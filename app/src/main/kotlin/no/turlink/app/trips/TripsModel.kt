package no.turlink.app.trips

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owed
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.Zone
import no.turlink.app.sync.LiveSharing
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** The map's own box and zoom once it has settled. */
data class SettledView(
    val box: Box,
    val zoom: Double,
)

/** The three switches the model reads from the device's settings. */
data class TripsSettings(
    /** Which of the person's own trips are on the map. */
    val tracks: TrackVisibility,
    val heat: Boolean,
    val heatFriends: Boolean,
)

/** A trip this device holds, as the model needs it (the screen builds it from a walk). [name] is the typed or the server's, or null. */
data class DeviceTrip(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val utcOffsetS: Int,
    val running: Boolean,
    val distanceM: Double,
    /** The server may hold it: a rename and a delete go there too. */
    val onServer: Boolean,
    /** The running time in milliseconds, as the web's `trip.runMs`: the review's time. */
    val runMs: Long = 0,
    /** The ascent as the server counted it, of a trip whose ends were cut (R44); null where it is worked out from the points. */
    val ascentM: Double? = null,
    /** A finished walk's actual end, including any pauses. */
    val endedAtMs: Long? = null,
)

/** A fix of a trip of the device, hidden-zone fixes already left out. */
data class DevicePoint(
    val lon: Double,
    val lat: Double,
    val ele: Double?,
    val newSegment: Boolean,
    /** When it was recorded (ms since 1970): what the smoothing of the height goes by. Null for a drawn point, or from a copy without times. */
    val timeMs: Long? = null,
)

/** What the model needs of the world; the screen's model builds it, a test fakes it. */
interface TripsDeps {
    val api: BrowseApi
    val cache: TripsCache

    /** Deletes the copies that are to go, later where the storage is full: a trip leaves the screen all the same. */
    val owed: Owed

    /** Retire the old calendar after an exclusion, removal or cut. */
    suspend fun forgetStatistics(owner: Owner) = Unit

    /** The login on this device, or null for a guest. */
    suspend fun login(): Login?

    /** Whether a walk is recorded or paused: no request about other trips is made then, and no review opens (R19). */
    fun walking(): Boolean

    fun position(): LatLon?

    /** The hidden zones, or null when they could not be read: nothing is asked of the server then (fail closed). */
    suspend fun zones(): List<Zone>?

    /** Trips the person deleted whose delete the server has not answered yet: they are not shown again meanwhile. */
    suspend fun discarded(owner: Owner): Set<String>

    fun settings(): TripsSettings

    fun now(): Long

    /** The finished and running trips of [owner] this device holds, newest first. */
    suspend fun deviceTrips(owner: Owner): List<DeviceTrip>

    /** The places of one of those trips, the originals outside the hidden zones. */
    suspend fun devicePoints(
        owner: Owner,
        uuid: String,
    ): List<DevicePoint>

    /** Deletes a trip of the account or the device where it is (`Library.discard` and the server's delete). */
    suspend fun deleteSaved(uuid: String)

    /** Gives a trip of the device a name the person typed. */
    suspend fun renameDevice(
        uuid: String,
        name: String,
    )

    /** Starts the service that follows the route kept on the device; false when the system refused. */
    suspend fun startFollowing(): Boolean

    fun stopFollowing()

    /** The route that is followed now and whose it is, or null: the service outlives the screen and its model. */
    fun following(): Following? = null

    /** A trip was renamed: the bar of a route being followed says the new name too. */
    fun followRenamed(
        uuid: String,
        name: String,
    ) = Unit

    /** The list of what friends shared was read and marked as seen (`204`): the menu's count of it goes (decision 7). */
    fun sharedSeen() = Unit

    /** A request made with [token] was answered: a `401` in [reply] goes to the login (`RecordingGraph.heard`). */
    suspend fun heard(
        token: String,
        reply: Reply,
    ) = Unit
}

/** A route being followed: its uuid on the device, and the account or guest who follows it. */
data class Following(
    val uuid: String,
    val owner: Owner,
)

enum class HeatStatus { OFF, LOADING, READY, TOO_WIDE, FAILED }

enum class FinderStatus { IDLE, LOADING, READY }

enum class ReviewStatus { LOADING, READY, FAILED }

enum class RenameResult { OK, INVALID, GONE, FAILED, SHARED }

data class HeatState(
    val status: HeatStatus = HeatStatus.OFF,
    val trails: List<HeatTrail>? = null,
    val friends: Boolean = false,
    /** Only a successful server reply can tell us that a walk at an earlier press has gone. */
    val confirmed: Box? = null,
)

/** One place of the profile: where on the map, how high and how far along the trip. */
data class Sample(
    val at: LonLatPoint,
    val ele: Double?,
    val alongM: Double,
)

/** Where the handle's dot is. */
data class Dot(
    val at: LonLatPoint,
    val alongM: Double,
)

/** The numbers and the line of a trip in review, from the device or the server. */
data class ReviewTrip(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val utcOffsetS: Int,
    val distanceM: Double?,
    val ascentM: Double?,
    val durationS: Double?,
    /** Every segment of the line, at most [TripsModel.ROUTE_POINTS] points in all: what is drawn and what is followed. */
    val segments: List<List<LonLatPoint>>,
    /** At most 300 places along the line, in order: where the handle's dot can be, and the profile. */
    val samples: List<Sample>,
    /** The device holds the walk: its GPX is the original. */
    val onDevice: Boolean,
    /** The server holds it as the account's own: a rename and a delete go there too. */
    val onServer: Boolean,
    /** The trip as a track, as it is kept for following. */
    val track: ServerTrack,
    /** What the account may do with a trip of the server's (`owner`, `friend`, `link`); null for a device's own. */
    val access: String? = null,
    /** The sharer's name of a friend's trip ("Shared by {name}"); null for any other, and for a friend's trip read from the kept copy. */
    val owner: String? = null,
    /** Whether the share of a friend's trip allows the GPX file. Never true from a kept copy: offline it is not offered. */
    val gpx: Boolean = false,
    /** An unfinished recording opened from Statistics is a read-only snapshot and is never cached as a finished route. */
    val running: Boolean = false,
    /** The recorded end is distinct from the time spent walking. */
    val endedAtMs: Long? = null,
)

data class Review(
    val uuid: String,
    val status: ReviewStatus,
    val trip: ReviewTrip? = null,
    /** 0 to 1 along the samples (the profile's horizontal axis). */
    val progress: Double = 0.0,
    val playing: Boolean = false,
    /** Owner readings stay in this review only. They never travel with a cached or followed route. */
    val walkStats: WalkStatsPanel? = null,
)

/** What the screen reads of the other trips. */
data class TripsState(
    /** The account's trips the server drew a line for, newest first: kept on the device too (D31). */
    val ghosts: List<Ghost> = emptyList(),
    /** The account's own list, for the rows of trips this device does not hold: the newest hundred, or all of it ([listComplete]). */
    val listed: List<ListedTrip> = emptyList(),
    /** Every page of the account's list was read: a trip that is not in it is no trip of the account. */
    val listComplete: Boolean = false,
    /** The pictures of the device's own trips for the finder's rows. */
    val pictures: Map<String, List<List<LonLatPoint>>> = emptyMap(),
    /** How far each trip is from the position, in metres, for those within [TripsModel.NEARBY_M] (R39). */
    val away: Map<String, Double> = emptyMap(),
    val finder: FinderStatus = FinderStatus.IDLE,
    val review: Review? = null,
    val heat: HeatState = HeatState(),
    /** What friends shared with the account, newest share first; their lines come with the review, cut as the share says (10b). */
    val shared: List<SharedListed> = emptyList(),
    /** The list of what friends shared was read: an empty one means that nobody shared anything. */
    val sharedKnown: Boolean = false,
)

