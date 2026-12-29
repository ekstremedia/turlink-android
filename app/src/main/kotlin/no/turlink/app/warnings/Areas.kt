package no.turlink.app.warnings

import no.turlink.app.trips.LonLatPoint
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/*
 * Whether a place is in an area, and whether a route's line runs into one (map-screen R52): a port of the geometry of
 * `resources/js/warnings/applies.ts`. All of it is worked out on the phone, so that the server is never told a place or a
 * route. Longitude first, degrees, flat.
 */

/**
 * How many segments of a line, and edges of an area's ring, are boxed together, so that what is far off is ruled out for all
 * of them at once.
 */
private const val RUN = 32

/** A line or a ring as `[lon, lat, lon, lat, …]`, with the boxes of its runs. Never changed. */
internal class Path(
    val xy: DoubleArray,
) {
    val points = xy.size / 2
    val runs = max(1, (points - 1 + RUN - 1) / RUN)

    /** `[west, south, east, north]` of all of it. */
    val box by lazy { boxOf(0, points - 1) }

    /** The same of each run, four numbers a run. */
    val boxes by lazy {
        DoubleArray(runs * 4).also { all -> repeat(runs) { boxOf(first(it), last(it)).copyInto(all, it * 4) } }
    }

    /** The first and the last point of run [run]; each begins where the one before it ends. */
    fun first(run: Int) = run * RUN

    fun last(run: Int) = min((run + 1) * RUN, points - 1)

    private fun boxOf(
        from: Int,
        to: Int,
    ): DoubleArray {
        var west = Double.POSITIVE_INFINITY
        var south = Double.POSITIVE_INFINITY
        var east = Double.NEGATIVE_INFINITY
        var north = Double.NEGATIVE_INFINITY
        for (at in from..to) {
            west = min(west, xy[at * 2])
            south = min(south, xy[at * 2 + 1])
            east = max(east, xy[at * 2])
            north = max(north, xy[at * 2 + 1])
        }
        return doubleArrayOf(west, south, east, north)
    }
}

/** A route's line to hold against the areas. Make it once for a route: what was worked out about it is remembered. */
class WarnedLine(
    points: List<LonLatPoint>,
) {
    internal val path =
        Path(DoubleArray(points.size * 2) { if (it % 2 == 0) points[it / 2].lon else points[it / 2].lat })
}

/** A warned area: polygons, each an outer ring and its holes. */
class Area internal constructor(
    private val polygons: List<List<Path>>,
) {
    /** What has been worked out about lines: the clock's tick asks again and again. */
    private val found: MutableMap<WarnedLine, Boolean> = Collections.synchronizedMap(WeakHashMap())

    /** Inside the outer ring of one of the polygons, and in none of that polygon's holes. */
    fun contains(
        lon: Double,
        lat: Double,
    ): Boolean = polygons.any { within(it, lon, lat) }

    /** The area with [other]'s polygons too. */
    internal operator fun plus(other: Area) = Area(polygons + other.polygons)

    /** Writes the area as a GeoJSON geometry, a `MultiPolygon` with its holes, for the map to draw. */
    fun writeGeometry(to: StringBuilder) {
        to.append("""{"type":"MultiPolygon","coordinates":[""")
        polygons.forEachIndexed { polygon, rings ->
            if (polygon > 0) to.append(',')
            to.append('[')
            rings.forEachIndexed { ring, path ->
                if (ring > 0) to.append(',')
                to.append('[')
                for (at in 0 until path.points) {
                    if (at > 0) to.append(',')
                    to
                        .append('[')
                        .append(path.xy[at * 2])
                        .append(',')
                        .append(path.xy[at * 2 + 1])
                        .append(']')
                }
                to.append(']')
            }
            to.append(']')
        }
        to.append("]}")
    }

    /**
     * Whether [line] runs into the area: between two of its points as much as at one, and a line that only touches the edge
     * does too, for too much is safer than too little. A route of thousands of points against a large area takes a while:
     * never on the main thread.
     */
    fun crossedBy(line: WarnedLine): Boolean = found.getOrPut(line) { line.path.points > 0 && polygons.any { meets(line.path, it) } }
}

