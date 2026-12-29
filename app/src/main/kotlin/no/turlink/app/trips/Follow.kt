package no.turlink.app.trips

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Following a route: where on it a walker is, how far is left, whether they strayed and whether they arrived (map-screen R27).
 *
 * A Kotlin port of `crates/turlink-core/src/follow.rs`, function for function, and proved against the cases that file's cargo test
 * writes (`tests/cases/follow.json`, copied by `scripts/sync-core-cases.sh`; `FollowTest`). **The whole rule is told at the head of
 * that file**, and the names here are its names: change it there first. In short: the nearest point alone does not say where somebody
 * is on an out-and-back, a loop or a route that crosses itself, so the [Follower] keeps every *explanation* of the walk still worth
 * keeping (a place on the line, a direction, the metres seen walked), adds up in metres what speaks against each, and tells the
 * cheapest. One position decides nothing that those before it do not lead up to.
 *
 * The ground is flat for a projection of a few kilometres (an equirectangular plane round the place asked about), the lengths along
 * the line are the sphere's (`Geodesy`), and nothing here reads a clock, a file or the network: a route that is being followed
 * depends on nothing but the fixes it is given.
 */

/** More than this far from the route is off it (R27), after [FIXES_IN_A_ROW] fixes. */
const val OFF_ROUTE_M = 50.0

/** Within this of the route, for [FIXES_IN_A_ROW] fixes, the off-route note is armed again (R27). */
const val BACK_ON_ROUTE_M = 40.0

/** Within this of the end (after [ARRIVED_AFTER] of the route) is arrived (R27). */
const val ARRIVED_M = 30.0

/** The share of the route that has to be behind the walker before arriving counts, so that a loop does not arrive at its start. */
const val ARRIVED_AFTER = 0.9

/** How many fixes in a row make a stray, and a return (R27: one bad fix does not fire the note). */
const val FIXES_IN_A_ROW = 2

/** And when no more than this of the line is left: a line may pass its end before it ends there (laps, a last small round). */
private const val ARRIVED_LEFT_M = 2.0 * ARRIVED_M

/** A route whose end is within this of its start is closed: a loop, or an out-and-back. */
const val CLOSED_M = 50.0

/** The share of a closed route that has to be seen walked before anybody arrives: its end is where they set out. */
private const val ENOUGH_OF_CLOSED = 0.25

/** So many metres have to be seen walked before anybody arrives on any route, and again after some were skipped. */
private const val PROVED_M = 50.0

/** Whoever goes on so far along the route has not arrived after all. */
private const val GONE_ON_M = 100.0

// What speaks against an explanation, in metres. Only how they stand to one another matters (the core's file says why each is so).

/** Another explanation is told when it is cheaper by more than this. */
private const val MARGIN_M = 30.0

/** To turn at a place where the line passes twice. */
private const val TURN_M = 45.0

/** To turn against the way the route was recorded: dearer than leaving one position out. */
private const val TURN_BACK_M = 160.0

/** To leave a position out as wrong: more than any leap costs ([LEAP_MOST]). */
private const val LEFT_OUT_M = 120.0

/** To be anywhere, however they came there: as much as leaving out two positions, so that the third is believed. */
private const val JUMP_M = 2.0 * LEFT_OUT_M

/** The square of the metres from a pass is divided by this. */
private const val OFFSET_M = 50.0

/** What a position is worth from somebody who stands still. */
private const val STANDING_STILL = 0.1

/** Farther than this from the last position that told anything new, a position tells something new. */
private const val NEWS_M = 20.0

/** A walker gets along the line at most so many times the straight way between two positions, and [REACH_SPARE_M] for the noise. */
private const val REACH_FACTOR = 2.0
private const val REACH_SPARE_M = 20.0

/** Farther than this, and than [LEAP_FACTOR] times the pace, a position is a leap from the one before. */
private const val LEAP_M = 50.0
private const val LEAP_FACTOR = 2.0

/** What each metre of a leap beyond that costs, and the most a leap does. */
private const val LEAP_PRICE = 2.0
private const val LEAP_MOST = 100.0

