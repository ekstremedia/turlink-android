package no.turlink.app.ui.map

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owed
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.BrowseApi
import no.turlink.app.trips.DevicePoint
import no.turlink.app.trips.DeviceTracks
import no.turlink.app.trips.DeviceTrip
import no.turlink.app.trips.Following
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.TripsDeps
import no.turlink.app.trips.TripsSettings

/**
 * The map's world for [no.turlink.app.trips.TripsModel]: the graph's login, stores and cache, the screen's position and settings, the
 * device's walks, and the follow service. Thin on purpose: every decision is in the model, which is tested with fakes.
 */
internal class AndroidTripsDeps(
    private val app: Application,
    private val graph: () -> RecordingGraph,
    private val position: () -> LatLon?,
    private val walking: () -> Boolean,
    private val settings: () -> DeviceSettings,
    private val changed: () -> Unit,
    private val seen: () -> Unit = {},
    private val visibility: () -> TrackVisibility = { TrackVisibility(settings().tracks) },
    /** Who the screen may read and ask for: the map's model leaves out the login of an account that has been left. */
    private val current: suspend () -> Login? = { graph().login.current() },
    /** A log out is under way, which ends what is followed. */
    private val leaving: () -> Boolean = { false },
) : TripsDeps {
    override suspend fun forgetStatistics(owner: Owner) = graph().forgetStatistics(owner)

    override fun sharedSeen() = seen.invoke()

    override suspend fun heard(
        token: String,
        reply: Reply,
    ) {
        graph().heard(token, reply)
    }

    override val api: BrowseApi get() = graph().tripsApi
    override val cache: TripsCache get() = graph().tripsCache
    override val owed: Owed get() = graph().owed

    override suspend fun login(): Login? = current()

    override fun walking() = walking.invoke()

    override fun position() = position.invoke()

    override suspend fun zones(): List<Zone>? = runCatching { graph().walks.zones() }.getOrNull()

    override suspend fun discarded(owner: Owner): Set<String> =
        runCatching {
            graph().walks.pendingDiscards(owner).toSet()
        }.getOrDefault(emptySet())

    override fun settings() = settings.invoke().let { TripsSettings(visibility.invoke(), it.heat, it.heatFriends) }

    override fun now() = System.currentTimeMillis()

    override suspend fun deviceTrips(owner: Owner): List<DeviceTrip> =
        runCatching { graph().walks.walks(owner) }.getOrDefault(emptyList()).map(DeviceTools::trip)

    override suspend fun devicePoints(
        owner: Owner,
        uuid: String,
    ): List<DevicePoint> =
        runCatching {
            DeviceTracks.points(graph().originals.originals(owner, uuid), graph().walks.walk(uuid)?.cut)
        }.getOrElse { failure ->
            // A refresh cancels the previous read. TripsModel would cache an empty result as a walk with no visible points.
            if (failure is CancellationException) throw failure
            emptyList()
        }

    // The model is the main thread's (D35): what is heavy here moves to the disk's own threads and comes back.
    override suspend fun deleteSaved(uuid: String) =
        withContext(Dispatchers.IO) {
            val g = graph()
            val signedInAs = g.login.current()?.owner
            // Written down before anything is waited for, since the process may end first: the system's next round then finishes it.
            val here = g.library.markDiscarded(uuid)
            // A trip of the account that this device does not hold waits for nothing: only the server is to be told.
            if (!here && signedInAs != null && signedInAs != Owners.GUEST) g.walks.queueDiscard(signedInAs, uuid)
            g.scheduleUpload(app)
            if (here) g.library.discard(uuid, signedInAs)
            g.trackChoices.forgetTrip(signedInAs ?: Owners.GUEST, uuid)
            g.scheduleUpload(app)
            changed()
        }

    override suspend fun renameDevice(
        uuid: String,
        name: String,
    ) = withContext(Dispatchers.IO) {
        graph().walks.updateWalk(uuid) { it.copy(typedName = name) }
        changed()
    }

    override fun followRenamed(
        uuid: String,
        name: String,
    ) = FollowHost.rename(uuid, name)

    override suspend fun startFollowing(): Boolean = !leaving() && FollowService.start(app)

    override fun following() = FollowHost.state.value?.let { Following(it.uuid, FollowHost.owner) }

    override fun stopFollowing() {
        // Nothing is stopped that is not running: a stop intent would start the service just to end it.
        if (FollowHost.state.value != null) FollowService.stop(app)
    }
}

/** Walks as the model's trips. */
internal object DeviceTools {
    private const val MS_PER_S = 1000

    fun trip(walk: Walk) =
        DeviceTrip(
            uuid = walk.uuid,
            name = walk.typedName?.takeIf { it.isNotBlank() } ?: walk.name?.takeIf { it.isNotBlank() },
            // The numbers of a trip whose ends were cut are the server's (R44).
            startedAtMs = walk.cut?.startedAtMs ?: walk.startedAtMs,
            utcOffsetS = walk.utcOffsetS,
            running = walk.running,
            distanceM = walk.cut?.distanceM ?: walk.distanceM,
            onServer = walk.created || walk.putSent,
            runMs = walk.cut?.durationS?.let { (it * MS_PER_S).toLong() } ?: walk.runMs,
            ascentM = walk.cut?.ascentM,
            endedAtMs = walk.cut?.endedAtMs ?: walk.endedAtMs,
        )
}
