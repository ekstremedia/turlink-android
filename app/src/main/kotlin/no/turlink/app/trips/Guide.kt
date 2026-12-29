package no.turlink.app.trips

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Of the ground between two fixes, so much more may lie along the route, for its bends and the noise. */
private const val BENDS = 2.0

/** And so many metres. */
private const val SPARE_M = 20.0

/** Walked stretches nearer one another than this are one. */
private const val JOINED_M = 20.0

/** A goal is not reached with more than this left along the route: the route may pass by it before. */
private const val REACHED_LEFT_M = 2.0 * ARRIVED_M

/** Whether they are on the route. [Ways] has it too. */
internal class Side {
    /** Nothing before the first fix. */
    private var off: Boolean? = null

    /** They have been on it. */
    private var been = false

    /** Fixes in a row that say the other thing. */
    private var against = 0

    val isOff: Boolean get() = off == true

    /** The next fix, so far from the route: whether it strayed, and whether it returned. */
    fun see(awayM: Double): Pair<Boolean, Boolean> {
        val was = off
        if (was == null) {
            off = awayM > OFF_ROUTE_M
            been = awayM <= OFF_ROUTE_M
            return false to false
        }
        val other = if (was) awayM <= BACK_ON_ROUTE_M else awayM > OFF_ROUTE_M
        against = if (other) against + 1 else 0
        if (against < FIXES_IN_A_ROW) return false to false
        val returned = was && been
        off = !was
        been = true
        against = 0
        return !was to returned
    }
}

/** The way along the route between two fixes is walked when it is no longer than this. */
internal fun walkedAtMost(
    from: LatLon,
    to: LatLon,
): Double = BENDS * Geodesy.between(from, to) + SPARE_M

/** One stretch more among those that are walked, joined with those it touches. */
internal fun MutableList<Guide.Stretch>.join(
    low: Double,
    high: Double,
) {
    if (high <= low) return
    val from = indexOfFirst { it.toM + JOINED_M >= low }.let { if (it < 0) size else it }
    val touched = subList(from, size).takeWhile { it.fromM - JOINED_M <= high }
    val joined = Guide.Stretch(min(low, touched.firstOrNull()?.fromM ?: low), max(high, touched.lastOrNull()?.toM ?: high))
    subList(from, from + touched.size).clear()
    add(from, joined)
}

/**
 * A route as something to look at, and not a task (R27): how far away it is and where, which of it has been walked, how far it is to each
 * end, and a goal for whoever wants one. Nothing assumes where a walker began, which way they go or how much of the route they want.
 *
 * A Kotlin port of `crates/turlink-core/src/guide.rs`, function for function, and proved against the cases that file's cargo test writes
 * (`guide.json`; `GuideTest`). **The whole rule is told at the head of that file**, and the names here are its names: change it there first.
 */
