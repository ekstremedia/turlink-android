package no.turlink.app.trips

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Visit adjacent points within one segment without allocating a result list for every GPS update. */
private inline fun List<LonLatPoint>.forEachLeg(visit: (LonLatPoint, LonLatPoint) -> Unit) {
    val points = iterator()
    if (!points.hasNext()) return
    var previous = points.next()
    while (points.hasNext()) {
        val current = points.next()
        visit(previous, current)
        previous = current
    }
}

/** A place on a route that is followed: so many metres along it, and where that is. */
data class AlongRoute(
    val alongM: Double,
    val at: LonLatPoint,
)

/**
 * What is drawn along a route that is followed (R27): the stretches that have been walked, and the way from the person to a goal.
 *
 * The core's [Guide] has the whole line and says places on it in metres along it. The map has a lighter one, somewhat shorter, and of an
 * outing that comes back the same way only the way out ([returns]). So a place is found on the drawn line near where its share of the
 * length puts it, by the place itself, and what is cut out of that line lies exactly on it. A port of `resources/js/trips/drawn.ts`.
 */
class DrawnRoute(
    segments: List<List<LonLatPoint>>,
    private val lengthM: Double,
    private val closed: Boolean,
    private val returns: Boolean,
) {
    /** A leg of the drawn line, and the metres along that line where it begins and ends. A break between segments adds none. */
    private class Leg(
        val a: LonLatPoint,
        val b: LonLatPoint,
        val from: Double,
        val to: Double,
    )

    private val legs = mutableListOf<Leg>()
    private var drawnM = 0.0

    init {
        for (line in segments) {
            line.forEachLeg { a, b ->
                val long = metresApart(a, b)
                legs += Leg(a, b, drawnM, drawnM + long)
                drawnM += long
            }
        }
    }

    /** What the drawn line shows of the route: all of it, or the way out. */
    private val shownM = if (returns) lengthM / 2 else lengthM

    private fun back(alongM: Double) = returns && alongM > shownM

    /** The metres along the drawn line of a place on the route. */
    private fun find(place: AlongRoute): Double {
        val near = (if (back(place.alongM)) lengthM - place.alongM else place.alongM) / shownM * drawnM
        val reach = SEARCH_M + SEARCH_SHARE * drawnM
        val narrow = cos(Math.toRadians(place.at.lat))
        var best = Double.POSITIVE_INFINITY
        var found = near.coerceIn(0.0, drawnM)
        for (leg in legs) {
            if (leg.to < near - reach || leg.from > near + reach) continue
            val ax = (leg.a.lon - place.at.lon) * narrow
            val ay = leg.a.lat - place.at.lat
            val dx = (leg.b.lon - leg.a.lon) * narrow
            val dy = leg.b.lat - leg.a.lat
            val long = dx * dx + dy * dy
            val share = if (long > 0) (-(ax * dx + ay * dy) / long).coerceIn(0.0, 1.0) else 0.0
            val away = hypot(ax + share * dx, ay + share * dy)
            val spot = leg.from + share * (leg.to - leg.from)
            // Where the line passes one place twice, as a small ring does at its ends, it is the time the metres say.
            val alike = away <= best + ALIKE && abs(spot - near) < abs(found - near)
            if (away < best - ALIKE || alike) found = spot
            best = min(best, away)
        }
        return found
    }

    /** The drawn line from [from] to [to], in its own pieces. */
    private fun cut(
        from: Double,
        to: Double,
    ): List<List<LonLatPoint>> {
        val pieces = mutableListOf<MutableList<LonLatPoint>>()
        var end: LonLatPoint? = null
        for (leg in legs) {
            if (leg.to <= from || leg.from >= to) continue

            fun at(metres: Double): LonLatPoint {
                val share = ((metres - leg.from) / (leg.to - leg.from)).coerceIn(0.0, 1.0)
                return when (share) {
                    0.0 -> leg.a
                    1.0 -> leg.b
                    else -> LonLatPoint(leg.a.lon + share * (leg.b.lon - leg.a.lon), leg.a.lat + share * (leg.b.lat - leg.a.lat))
                }
            }
            // The next leg of the same piece begins at the very point the last one ended.
            if (leg.a !== end) pieces += mutableListOf(at(from))
            pieces.last() += at(to)
            end = leg.b
        }
        return pieces
    }

    private fun reversed(lines: List<List<LonLatPoint>>) = lines.map { it.reversed() }.reversed()

    /** The walked [stretches], cut out of the drawn line. */
    fun walked(stretches: List<Pair<AlongRoute, AlongRoute>>): List<List<LonLatPoint>> {
        val shown =
            stretches
                .map { (from, to) ->
                    val one = find(from)
                    val other = find(to)
                    // One that goes round the turn has been out to it.
                    val far = if (!back(from.alongM) && back(to.alongM)) drawnM else max(one, other)
                    min(one, other) to far
                }.sortedBy { it.first }
        // Out and back over the same ground is drawn once: twice would be twice as pale.
        val joined = mutableListOf<Pair<Double, Double>>()
        for ((from, to) in shown) {
            val last = joined.lastOrNull()
            if (last != null && from <= last.second) {
                joined[joined.lastIndex] = last.first to max(last.second, to)
            } else {
                joined += from to to
            }
        }
        return joined.flatMap { (from, to) -> cut(from, to) }
    }

    /** From where the person is to the [goal], in the direction they go. Of a way out and back only the leg they are on. */
    fun towards(
        from: AlongRoute,
        goal: Guide.ToGoal,
    ): List<List<LonLatPoint>> {
        val here = find(from)
        val there = find(AlongRoute(goal.atM, LonLatPoint(goal.lon, goal.lat)))
        val on = there >= here
        return when {
            // The goal is on the other leg: over the turn, whichever way.
            returns && back(from.alongM) != back(goal.atM) -> cut(here, drawnM)
            returns -> if (on) cut(here, there) else reversed(cut(there, here))
            goal.forwards -> if (on || !closed) cut(here, there) else cut(here, drawnM) + cut(0.0, there)
            !on || !closed -> reversed(cut(there, here))
            else -> reversed(cut(0.0, here)) + reversed(cut(there, drawnM))
        }
    }

    companion object {
        private const val DEGREE_M = 111_195.0

        /** So far from where its share of the length puts it a place may lie: of the line's length, and in metres. */
        private const val SEARCH_SHARE = 0.03
        private const val SEARCH_M = 100.0

        /** Two places on the line whose distances differ by no more than this are equally near: the drawn line is so far from the whole one. */
        private const val ALIKE = 1 / DEGREE_M

        /** How far it is between two places near each other. */
        fun metresApart(
            one: LonLatPoint,
            other: LonLatPoint,
        ): Double = hypot((other.lon - one.lon) * cos(Math.toRadians(one.lat)), other.lat - one.lat) * DEGREE_M

        /** Which way it is from one place to another nearby, in degrees clockwise from north. */
        fun bearingTo(
            from: LonLatPoint,
            to: LonLatPoint,
        ): Double = Math.toDegrees(atan2((to.lon - from.lon) * cos(Math.toRadians(from.lat)), to.lat - from.lat))

        /** The place on [lines] nearest [at]; null without a line. */
        fun nearestOf(
            lines: List<List<LonLatPoint>>,
            at: LonLatPoint,
        ): LonLatPoint? {
            val narrow = cos(Math.toRadians(at.lat))
            var best = Double.POSITIVE_INFINITY
            var nearest: LonLatPoint? = null
            for (line in lines) {
                line.forEachLeg { a, b ->
                    val ax = (a.lon - at.lon) * narrow
                    val ay = a.lat - at.lat
                    val dx = (b.lon - a.lon) * narrow
                    val dy = b.lat - a.lat
                    val long = dx * dx + dy * dy
                    val share = if (long > 0) (-(ax * dx + ay * dy) / long).coerceIn(0.0, 1.0) else 0.0
                    val away = abs(hypot(ax + share * dx, ay + share * dy))
                    if (away < best) {
                        best = away
                        nearest = LonLatPoint(a.lon + share * (b.lon - a.lon), a.lat + share * (b.lat - a.lat))
                    }
                }
            }
            return nearest
        }
    }
}
