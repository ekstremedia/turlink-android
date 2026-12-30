package no.turlink.app.follow

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Owner
import no.turlink.app.routes.CourseMark
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.routes.RouteFinish
import no.turlink.app.routes.RouteLines
import no.turlink.app.trips.AlongRoute
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.Route
import no.turlink.app.trips.RoutePoint
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.Ways
import kotlin.math.abs

/**
 * What there is to tell whoever asked to be told (R27), each once: they left the route, they came back, they reached their goal. [FAILED] is
 * not a position's: the service could not go on (the system refused it, or the position stopped coming), the person is told, the bar goes.
 */
enum class FollowEvent { STRAYED, RETURNED, REACHED, FAILED }

/** Where the person is, seen from the route. */
data class Whereabouts(
    /** Metres to the nearest point of the route, which is at [nearest]. */
    val awayM: Double,
    val nearest: LonLatPoint,
    val off: Boolean,
    /** Null on a route that branches: there is no one way through it to be along. */
    val along: Along? = null,
)

/** So many metres along the route the person is, and so many it is along it to each end. */
data class Along(
    val alongM: Double,
    val toStartM: Double,
    val toEndM: Double,
)

/** The one way through a route, from its start to its end. */
data class OneWay(
    val lengthM: Double,
    /** Its two ends are one place. */
    val closed: Boolean = false,
)

/** What the bar, its sheet, the notification and the map read of the route that is followed. */
data class FollowState(
    val uuid: String,
    val name: String?,
    /** The route as it is drawn. */
    val segments: List<List<LonLatPoint>>,
    /** Null for a route that branches or lies in loose parts: it has no ends, no direction and no length to go, and nothing says that it has. */
    val way: OneWay?,
    /** Null before the first position. */
    val seen: Whereabouts? = null,
    /** No position comes any more: what [seen] says is old, and is not said. */
    val lost: Boolean = false,
    val aim: FollowAim = FollowAim.NONE,
    /** How it stands with the goal, once there is a position. */
    val toGoal: Guide.ToGoal? = null,
    /** What of the route has been walked, whichever way. */
    val walked: List<List<LonLatPoint>> = emptyList(),
    /** From the person to the goal. */
    val towards: List<List<LonLatPoint>> = emptyList(),
    /** How many times whoever asked was told that they left the route, and that they came back: a count, so that "again" is seen. */
    val strays: Int = 0,
    val returns: Int = 0,
    /** The named ends of a route of the catalogue. */
    val marks: List<CourseMark> = emptyList(),
    /** Of a route of the catalogue. */
    val marked: MarkedRoute? = null,
    /** It came with a link: there is nothing on this device to look at but its line. */
    val link: Boolean = false,
    /** The person's own trip, or a route of the catalogue: nobody else's line, so the person may show it to others. */
    val mayShow: Boolean = false,
    /** When a followed trip began, and its offset from UTC: a trip with no name goes by its day. Not of a marked route. */
    val startedAtMs: Long = 0,
    val utcOffsetS: Int = 0,
) {
    /** Whoever asked to be told is off the route: the bar comes in over a full screen for it (R38). */
    val calls: Boolean get() = aim.tell && (lost || seen?.off == true)
}

/**
 * A route that is followed, position by position (R27): a trip, a link's or a route of the catalogue, all alike. **The route is a line to look
 * at, and not a task**: the core's [Guide] says how far away it is, what of it is walked and how far each end is, whichever way the person
 * goes, and nothing is told that was not asked for. Of a route that branches it is [Ways] that says the same but for the ends
 * ([Ground]). A port of `resources/js/trips/following.ts`.
 *
 * It holds only what the device kept ([CachedRoute]): **no network**. Pure Kotlin, so every rule is a unit test; the service feeds it.
 */