/** Pace and step fall by this at a position: one close after the last does not at once make the next a leap. */
private const val PACE_KEPT = 0.5

/** So many explanations are kept. */
private const val KEPT = 32

/** Two legs whose distances to the walker differ by less than this are the same distance: the walker is on both (an out-and-back). */
internal const val TIE_M = 5.0

/** Two passes whose places along the route are this near the walker's last one are equally near it (the turn of an out-and-back). */
private const val EQUALLY_NEAR_M = 1.0

/** Two passes closer together than this, along the line, are one. */
private const val SAME_PASS_M = 20.0

/** Two distances that differ by less than this are one: the last digits of a cosine are not to say which. */
internal const val ALIKE_M = 0.001

/** So many legs have their bounds told together, so that a look at the whole of a long route measures only what is near. */
private const val BLOCK = 64

/** One place of a route: degrees, and whether it starts a new segment (the first place always does). */
data class RoutePoint(
    val lat: Double,
    val lon: Double,
    /** A break in the recording before this place: it is not joined to the one before. */
    val newSegment: Boolean,
)

/** Where the nearest point of the route to a place is. */
data class Location(
    /** Metres from the place to that point. */
    val offsetM: Double,
    /** Metres along the route to that point. */
    val alongM: Double,
    /** Metres of the route from that point to its end. */
    val leftM: Double,
)

/** A point of the line near a position: metres from the position to it, and metres along the line to it. */
internal class Pass(
    val awayM: Double,
    val alongM: Double,
)

/** Metres of a degree of longitude at a latitude. */
internal fun degreeEast(lat: Double): Double = Geodesy.METRES_PER_DEGREE * cos(Math.toRadians(lat))

/** One stretch of the route between two places of a segment. */
private class Leg(
    val from: LatLon,
    val to: LatLon,
    /** Metres along the route at the start of the leg. */
    val startM: Double,
    val lenM: Double,
) {
    val endM: Double get() = startM + lenM

    /** The nearest point of what of the leg lies between [low] and [high] metres along the route. */
    fun nearest(
        place: LatLon,
        low: Double = Double.NEGATIVE_INFINITY,
        high: Double = Double.POSITIVE_INFINITY,
    ): Pass {
        // A plane round the place: x east, y north, in metres. A leg is short beside the earth, and 50 m is what matters.
        val east = degreeEast(place.lat)
        val ax = (from.lon - place.lon) * east
        val ay = (from.lat - place.lat) * Geodesy.METRES_PER_DEGREE
        val bx = (to.lon - place.lon) * east
        val by = (to.lat - place.lat) * Geodesy.METRES_PER_DEGREE
        val dx = bx - ax
        val dy = by - ay
        // Where the place falls on the leg, 0 at its start and 1 at its end, held to what of the leg counts.
        val first = ((low - startM) / lenM).coerceIn(0.0, 1.0)
        val last = ((high - startM) / lenM).coerceIn(first, 1.0)
        val along = (-(ax * dx + ay * dy) / (dx * dx + dy * dy)).coerceIn(first, last)
        return Pass(hypot(ax + along * dx, ay + along * dy), startM + along * lenM)
    }
}

/** What a stretch of legs lies within, in degrees. */
private class Bounds(
    legs: List<Leg>,
) {
    private val south = legs.minOf { min(it.from.lat, it.to.lat) }
    private val north = legs.maxOf { max(it.from.lat, it.to.lat) }
    private val west = legs.minOf { min(it.from.lon, it.to.lon) }
    private val east = legs.maxOf { max(it.from.lon, it.to.lon) }

    /**
     * No leg within the bounds is nearer the place than this, in metres of the plane [Leg.nearest] measures in, where a degree east is
     * [eastM] metres ([degreeEast]: once for all the bounds a position is held against, of which a route of lines has thousands).
     */
    fun away(
        place: LatLon,
        eastM: Double,
    ): Double {
        val across = max(max(west - place.lon, place.lon - east), 0.0) * eastM
        val along = max(max(south - place.lat, place.lat - north), 0.0) * Geodesy.METRES_PER_DEGREE
        // A millimetre less, for what the last digits of either reckoning may differ.
        return sqrt(across * across + along * along) - ALIKE_M
    }
}

