package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** The answer of `GET routes/{id}/geometry`, to follow. */
data class RouteLine(
    val id: String,
    val revision: String,
    val routeId: String,
    val activity: RouteActivity,
    /** Of a reviewed outing only: a route has no direction. */
    val finish: RouteFinish?,
    val totalM: Double,
    val turnsAt: Int?,
    /** Every point of the source: of a line the one, and of a route that [branches] all its lines, whose order and direction mean nothing. */
    val lines: List<List<LonLatPoint>>,
    val branches: Boolean = false,
)

/**
 * The line of a route made into something to follow, or refused (R27). It is held against the preview the person pressed Follow on: the same
 * route, as long as it says, from one end they saw to the other. The server checks the same before it answers; this is for an answer that was
 * changed or cut on the way, or that is of something else. A port of `resources/js/routes/follow.ts`.
 */
object RouteLines {
    /** The server lets a line begin and end 2 m from the preview's places, which have six decimals: a little more than that. */
    private const val NEAR_M = 2.5

    /** How far the drawn line may be from the one that is followed, and the most points it has. */
    const val DRAWN_WITHIN_M = 1.0
    const val DRAWN_POINTS = 4_000

    /** The line is thinned so many points at a time, which bounds the work of the worst line. */
    private const val PIECE = 500
    private const val DEGREE_M = 111_195.0

    /** What is looked at: [preview] as it was answered, or with [part] that part of it as a route of its own. */
    fun lookedAt(
        preview: RoutePreview,
        part: Int?,
    ): RoutePreview {
        val chosen = part?.let { preview.parts.getOrNull(it) } ?: return preview
        val summary =
            preview.summary.copy(
                shape = chosen.shape,
                sections = 1,
                lengthM = chosen.lengthM,
                crossing = chosen.crossing,
                crossingM = chosen.crossingM,
                follow = chosen.follow,
                followReason = chosen.followReason,
            )
        return preview.copy(summary = summary, lines = chosen.lines)
    }

    /** Whether [answer] is the line of [looked] ([lookedAt]), as long and between the same ends, or the lines of one that branches. */
    fun isOf(
        answer: RouteLine,
        looked: RoutePreview,
    ): Boolean {
        val summary = looked.summary
        val same =
            answer.id == summary.id &&
                answer.revision == looked.revision &&
                answer.activity == summary.activity &&
                answer.totalM > 0 &&
                answer.branches == (summary.shape.combined && !summary.outing)
        val fits =
            when {
                summary.outing -> ::isOuting
                answer.branches -> ::areLines
                else -> ::isRoute
            }
        return same && fits(answer, looked) && isAsLong(answer)
    }

    /**
     * Nothing says where such a route begins or ends, so the lines are held against the ground of the whole route, of a part too: a part's
     * picture is coarser than its lines, and may leave out some of them. Their length is held against what the answer says it is, as the
     * preview's leaves the boat out, or counts the same ground once.
     */
    private fun areLines(
        answer: RouteLine,
        looked: RoutePreview,
    ): Boolean {
        val ground = looked.summary.bounds
        val north = NEAR_M / DEGREE_M
        val east = north / cos(Math.toRadians(max(abs(ground.south), abs(ground.north))))
        return answer.routeId == looked.summary.id &&
            answer.finish == null &&
            answer.turnsAt == null &&
            answer.lines.all { line ->
                line.all { at ->
                    at.lat in ground.south - north..ground.north + north && at.lon in ground.west - east..ground.east + east
                }
            }
    }

    private fun isOuting(
        answer: RouteLine,
        looked: RoutePreview,
    ): Boolean {
        val summary = looked.summary
        val line = answer.lines.single()
        val start = summary.start ?: return false
        val end = if (summary.finish == RouteFinish.ONE_WAY) summary.end ?: return false else start
        // As far back as out; no other turns.
        val turns =
            if (answer.finish == RouteFinish.RETURN_SAME_WAY) line.size == 2 * (answer.turnsAt ?: 0) + 1 else answer.turnsAt == null
        return answer.finish != null &&
            answer.finish == summary.finish &&
            answer.routeId == summary.routeId &&
            turns &&
            near(line.first(), start) &&
            near(line.last(), end)
    }

