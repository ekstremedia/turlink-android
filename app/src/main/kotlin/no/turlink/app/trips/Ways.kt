package no.turlink.app.trips

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A route that is followed as the lines it is made of (R27, "A route that branches"): one that branches, that has no plain order, or that
 * lies in loose parts. Nothing says where such a route begins, ends or goes, and so nothing here does. What is true of it is how far it is
 * to the nearest of its lines and where, whether they are on it, and which of it has been walked. [Guide] is the same for one line.
 *
 * A Kotlin port of `crates/turlink-core/src/ways.rs`, function for function, and proved against the cases that file's cargo test writes
 * (`ways.json`; `WaysTest`). **The whole rule is told at the head of that file**, and the names here are its names: change it there first.
 */
class Ways private constructor(
    /** Those with a length, in their order. */
    private val lines: List<Line>,
) {
    /** What one fix says. */
    data class Seen(
        /** The nearest point of all the lines. */
        val nearest: Guide.Nearest,
        val off: Boolean,
        val strayed: Boolean,
        val returned: Boolean,
    )

    /** A stretch of a line that has been walked, in metres along it. */
    data class Walked(
        /** The line's place in the list it came in. */
        val line: Int,
        val fromM: Double,
        val toM: Double,
    )

    private class Line(
        val number: Int,
        val route: Route,
    ) {
        /** In their order along it, none touching another. */
        val walked = mutableListOf<Guide.Stretch>()

        /** Its two ends, in metres along it and as places. */
        val ends = listOf(0.0 to route.start, route.lengthM to route.end)
    }

    /** A place on one of the lines, so many metres along it. */
    private class Spot(
        val line: Line,
        val alongM: Double,
    )

    /** The shortest way between two spots. */
    private class Way(
        val metres: Double,
        /** Over which ends it goes, in metres along the line it leaves and along the one it comes to. Null along one line. */
        val over: Pair<Double, Double>? = null,
    )

    /** The last fix by the route, and where on it that was. */
    private class By(
        val place: LatLon,
        val spot: Spot,
    )

    private var by: By? = null

    /** Fixes in a row that were not by the route. */
    private var away = 0
    private val side = Side()
    private var seen: Seen? = null

    /** All the lines together. It is no distance anybody walks. */
    val lengthM: Double = lines.sumOf { it.route.lengthM }

    /** What has been walked, by the numbers of the lines and then along them. */
    val walked: List<Walked> get() = lines.flatMap { line -> line.walked.map { Walked(line.number, it.fromM, it.toM) } }

    private val numbered = lines.associateBy { it.number }

    /** The place so many metres along the line of a number. */
    fun place(
        line: Int,
        alongM: Double,
    ): LonLatPoint? = numbered[line]?.route?.at(alongM)?.let { LonLatPoint(it.lon, it.lat) }

    /** How long the line of a number is; nothing for one that has no length. */
    fun lengthM(line: Int): Double = numbered[line]?.route?.lengthM ?: 0.0

    /** The next fix. One that is not two finite numbers says what was last said, without its events; null before any other. */
    fun fix(
        lat: Double,
        lon: Double,
    ): Seen? {
        if (!lat.isFinite() || !lon.isFinite()) return seen
        val place = LatLon(lat, lon)
        val (nearest, near) = near(place)
        if (nearest.awayM <= BACK_ON_ROUTE_M) {
            away = 0
            walk(near, place, nearest.awayM)
        } else {
            away = min(away + 1, FIXES_IN_A_ROW)
            if (away >= FIXES_IN_A_ROW) by = null
        }
        val (strayed, returned) = side.see(nearest.awayM)
        // What happened at a fix is told once.
        seen = Seen(nearest, side.isOff, strayed = false, returned = false)
        return Seen(nearest, side.isOff, strayed, returned)
    }

    /** The nearest point of all the lines, and the lines that can have one no more than [TIE_M] farther away. */
    private fun near(place: LatLon): Pair<Guide.Nearest, List<Line>> {
        val east = degreeEast(place.lat)
        // The line whose box begins nearest is measured first: nearly all the others are then too far off.
        var first = lines.first()
        var least = Double.POSITIVE_INFINITY
        for (line in lines) {
            val noNearer = line.route.noNearer(place, east)
            if (noNearer < least) {
                least = noNearer
                first = line
            }
        }
        val reachM = first.route.locate(place.lat, place.lon, null).offsetM + TIE_M
        val near = mutableListOf<Line>()
        var awayM = reachM
        var nearest = Spot(lines.first(), 0.0)
        for (line in lines) {
            if (line.route.noNearer(place, east) > reachM) continue
            near += line
            val pass = line.route.nearer(place, awayM - ALIKE_M) ?: continue
            awayM = pass.awayM
            nearest = Spot(line, pass.alongM)
        }
        val at = nearest.line.route.at(nearest.alongM)
        return Guide.Nearest(awayM, at.lat, at.lon) to near
    }

    /** A fix by the route, [awayM] from it: where on it they are, and the way there from where they were. */
    private fun walk(
        near: List<Line>,
        place: LatLon,
        awayM: Double,
    ) {
        val before = by
        var here: Pair<Spot, Way>? = null
        for (line in near) {
            for (pass in line.route.passes(place)) {
                if (pass.awayM > awayM + TIE_M) continue
                val spot = Spot(line, pass.alongM)
                val way = if (before == null) Way(pass.awayM) else way(before.spot, spot)
                if (here == null || way.metres < here.second.metres - ALIKE_M) here = spot to way
            }
        }
        val (spot, way) = here ?: return
        by = By(place, spot)
        if (before == null || way.metres > walkedAtMost(before.place, place)) return
        if (way.over == null) {
            spot.line.add(before.spot.alongM, spot.alongM)
        } else {
            before.spot.line.add(before.spot.alongM, way.over.first)
            spot.line.add(way.over.second, spot.alongM)
        }
    }

    /** The shortest way there: along the line, or over one pair of ends in the order the head of the core's file has them. */
    private fun way(
        from: Spot,
        to: Spot,
    ): Way {
        var way = Way(if (from.line === to.line) abs(from.alongM - to.alongM) else Double.POSITIVE_INFINITY)
        for ((leftM, left) in from.line.ends) {
            for ((enteredM, entered) in to.line.ends) {
                val metres = abs(from.alongM - leftM) + abs(to.alongM - enteredM) + Geodesy.between(left, entered)
                if (metres < way.metres - ALIKE_M) way = Way(metres, leftM to enteredM)
            }
        }
        return way
    }

    /** Between two places along a line, whichever comes first, it is walked. */
    private fun Line.add(
        one: Double,
        other: Double,
    ) = walked.join(min(one, other), max(one, other))

    companion object {
        /** The lines through [points], each beginning at a `newSegment`. Null when none has a length, or a place is no number. */
        fun of(points: List<RoutePoint>): Ways? {
            if (points.any { !it.lat.isFinite() || !it.lon.isFinite() }) return null
            val starts = points.indices.filter { it == 0 || points[it].newSegment }
            val lines =
                starts.mapIndexedNotNull { number, from ->
                    val until = starts.getOrElse(number + 1) { points.size }
                    Route.of(points.subList(from, until))?.let { Line(number, it) }
                }
            return if (lines.isEmpty()) null else Ways(lines)
        }
    }
}