/**
 * A line to follow: its legs, their lengths, the start and the end. A gap between two segments is a break in the recording, not a
 * stretch to walk: it adds no length and the line is never projected onto it.
 */
class Route private constructor(
    private val legs: List<Leg>,
    /** The whole route's length in metres, the breaks not counted. */
    val lengthM: Double,
    internal val start: LatLon,
    internal val end: LatLon,
) {
    /** Of each [BLOCK] of the legs, in their order. */
    private val blocks = legs.chunked(BLOCK).map(::Bounds)

    /**
     * The nearest point of the route to `(lat, lon)`. Of legs as near as one another (within [TIE_M], as on an out-and-back) it is on
     * the one nearest, along, to [around], where the walker was last (and of two as near to that, the one ahead); without [around] on
     * the earliest.
     */
    fun locate(
        lat: Double,
        lon: Double,
        around: Double?,
    ): Location = nearestOf(0, legs.size, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, LatLon(lat, lon), around)

    /** The nearest point of the stretch within [reach] metres along the route of [last], by the tie rule of [locate]. */
    internal fun locateWithin(
        place: LatLon,
        last: Double,
        reach: Double,
    ): Location {
        val low = last - reach
        val high = last + reach
        val first = partitionPoint { it.endM < low }
        val lastLeg = partitionPoint { it.startM <= high }
        return nearestOf(first, max(lastLeg, first + 1), low, high, place, last)
    }

    /** The passes of the line by a place, in their order along it: where the line is nearer than just before and just after. */
    internal fun passes(place: LatLon): List<Pass> {
        val passes = mutableListOf<Pass>()
        val east = degreeEast(place.lat)
        blocks.forEachIndexed { block, bounds ->
            if (bounds.away(place, east) > OFF_ROUTE_M) return@forEachIndexed
            for (i in block * BLOCK until min((block + 1) * BLOCK, legs.size)) {
                val pass = legs[i].nearest(place)
                if (pass.awayM > OFF_ROUTE_M || !isPass(i, pass.alongM, place)) continue
                val before = passes.lastOrNull()
                if (before != null && pass.alongM - before.alongM < SAME_PASS_M) {
                    if (pass.awayM < before.awayM - ALIKE_M) passes[passes.lastIndex] = pass
                } else {
                    passes += pass
                }
            }
        }
        return passes
    }

    /**
     * Whether the nearest point of leg [i], at [alongM], is one from which the line goes farther away on both sides. Inside a leg it
     * is. At a corner it depends on the other leg of it, and is the later leg's.
     */
    private fun isPass(
        i: Int,
        alongM: Double,
        place: LatLon,
    ): Boolean {
        val leg = legs[i]
        return when {
            alongM <= leg.startM -> {
                val before = legs.getOrNull(i - 1)
                before == null || before.to != leg.from || before.nearest(place).alongM >= leg.startM
            }
            alongM >= leg.endM -> {
                val after = legs.getOrNull(i + 1)
                after == null || after.from != leg.to
            }
            else -> true
        }
    }

    /** The place so many metres along the route. */
    internal fun at(alongM: Double): LatLon {
        val leg = legs[min(partitionPoint { it.endM < alongM }, legs.size - 1)]
        val share = ((alongM - leg.startM) / leg.lenM).coerceIn(0.0, 1.0)
        return LatLon(leg.from.lat + share * (leg.to.lat - leg.from.lat), leg.from.lon + share * (leg.to.lon - leg.from.lon))
    }

    /**
     * The place so many metres along the route that is the nearer to [place]. Over a break the metres go on while the ground does not:
     * there one number is two places, where a part ends and where the next begins.
     */
    internal fun atBy(
        alongM: Double,
        place: LatLon,
    ): LatLon {
        val ended = at(alongM)
        val began = legs.getOrNull(partitionPoint { it.startM < alongM })?.takeIf { it.startM <= alongM }?.from ?: return ended
        return if (Geodesy.between(place, began) < Geodesy.between(place, ended)) began else ended
    }

    /** No point of the route is nearer [place] than this, by the bounds of its blocks alone. [eastM] is [degreeEast] there. */
    internal fun noNearer(
        place: LatLon,
        eastM: Double,
    ): Double {
        var least = Double.POSITIVE_INFINITY
        for (block in blocks.indices) least = min(least, blocks[block].away(place, eastM))
        return least
    }

    /** The nearest point of the route, if it is nearer [place] than [than] metres, and the first of those as near. */
    internal fun nearer(
        place: LatLon,
        than: Double,
    ): Pass? {
        var nearest: Pass? = null
        var best = than
        val east = degreeEast(place.lat)
        blocks.forEachIndexed { block, bounds ->
            if (bounds.away(place, east) >= best) return@forEachIndexed
            for (i in block * BLOCK until min((block + 1) * BLOCK, legs.size)) {
                val pass = legs[i].nearest(place)
                if (pass.awayM < best) {
                    best = pass.awayM
                    nearest = pass
                }
            }
        }
        return nearest
    }

    /** The number of leading legs for which [test] holds (the legs are in route order, so it is a binary search). */
    private inline fun partitionPoint(test: (Leg) -> Boolean): Int {
        var low = 0
        var high = legs.size
        while (low < high) {
            val middle = (low + high) / 2
            if (test(legs[middle])) low = middle + 1 else high = middle
        }
        return low
    }

    /**
     * The nearest point among the legs from [first] up to [until], of what of them lies between [low] and [high] metres along, the
     * tie rule of [locate] applied. A block of legs farther off than one that was measured, and than a tie with it, is passed by.
     */
    private fun nearestOf(
        first: Int,
        until: Int,
        low: Double,
        high: Double,
        place: LatLon,
        around: Double?,
    ): Location {
        val measured = { block: Int ->
            (max(block * BLOCK, first) until min((block + 1) * BLOCK, until)).map { legs[it].nearest(place, low, high) }
        }
        val east = degreeEast(place.lat)
        val near = (first / BLOCK until (until + BLOCK - 1) / BLOCK).map { it to blocks[it].away(place, east) }
        // The block that begins nearest is measured first: most of the others are then too far off.
        var best = measured(near.minBy { it.second }.first).minOf { it.awayM }
        val found = mutableListOf<Pass>()
        for ((block, away) in near) {
            if (away > best + TIE_M) continue
            val here = measured(block)
            best = min(best, here.minOf { it.awayM })
            found += here
        }
        val tied = found.filter { it.awayM <= best + TIE_M }
        // The tied candidates are in route order. The pass the walker is on is the one whose place along the route is nearest where
        // they were: a step of a few metres back must not carry them to the other pass of an out-and-back or to the end of a loop.
        // Only when two are as near (the turn) does the one ahead win. With no past the earliest.
        val alongM =
            if (around == null) {
                tied.first().alongM
            } else {
                val nearest = tied.minOf { abs(it.alongM - around) }
                val asNear = tied.filter { abs(it.alongM - around) <= nearest + EQUALLY_NEAR_M }
                (asNear.firstOrNull { it.alongM >= around } ?: asNear.minBy { abs(it.alongM - around) }).alongM
            }
        // The tie only chooses WHICH pass; the offset reported is the nearest the walker is to the route, on either.
        return Location(best, alongM, max(lengthM - alongM, 0.0))
    }

    companion object {
        /** The route through [points], or null when it has no length (fewer than two places, or every leg of nothing). */
        fun of(points: List<RoutePoint>): Route? {
            val legs = mutableListOf<Leg>()
            var total = 0.0
            for ((i, point) in points.withIndex()) {
                if (!point.lat.isFinite() || !point.lon.isFinite()) return null
                if (i == 0 || point.newSegment) continue
                val from = LatLon(points[i - 1].lat, points[i - 1].lon)
                val to = LatLon(point.lat, point.lon)
                val length = Geodesy.between(from, to)
                // A leg of no length can never be the nearest point that matters and would divide by nothing.
                if (length > 0.0) {
                    legs += Leg(from, to, total, length)
                    total += length
                }
            }
            if (total <= 0.0) return null
            return Route(legs, total, points.first().let { LatLon(it.lat, it.lon) }, points.last().let { LatLon(it.lat, it.lon) })
        }
    }
}