class Guide(
    route: Route,
) {
    /** Where the person wants to go on the route. */
    sealed interface Goal {
        /** The route's start, going back along it. */
        data object Start : Goal

        /** The route's end, going on along it. */
        data object End : Goal

        /** So many metres along it. */
        data class At(
            val alongM: Double,
        ) : Goal
    }

    /** The nearest point of the route. */
    data class Nearest(
        val awayM: Double,
        val lat: Double,
        val lon: Double,
    )

    /** How it stands with the goal. */
    data class ToGoal(
        /** Metres along the route to it. */
        val leftM: Double,
        /** Where it is: so many metres along the route, and its place. */
        val atM: Double,
        val lat: Double,
        val lon: Double,
        /** It lies on along the route, and not back. */
        val forwards: Boolean,
        /** This fix reached it: it is gone. */
        val reached: Boolean,
    )

    /** What one fix says. */
    data class Told(
        val status: Status,
        val nearest: Nearest,
        val off: Boolean,
        val strayed: Boolean,
        val returned: Boolean,
        val toStartM: Double,
        val toEndM: Double,
        val goal: ToGoal?,
    )

    /** A stretch of the route that has been walked, in metres along it. */
    data class Stretch(
        val fromM: Double,
        val toM: Double,
    )

    /** The goal that is chosen, and whether the walker has been away from it since. */
    private data class Chosen(
        val goal: Goal,
        val left: Boolean,
    )

    /** The last fix by the route. */
    private class By(
        val place: LatLon,
        val alongM: Double,
    )

    private val follower = Follower(route)
    private val route get() = follower.route

    /** A loop or an out-and-back: its two ends are one place. */
    val closed: Boolean = Geodesy.between(route.start, route.end) <= CLOSED_M

    /** The route's length, in metres. */
    val lengthM: Double get() = follower.lengthM

    /** In their order along the route, none touching another. */
    private val stretches = mutableListOf<Stretch>()

    /** What of the route has been walked, whichever way, in order. */
    val walked: List<Stretch> get() = stretches

    private var by: By? = null

    /** Fixes in a row that were not by the route. */
    private var away = 0
    private val side = Side()
    private var chosen: Chosen? = null
    private var last: Pair<LatLon, Told>? = null

    /** The place so many metres along the route. */
    fun place(alongM: Double): LonLatPoint = route.at(alongM).let { LonLatPoint(it.lon, it.lat) }

    /** The next fix. One that is not two finite numbers says what was last said, without its events; null before any other. */
    fun fix(
        lat: Double,
        lon: Double,
    ): Told? {
        val status = follower.fix(lat, lon)
        if (!lat.isFinite() || !lon.isFinite()) return last?.second?.copy(status = status)
        val place = LatLon(lat, lon)
        walk(place, status)
        val seen = tell(place, status)
        val (strayed, returned) = side.see(seen.nearest.awayM)
        val told = seen.copy(off = side.isOff, strayed = strayed, returned = returned)
        // What happened at a fix is told once.
        last = place to told.copy(strayed = false, returned = false, goal = told.goal?.takeIf { !it.reached })
        return told
    }

    /** Chooses a goal, or none. What is known of it now, from the last fix. */
    fun aim(goal: Goal?): Told? {
        chosen = goal?.let { Chosen(it, left = false) }
        val (place, was) = last ?: return null
        val told = tell(place, was.status)
        last = place to told
        return told
    }

    /** The goal a press at a place on the map stands for. */
    fun goalNear(
        lat: Double,
        lon: Double,
    ): Goal? {
        if (!lat.isFinite() || !lon.isFinite()) return null
        return Goal.At(route.locate(lat, lon, last?.second?.status?.alongM).alongM)
    }

    private fun tell(
        place: LatLon,
        status: Status,
    ): Told {
        val near = route.locate(place.lat, place.lon, null)
        val at = route.atBy(near.alongM, place)
        val atHome = closed && Geodesy.between(place, route.start) <= ARRIVED_M
        return Told(
            status = status,
            nearest = Nearest(near.offsetM, at.lat, at.lon),
            off = side.isOff,
            strayed = false,
            returned = false,
            toStartM = if (atHome) lengthM else status.alongM,
            toEndM = if (atHome) lengthM else status.leftM,
            goal = towards(place, status),
        )
    }

    /** The way to the goal, which goes when it is reached. */
    private fun towards(
        place: LatLon,
        status: Status,
    ): ToGoal? {
        val chosen = chosen ?: return null
        val goalM =
            when (val goal = chosen.goal) {
                Goal.Start -> 0.0
                Goal.End -> lengthM
                is Goal.At -> goal.alongM.coerceIn(0.0, lengthM)
            }
        val at = route.at(goalM)
        val isNear = Geodesy.between(place, at) <= ARRIVED_M
        val left = chosen.left || !isNear
        val directM = abs(goalM - status.alongM)
        val ahead = goalM >= status.alongM
        val (leftM, forwards) =
            when {
                // Home, and not been away: the whole round, whichever way.
                chosen.goal !is Goal.At && closed && !left -> lengthM to (chosen.goal == Goal.End)
                chosen.goal == Goal.Start -> directM to false
                chosen.goal == Goal.End -> directM to true
                closed && lengthM - directM < directM -> lengthM - directM to !ahead
                else -> directM to ahead
            }
        val reached = left && isNear && leftM <= REACHED_LEFT_M
        this.chosen = if (reached) null else chosen.copy(left = left)
        return ToGoal(leftM, goalM, at.lat, at.lon, forwards, reached)
    }

    private fun walk(
        place: LatLon,
        status: Status,
    ) {
        if (status.offsetM > BACK_ON_ROUTE_M) {
            away = min(away + 1, FIXES_IN_A_ROW)
            if (away >= FIXES_IN_A_ROW) by = null
            return
        }
        away = 0
        if (Geodesy.between(place, route.atBy(status.alongM, place)) > BACK_ON_ROUTE_M) return
        val before = by
        by = By(place, status.alongM)
        if (before == null) return
        val reachM = walkedAtMost(before.place, place)
        val low = min(before.alongM, status.alongM)
        val high = max(before.alongM, status.alongM)
        if (high - low <= reachM) {
            stretches.join(low, high)
        } else if (closed && lengthM - (high - low) <= reachM) {
            stretches.join(0.0, low)
            stretches.join(high, lengthM)
        }
    }
}