class FollowSession private constructor(
    private val ground: Ground,
    initial: FollowState,
) {
    var state: FollowState = initial
        private set

    /** The walk at the last drawing: the metres walked of the route, and where the arrows began. */
    private var walkedM = 0.0
    private var fromM = 0.0

    /** Since when they have been away from a route they had come to the end of. */
    private var leftAtMs: Long? = null

    /** The route is behind them: nobody reads its position on ([OVER_MS]). */
    var over = false
        private set

    init {
        initial.aim.goal?.let(ground::aim)
    }

    /** Takes a position, got at [atMs] by the clock that does not jump. One that is not two numbers changes nothing. */
    fun take(
        lat: Double,
        lon: Double,
        atMs: Long,
    ): List<FollowEvent> {
        if (!lat.isFinite() || !lon.isFinite()) return emptyList()
        val told = ground.fix(lat, lon) ?: return emptyList()
        val asked = state.aim
        val events =
            buildList {
                if (!asked.tell) return@buildList
                if (told.strayed) add(FollowEvent.STRAYED)
                if (told.returned) add(FollowEvent.RETURNED)
                if (told.goal?.reached == true) add(FollowEvent.REACHED)
            }
        val goal = told.goal?.takeIf { !it.reached }
        val next =
            state.copy(
                seen = told.seen,
                lost = false,
                // A goal goes by itself where it is reached, and what it had turned on with it.
                aim = if (told.goal?.reached == true) FollowAim.NONE else asked,
                toGoal = goal,
                strays = state.strays + if (FollowEvent.STRAYED in events) 1 else 0,
                returns = state.returns + if (FollowEvent.RETURNED in events) 1 else 0,
            )
        state = drawn(next, anew = false)
        leftAtMs = if (told.arrived && told.seen.off && state.aim == FollowAim.NONE) leftAtMs ?: atMs else null
        over = leftAtMs?.let { atMs - it >= OVER_MS } == true
        return events
    }

    /**
     * Chooses a goal, or none. Whoever has one wants to know that they leave the route, and whoever takes it away does not. A route that
     * branches has none: nothing says which way it would be to it.
     */
    fun aim(goal: Guide.Goal?) {
        if (state.way == null) return
        val next = state.copy(aim = FollowAim(goal, tell = goal != null), toGoal = ground.aim(goal))
        state = drawn(next, anew = true)
    }

    /** A press on the route: the goal is that place on it. */
    fun aimNear(at: LonLatPoint) {
        ground.goalNear(at)?.let(::aim)
    }

    /** "Tell me if I leave the route". */
    fun tell(on: Boolean) {
        state = state.copy(aim = state.aim.copy(tell = on))
    }

    /** No position has come for a while: nothing old is said on (the next one takes it back). */
    fun lose() {
        state = state.copy(lost = true)
    }

    /** What is drawn along the route, where there is more of it than was drawn last: each drawing costs the map a new line. */
    private fun drawn(
        next: FollowState,
        anew: Boolean,
    ): FollowState {
        val seen = next.seen ?: return next
        val nowWalkedM = ground.walkedM
        val walked =
            if (nowWalkedM - walkedM >= REDRAWN_M) {
                walkedM = nowWalkedM
                ground.walked()
            } else {
                next.walked
            }
        val goal = next.toGoal
        val alongM = seen.along?.alongM
        val towards =
            when {
                goal == null || alongM == null -> emptyList()
                anew || next.towards.isEmpty() || abs(alongM - fromM) >= REDRAWN_M -> {
                    fromM = alongM
                    ground.towards(AlongRoute(alongM, seen.nearest), goal)
                }
                else -> next.towards
            }
        return next.copy(walked = walked, towards = towards)
    }

    companion object {
        /** What is drawn along the route is drawn again once the walk has gone so far on. */
        private const val REDRAWN_M = 5.0

        /**
         * So long away from a route they had come to the end of, with nothing asked of it, and they have gone home: a phone is not left
         * reading its position all evening for a line nobody looks at (D89). Whoever goes back along it is on it, and is followed on.
         */
        const val OVER_MS = 10 * 60 * 1000L

        /** [CachedRoute.access] of a route that was followed from a link. */
        private const val LINK = "link"

        /** The session of a route kept on the device, or null when it has no length (fewer than two places). */
        fun of(kept: CachedRoute): FollowSession? {
            val track = kept.track
            val starts = track.starts.toSet()
            val points = track.lon.indices.map { LonLatPoint(track.lon[it], track.lat[it]) }
            val ground = groundOf(kept.marked, points, starts) ?: return null
            val state =
                FollowState(
                    uuid = kept.uuid,
                    name = kept.name,
                    segments = ground.segments,
                    way = ground.way,
                    // A goal is a place along the one way through a route.
                    aim = if (ground.way == null) FollowAim(tell = kept.aim.tell) else kept.aim,
                    marks = kept.marked?.marks(points).orEmpty(),
                    marked = kept.marked,
                    link = kept.access == LINK,
                    mayShow = kept.marked != null || kept.access == "owner",
                    startedAtMs = kept.startedAtMs,
                    utcOffsetS = kept.utcOffsetS,
                )
            return FollowSession(ground, state)
        }

        private fun groundOf(
            marked: MarkedRoute?,
            points: List<LonLatPoint>,
            starts: Set<Int>,
        ): Ground? {
            val line = points.mapIndexed { i, at -> RoutePoint(at.lat, at.lon, i in starts) }
            if (marked?.ways == true) {
                return Ways.of(line)?.let { BranchingGround(it, RouteLines.drawnLines(segmentsOf(points, starts))) }
            }
            val route = Route.of(line) ?: return null
            // A trip is drawn in its pieces, and one position alone is no line.
            val segments = if (marked == null) segmentsOf(points, starts).filter { it.size > 1 } else listOf(pictureOf(points, marked))
            return LineGround(Guide(route), segments, returns = marked?.finish == RouteFinish.RETURN_SAME_WAY)
        }

        private fun segmentsOf(
            points: List<LonLatPoint>,
            starts: Set<Int>,
        ): List<List<LonLatPoint>> {
            val segments = mutableListOf<MutableList<LonLatPoint>>()
            points.forEachIndexed { i, at ->
                if (i == 0 || i in starts) segments += mutableListOf<LonLatPoint>()
                segments.last() += at
            }
            return segments
        }

        /** The line of a route of the catalogue has every point of the source: fewer are drawn, and a way back that lies on the way out once. */
        private fun pictureOf(
            line: List<LonLatPoint>,
            marked: MarkedRoute,
        ) = RouteLines.drawn(marked.turnsAt?.takeIf { it in 1 until line.size }?.let { line.subList(0, it + 1) } ?: line)

        /**
         * The session to take up again after the process was killed or the service restarted (D35): the route the device still has
         * flagged as followed for [owner], with what was asked of it, read from the device and nothing else. Null when there is none (Stop
         * clears the flag, so a route that was stopped never comes back) or the route has no length.
         */
        suspend fun resume(
            cache: TripsCache,
            owner: Owner,
            reading: CoroutineDispatcher = Dispatchers.Default,
        ): FollowSession? {
            val kept = cache.followed(owner) ?: return null
            // A route of the catalogue has every point of the source, up to 20,000: read off the main thread.
            return withContext(reading) { of(kept) }
        }
    }
}