/** What one fix says about the walk of a route. */
data class Status(
    /** Metres of the route from the place the walker is told to be at to its end. */
    val leftM: Double,
    /**
     * Metres from the fix to that place. While the fix is not taken to be on the walk, to the nearest point of the route they can
     * have come to, or to the route itself where it is within 50 m.
     */
    val offsetM: Double,
    /** Metres along the route to that place. */
    val alongM: Double,
    /** More than [OFF_ROUTE_M] away for [FIXES_IN_A_ROW] fixes, and not yet back: the note is up. */
    val offRoute: Boolean,
    /** This fix is the one that made [offRoute] true: one vibration (R27). */
    val wentOff: Boolean,
    /** This fix is the one that made it false again. */
    val backOn: Boolean,
    /** The walker has arrived. It falls when they go on along the route. */
    val arrived: Boolean,
    /** This fix is the one that made [arrived] true: the second vibration (R27). */
    val justArrived: Boolean,
)

/** One explanation of the walk so far. Copied before it is changed: the follower shares them between two fixes. */
private data class Explanation(
    /** Where on the line it has the walker, how far that is from the position it last took, and whether they go as it was recorded. */
    var alongM: Double,
    var awayM: Double,
    var forwards: Boolean,
    /** The farthest it has come that way since it began or turned. */
    var farthestM: Double,
    /** What it has paid, but for being short of [farthestM]. */
    var paid: Double,
    /** Metres of the route it has seen walked, and up to where along it they are counted. */
    var walkedM: Double,
    var countedM: Double,
    /** Of them those since it was last by the end. */
    var goneOnM: Double,
    /** It does not arrive before [walkedM] is this. */
    var toProveM: Double,
    /** The position it last took, the step that led there, and how many it has left out since. */
    var took: LatLon,
    var stepM: Double,
    var leftOut: Int,
) {
    /** To a thousandth, so that what is as cheap is so on every machine, whatever the last digits of a cosine are. */
    val cost: Double
        get() = floor((paid + if (forwards) farthestM - alongM else alongM - farthestM) * THOUSAND + 0.5) / THOUSAND

    /** How far along the line, either way, they can have walked to [place]. The last step counts too: a path bends. */
    fun reachM(place: LatLon): Double = max(REACH_FACTOR * Geodesy.between(took, place), stepM) + REACH_SPARE_M

    /** The same explanation after taking a position on [pass]; [step] is the step there. */
    fun takes(
        place: LatLon,
        pass: Pass,
        step: Double,
    ): Explanation = copy(alongM = pass.alongM, awayM = pass.awayM, took = place, stepM = max(step, PACE_KEPT * stepM), leftOut = 0)

    /** Whether [other] says the same as this one, as near as makes a difference. */
    fun saysTheSame(other: Explanation): Boolean =
        forwards == other.forwards &&
            abs(alongM - other.alongM) < SAME_PASS_M &&
            abs(farthestM - other.farthestM) < SAME_PASS_M

    companion object {
        private const val THOUSAND = 1_000.0

        /** An explanation that begins at a pass, forwards, with nothing walked. */
        fun begun(
            place: LatLon,
            pass: Pass,
            paid: Double,
        ) = Explanation(
            alongM = pass.alongM,
            awayM = pass.awayM,
            forwards = true,
            farthestM = pass.alongM,
            paid = paid,
            walkedM = 0.0,
            countedM = pass.alongM,
            goneOnM = 0.0,
            toProveM = 0.0,
            took = place,
            stepM = 0.0,
            leftOut = 0,
        )
    }
}

