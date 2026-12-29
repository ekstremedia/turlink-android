package no.turlink.app.follow

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.data.db.storageNet
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.service.NotificationKind
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.PositionSource
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.recording.service.RecordingNotifications
import no.turlink.app.recording.service.RecordingService
import no.turlink.app.trips.TripsCache

/**
 * The foreground service that follows a route while the screen is off (R27, decisions D32 and D35): the same kind (`location`) and the
 * same permissions as the recording's, **no background-location permission** (the person pressed Follow with the app on the screen),
 * and **no network for the route**: the one it follows is the copy `TripsCache.follow` wrote on the device before this was started.
 * While it follows, the danger warnings are kept through it (R52, D82), which are the same requests for every route.
 *
 * What it decides is in [FollowSession] (tested on the JVM). It keeps the one ongoing notification (how it stands with the route, with Stop;
 * "waiting" until the first position, never a distance it does not know), and for whoever asked to be told it buzzes and posts an
 * alert when they leave the route. **The route is a line to look at, and not a task** (R27, D89): it ends at Stop, and by itself once
 * the person has come to its end and been away from it for a while ([FollowSession.OVER_MS]).
 *
 * **It survives a kill**: it is [START_STICKY], and a start with no intent (the system's) takes the route the device still flags as
 * followed, with what was asked of it (Stop clears the flag, so a route that was stopped never comes back). **It fails closed**: when the system
 * refuses the start, when the route cannot be followed, or when the position stops coming (the permission was taken away), the flag
 * is cleared, the bar goes, and the person is told (an alert and the toast), never a bar of "0 km left" that nobody feeds.
 *
 * **With a walk recorded there is one notification for both** (D90): the recording's, which this service is then in the foreground with too.
 *
 * Every start, also the second of a switch to another route, calls `startForeground` again: the system asks for it at each
 * `startForegroundService`, and a service that skipped it would be killed with a "did not start in time" error.
 */
