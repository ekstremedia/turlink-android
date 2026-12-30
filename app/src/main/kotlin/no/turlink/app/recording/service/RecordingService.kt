package no.turlink.app.recording.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.data.db.storageNet
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowText
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.SyncBeat

/**
 * The foreground service that keeps a recording alive while the screen is off or the app is in the background (decision 15, R13 to
 * R15). It owns the [Recorder] ([RecordingGraph.newRecorder]) and the sensors; the screens give the recorder their commands through
 * [RecordingHost], and the service watches the recorder and keeps the one notification and the questions in line with it. What it
 * decides is in [RecordingSession] (tested on the JVM); this class wires that to the platform.
 *
 *  - Foreground service type `location`; **no background-location permission**: a `location` service started while the app is on the
 *    screen may keep reading the position (the person pressed Record there).
 *  - One notification: Pause and Stop while recording, Continue and Stop while paused. It shows the running time and the distance
 *    and nothing else.
 *  - After a kill or a restart the system may bring the service back ([START_STICKY]); a start from the background is then refused on
 *    Android 12 and later, and the one "Resume recording" notification is posted instead (R15): its tap opens the app, which starts
 *    the service again from the foreground. The service never starts the recording by itself, only continues one the person began.
 *  - **The service keeps the processor awake only while the walk is shared live, or while a Stop of that sharing has not got
 *    through and friends may still see** ([SharingAwake], D72). Otherwise the fused provider and the sensors keep theirs, and the
 *    app holds none (D26).
 *  - While the walk is shared, the beat also renews the lease ([no.turlink.app.sync.LiveSharing]); the notification says where
 *    the sharing stands, and one more says so when it stops by itself.
 *  - For as long as a walk is on, paused too, the danger warnings are kept through it ([no.turlink.app.warnings.WarningsClient.walk]).
 *  - When the walk is over the upload gets one bounded round, the system's schedule is brought in line ([RecordingGraph.scheduleUpload])
 *    and the service ends.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + storageNet())
    private val graph by lazy { RecordingGraph.get(this) }
    private val sensors by lazy { SensorCollector(this, graph.clock) }
    private val awake by lazy { SharingAwake(this) }
    private var recorder: Recorder? = null
    private var session: RecordingSession? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        RecordingNotifications.ensureChannels(this)
        val action = intent?.action
        if (!enterForeground()) {
            // R15: a start the system refuses (from the background, or without the location permission) leaves one notification to
            // tap, and no service. Stopping at once is what the system expects of a service that cannot go to the foreground.
            scope.launch {
                try {
                    RecordingResume.postIfWalkRunning(this@RecordingService)
                } finally {
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        val button = NotifyAction.fromIntentAction(action)
        scope.launch {
            val current = ensure()
            when {
                action == ACTION_START -> current.begin(restore = false)
                button != null -> current.command(button)
                else -> current.begin(restore = true)
            }
        }
        return START_STICKY
    }

    /** The service's first notification, made at once (the system allows a few seconds); false when the system refuses the service. */
    private fun enterForeground(): Boolean {
        if (foreground) return true
        val plan = RecordingNotifications.plan(NotificationKind.RECORDING, time = NumbersFormat.runningTime(0), distance = distance(0.0))
        return try {
            ServiceCompat.startForeground(
                this,
                RecordingNotifications.id(NotificationKind.RECORDING),
                RecordingNotifications.build(this, plan),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            foreground = true
            true
        } catch (_: Exception) {
            // `SecurityException` (no location permission or no while-in-use grant) and the 12+ start-from-background refusal.
            false
        }
    }

    /** The session of this service, made once with its recorder. */
    private fun ensure(): RecordingSession {
        session?.let { return it }
        val location =
            FusedLocationFeed(
                this,
                intervalSeconds = { graph.settings.settings.value.interval.seconds },
                pressureHpa = { sensors.barometerHpa() },
            )
        val made = graph.newRecorder(feed = location, scope = scope, sensors = { sensors })
        val created = RecordingSession(made, ports)
        recorder = made
        session = created
        RecordingHost.attach(made)
        watch(made, created, location)
        return created
    }

    private val ports =
        object : SessionPorts {
            override suspend fun flushUpload() {
                withContext(Dispatchers.IO) { withTimeoutOrNull(FLUSH_MS) { runCatching { graph.uploader.flush() } } }
            }

            override suspend fun scheduleUpload() {
                withContext(Dispatchers.IO) { runCatching { graph.scheduleUpload(applicationContext) } }
            }

            override suspend fun discardRecording() {
                graph.discardRecording()
            }

            override suspend fun stopWhereStill() {
                graph.stopWhereStill()
            }

            override fun couldNotStart() = RecordingHost.tellNoRoom()

            override fun showPrompt(kind: NotificationKind) = postPrompt(kind)

            override fun cancelPrompt(kind: NotificationKind) = cancel(kind)

            override fun endService() {
                ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            override fun screenInFront() = RecordingHost.visible.value
        }

    /** Keeps the notification, the sensors and the questions in line with the recorder, and ends the service when the walk is over. */
    private fun watch(
        current: Recorder,
        session: RecordingSession,
        location: FusedLocationFeed,
    ) {
        scope.launch {
            current.state.map { it.phase }.distinctUntilChanged().collect { phase ->
                if (phase == Phase.RECORDING) sensors.start(graph.settings.settings.value.sensors) else sensors.stop()
                // Read again by the session: a stale idle that was queued before the walk began must not end it.
                if (phase == Phase.IDLE) session.idled()
            }
        }
        scope.launch {
            // The questions are posted when they are asked, and again when the person leaves the map while one is open.
            combine(current.state, RecordingHost.visible) { state, _ -> state }.collect { state ->
                refresh(state)
                session.prompts(state)
            }
        }
        scope.launch {
            // R25: an interval or a sensor changed in the middle of a walk is used at once.
            var last = graph.settings.settings.value
            graph.settings.settings.collect { now ->
                val change = LiveSettings.react(last, now, current.state.value.phase)
                last = now
                if (change.restartFeed) location.restart()
                change.sensors?.let(sensors::start)
            }
        }
        scope.launch {
            // What the sharing stands at, also straight after a choice made on the screen: the screen may go off at once.
            graph.sharing.state.map { it.sign to it.awake }.distinctUntilChanged().collect {
                awake.keep(graph.sharing.state.value.awake)
                refresh(current.state.value)
            }
        }
        scope.launch {
            // A route that is followed has its line in the notification (D90): at once when it says something else.
            val style = NumbersFormat.style(AppLocale.of(this@RecordingService).tag)
            FollowHost.state.map { route -> route?.let { FollowText.of(it, walking = true, style) } }.distinctUntilChanged().collect {
                refresh(current.state.value)
            }
        }
        // "Sharing" on the notification ends when the server's last answer does, also while a request is out.
        scope.launch { graph.sharing.watch() }
        scope.launch {
            // Told once for each way it ended, not again at every beat: a swiped notification stays away.
            graph.sharing.state
                .map { if (it.running && it.phase == SharePhase.OFF) it.ended else null }
                .distinctUntilChanged()
                .collect { ended ->
                    if (ended != null) postPrompt(NotificationKind.SHARE_ENDED) else cancel(NotificationKind.SHARE_ENDED)
                }
        }
        // The danger warnings are kept for as long as this walk is on and the service runs (R52). On the main thread, as their
        // client is. A fix is the walk's own wake-up: nothing is woken or started for them.
        scope.launch(Dispatchers.Main) {
            current.state
                .map { it.phase != Phase.IDLE }
                .distinctUntilChanged()
                .collectLatest { on -> if (on) graph.warnings.walk() }
        }
        scope.launch(Dispatchers.Main) { current.state.collect { graph.warnings.beat() } }
        scope.launch {
            var round = 0
            val sync = SyncBeat(scope, graph.uploader, graph.sharing)
            while (true) {
                delay(BEAT_MS)
                current.tick()
                awake.keep(graph.sharing.state.value.awake)
                // Every third beat: the live upload is not a reason to wake the radio every five seconds. A walk that is shared
                // is also sent while paused (what was recorded before the pause), at the upload's own cadence.
                val due = ++round % UPLOAD_EVERY_BEATS == 0 && current.state.value.phase == Phase.RECORDING
                sync.beat(upload = due || graph.sharing.state.value.standing)
                awake.keep(graph.sharing.state.value.awake)
                refresh(current.state.value)
            }
        }
    }

    private fun refresh(state: RecorderState) {
        val sharing = graph.sharing.state.value.sign
        val now = RecordingNotifications.ongoing(this, state, graph.clock.now(), sharing, FollowHost.state.value) ?: return
        post(RecordingNotifications.id(NotificationKind.RECORDING), now)
    }

    private fun postPrompt(kind: NotificationKind) {
        val plan = RecordingNotifications.plan(kind, time = "", distance = "")
        post(RecordingNotifications.id(kind), RecordingNotifications.build(this, plan))
    }

    private fun cancel(kind: NotificationKind) {
        getSystemService(NotificationManager::class.java)?.cancel(RecordingNotifications.id(kind))
    }

    private fun post(
        id: Int,
        notification: Notification,
    ) {
        // Without the notification permission this is dropped by the system, and the foreground service's own stays.
        runCatching { getSystemService(NotificationManager::class.java)?.notify(id, notification) }
    }

    private fun distance(metres: Double): String = NumbersFormat.distanceKm(metres, NumbersFormat.style(AppLocale.of(this).tag))

    override fun onDestroy() {
        sensors.stop()
        recorder?.let(RecordingHost::detach)
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "no.turlink.app.recording.START"
        const val ACTION_RESTORE = "no.turlink.app.recording.RESTORE"

        private const val BEAT_MS = 5_000L
        private const val UPLOAD_EVERY_BEATS = 3
        private const val FLUSH_MS = 10_000L

        fun intent(
            context: Context,
            action: NotifyAction,
        ): Intent = Intent(context, RecordingService::class.java).setAction(action.intentAction)

        /** Whether the app may read the position now: without it the service cannot be a `location` service at all. */
        fun mayRecord(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /**
         * Starts a recording: called from the screen, with the app in front (the only place the system allows it). False when the
         * system refuses (no location permission, or the app is not in front after all): nothing was started.
         */
        fun start(context: Context): Boolean = launch(context, ACTION_START)

        /** Takes up a walk the device holds as running (after a kill): the app is in front, so the service may start. */
        fun restore(context: Context): Boolean = launch(context, ACTION_RESTORE)

        private fun launch(
            context: Context,
            action: String,
        ): Boolean {
            // No permission, no service: a service that cannot enter the foreground is the system's crash, not a note.
            if (!mayRecord(context)) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java).setAction(action))
                true
            } catch (_: Exception) {
                // `ForegroundServiceStartNotAllowedException` (Android 12+) and `SecurityException`.
                false
            }
        }
    }
}

/** The one notification a killed walk leaves (R15): nothing is posted for a walk that was paused, finished or never was. */
object RecordingResume {
    /** Posts the "Resume recording" notification if this device holds a walk to take up ([RecordingGraph.runningWalk]) that was running, not paused. */
    suspend fun postIfWalkRunning(context: Context) {
        val graph = RecordingGraph.get(context)
        val owner = graph.login.current()?.owner ?: Owners.GUEST
        val waiting = graph.runningWalk(owner)
        if (waiting == null || waiting.paused) return
        RecordingNotifications.ensureChannels(context)
        val plan = RecordingNotifications.plan(NotificationKind.RESUME, time = "", distance = "")
        val manager = context.getSystemService(NotificationManager::class.java)
        runCatching { manager?.notify(RecordingNotifications.id(NotificationKind.RESUME), RecordingNotifications.build(context, plan)) }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(RecordingNotifications.id(NotificationKind.RESUME))
    }
}