/** The cheapest explanation of being on each pass, forwards and backwards: two slots for each pass. */
private class Slots(
    passes: Int,
) {
    private val held = arrayOfNulls<Explanation>(2 * passes)

    /** Puts [new] in its slot when it is cheaper than what is there. */
    fun put(
        pass: Int,
        new: Explanation,
    ) {
        val slot = 2 * pass + if (new.forwards) 0 else 1
        val old = held[slot]
        if (old == null || new.cost < old.cost) held[slot] = new
    }

    /** What is held, by the passes along the line, forwards before backwards. */
    fun all(): List<Explanation> = held.filterNotNull()
}

/** A route being followed, fix by fix. */
class Follower(
    internal val route: Route,
) {
    /** Every explanation that is kept, the told one first; none before the walker has come to the route. */
    private var explanations: List<Explanation> = emptyList()

    /** What the told one had seen walked when it took over from another. */
    private var walkedUntoldM = 0.0

    /** The last position that told something new, the last of all, and how far apart they come. */
    private var news: LatLon? = null
    private var last: LatLon? = null
    private var paceM = 0.0
    private var far = 0
    private var near = 0
    private var said = Status(route.lengthM, 0.0, 0.0, false, false, false, false, false)

    private val closed = Geodesy.between(route.start, route.end) <= CLOSED_M

    /** The route's length, in metres. */
    val lengthM: Double get() = route.lengthM

    /**
     * Takes the next fix of the walk and says what it makes of the walk. A fix that is not a number is not a fix (no provider gives
     * one; but one would count as "far" for ever): it changes nothing and the last answer is repeated, with no event.
     */
    fun fix(
        lat: Double,
        lon: Double,
    ): Status {
        if (!lat.isFinite() || !lon.isFinite()) return said.copy(wentOff = false, backOn = false, justArrived = false)
        val place = LatLon(lat, lon)
        val passes = route.passes(place)
        explain(place, passes)
        val step = last?.let { Geodesy.between(it, place) } ?: 0.0
        last = place
        paceM = max(step, PACE_KEPT * paceM)

        val here = here(place, passes, step)
        far = if (passes.isEmpty()) min(far + 1, MAX_COUNT) else 0
        near = if (passes.any { it.awayM <= BACK_ON_ROUTE_M }) min(near + 1, MAX_COUNT) else 0
        val was = said
        val wentOff = !was.offRoute && far >= FIXES_IN_A_ROW
        val backOn = was.offRoute && near >= FIXES_IN_A_ROW
        val arrived = arrived(place)
        said =
            Status(
                leftM = here.leftM,
                offsetM = here.offsetM,
                alongM = here.alongM,
                offRoute = (was.offRoute || wentOff) && !backOn,
                wentOff = wentOff,
                backOn = backOn,
                arrived = arrived,
                justArrived = arrived && !was.arrived,
            )
        return said
    }

    /** Where the walker is told to be, and how far from the route. */
    private fun here(
        place: LatLon,
        passes: List<Pass>,
        step: Double,
    ): Location {
        val told = explanations.firstOrNull() ?: return route.locate(place.lat, place.lon, null)
        if (told.leftOut == 0) return Location(told.awayM, told.alongM, max(lengthM - told.alongM, 0.0))
        // From where they were last said to be: far off the route the nearest of all jumps from bend to bend.
        val found = route.locateWithin(place, said.alongM, REACH_FACTOR * step + REACH_SPARE_M)
        // A position that is left out may still lie on the line, somewhere they cannot have come to: they are not far off it.
        return found.copy(offsetM = min(nearest(passes), found.offsetM))
    }

    /** Whether they have arrived: now, or before and not gone on since. */
    private fun arrived(place: LatLon): Boolean {
        val told = explanations.firstOrNull()?.takeIf { it.leftOut == 0 } ?: return said.arrived
        if (said.arrived) return told.goneOnM < GONE_ON_M
        return told.forwards &&
            byTheEnd(told.alongM) &&
            Geodesy.between(place, route.end) <= ARRIVED_M &&
            walkedEnough(told) &&
            // Laps of a few steps are told apart by nothing but having been counted all the way.
            (
                byTheEnd(told.walkedM - walkedUntoldM) ||
                    explanations.none { !byTheEnd(it.alongM) && it.cost < told.cost + MARGIN_M }
            )
    }

    private fun byTheEnd(alongM: Double) = alongM >= ARRIVED_AFTER * lengthM && lengthM - alongM <= ARRIVED_LEFT_M

    /** Whether so much was seen walked that they may arrive. */
    private fun walkedEnough(one: Explanation): Boolean {
        val enough = max(PROVED_M, if (closed) ENOUGH_OF_CLOSED * lengthM else 0.0)
        return one.walkedM >= min(enough, ARRIVED_AFTER * lengthM) && one.walkedM >= one.toProveM
    }

    /**
     * [to] came to its place from [from] over metres that nobody saw walked. Whoever had all but the last of the route behind them is
     * still let in: they cut the last bend.
     */
    private fun skips(
        to: Explanation,
        from: Explanation,
    ) {
        val past = from.alongM >= ARRIVED_AFTER * lengthM && walkedEnough(from)
        if (!past) to.toProveM = to.walkedM + PROVED_M
    }

    /** Brings the explanations up to a position and the passes by it. */
    private fun explain(
        place: LatLon,
        passes: List<Pass>,
    ) {
        val isNews = news?.let { Geodesy.between(it, place) >= NEWS_M } ?: true
        if (isNews) news = place
        when {
            // Off the line there is nothing to choose between.
            passes.isEmpty() -> explanations = explanations.map { it.copy(leftOut = it.leftOut + 1) }
            explanations.isEmpty() -> begin(place, passes)
            else -> goOn(place, passes, if (isNews) 1.0 else STANDING_STILL)
        }
    }

    private fun byTheStart(place: LatLon) = Geodesy.between(place, route.start) <= OFF_ROUTE_M

    /** The first position that has a pass. */
    private fun begin(
        place: LatLon,
        passes: List<Pass>,
    ) {
        val begins = if (byTheStart(place)) passes.take(1) else passes
        val on = Slots(passes.size)
        begins.forEachIndexed { i, pass -> on.put(i, Explanation.begun(place, pass, beingThere(pass, 1.0))) }
        turn(on, passes, 1.0)
        val told = begins.indexOfFirst { it.awayM <= nearest(passes) + TIE_M }.coerceAtLeast(0)
        // The turn filled both ways along every pass, so the forward one of pass n is the 2n-th.
        keep(on.all(), 2 * told)
    }

    /** Every position after it: the cheapest way to each pass, in each direction, and leaving the position out. */
    private fun goOn(
        place: LatLon,
        passes: List<Pass>,
        news: Double,
    ) {
        val on = Slots(passes.size)
        val least = explanations.minBy { it.cost }
        passes.forEachIndexed { i, pass ->
            val there = beingThere(pass, news)
            for (from in explanations) on.put(i, walkOn(from, place, pass, there))
            on.put(i, jump(least, place, pass, there))
        }
        if (byTheStart(place)) {
            // A metre at least, so that whoever has just begun walks on instead of beginning again at every position.
            val price = least.cost + max(least.walkedM, 1.0) + beingThere(passes.first(), news)
            on.put(0, Explanation.begun(place, passes.first(), price))
        }
        turn(on, passes, news)

        val all = on.all() + explanations.map { it.copy(paid = it.paid + LEFT_OUT_M * news, leftOut = it.leftOut + 1) }
        val was = explanations.first()
        val reach = was.reachM(place)
        // There is always one: `was` itself, with the position left out.
        var told =
            all.indices
                .filter {
                    all[it].forwards == was.forwards &&
                        abs(
                            all[it].alongM - was.alongM,
                        ) <= reach
                }.minBy { all[it].cost }
        val best = all.indices.minBy { all[it].cost }
        if (all[told].cost - all[best].cost > MARGIN_M) {
            told = best
            walkedUntoldM = all[best].walkedM
        }
        walkedUntoldM = min(walkedUntoldM, all[told].walkedM)
        keep(all, told)
    }

    /** Walking along the line to a pass, in the direction they go. */
    private fun walkOn(
        from: Explanation,
        place: LatLon,
        pass: Pass,
        there: Double,
    ): Explanation {
        val direct = Geodesy.between(from.took, place)
        val forwards = pass.alongM - from.alongM
        val reach = from.reachM(place)
        val leap = direct - max(LEAP_FACTOR * paceM * (from.leftOut + 1), LEAP_M)
        val step = if (leap > 0.0) 0.0 else min(abs(forwards), reach)
        val to = from.takes(place, pass, max(direct, step))
        to.paid += there + max(abs(forwards) - reach, 0.0) + (LEAP_PRICE * leap).coerceIn(0.0, LEAP_MOST)
        to.farthestM = if (from.forwards) max(from.farthestM, pass.alongM) else min(from.farthestM, pass.alongM)
        to.countedM = max(from.countedM, pass.alongM)
        // One position left out may be a wrong one; after two nobody knows which way they went.
        val unseen = from.leftOut > 1
        if (!unseen && leap <= 0.0) {
            to.walkedM += to.countedM - from.countedM
            to.goneOnM += to.countedM - from.countedM
        }
        if (unseen && forwards > REACH_SPARE_M) skips(to, from)
        atTheEndAgain(to)
        return to
    }

    /** Being at a pass, however they came there. */
    private fun jump(
        from: Explanation,
        place: LatLon,
        pass: Pass,
        there: Double,
    ): Explanation {
        val to = from.takes(place, pass, Geodesy.between(from.took, place))
        to.paid = from.cost + JUMP_M + there
        to.forwards = true
        to.farthestM = pass.alongM
        to.countedM = pass.alongM
        if (pass.alongM - from.alongM > REACH_SPARE_M) skips(to, from)
        atTheEndAgain(to)
        return to
    }

    /**
     * Turning, here and now: from the cheapest of what is on the passes to each of them, in either direction. It is paid for when it
     * happens, so nobody is on the last leg of a loop only because it meets the first.
     */
    private fun turn(
        on: Slots,
        passes: List<Pass>,
        news: Double,
    ) {
        val from = on.all().minBy { it.cost }
        passes.forEachIndexed { i, pass ->
            val over = Geodesy.between(route.at(from.alongM), route.at(pass.alongM))
            for (forwards in listOf(true, false)) {
                val to =
                    from.copy(
                        paid = from.cost + (if (forwards) TURN_M else TURN_BACK_M) + beingThere(pass, news),
                        alongM = pass.alongM,
                        awayM = pass.awayM,
                        forwards = forwards,
                        farthestM = pass.alongM,
                    )
                // On the same pass it is the same ground: who walked it backwards and then forwards has seen nothing new.
                if (abs(pass.alongM - from.alongM) > EQUALLY_NEAR_M) to.countedM = pass.alongM
                if (forwards && over > SAME_PASS_M && pass.alongM > from.alongM) skips(to, from)
                atTheEndAgain(to)
                on.put(i, to)
            }
        }
    }

    private fun atTheEndAgain(one: Explanation) {
        if (byTheEnd(one.alongM)) one.goneOnM = 0.0
    }

    /** Keeps the one that is told and the cheapest of the others that say something else. */
    private fun keep(
        all: List<Explanation>,
        told: Int,
    ) {
        val costs = all.map { it.cost }
        val least = costs.min()
        val kept = mutableListOf<Explanation>()
        // The sort is stable: of those as cheap as one another the first stays first.
        for (i in listOf(told) + all.indices.filter { it != told }.sortedBy { costs[it] }) {
            if (kept.size == KEPT) break
            val one = all[i].copy(paid = all[i].paid - least)
            if (kept.none { it.saysTheSame(one) && it.leftOut <= one.leftOut }) kept += one
        }
        explanations = kept
    }

    private companion object {
        const val MAX_COUNT = 250

        /** Metres to the nearest of them. */
        fun nearest(passes: List<Pass>): Double = passes.minOfOrNull { it.awayM } ?: Double.POSITIVE_INFINITY

        /** What being on a pass costs. The square, because a position twice as far off is much less likely than that. */
        fun beingThere(
            pass: Pass,
            news: Double,
        ): Double = news * pass.awayM * pass.awayM / OFFSET_M
    }
}

/**
 * Metres from `(lat, lon)` to the nearest point of the line through [points], or null for a line with no length. The finder's
 * "Nearby" is this to the nearest point of each trip, not to its start.
 */
fun distanceToLine(
    points: List<RoutePoint>,
    lat: Double,
    lon: Double,
): Double? = Route.of(points)?.locate(lat, lon, null)?.offsetM