    private fun isRoute(
        answer: RouteLine,
        looked: RoutePreview,
    ): Boolean {
        val summary = looked.summary
        val line = answer.lines.single()
        val closed = summary.shape == RouteShape.LOOP
        val picture = looked.lines.singleOrNull()?.takeIf { it.size > 1 } ?: return false
        return (closed || summary.shape == RouteShape.LINE) &&
            answer.routeId == summary.id &&
            // A route has no direction, so an answer that claims one is of something else.
            answer.finish == null &&
            answer.turnsAt == null &&
            abs(answer.totalM - (summary.lengthM ?: 0.0)) <= 1 &&
            near(line.first(), picture.first()) &&
            near(line.last(), picture.last()) &&
            (!closed || near(line.first(), line.last()))
    }

    private fun near(
        a: LonLatPoint,
        b: LonLatPoint,
    ) = RouteAreas.metresBetween(a, b) <= NEAR_M

    /** A jump in a line makes it too long, and a piece that is gone too short. */
    private fun isAsLong(answer: RouteLine): Boolean {
        val long = answer.lines.sumOf { it.zipWithNext(RouteAreas::metresBetween).sum() }
        return abs(long - answer.totalM) <= 1 + answer.totalM / 1000
    }

    /** The line to draw: as [line] to the eye, with far fewer points. One that would still have too many is drawn more coarsely. */
    fun drawn(line: List<LonLatPoint>): List<LonLatPoint> {
        var within = DRAWN_WITHIN_M
        while (true) {
            val drawn = thinned(line, within)
            if (drawn.size <= DRAWN_POINTS) return drawn
            within *= 2
        }
    }

    /**
     * The lines to draw of a route that branches, all as coarse as one another. Their ends are not counted, as every one is drawn: some
     * thousand short lines have more ends than [DRAWN_POINTS], and would be drawn straight in vain.
     */
    fun drawnLines(lines: List<List<LonLatPoint>>): List<List<LonLatPoint>> {
        var within = DRAWN_WITHIN_M
        while (true) {
            val drawn = lines.map { thinned(it, within) }
            if (drawn.sumOf { max(it.size - 2, 0) } <= DRAWN_POINTS) return drawn
            within *= 2
        }
    }

    private fun thinned(
        line: List<LonLatPoint>,
        within: Double,
    ): List<LonLatPoint> {
        if (line.size <= 2) return line
        val kept = BooleanArray(line.size)
        kept[0] = true
        for (from in 0 until line.size - 1 step PIECE) {
            val to = min(from + PIECE, line.size - 1)
            kept[to] = true
            keep(line, from, to, within, kept)
        }
        return line.filterIndexed { at, _ -> kept[at] }
    }

    /** Marks the points of [line] from [from] to [to] that a line within [within] metres of it needs (Douglas and Peucker). */
    private fun keep(
        line: List<LonLatPoint>,
        from: Int,
        to: Int,
        within: Double,
        kept: BooleanArray,
    ) {
        val east = DEGREE_M * cos(Math.toRadians(line[from].lat))
        val stack = ArrayDeque(listOf(from to to))
        while (stack.isNotEmpty()) {
            val (first, last) = stack.removeLast()
            val origin = line[first]
            val dx = (line[last].lon - origin.lon) * east
            val dy = (line[last].lat - origin.lat) * DEGREE_M
            val long = dx * dx + dy * dy
            var farthest = within * within
            var at = 0
            for (i in first + 1 until last) {
                val x = (line[i].lon - origin.lon) * east
                val y = (line[i].lat - origin.lat) * DEGREE_M
                // Along the stretch and not the endless line through it: a point beyond an end counts from that end.
                val along = if (long > 0) min(1.0, max(0.0, (x * dx + y * dy) / long)) else 0.0
                val away = (x - along * dx) * (x - along * dx) + (y - along * dy) * (y - along * dy)
                if (away > farthest) {
                    farthest = away
                    at = i
                }
            }
            if (at == 0) continue
            kept[at] = true
            stack += first to at
            stack += at to last
        }
    }
}