/** One row of the finder (R39). */
data class FinderRow(
    val uuid: String,
    /** The trip's own name; null when it has none: the screen names it by its day. */
    val name: String?,
    /** Null for a friend's trip that is too short to show ([SharedListed.startedAtMs]): it has no day, and is not [openable]. */
    val startedAtMs: Long?,
    val utcOffsetS: Int,
    val distanceM: Double?,
    val lines: List<List<LonLatPoint>>?,
    val recording: Boolean,
    /** A trip being recorded cannot be reviewed. */
    val openable: Boolean,
    /** Metres from the position to the trip's nearest point, for a Nearby row. */
    val awayM: Double?,
    /** The sharer's name of a "Shared with me" row; null for the rest. */
    val owner: String? = null,
    /** The device holds this trip (a running one is this device's own walk, not another device's). */
    val onDevice: Boolean = false,
    /** When the server last heard of a trip on another device that is neither ended nor in the news ([ListedTrip.quietSinceMs]). */
    val heardAtMs: Long? = null,
)

/** The finder's groups. A group with no rows is not drawn. */
data class FinderGroups(
    /** The person's own trips within [TripsModel.NEARBY_M] of the position, the newest first. */
    val nearby: List<FinderRow>,
    /** All the person's own trips, the near ones too, the newest first ("Mine spor", D48). */
    val own: List<FinderRow>,
    /** "Shared with me": what friends shared, with the sharer's name for the row's place (R39). */
    val shared: List<FinderRow>,
    /** Whether there is a position to be near: "no routes nearby" is said only then. */
    val hasPosition: Boolean,
)

/** The footprint at a trip's start. */
data class TripMarker(
    val uuid: String,
    val name: String?,
    val lon: Double,
    val lat: Double,
)

/** What My tracks draws: the lines, the trip each belongs to (`owners[i]` for `lines[i]`) and the footprints. */
data class TracksView(
    val lines: List<List<LonLatPoint>>,
    val owners: List<String>,
    val markers: List<TripMarker>,
) {
    /** The same without the trip [uuid]. */
    fun without(uuid: String?): TracksView {
        val kept = owners.indices.filter { owners[it] != uuid }
        return TracksView(kept.map(lines::get), kept.map(owners::get), markers.filter { it.uuid != uuid })
    }
}

/**
 * The trips of the map that the person did not just record: the ghosts of their other trips and the footprints at their starts
 * (R41), the finder's groups (R39), the review a tap opens, following a route (R27) and the heatmap (R30). A port of
 * `resources/js/trips/model.ts` that keeps what the server answered on the device (D31).
 *
 * The rules that matter are the web's, and each is a test: a view's ghosts are asked for when the view has settled, in a box larger
 * than the view, and not again while the view stays inside it; **every box passes `BoxPrivacy` first** and nothing is asked while the
 * zones are unread or a walk is recorded; an answer that comes after the account changed ([reset]) is dropped; and the route being
 * followed is **written to the device before the service is asked to start**, so that following never needs the network again.
 */