class FollowService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + storageNet())
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        FollowNotifications.ensureChannels(this)
        if (intent?.action == ACTION_STOP) {
            if (intent.getBooleanExtra(EXTRA_BY_PERSON, false)) FollowHost.stoppedByPerson()
            finish(startId)
            return START_NOT_STICKY
        }
        if (!enterForeground()) {
            // The system refuses a start from the background (also its own restart of this service) or without the location
            // permission: nothing is followed, and the person is told.
            watching?.cancel()
            scope.launch { fail(startId) }
            return START_NOT_STICKY
        }
        watching?.cancel()
        watching = scope.launch { follow(startId) }
        return START_STICKY
    }

    private fun walks(state: RecorderState) = state.phase != Phase.IDLE && state.walk != null

    /** The walk's own notification, where one is recorded: it has the route's line too, and this service is in the foreground with it (D90). */
    private fun ofWalk(): Notification? {
        val graph = RecordingGraph.get(this)
        val state =
            RecordingHost.recorder.value
                ?.state
                ?.value
                ?.takeIf(::walks) ?: return null
        return RecordingNotifications.ongoing(this, state, graph.clock.now(), graph.sharing.state.value.sign, FollowHost.state.value)
    }

    /** With a walk recorded the recording's service keeps the notification that both are in the foreground with. */
    private var joined = false

    /** The notification this service is in the foreground with: the walk's, or its own. */
    private var stands = FollowNotifications.id(FollowNoteKind.ONGOING)

    /**
     * A walk began or ended. The system may refuse to change the notification while the app is out of sight: then this service keeps the one it
     * stands on, and writes its own words on it, so that the numbers of a finished walk do not stay.
     *
     * With nothing followed the service is on its way out: "Remove everything" drops the walk just after the route, and the storage that is
     * being erased is not to be asked for then.
     */
    private fun moveTo(walks: Boolean) {
        if (FollowHost.state.value == null) return
        if (walks == joined || enterForeground()) return
        joined = walks
        shown = null
        FollowHost.state.value?.let(::show)
    }

    /**
     * Puts the notification up as the foreground one: the walk's, or this one's own; false when the system refuses. It is called again when a
     * walk begins or ends. The system takes down the one that is left, but not while the other service still stands on it.
     */
    private fun enterForeground(): Boolean {
        val walk = ofWalk()
        val own = FollowHost.state.value?.let(::said) ?: WAITING
        val id = if (walk != null) RecordingNotifications.id(NotificationKind.RECORDING) else FollowNotifications.id(FollowNoteKind.ONGOING)
        return try {
            ServiceCompat.startForeground(
                this,
                id,
                walk ?: FollowNotifications.build(this, FollowNotifications.plan(FollowNoteKind.ONGOING, own)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            joined = walk != null
            stands = id
            shown = own.takeUnless { joined }
            true
        } catch (_: Exception) {
            // `SecurityException` (no location permission) and the Android 12+ refusal of a start from the background.
            false
        }
    }

    /**
     * Whose route is followed: the signed-in account's or, with nobody signed in, the guest's. Where the guest follows none it is that
     * of the account whose login ended by itself on the way, as with a walk ([no.turlink.app.recording.runningWalk]).
     */
    private suspend fun owner(): Owner {
        val graph = RecordingGraph.get(this)
        graph.login.current()?.let { return it.owner }
        val ended = graph.login.ended() ?: return Owners.GUEST
        return if (graph.tripsCache.followed(Owners.GUEST) == null && graph.tripsCache.followed(ended) != null) ended else Owners.GUEST
    }

    /** The route is no longer "the followed": a service started again by the system must not take it up. A closed database is a no-op. */
    private suspend fun clearFlag() {
        runCatching {
            val graph = RecordingGraph.get(this)
            setOfNotNull(following, owner(), graph.login.ended()).forEach { graph.tripsCache.stopFollowing(it) }
        }
    }

    /** Whose route is followed: another account may have logged in since. */
    private var following: Owner? = null

    /** Reads the route from the device (never the network) and follows it position by position until Stop or a failure. */
    private suspend fun follow(startId: Int) {
        val graph = RecordingGraph.get(this)
        val owner = owner()
        following = owner
        FollowHost.owner = owner
        // A flagged route that cannot be followed is a failure the person is told of, and so is one that cannot be read (the storage is
        // full, and the database does not open). No flag at all is a Stop that came first.
        val session =
            try {
                FollowSession.resume(graph.tripsCache, owner, graph.io)
                    ?: if (graph.tripsCache.followed(owner) == null) return finish(startId) else null
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return fail(startId)
        // Another route may have been followed until now: nothing is known of this one before its first position.
        show(session.state)
        coroutineScope {
            val asks = launch { FollowHost.asks.collect { ask -> heed(session, ask, graph.tripsCache, owner) } }
            val walks =
                launch {
                    RecordingHost.state
                        .map(::walks)
                        .distinctUntilChanged()
                        .collect(::moveTo)
                }
            // The danger warnings are kept for as long as the route is followed (R52); each position is their wake-up.
            val warnings = graph.warnings
            val warned = launch { warnings.walk() }
            var missing = launch { sayLost(session) }
            positions(this@FollowService)
                .catch { }
                .collect { position ->
                    missing.cancel()
                    val asked = session.state.aim
                    val events = session.take(position.at.lat, position.at.lon, SystemClock.elapsedRealtime())
                    warnings.beat()
                    show(session.state)
                    events.forEach { tell(it, session.state) }
                    // A goal that is reached goes by itself.
                    if (session.state.aim != asked) keepAim(session, graph.tripsCache, owner)
                    if (session.over) {
                        finish(startId)
                        return@collect
                    }
                    missing = launch { sayLost(session) }
                }
            asks.cancel()
            walks.cancel()
            warned.cancel()
            missing.cancel()
        }
        // The position ended (the permission was taken away, the provider is gone): nobody feeds this route.
        fail(startId)
    }

    /** With no position for a while the bar says so, and never goes on saying "On the route" (R27). */
    private suspend fun sayLost(session: FollowSession) {
        delay(LOST_MS)
        session.lose()
        show(session.state)
    }

    /** Does what the person asked of the route. */
    private suspend fun heed(
        session: FollowSession,
        ask: FollowAsk,
        cache: TripsCache,
        owner: Owner,
    ) {
        when (ask) {
            is FollowAsk.Aim -> session.aim(ask.goal)
            is FollowAsk.AimNear -> session.aimNear(ask.at)
            is FollowAsk.Tell -> session.tell(ask.on)
        }
        show(session.state)
        // Whoever no longer wants to be told has no use for what they were told.
        if (!session.state.aim.tell) cancel(FollowNoteKind.OFF_ROUTE)
        keepAim(session, cache, owner)
    }

    /** Writes what is asked of the route, so that a service that was killed goes on with it. */
    private suspend fun keepAim(
        session: FollowSession,
        cache: TripsCache,
        owner: Owner,
    ) {
        // A Stop meanwhile ends what called this too: it must not go on and put the notification up again.
        runCatching { cache.keepAim(owner, session.state.uuid, session.state.aim) }.onFailure { if (it is CancellationException) throw it }
    }

    /** What the ongoing notification says now: it is posted anew only when that is something else. */
    private var shown: FollowText.Said? = null

    private fun show(state: FollowState) {
        FollowHost.set(state)
        val said = said(state)
        if (joined || said == shown) return
        shown = said
        post(FollowNoteKind.ONGOING, said)
    }

    /** One thing that whoever asked is told: a buzz, and a note of having left the route for as long as that is so. */
    private fun tell(
        event: FollowEvent,
        state: FollowState,
    ) {
        FollowHost.emit(event)
        FollowHaptics.play(this, event)
        if (event == FollowEvent.STRAYED) post(FollowNoteKind.OFF_ROUTE, said(state)) else cancel(FollowNoteKind.OFF_ROUTE)
    }

    private fun post(
        kind: FollowNoteKind,
        said: FollowText.Said,
    ) {
        val notification: Notification = FollowNotifications.build(this, FollowNotifications.plan(kind, said))
        // Without the notification permission the system drops this, and the foreground service's own stays.
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(
                if (kind ==
                    FollowNoteKind.ONGOING
                ) {
                    stands
                } else {
                    FollowNotifications.id(kind)
                },
                notification,
            )
        }
    }

    private fun cancel(kind: FollowNoteKind) {
        getSystemService(NotificationManager::class.java)?.cancel(FollowNotifications.id(kind))
    }

    private fun said(state: FollowState): FollowText.Said {
        val walking =
            (
                RecordingHost.recorder.value
                    ?.state
                    ?.value
                    ?.phase ?: Phase.IDLE
            ) != Phase.IDLE
        return FollowText.of(state, walking, NumbersFormat.style(AppLocale.of(this).tag))
    }

    /** The person's own Stop, or the end of a route that is behind them: the flag, the bar and the service go. */
    private fun finish(startId: Int) {
        // No position is taken after this: one that came while the flag is being cleared would bring the bar back, for good.
        watching?.cancel()
        FollowHost.clear()
        cancel(FollowNoteKind.OFF_ROUTE)
        scope.launch {
            clearFlag()
            endService(startId)
        }
    }

    /** The route could not be followed: the flag and the bar go, the person is told (the toast reads the event, the alert stays). */
    private suspend fun fail(startId: Int) {
        clearFlag()
        FollowHost.clear()
        FollowHost.emit(FollowEvent.FAILED)
        cancel(FollowNoteKind.OFF_ROUTE)
        endService(startId)
        // After the foreground notification is gone, so that stopping it does not take the alert with it.
        post(FollowNoteKind.FAILED, WAITING)
    }

    /** Ends the service: unless a newer start has come since [startId] (a Follow right after a Stop), which keeps it. */
    private fun endService(startId: Int) {
        watching?.cancel()
        if (stopSelfResult(startId)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_FOLLOW = "no.turlink.app.follow.FOLLOW"
        const val ACTION_STOP = "no.turlink.app.follow.STOP"

        /** On an [ACTION_STOP] that the person pressed (the notification's button), not one the app sends itself. */
        const val EXTRA_BY_PERSON = "by_person"

        /** The position comes every other second: with none for so long there is none. */
        const val LOST_MS = 30_000L

        private val WAITING = FollowText.Said(R.string.map_status_waiting)

        /** Where the position comes from: the fused provider, and a test's own flow in the tests. */
        @Volatile
        internal var positions: (Context) -> Flow<Position> = { PositionSource(it).positions() }

        /**
         * Starts following the route kept on the device: called from the screen, with the app in front (the only place the system allows
         * it). False when the system refuses (no location permission, or the app is not in front after all): nothing was started.
         */
        fun start(context: Context): Boolean {
            if (!RecordingService.mayRecord(context)) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, FollowService::class.java).setAction(ACTION_FOLLOW))
                true
            } catch (_: Exception) {
                false
            }
        }

        /** Ends the following: the bar goes and the service stops. */
        fun stop(context: Context) {
            FollowHost.clear()
            runCatching { context.startService(Intent(context, FollowService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