private fun within(
    rings: List<Path>,
    lon: Double,
    lat: Double,
): Boolean {
    if (!inside(lon, lat, rings[0])) return false
    for (hole in 1 until rings.size) if (inside(lon, lat, rings[hole])) return false
    return true
}

/** Ray casting. */
private fun inside(
    lon: Double,
    lat: Double,
    ring: Path,
): Boolean {
    val box = ring.box
    if (lon < box[0] || lon > box[2] || lat < box[1] || lat > box[3]) return false
    val xy = ring.xy
    var crossings = false
    var before = ring.points - 1
    for (at in 0 until ring.points) {
        val x = xy[at * 2]
        val y = xy[at * 2 + 1]
        val previousX = xy[before * 2]
        val previousY = xy[before * 2 + 1]
        if ((y > lat) != (previousY > lat) && lon < (previousX - x) * (lat - y) / (previousY - y) + x) crossings = !crossings
        before = at
    }
    return crossings
}

private fun apart(
    a: DoubleArray,
    atA: Int,
    b: DoubleArray,
    atB: Int,
): Boolean = a[atA] > b[atB + 2] || a[atA + 2] < b[atB] || a[atA + 1] > b[atB + 3] || a[atA + 3] < b[atB + 1]

/** Whether a line is anywhere in one polygon, its edges included. */
private fun meets(
    line: Path,
    rings: List<Path>,
): Boolean {
    for (run in 0 until line.runs) if (runMeets(line, run, rings)) return true
    // It meets no edge, so it is all in the polygon or all out of it: one of its points tells which.
    return within(rings, line.xy[0], line.xy[1])
}

/** Whether one run of a line meets an edge of one polygon, its holes' too. */
private fun runMeets(
    line: Path,
    run: Int,
    rings: List<Path>,
): Boolean {
    if (apart(line.boxes, run * 4, rings[0].box, 0)) return false
    return rings.any { ring ->
        (0 until ring.runs).any { !apart(line.boxes, run * 4, ring.boxes, it * 4) && runsMeet(line, run, ring, it) }
    }
}

/** Whether any segment of one run of a line meets any edge of one run of a ring. */
private fun runsMeet(
    line: Path,
    run: Int,
    ring: Path,
    edges: Int,
): Boolean {
    val box = line.boxes
    val west = box[run * 4]
    val south = box[run * 4 + 1]
    val east = box[run * 4 + 2]
    val north = box[run * 4 + 3]
    val xy = ring.xy
    for (at in ring.first(edges) + 1..ring.last(edges)) {
        val fromX = xy[at * 2 - 2]
        val fromY = xy[at * 2 - 1]
        val toX = xy[at * 2]
        val toY = xy[at * 2 + 1]
        // Most edges near a run are not near enough: one look spares all its segments.
        if ((fromX < west && toX < west) || (fromX > east && toX > east)) continue
        if ((fromY < south && toY < south) || (fromY > north && toY > north)) continue
        for (point in line.first(run) + 1..line.last(run)) {
            if (meet(line.xy, point * 2 - 2, fromX, fromY, toX, toY)) return true
        }
    }
    return false
}

/** On which side of the line through `a` and `b` the point `p` lies: -1, 1, or 0 for on it. */
private fun side(
    ax: Double,
    ay: Double,
    bx: Double,
    by: Double,
    px: Double,
    py: Double,
): Double = sign((bx - ax) * (py - ay) - (by - ay) * (px - ax))

/** Whether the segment at [at] of [line] and the edge `cd` have a point in common, a touch too. */
private fun meet(
    line: DoubleArray,
    at: Int,
    cx: Double,
    cy: Double,
    dx: Double,
    dy: Double,
): Boolean {
    val ax = line[at]
    val ay = line[at + 1]
    val bx = line[at + 2]
    val by = line[at + 3]
    return max(ax, bx) >= min(cx, dx) &&
        min(ax, bx) <= max(cx, dx) &&
        max(ay, by) >= min(cy, dy) &&
        min(ay, by) <= max(cy, dy) &&
        side(cx, cy, dx, dy, ax, ay) * side(cx, cy, dx, dy, bx, by) <= 0 &&
        side(ax, ay, bx, by, cx, cy) * side(ax, ay, bx, by, dx, dy) <= 0
}