class TripsModel(
    private val deps: TripsDeps,
    private val scope: CoroutineScope,
    /** Where the answers are parsed and the nearest trips are worked out: never the main thread. */
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    /** A press can outlive the heat box it came from. This lookup stays on the device. */
    private val heatPage: (String) -> Boolean = { false },
) {
    private val mutable = MutableStateFlow(TripsState())

    /** What the screen reads. */
    val state: StateFlow<TripsState> = mutable.asStateFlow()

    private var lastView: SettledView? = null
    private var settleJob: Job? = null
    private var playJob: Job? = null
    private var heatAsked = 0
    private var finderAsked = 0
    private var nearbyKnown = false

    /** The account generation: [reset] moves it on, and everything that waits for the network checks it before it writes. */
    private var epoch = 0
    private var coveredLines = listOf<Covered>()
    private var coveredHeat: CoveredHeat? = null

    @Volatile
    private var followingUuid: String? = null

    /** Whose route is followed: [stopFollow] and [reset] clear that account's flag on the device, not the next one's. */
    @Volatile
    private var followingOwner: Owner? = null

    /** The last trips read for a review or a follow, so that Follow after a review asks nothing again. Guarded by itself. */
    private val loaded = LinkedHashMap<String, ReviewTrip>()

    /**
     * The lines of the device's own finished trips, read from the originals once (D35): the answers of the server move the screen
     * often, and the originals of thirty walks are many thousands of rows. A trip being recorded is never kept here, and
     * [invalidateDevice] empties it. Read by the screen's background thread and written by it.
     */
    private val deviceLines = ConcurrentHashMap<String, List<List<LonLatPoint>>>()

    private data class Covered(
        val box: Box,
        val at: Long,
    )

    private data class CoveredHeat(
        val box: Box,
        val friends: Boolean,
        val at: Long,
    )

    private class Session(
        val token: String,
        val owner: Owner,
    )

    private suspend fun session(): Session? = deps.login()?.let { Session(it.token, it.owner) }

    private suspend fun owner(): Owner = deps.login()?.owner ?: Owners.GUEST

    // ----------------------------------------------------------------------------------------------------------------
    // The account opens: what the device kept is shown at once

    /** The signed-in account's ghosts that the device kept are shown with no network (D31). Call it when an account is opened. */
    suspend fun activate() {
        val mine = epoch
        val session = session() ?: return
        val kept = deps.cache.ghosts(session.owner)
        if (mine != epoch || kept.isEmpty()) return
        mutable.update { it.copy(ghosts = mergeGhosts(it.ghosts, kept)) }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The ghosts

    private fun mergeGhosts(
        known: List<Ghost>,
        found: List<Ghost>,
    ): List<Ghost> {
        val byUuid = LinkedHashMap<String, Ghost>()
        known.forEach { byUuid[it.uuid] = it }
        found.forEach { byUuid[it.uuid] = it }
        return byUuid.values.sortedByDescending { it.startedAtMs }.take(TripsCache.GHOSTS_KEPT)
    }

    /**
     * What a whole answer for [box] does to the ghosts known: a ghost that has a place in the box and is not in the answer is gone
     * (deleted since, or cut away: a share ended, a hidden zone was added), and the answer replaces the rest (D35). An answer the
     * server stopped at its [limit] is not whole: a trip it left out may still be there, so it only adds.
     */
    private fun replaceGhosts(
        known: List<Ghost>,
        box: Box,
        found: List<Ghost>,
        complete: Boolean,
    ): List<Ghost> {
        val answered = found.map { it.uuid }.toSet()
        val kept = if (complete) known.filter { it.uuid in answered || !it.touches(box) } else known
        return mergeGhosts(kept, found)
    }

    /** Nothing of a trip stays on the screen: not as a ghost, a row, a picture or a distance. */
    private fun dropFromScreen(uuid: String) {
        // A removed walk changes the counts on neighbouring trails too. Drop the whole answer, including any in flight.
        if (heatPage(uuid) ||
            mutable.value.heat.trails
                ?.any { trail -> trail.walks.any { it.uuid == uuid } } == true ||
            mutable.value.heat.status == HeatStatus.LOADING
        ) {
            clearHeat()
        }
        mutable.update { s ->
            s.copy(
                ghosts = s.ghosts.filter { it.uuid != uuid },
                listed = s.listed.filter { it.uuid != uuid },
                shared = s.shared.filter { it.uuid != uuid },
                pictures = s.pictures - uuid,
                away = s.away - uuid,
            )
        }
    }

    /** Whether [session] is still the signed-in account: a write for an account that went is not made (the epoch is not enough). */
    private suspend fun stillSignedIn(session: Session): Boolean = deps.login()?.owner == session.owner

    /** [reply] to a request made with the token of [session]: a `401` is passed on to the login ([TripsDeps.heard]). */
    private suspend fun heard(
        session: Session,
        reply: Reply,
    ): Reply = reply.also { deps.heard(session.token, it) }

    /**
     * Asks the server for the ghosts crossing [box]. Returns the box that was sent (the rule for hidden zones may have widened it), or
     * null when nothing was asked or it could not be had.
     */
    private suspend fun askLines(
        session: Session,
        box: Box,
        limit: Int,
    ): Box? {
        val mine = epoch
        val zones = deps.zones() ?: return null
        if (mine != epoch) return null
        val sent = BoxPrivacy.forServer(zones, box) ?: return null
        val reply = heard(session, deps.api.lines(session.token, sent, false, limit))
        if (mine != epoch || reply.status != 200) return null
        val gone = deps.discarded(session.owner)
        if (mine != epoch || !stillSignedIn(session)) return null
        val answer = withContext(compute) { TripsJson.ghosts(reply.body) }
        val found = answer.filter { it.uuid !in gone }
        val complete = answer.size < limit
        mutable.update { it.copy(ghosts = replaceGhosts(it.ghosts, sent, found, complete)) }
        deps.cache.replaceGhostsIn(session.owner, sent, found, complete)
        return sent
    }

    private suspend fun refreshGhosts(
        view: SettledView,
        fresh: Boolean,
    ) {
        if (deps.walking() || !deps.settings().tracks.any) return
        val session = session() ?: return
        val now = deps.now()
        coveredLines = coveredLines.filter { now - it.at < COVER_TTL_MS }
        if (!fresh && coveredLines.any { Boxes.within(view.box, it.box) }) return
        val asked = askLines(session, Boxes.widen(view.box, VIEW_MARGIN), GHOSTS_PER_VIEW) ?: return
        coveredLines = coveredLines.takeLast(COVERED_KEPT - 1) + Covered(asked, deps.now())
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The heatmap

    private fun clearHeat() {
        heatAsked++
        coveredHeat = null
        mutable.update { it.copy(heat = HeatState()) }
    }

    private suspend fun refreshHeat(
        view: SettledView,
        fresh: Boolean,
    ) {
        val settings = deps.settings()
        val session = if (settings.heat) session() else null
        if (session == null || deps.walking()) {
            clearHeat()
            return
        }
        val friends = settings.heatFriends
        val sent = Boxes.heatBox(view.box)
        val held = coveredHeat
        if (!fresh &&
            held != null &&
            held.friends == friends &&
            deps.now() - held.at < COVER_TTL_MS &&
            (Boxes.within(view.box, held.box) || Boxes.within(sent, held.box))
        ) {
            return
        }
        val asked = ++heatAsked
        val mine = epoch

        fun current() =
            asked == heatAsked &&
                mine == epoch &&
                !deps.walking() &&
                deps.settings().let { it.heat && it.heatFriends == friends }
        // Reserve the region before the read: zooming during a request must not start a second copy.
        coveredHeat = CoveredHeat(sent, friends, deps.now())
        val previous =
            mutable.value.heat
                .takeIf { it.friends == friends }
                ?.trails
        mutable.update { it.copy(heat = HeatState(HeatStatus.LOADING, previous, friends)) }
        val known = deps.zones() != null
        if (!current()) return
        if (!known) {
            clearHeat()
            return
        }
        val z = floor(view.zoom).toInt().coerceIn(0, MAX_HEAT_ZOOM)
        val sentZoom = (z downTo 1).firstOrNull { Boxes.heatFits(sent, it) } ?: 0
        val reply = heard(session, deps.api.heat(session.token, sent, sentZoom, friends))
        if (!current()) return
        val trails =
            when {
                reply.status == 200 -> withContext(compute) { TripsJson.heat(reply.body) }
                !friends && (reply.status == 0 || reply.status >= SERVER_ERROR) -> {
                    val kept = deps.cache.heatCovering(session.owner, CachedHeat.LINES, false, view.box)
                    kept?.let { withContext(compute) { runCatching { TripsJson.heat(JSONObject(it.json)) }.getOrNull() } }
                }
                else -> null
            }
        if (!stillSignedIn(session) || !current()) return
        coveredHeat = if (reply.status == 200 && trails != null) CoveredHeat(sent, friends, deps.now()) else null
        val status =
            when {
                trails != null -> HeatStatus.READY
                TripsJson.isTooWide(reply) -> HeatStatus.TOO_WIDE
                else -> HeatStatus.FAILED
            }
        val confirmed = sent.takeIf { reply.status == 200 && trails != null }
        mutable.update { it.copy(heat = HeatState(status, trails, friends, confirmed)) }
        // A shared walk can be withdrawn. Keep only the owner's reply offline, and only when it fits a Room row.
        if (reply.status == 200 && !friends && trails != null && trails.none { trail -> trail.walks.any { it.owner != null } }) {
            val json =
                withContext(compute) {
                    // Two coordinates require at least six bytes per sample, even in an all-integer answer.
                    val samples = trails.sumOf { trail -> trail.parts.sumOf { it.line.size } }
                    if (samples >
                        MAX_HEAT_BYTES / 6
                    ) {
                        null
                    } else {
                        reply.body.toString().takeIf {
                            it.length <= MAX_HEAT_BYTES &&
                                it.toByteArray().size <= MAX_HEAT_BYTES
                        }
                    }
                }
            if (json != null && stillSignedIn(session) && current()) {
                deps.cache.putHeat(session.owner, CachedHeat(CachedHeat.LINES, false, sent, json))
            }
        }
    }

    /** The map has settled on a view: asks for its ghosts and its heat once the view has stood still for [SETTLE_MS]. */
    fun viewSettled(view: SettledView) {
        lastView = view
        settleJob?.cancel()
        settleJob =
            scope.launch {
                delay(SETTLE_MS)
                // Not a child of the settle job: a new view cancels the wait, not an answer on its way (the epoch guards that).
                scope.launch { ask(false) }
            }
    }

    /** The map stands still while nothing may be asked: [view] is what [refresh] asks about when that is over. */
    fun keepView(view: SettledView) {
        lastView = view
        settleJob?.cancel()
    }

    private suspend fun ask(fresh: Boolean) {
        deps.owed.settle()
        val view = lastView ?: return
        coroutineScope {
            launch { refreshGhosts(view, fresh) }
            launch { refreshHeat(view, fresh) }
        }
    }

    /** The switches changed (My tracks, the heatmap, the friends): asks again at once for the last view. */
    suspend fun refresh() {
        settleJob?.cancel()
        ask(true)
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The finder

    private fun routeOf(lines: List<List<LonLatPoint>>): List<RoutePoint> =
        lines.flatMap { line -> line.mapIndexed { i, p -> RoutePoint(p.lat, p.lon, i == 0) } }

    private suspend fun findNearby(
        asked: Int,
        deviceOnly: Boolean = false,
    ) {
        val position = deps.position() ?: return
        if (asked != finderAsked) return
        val state = mutable.value
        val candidates = LinkedHashMap<String, List<List<LonLatPoint>>>()
        if (!deviceOnly) state.ghosts.forEach { candidates[it.uuid] = it.lines }
        candidates.putAll(state.pictures)
        // Up to a few hundred lines, point by point: not the main thread's work.
        val away =
            withContext(compute) {
                val found = HashMap<String, Double>()
                for ((uuid, lines) in candidates) {
                    val metres = distanceToLine(routeOf(lines), position.lat, position.lon)
                    if (metres != null && metres <= NEARBY_M) found[uuid] = metres
                }
                found
            }
        if (asked != finderAsked) return
        mutable.update {
            // Keep previously known account rows until the complete pass can replace them.
            it.copy(away = if (deviceOnly) (it.away - candidates.keys) + away else away)
        }
    }

    /** The trips round the position, whatever their age: a box of 10 km each way on a grid of 0.05 degree, never the place itself. */
    private suspend fun askNearby(
        session: Session,
        position: LatLon,
    ) {
        if (deps.walking()) return
        askLines(session, BoxPrivacy.nearby(LonLatPoint(position.lon, position.lat), NEARBY_M), NEARBY_LIMIT)
    }

    /**
     * The account's list: the first page, or [everything], page by page (D48: the person's own list is all of their trips). What a page
     * brings is shown at once. A list that was whole stays until the new one is: rows do not go away and come back while it is read.
     */
    private suspend fun askList(
        session: Session,
        mine: Int,
        everything: Boolean,
    ) {
        val read = mutableListOf<ListedTrip>()
        var cursor: String? = null
        do {
            val reply = heard(session, deps.api.page(session.token, cursor))
            val gone = deps.discarded(session.owner)
            if (mine != epoch || reply.status != 200) return
            read += TripsJson.listed(reply.body)
            cursor = TripsJson.nextCursor(reply.body)
            val last = cursor == null
            val now = read.filter { it.uuid !in gone }
            mutable.update { state ->
                val known = now.map { it.uuid }.toSet()
                val before = if (state.listComplete && !last) state.listed.filter { it.uuid !in known && it.uuid !in gone } else emptyList()
                state.copy(listed = now + before, listComplete = last || state.listComplete)
            }
        } while (everything && cursor != null && read.size < MAX_LISTED)
    }

    /**
     * The finder or the person's own list opened: reads the account's list ([everything] of it for the own list), the pictures of the
     * device's trips and what is nearby.
     */
    suspend fun loadFinder(everything: Boolean = false) {
        val asked = ++finderAsked
        val mine = epoch
        mutable.update { it.copy(finder = FinderStatus.LOADING) }
        val position = deps.position()
        nearbyKnown = position != null
        val session = session()
        val owner = session?.owner ?: Owners.GUEST
        coroutineScope {
            if (session != null) {
                launch { askList(session, mine, everything) }
                launch { askShared(session, mine) }
                // The newest trips anywhere, for the rows' pictures; then the ones round the position, whatever their age.
                launch { if (!deps.walking()) askLines(session, Boxes.WORLD, GHOSTS_PER_VIEW) }
                if (position != null) launch { askNearby(session, position) }
            }
            launch {
                val device = deps.deviceTrips(owner).filter { !it.running }.take(DEVICE_PICTURES)
                val pictures = device.associate { it.uuid to deviceSegments(owner, it.uuid) }.filterValues { it.isNotEmpty() }
                if (mine != epoch || asked != finderAsked) return@launch
                mutable.update { it.copy(pictures = pictures) }
                // A just-saved walk is already on the phone. Show nearby device trips while
                // the account's pages, shared trips and map lines are still in flight.
                if (session != null && pictures.isNotEmpty()) findNearby(asked, deviceOnly = true)
            }
        }
        if (mine != epoch || asked != finderAsked) return
        findNearby(asked)
        if (asked == finderAsked) mutable.update { it.copy(finder = FinderStatus.READY) }
    }

    /**
     * "Shared with me": the list is read, and **only after it was read** is it marked as seen; the menu's count goes only when the server
     * said `204` (a failed call leaves the trips new, and the next opening asks again). A list that cannot be read leaves the group as
     * it was, and an answer for an account that has gone writes nothing and marks nothing.
     */
    private suspend fun askShared(
        session: Session,
        mine: Int,
    ) {
        val reply = heard(session, deps.api.sharedTrips(session.token))
        if (mine != epoch || reply.status != 200) return
        val shared = TripsJson.sharedListed(reply.body)
        mutable.update { it.copy(shared = shared, sharedKnown = true) }
        if (!TripsJson.anyNew(reply.body)) return
        val seen = heard(session, deps.api.markSharedSeen(session.token))
        if (mine == epoch && seen.status == 204) deps.sharedSeen()
    }

    /** A first fix after the finder opened: what is nearby is worked out now, once. */
    suspend fun positionChanged(position: LatLon) {
        if (mutable.value.finder == FinderStatus.IDLE || nearbyKnown) return
        nearbyKnown = true
        val asked = finderAsked
        // The first fix can arrive while the account is still being read. Local lines
        // can already be matched without waiting for a second network request.
        if (mutable.value.pictures.isNotEmpty()) findNearby(asked, deviceOnly = true)
        if (asked != finderAsked) return
        session()?.let { if (asked == finderAsked) askNearby(it, position) }
        findNearby(asked)
    }

    private fun segmentsOf(points: List<DevicePoint>): List<List<LonLatPoint>> {
        val segments = mutableListOf<MutableList<LonLatPoint>>()
        points.forEachIndexed { i, p ->
            if (i == 0 || p.newSegment) segments += mutableListOf<LonLatPoint>()
            segments.last() += LonLatPoint(p.lon, p.lat)
        }
        return segments.filter { it.size > 1 }
    }

    /** The segments of a finished trip of the device, read from its originals the first time and kept after (see [deviceLines]). */
    private suspend fun deviceSegments(
        owner: Owner,
        uuid: String,
    ): List<List<LonLatPoint>> {
        deviceLines[uuid]?.let { return it }
        val read = segmentsOf(deps.devicePoints(owner, uuid))
        deviceLines[uuid] = read
        return read
    }

    /** The finder's groups, from what the device holds and what the server told (R39). The search is the screen's. */
    suspend fun finderRows(): FinderGroups {
        val state = mutable.value
        val owner = owner()
        val device = deps.deviceTrips(owner)
        val known = HashSet<String>()
        val rows = mutableListOf<FinderRow>()
        for (trip in device) {
            known += trip.uuid
            rows +=
                FinderRow(
                    trip.uuid,
                    trip.name,
                    trip.startedAtMs,
                    trip.utcOffsetS,
                    trip.distanceM,
                    state.pictures[trip.uuid],
                    recording = trip.running,
                    openable = !trip.running,
                    awayM = state.away[trip.uuid],
                    onDevice = true,
                )
        }
        val lineOf = state.ghosts.associate { it.uuid to it.lines }
        for (trip in state.listed) {
            if (!known.add(trip.uuid)) continue
            rows +=
                FinderRow(
                    trip.uuid,
                    if (trip.running) null else trip.name,
                    trip.startedAtMs,
                    trip.utcOffsetS,
                    trip.distanceM,
                    lineOf[trip.uuid],
                    recording = trip.running,
                    openable = !trip.running,
                    awayM = state.away[trip.uuid],
                    heardAtMs = trip.quietSinceMs,
                )
        }
        // A trip with a line that the list did not reach is a row as well: near the position, or anywhere while the list is not whole
        // (no network: the lines the device kept are what it knows of the account's trips).
        for (ghost in state.ghosts) {
            if (ghost.uuid in known || (state.listComplete && state.away[ghost.uuid] == null)) continue
            rows +=
                FinderRow(ghost.uuid, ghost.name, ghost.startedAtMs, 0, ghost.distanceM, ghost.lines, false, true, state.away[ghost.uuid])
        }
        val own = rows.sortedByDescending { it.startedAtMs }
        // Distance decides membership. Recording time decides the order in both lists.
        val nearby = own.filter { it.awayM != null }
        // A friend's trip is never in Nearby or My tracks: its line is the owner's data, and the friend reads only the cut one in a review.
        val shared =
            state.shared.map {
                FinderRow(
                    it.uuid,
                    it.name,
                    it.startedAtMs,
                    it.utcOffsetS,
                    it.distanceM,
                    lines = null,
                    recording = false,
                    openable = it.startedAtMs != null,
                    awayM = null,
                    owner = it.owner,
                )
            }
        return FinderGroups(nearby, own, shared, deps.position() != null)
    }

    // ----------------------------------------------------------------------------------------------------------------
    // My tracks: the lines and the footprints

    /**
     * The lines of My tracks and the footprints at their starts: the device's own trips, then the server's the device does not hold. Only
     * the trips the person wants to see ([TrackVisibility]); the originals of the others are not read.
     */
    suspend fun tracksView(): TracksView {
        val owner = owner()
        val all = deps.deviceTrips(owner)
        // A walk that goes on again is read again when it ends.
        all.filter { it.running }.forEach { deviceLines.remove(it.uuid) }
        val wanted = deps.settings().tracks
        // Those chosen by hand first: a trip the person put on the map is never the one there was no room for.
        val shown = all.filter { !it.running && wanted.shows(it.uuid) }.sortedByDescending { wanted.choices[it.uuid] == true }
        val device = shown.take(MAX_TRACKS)
        val lines = mutableListOf<List<LonLatPoint>>()
        val owners = mutableListOf<String>()
        val markers = mutableListOf<TripMarker>()
        for (trip in device) {
            val own = deviceSegments(owner, trip.uuid).map { thin(it, MAX_POINTS_PER_TRACK) }
            lines += own
            owners += own.map { trip.uuid }
            own.firstOrNull()?.firstOrNull()?.let { markers += TripMarker(trip.uuid, trip.name, it.lon, it.lat) }
        }
        // For those there was no room for, the server's line stands in, where the account has them.
        val held = all.map { it.uuid }.toSet() - shown.drop(MAX_TRACKS).map { it.uuid }.toSet()
        for (ghost in mutable.value.ghosts.filter { it.uuid !in held && wanted.shows(it.uuid) }) {
            lines += ghost.lines
            owners += ghost.lines.map { ghost.uuid }
            ghost.lines
                .firstOrNull()
                ?.firstOrNull()
                ?.let { markers += TripMarker(ghost.uuid, ghost.name, it.lon, it.lat) }
        }
        return TracksView(lines, owners, markers)
    }

    /** At most [most] places, evenly spaced along the line, the first and the last always in (the web's `trackLines`: `round(k * last / (most - 1))`). */
    private fun thin(
        line: List<LonLatPoint>,
        most: Int,
    ): List<LonLatPoint> {
        if (line.size <= most) return line
        val last = line.lastIndex
        return List(most) { k -> line[(k.toDouble() * last / (most - 1)).roundToInt()] }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // One trip, for the review and for following

    private fun build(
        head: ReviewTrip,
        points: List<DevicePoint>,
    ): ReviewTrip {
        val along = ArrayList<Double>(points.size)
        var metres = 0.0
        points.forEachIndexed { i, p ->
            val before = points.getOrNull(i - 1)
            // A break adds no length (R27: the same as the core's route).
            if (before != null && !p.newSegment) metres += Geodesy.between(LatLon(before.lat, before.lon), LatLon(p.lat, p.lon))
            along += metres
        }
        val taken = profileSamples(points.indices.toList())
        // The profile's heights are smoothed as every height is (R44); the track below keeps the recorded ones.
        val shown = shownHeights(points)
        val starts = points.indices.filter { it == 0 || points[it].newSegment }
        return head.copy(
            segments = segmentsOf(points),
            samples = taken.map { Sample(LonLatPoint(points[it].lon, points[it].lat), shown[it], along[it]) },
            track =
                ServerTrack(
                    points.map { it.lon },
                    points.map { it.lat },
                    points.map { it.ele },
                    starts,
                    points.map { it.timeMs },
                ),
        )
    }

    /** Up to 300 of [items], the first and the last always in (`crates/turlink-core` "profile": whole numbers, half up). */
    private fun <T> profileSamples(items: List<T>): List<T> {
        val n = items.size
        if (n <= PROFILE_SAMPLES) return items
        val last = PROFILE_SAMPLES - 1
        return List(PROFILE_SAMPLES) { k -> items[(2L * k * (n - 1) + last).div(2L * last).toInt()] }
    }

    private fun emptyHead(
        uuid: String,
        name: String?,
        startedAtMs: Long,
        utcOffsetS: Int,
        distanceM: Double?,
        ascentM: Double?,
        durationS: Double?,
        onDevice: Boolean,
        onServer: Boolean,
    ) = ReviewTrip(
        uuid,
        name,
        startedAtMs,
        utcOffsetS,
        distanceM,
        ascentM,
        durationS,
        emptyList(),
        emptyList(),
        onDevice,
        onServer,
        ServerTrack(emptyList(), emptyList(), emptyList(), emptyList()),
    )

    /**
     * A trip of the device as a review. One with no place outside the hidden zones, or one only, still opens (its numbers and its
     * menu are the person's to use), with no line, no profile and nothing to follow: the web's review does the same.
     */
    private suspend fun fromDevice(
        owner: Owner,
        trip: DeviceTrip,
        signedIn: Boolean,
    ): ReviewTrip {
        val points = deps.devicePoints(owner, trip.uuid)
        // A long walk is tens of thousands of points to smooth, twice: not on the thread that draws.
        val ascentM = trip.ascentM ?: withContext(compute) { Numbers.ascent(heightRuns(points)) }
        val head =
            emptyHead(
                trip.uuid,
                trip.name,
                trip.startedAtMs,
                trip.utcOffsetS,
                trip.distanceM,
                ascentM,
                // The web's `trip.runMs / 1000`: the time the walk ran, pauses not counted.
                trip.runMs / MS_PER_S,
                onDevice = true,
                onServer = signedIn && trip.onServer,
            ).copy(endedAtMs = trip.endedAtMs)
        return if (points.size < 2) head else withContext(compute) { build(head, points) }
    }

    /** A trip from the copy kept: what the account may do with it is what the server said when it was read (a friend's is never its own). */
    private fun fromCached(
        route: CachedRoute,
        running: Boolean = false,
    ): ReviewTrip? {
        val points = route.track.points()
        if (points.isEmpty()) return null
        val head =
            emptyHead(
                route.uuid,
                route.name,
                route.startedAtMs,
                route.utcOffsetS,
                route.distanceM,
                route.ascentM,
                route.durationS,
                onDevice = false,
                onServer = route.access == "owner",
            ).copy(access = route.access, running = running, endedAtMs = route.endedAtMs)
        return build(head, points)
    }

    private suspend fun fromServer(
        session: Session,
        uuid: String,
        onStats: ((WalkStats) -> Unit)?,
    ): ReviewTrip? {
        val mine = epoch
        val reply = heard(session, deps.api.trip(session.token, uuid, ROUTE_POINTS))
        if (mine != epoch) return null
        when {
            reply.status == 200 -> {
                val trip = withContext(compute) { TripsJson.trip(reply.body) }
                if (trip == null || trip.track.lon.isEmpty()) return null
                val running = trip.access == "owner" && trip.endedAtMs == null
                val route =
                    CachedRoute(
                        uuid,
                        trip.name,
                        trip.startedAtMs,
                        trip.distanceM,
                        trip.ascentM,
                        trip.durationS,
                        trip.track,
                        trip.utcOffsetS,
                        trip.access,
                        endedAtMs = trip.endedAtMs.takeIf { trip.access == "owner" },
                    )
                // The account may have gone while the trip was on its way: its copy is not written for the next one (D35).
                if (mine != epoch || !stillSignedIn(session)) return null
                // Running trips can change after every batch. Even a single fix can be shown as a dot.
                if (running) return fromCached(route, running = true)
                deps.cache.putRoute(session.owner, route)
                // A calendar link can use the ordinary owner reply. Private totals never enter the kept route.
                if (onStats != null) reply.ownerStats(uuid)?.let(onStats)
                // The sharer's name and the file's permission are the server's word of this read: the kept copy holds neither (D36).
                return fromCached(route)?.copy(owner = trip.ownerName, gpx = trip.gpx)
            }
            reply.status == 404 || reply.status == 403 -> {
                synchronized(loaded) { loaded.remove(uuid) }
                // Not readable any more: nothing of it stays on the device either.
                deps.owed.forgetTrip(session.owner, uuid)
                if (mine == epoch) dropFromScreen(uuid)
                return null
            }
            // No network, or a server that is down: the copy the device kept is read instead.
            reply.status == 0 || reply.status >= SERVER_ERROR -> return deps.cache.route(session.owner, uuid)?.let(::fromCached)
            else -> return null
        }
    }

    private suspend fun loadTrip(
        uuid: String,
        onStats: ((WalkStats) -> Unit)? = null,
    ): ReviewTrip? {
        // A shared heat hit may refer to an older grant. Recheck the current cut when opening it.
        val cached = synchronized(loaded) { loaded[uuid] }
        if (cached != null) {
            val heat = mutable.value.heat
            val sharedHeat =
                heat.friends &&
                    (
                        cached.access == FRIEND &&
                            heatPage(uuid) ||
                            heat.trails?.any { trail -> trail.walks.any { it.uuid == uuid && it.owner != null } } == true
                    )
            if (!sharedHeat) return cached
        }
        val mine = epoch
        val session = session()
        val owner = session?.owner ?: Owners.GUEST
        val held = deps.deviceTrips(owner).firstOrNull { it.uuid == uuid && !it.running }
        val trip =
            when {
                held != null -> fromDevice(owner, held, session != null)
                session != null -> fromServer(session, uuid, onStats)
                else -> null
            }
        // The account went while the trip was on its way: it is not the new account's, and is not kept.
        if (mine != epoch) return null
        if (trip != null && !trip.running) {
            synchronized(loaded) {
                if (loaded.size >= LOADED_KEPT) loaded.remove(loaded.keys.first())
                loaded[uuid] = trip
            }
        }
        return trip
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The review

    private fun stopPlay() {
        playJob?.cancel()
        playJob = null
        mutable.update { s -> s.review?.takeIf { it.playing }?.let { s.copy(review = it.copy(playing = false)) } ?: s }
    }

    /** Opens a trip for review; nothing opens while a walk is recorded (the walk is the picture). The screen closes the finder. */
    suspend fun openReview(
        uuid: String,
        withStats: Boolean = false,
    ) {
        if (deps.walking()) return
        stopPlay()
        val waiting = Review(uuid, ReviewStatus.LOADING)
        mutable.update { it.copy(review = waiting) }
        var panel: WalkStatsPanel? = null
        val trip = loadTrip(uuid, if (withStats) { stats -> panel = WalkStatsPanel(stats) } else null)
        val review = if (trip != null) Review(uuid, ReviewStatus.READY, trip, walkStats = panel) else Review(uuid, ReviewStatus.FAILED)
        // A map link can close the review mid-load. Only this request may publish its
        // result, even if the same trip has since reopened without private statistics.
        mutable.update { state ->
            if (state.review === waiting) state.copy(review = review) else state
        }
        if (trip != null && withStats && panel == null && mutable.value.review === review) walkStats()
    }

    /** Open the owner's statistics, or change only the calendar choice. Never wait on this to draw the track. */
    fun walkStats(included: Boolean? = null) {
        val review = mutable.value.review ?: return
        val trip = review.trip ?: return
        if (!ReviewMenu.mayEdit(trip) || deps.walking() || review.walkStats?.busy == true) return
        val before = review.walkStats?.stats
        if (included != null && (before == null || included == before.included)) return
        val request = WalkStatsPanel(before, busy = true)
        val mine = epoch
        stopPlay()
        mutable.update { it.copy(review = it.review?.copy(walkStats = request)) }
        scope.launch {
            val session = session()
            if (mine != epoch || mutable.value.review?.walkStats !== request) return@launch
            val received =
                if (session == null) {
                    null
                } else {
                    val response =
                        if (included == null) {
                            // Even a device recording needs the server's unthinned walking totals. The two points are not used.
                            deps.api.trip(session.token, trip.uuid, 2)
                        } else {
                            deps.api.countInStats(session.token, trip.uuid, included)
                        }
                    val saved = heard(session, response).ownerStats(trip.uuid)
                    if (included != null && saved != null) deps.forgetStatistics(session.owner)
                    saved?.takeIf { stillSignedIn(session) }
                }
            if (mine != epoch) return@launch
            val result =
                when {
                    received == null -> WalkStatsPanel(before, failed = true)
                    included == null -> WalkStatsPanel(received)
                    // An inclusion-only PATCH deliberately omits walk. Keep the totals read when the dialog opened.
                    else -> WalkStatsPanel(received.copy(totals = before?.totals), failed = received.included != included)
                }
            mutable.update { state ->
                val current = state.review?.takeIf { it.walkStats === request } ?: return@update state
                state.copy(review = current.copy(walkStats = result))
            }
        }
    }

    /** Drop the owner's readings as soon as their dialog is dismissed. */
    fun closeWalkStats() {
        mutable.update { it.copy(review = it.review?.copy(walkStats = null)) }
    }

    /** The trip has other ends now (R44): its line and numbers are read again, and the review that shows it goes on with them. */
    suspend fun reread(uuid: String) {
        deps.forgetStatistics(owner())
        synchronized(loaded) { loaded.remove(uuid) }
        deviceLines.remove(uuid)
        // The account's line of it is another one too.
        coveredLines = emptyList()
        if (mutable.value.review?.uuid == uuid) {
            stopPlay()
            val trip = loadTrip(uuid)
            mutable.update { s ->
                val review = s.review?.takeIf { it.uuid == uuid } ?: return@update s
                s.copy(review = if (trip != null) Review(uuid, ReviewStatus.READY, trip) else review)
            }
        }
        refresh()
    }

    fun closeReview() {
        stopPlay()
        mutable.update { it.copy(review = null) }
    }

    /** The handle: moves the dot, and stops the play (a touch on the handle stops it). */
    fun setProgress(progress: Double) {
        val review = mutable.value.review?.takeIf { it.status == ReviewStatus.READY } ?: return
        stopPlay()
        mutable.update { it.copy(review = review.copy(progress = progress.coerceIn(0.0, 1.0), playing = false)) }
    }

    /** Where the dot is at the review's progress: between two samples the place and the distance are in proportion. */
    fun dot(): Dot? {
        val review = mutable.value.review ?: return null
        val samples = review.trip?.samples?.takeIf { it.isNotEmpty() } ?: return null
        val position = review.progress.coerceIn(0.0, 1.0) * (samples.size - 1)
        val before = floor(position).toInt()
        val from = samples[before]
        val to = samples[min(before + 1, samples.lastIndex)]
        val share = position - before
        return Dot(
            LonLatPoint(from.at.lon + (to.at.lon - from.at.lon) * share, from.at.lat + (to.at.lat - from.at.lat) * share),
            from.alongM + (to.alongM - from.alongM) * share,
        )
    }

    /** Play or stop: the whole trip plays in 30 seconds whatever its length; a second press at the end starts over. */
    fun togglePlay() {
        val review = mutable.value.review?.takeIf { it.status == ReviewStatus.READY } ?: return
        if (review.playing) return stopPlay()
        val from = if (review.progress >= 1.0) 0.0 else review.progress
        mutable.update { it.copy(review = review.copy(progress = from, playing = true)) }
        playJob?.cancel()
        playJob =
            scope.launch {
                var beats = 0
                while (true) {
                    delay(PLAY_BEAT_MS)
                    beats++
                    val progress = min(1.0, from + beats * PLAY_BEAT_MS.toDouble() / PLAY_MS)
                    val now = mutable.value.review ?: return@launch
                    if (!now.playing) return@launch
                    mutable.update { it.copy(review = now.copy(progress = progress)) }
                    if (progress >= 1.0) {
                        stopPlay()
                        return@launch
                    }
                }
            }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Following

    /**
     * Ends the route followed, if there is one: the service stops and the copy is no longer "the followed" (a service the system
     * starts again after it killed it follows only a route that is flagged, so Stop must clear the flag, D35).
     */
    fun stopFollow() {
        followingUuid = null
        val was = followingOwner
        followingOwner = null
        deps.stopFollowing()
        if (was != null) scope.launch { runCatching { deps.cache.stopFollowing(was) } }
    }

    /**
     * Follows a trip (R27). The route is **written to the device first** (`cache.follow`), and only then is the service asked to start:
     * the service reads the route from the device alone, so a hike that loses its signal at the first tunnel goes on. A trip that cannot
     * be read, or has no length, cannot be followed and **leaves the route being followed alone** (answers false, which the screen says
     * with `map_follow_failed`), and so does one that the device has no room for; a service the system refused to start ends the route
     * that was being started.
     */
    suspend fun startFollow(uuid: String): Boolean {
        val mine = epoch
        val trip = loadTrip(uuid)
        if (mine != epoch) return false
        val route = trip?.let { Route.of(routeOf(it.segments)) }
        // A route that cannot be had leaves the one being followed alone: following never depends on the network (the plan).
        if (trip == null || trip.running || route == null) return false
        // No STOP here: a switch to another route is a second FOLLOW to the service that runs, which takes the new route from the
        // device; a STOP in between would end the service with the new route flagged and nobody following it (D35).
        return follow(
            owner(),
            CachedRoute(
                trip.uuid,
                trip.name,
                trip.startedAtMs,
                trip.distanceM,
                trip.ascentM,
                trip.durationS,
                trip.track,
                trip.utcOffsetS,
                trip.access,
                endedAtMs = trip.endedAtMs,
            ),
        )
    }

    /** Writes [route] to the device as the one that is followed and starts the service on it. False when either could not be done. */
    private suspend fun follow(
        owner: Owner,
        route: CachedRoute,
    ): Boolean {
        try {
            deps.cache.follow(owner, route)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // No room for it: the service would find the route followed before, or none, so it is not asked.
            return false
        }
        if (!deps.startFollowing()) {
            // Tried once, as in [stopFollow]: made again later it could end a route that is followed by then.
            runCatching { deps.cache.stopFollowing(owner) }
            return false
        }
        followingUuid = route.uuid
        followingOwner = owner
        closeReview()
        return true
    }

    /**
     * "Walk the same trip" from a share code (R28): reads the **cut** trip the code gives, with no account and no token, keeps it on the
     * device as the route to follow, and only then starts the service, as [startFollow] does. A guest can walk one too. The route is
     * named by a hash of the code, never by the code or by the owner's trip uuid, so a secret is not written to the device's database
     * and the same link is the same route (a second walk of it replaces the first). A code that is dead and a trip with no length answer
     * false and **leave the route being followed alone**; a service the system refused answers false and keeps nothing followed.
     *
     * [stillWanted] is asked last, just before the write; a caller cancelled up to there writes nothing, and one cancelled after
     * it cannot break the write off half way.
     */
    suspend fun startFollowShared(
        code: String,
        stillWanted: suspend () -> Boolean = { true },
    ): Boolean {
        val mine = epoch
        val owner = owner()
        val shared = (SharedTripLoader(deps.api).load(code) as? SharedLoad.Ready)?.trip?.trip
        // The account may have changed, or the screen reset, while the code was on its way: nothing is written for it then.
        if (mine != epoch || owner() != owner) return false
        val route =
            shared?.let {
                CachedRoute(
                    routeIdOf(code),
                    it.name,
                    it.startedAtMs,
                    it.distanceM,
                    it.ascentM,
                    it.durationS,
                    it.track,
                    it.utcOffsetS,
                    "link",
                )
            }
        val segments = route?.let { fromCached(it) }?.segments
        if (route == null || segments == null || Route.of(routeOf(segments)) == null) return false
        if (!stillWanted() || mine != epoch) return false
        currentCoroutineContext().ensureActive()
        // A route left flagged with nobody following it would be taken up by a service the system starts again (D35).
        return withContext(NonCancellable) { follow(owner, route) }
    }

    /**
     * Follows a route of the catalogue, whose line has been read and checked already ([no.turlink.app.routes.RouteFinder.follow]): it is
     * written to the device first, as a trip is, and lives there while it is followed. False where the system refused the service.
     */
    suspend fun startFollowRoute(route: CachedRoute): Boolean {
        val mine = epoch
        val owner = owner()
        return mine == epoch && follow(owner, route)
    }

    /** What a followed code's route is called on the device: a hash that says nothing of the code, the same for the same code. */
    fun routeIdOf(code: String): String =
        "link-" +
            MessageDigest
                .getInstance("SHA-256")
                .digest(code.toByteArray(Charsets.UTF_8))
                .take(ROUTE_ID_BYTES)
                .joinToString("") { "%02x".format(it) }

    // ----------------------------------------------------------------------------------------------------------------
    // The trip's menu

    private fun renamed(
        uuid: String,
        name: String,
    ) {
        mutable.update { s ->
            s.copy(
                ghosts = s.ghosts.map { if (it.uuid == uuid) it.copy(name = name) else it },
                listed = s.listed.map { if (it.uuid == uuid) it.copy(name = name) else it },
                heat =
                    s.heat.copy(
                        trails =
                            s.heat.trails?.map { trail ->
                                if (trail.walks.none { it.uuid == uuid }) {
                                    trail
                                } else {
                                    trail.copy(walks = trail.walks.map { if (it.uuid == uuid) it.copy(name = name) else it })
                                }
                            },
                    ),
                review =
                    s.review?.takeIf { it.uuid == uuid && it.trip != null }?.let { it.copy(trip = it.trip?.copy(name = name)) } ?: s.review,
            )
        }
        synchronized(loaded) { loaded[uuid]?.let { loaded[uuid] = it.copy(name = name) } }
    }

    /** Renames a trip: [typed] is tidied as the finish dialog's name is; the server and the device both hear it where they hold the trip. */
    suspend fun rename(
        uuid: String,
        typed: String,
    ): RenameResult {
        val name = NumbersFormat.tidyName(typed)
        if (name.isEmpty()) return RenameResult.INVALID
        val session = session()
        val held = deps.deviceTrips(session?.owner ?: Owners.GUEST).firstOrNull { it.uuid == uuid && !it.running }
        val goesToServer = held == null || held.onServer
        if (goesToServer) {
            if (session == null) return RenameResult.FAILED
            val reply = heard(session, deps.api.rename(session.token, uuid, name))
            when {
                reply.status == LiveSharing.RENAME_WHILE_SHARED -> return RenameResult.SHARED
                reply.status == 404 -> return RenameResult.GONE
                reply.status != 200 -> return RenameResult.FAILED
            }
        }
        if (held != null) deps.renameDevice(uuid, name)
        renamed(uuid, name)
        val owner = session?.owner ?: Owners.GUEST
        // The kept ghost and the kept route, the one being followed included: the offline review and the bar say the new name too.
        deps.cache.rename(owner, uuid, name)
        if (followingUuid == uuid) deps.followRenamed(uuid, name)
        return RenameResult.OK
    }

    /** The trip was deleted on another device, and its walk is gone from this one: nothing shows or keeps it any more. */
    suspend fun goneElsewhere(uuid: String) {
        deps.forgetStatistics(owner())
        deps.owed.forgetTrip(owner(), uuid)
        synchronized(loaded) { loaded.remove(uuid) }
        deviceLines.remove(uuid)
        dropFromScreen(uuid)
        if (mutable.value.review?.uuid == uuid) closeReview()
        if (followingUuid == uuid) stopFollow()
    }

    /** Deletes a trip everywhere it is, and everything that shows or keeps it: lists, review, follow and the copies on the device. */
    suspend fun remove(uuid: String) {
        val owner = owner()
        deps.deleteSaved(uuid)
        deps.forgetStatistics(owner)
        deps.owed.forgetTrip(owner, uuid)
        synchronized(loaded) { loaded.remove(uuid) }
        deviceLines.remove(uuid)
        dropFromScreen(uuid)
        if (mutable.value.review?.uuid == uuid) closeReview()
        if (followingUuid == uuid) stopFollow()
    }

    /** The person ended a friendship themself (Remove, or Block of a friend): nothing of friends' trips stays on the screen, in memory or on the device. */
    suspend fun forgetFriends() {
        if (mutable.value.heat.friends || coveredHeat?.friends == true) clearHeat()
        val owner = owner()
        // Read before the copies go: it is the kept copy that says whose the followed route is.
        val access =
            try {
                deps.cache.followed(owner)?.access
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The database cannot be read: as the route was when it was loaded to be followed.
                synchronized(loaded) { loaded[followingUuid]?.access }
            }
        if (access == FRIEND) stopFollow()
        deps.owed.forgetFriends(owner)
        synchronized(loaded) { loaded.values.removeAll { it.access == FRIEND } }
        val reviewed = mutable.value.review?.trip
        if (reviewed?.access == FRIEND) closeReview()
        mutable.update { it.copy(shared = emptyList()) }
    }

    /** The device's own trips changed (a walk ended, a trip was deleted): the lines drawn from them are read again. */
    fun invalidateDevice() = deviceLines.clear()

    /**
     * The trips are [owner]'s from now on: nothing held of another stays, and no answer on its way may write. The route that is
     * followed goes on where it is [owner]'s own, which it is each time the app is opened again while the service follows it, and
     * where a login ended elsewhere: that is no reason to stop on the way (R23). Log out ends the route itself.
     */
    fun belongTo(owner: Owner) {
        val going = deps.following()?.takeIf { owner == Owners.GUEST || it.owner == owner } ?: return reset()
        forget()
        followingUuid = going.uuid
        followingOwner = going.owner
    }

    /** The device was erased or everything is read anew: nothing stays, the route that is followed included. */
    fun reset() {
        stopFollow()
        forget()
    }

    /**
     * Lets go of everything held in memory, the view too, and writes nothing to the device: for "Remove everything", while the
     * storage is being erased (the erase ends the following's service itself). No answer on its way may write.
     */
    fun drop() {
        forget()
        lastView = null
    }

    /** What is held of an account. The view stays: the map still looks there, and another account is asked about it. */
    private fun forget() {
        settleJob?.cancel()
        epoch++
        heatAsked++
        finderAsked++
        coveredLines = emptyList()
        coveredHeat = null
        closeReview()
        followingUuid = null
        followingOwner = null
        synchronized(loaded) { loaded.clear() }
        deviceLines.clear()
        mutable.value = TripsState()
    }

    companion object {
        /** How long the map must have stood still before the page asks the server about its view. */
        const val SETTLE_MS = 350L

        /** "Nearby" is this far from the position, to the nearest point of the line (R39). */
        const val NEARBY_M = 10_000.0

        /** The whole trip plays in this many milliseconds, whatever its length (R41). */
        const val PLAY_MS = 30_000L

        /** The points a reviewed or followed trip is read at: enough for a line the eye cannot tell, and for the 50 m of following. */
        const val ROUTE_POINTS = 2_000

        private const val PLAY_BEAT_MS = 100L
        private const val ROUTE_ID_BYTES = 8
        private const val GHOSTS_PER_VIEW = 100

        /** Where reading the account's list stops: far more trips than anyone has, and an end should the server never give one. */
        private const val MAX_LISTED = 10_000
        private const val NEARBY_LIMIT = 200
        private const val VIEW_MARGIN = 0.5
        private const val COVER_TTL_MS = 60_000L
        private const val COVERED_KEPT = 8
        private const val DEVICE_PICTURES = 30
        private const val LOADED_KEPT = 3

        /** The `access` of a trip a friend shared. */
        private const val FRIEND = "friend"
        private const val MAX_HEAT_ZOOM = 22
        private const val MAX_TRACKS = 30
        private const val MAX_POINTS_PER_TRACK = 300
        private const val PROFILE_SAMPLES = 300
        private const val MS_PER_S = 1000.0
        private const val SERVER_ERROR = 500
        private const val MAX_HEAT_BYTES = 1_048_576
    }
}
