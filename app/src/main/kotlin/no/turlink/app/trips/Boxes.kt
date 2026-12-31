package no.turlink.app.trips

import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/*
 * The boxes and the drawings of the trips on the map: what a request for a view may carry (R19, R30) and where things go on a screen.
 * A port of `resources/js/trips/geometry.ts` and `boxForServer` of `resources/js/record/zones.ts`, plain functions with no map and no
 * clock, so every rule is a unit test. The numbers of following are not here (`Follow.kt`).
 */

/** A place in the order GeoJSON and the server's lines have it: longitude first. */
data class LonLatPoint(
    val lon: Double,
    val lat: Double,
)

/** A view of the map as the server's `bbox` reads it: `west, south, east, north`, degrees. */
data class Box(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

/** A point of a small drawing, in its box's own units. */
data class DrawPoint(
    val x: Double,
    val y: Double,
)

object Boxes {
    /** The radius of the sphere the Web Mercator plane is made on, in metres (EPSG:3857; `crates/turlink-core/src/cells.rs`). */
    private const val RADIUS_M = 6_378_137.0

    /** The latitude the plane ends at. */
    private const val MAX_LAT = 85.051_128_779_806_59

    /** The most tiles a heat request may be wide and tall (`docs/app-api.md`, "A view that no map could show is refused"). */
    const val HEAT_MAX_TILES = 64

    /** Metres of the Web Mercator plane round the world. */
    private const val PLANE_M = 2 * PI * RADIUS_M

    /** The whole world, for the finder's drawings. */
    val WORLD = Box(-180.0, -90.0, 180.0, 90.0)

    private fun planeY(lat: Double): Double = RADIUS_M * ln(tan(PI / 4 + (lat.coerceIn(-MAX_LAT, MAX_LAT) * PI) / 360))

    /**
     * Four numbers as the server's `bbox` reads them: `west,south,east,north`, to five decimals. A map panned over the antimeridian
     * reports longitudes beyond 180 (the world repeats); the server refuses those, so they are held to the world's edge.
     */
    fun text(box: Box): String =
        listOf(
            box.west.coerceIn(-180.0, 180.0),
            box.south.coerceIn(-90.0, 90.0),
            box.east.coerceIn(-180.0, 180.0),
            box.north.coerceIn(-90.0, 90.0),
        ).joinToString(",") { String.format(Locale.ROOT, "%.5f", it) }

    /** [box] widened outward to the lines of a grid of [step] degrees, and held to the world: the box says a region, never a place. */
    fun snapOut(
        box: Box,
        step: Double,
    ): Box =
        Box(
            max(-180.0, floor(box.west / step) * step),
            max(-90.0, floor(box.south / step) * step),
            min(180.0, ceil(box.east / step) * step),
            min(90.0, ceil(box.north / step) * step),
        )

    /** [box] grown by [share] of its own width and height on every side (held to the world): a request that a small pan stays inside. */
    fun widen(
        box: Box,
        share: Double,
    ): Box {
        val width = box.east - box.west
        val height = box.north - box.south
        return Box(
            max(-180.0, box.west - width * share),
            max(-90.0, box.south - height * share),
            min(180.0, box.east + width * share),
            min(90.0, box.north + height * share),
        )
    }

    /** Whether [inner] lies inside [outer]. */
    fun within(
        inner: Box,
        outer: Box,
    ): Boolean = inner.west >= outer.west && inner.south >= outer.south && inner.east <= outer.east && inner.north <= outer.north

    /** Whether a heat request for [box] at the integer zoom [z] is within the 64 tiles a side that the server counts (R30). */
    fun heatFits(
        box: Box,
        z: Int,
    ): Boolean {
        val wide = ((box.east - box.west) / 360) * 2.0.pow(z)
        val tall = ((planeY(box.north) - planeY(box.south)) / PLANE_M) * 2.0.pow(z)
        return wide <= HEAT_MAX_TILES && tall <= HEAT_MAX_TILES
    }

    /**
     * R30, regionForServer on the web. Round the centre to a whole grid square and the span separately.
     * Rounding the edges of a small view would reveal when its centre lies exactly on a grid line.
     */
    fun heatBox(view: Box): Box {
        val box = widen(view, 0.25)
        val step = BoxPrivacy.REGION_GRID_DEG

        fun side(
            from: Double,
            to: Double,
            edge: Double,
        ): Pair<Double, Double> {
            val middle = ((from + to) / 2).coerceIn(-edge, edge - step)
            val square = floor(middle / step) * step
            val room = ceil(max(0.0, to - from) / step) * step / 2
            return max(-edge, square - room) to min(edge, square + step + room)
        }
        val (west, east) = side(box.west, box.east, 180.0)
        val (south, north) = side(box.south, box.north, 90.0)
        return Box(west, south, east, north)
    }

    /** Bounds across all segments, including isolated points. Scan in place to avoid copying long tracks into a flat list. */
    fun boundsOf(lines: List<List<LonLatPoint>>): Box? {
        val first = lines.firstNotNullOfOrNull { it.firstOrNull() } ?: return null
        var west = first.lon
        var south = first.lat
        var east = first.lon
        var north = first.lat
        for (line in lines) {
            for (point in line) {
                west = min(west, point.lon)
                south = min(south, point.lat)
                east = max(east, point.lon)
                north = max(north, point.lat)
            }
        }
        return Box(west, south, east, north)
    }

    /**
     * A route drawn small, for the finder's rows: the lines scaled to fit a [size] by [size] box with [pad] round it, keeping their
     * shape (a degree of longitude is `cos(latitude)` of a degree of latitude), one list of points for each segment. Empty for no line.
     */
    fun routeDrawing(
        lines: List<List<LonLatPoint>>,
        size: Double,
        pad: Double,
    ): List<List<DrawPoint>> {
        val bounds = boundsOf(lines) ?: return emptyList()
        val across = cos(Math.toRadians((bounds.south + bounds.north) / 2))
        val width = (bounds.east - bounds.west) * across
        val height = bounds.north - bounds.south
        val scale = (size - 2 * pad) / max(max(width, height), 1e-9)
        val dx = (size - width * scale) / 2
        val dy = (size - height * scale) / 2
        return lines.mapNotNull { line ->
            if (line.size < 2) return@mapNotNull null
            line.map { DrawPoint(dx + (it.lon - bounds.west) * across * scale, dy + (bounds.north - it.lat) * scale) }
        }
    }

    /** The box of the circle of [radiusM] metres round a place: what a request for "Nearby" asks the server for (2 % to spare). */
    fun around(
        place: LonLatPoint,
        radiusM: Double,
    ): Box {
        val dLat = ((radiusM * 1.02) / RADIUS_M) * (180 / PI)
        val dLon = dLat / max(0.01, cos(Math.toRadians(place.lat)))
        return Box(max(-180.0, place.lon - dLon), max(-90.0, place.lat - dLat), min(180.0, place.lon + dLon), min(90.0, place.lat + dLat))
    }
}

/**
 * What the server may be asked about a map view (R19: a zone never leaves the device, and a view centred on a place inside one *is*
 * that place, as when the map follows the person's own position). The port of `boxForServer`. Ghosts and Nearby use [forServer].
 * The heatmap always uses the larger [Boxes.heatBox] region, regardless of hidden zones.
 */
object BoxPrivacy {
    /** A view whose SHORTER side is up to this long, in metres, names a place (a strip of 26 by 1 km is a street). */
    const val LOCATING_BOX_M = 25_000.0

    /** The grid, in degrees, that a large view is widened outward to before it is sent: a region, never a place. */
    const val REGION_GRID_DEG = 0.25

    /** The finder's box round the position is sent on a grid this coarse, in degrees (5 km of latitude): never the person's own place. */
    const val NEARBY_GRID_DEG = 0.05

    /** Metres of a degree of arc, for the flat distances below (the web's constant; a flat distance is exact to metres at these sizes). */
    private const val FLAT_M_PER_DEGREE = 111_195.0

    /**
     * What the server may be asked about [box], given the hidden [zones]. **The size of the box alone decides the form of what is sent**
     * because a box that looked different near a zone would reveal its presence.
     *
     * - A large box (its shorter side is over 25 km) is always widened outward to the 0.25 degree grid, with a zone or without: a
     *   region, whose middle is the grid's and not the person's.
     * - A small one names a place. It is sent exactly as it is, or not at all (null) when a zone's cut circle reaches into it. That
     *   silence still hints a little at where a zone is.
     *
     * A zone with no usable place or radius reaches every box. **Callers must fail closed**: with the zones not read yet they do not
     * ask (see [no.turlink.app.trips.TripsModel]).
     */
    fun forServer(
        zones: List<Zone>,
        box: Box,
    ): Box? {
        val shorter =
            min(
                (box.north - box.south) * FLAT_M_PER_DEGREE,
                (box.east - box.west) * FLAT_M_PER_DEGREE * cos(Math.toRadians((box.north + box.south) / 2)),
            )
        if (shorter > LOCATING_BOX_M) return Boxes.snapOut(box, REGION_GRID_DEG)
        return if (zones.any { reaches(it, box) }) null else box
    }

    /** The finder's Nearby box round [place], on the 0.05 degree grid (the distances are still worked out from the place itself). */
    fun nearby(
        place: LonLatPoint,
        radiusM: Double,
    ): Box = Boxes.snapOut(Boxes.around(place, radiusM), NEARBY_GRID_DEG)

    /** Whether any of [zones] reaches [place], margin and all: a place marked for others to see is then not to leave the phone. */
    fun hides(
        zones: List<Zone>,
        place: LonLatPoint,
    ): Boolean = zones.any { reaches(it, Box(place.lon, place.lat, place.lon, place.lat)) }

    /** Whether any of [zones] reaches into [box], margin and all. */
    fun reached(
        zones: List<Zone>,
        box: Box,
    ): Boolean = zones.any { reaches(it, box) }

    /** Whether the cut circle of [zone], with a safety margin, reaches into [box]. */
    private fun reaches(
        zone: Zone,
        box: Box,
    ): Boolean {
        val cut = Zones.checkedCircle(zone) ?: return true
        // The nearest point of the box to the circle's centre: the circle reaches in when that is within the radius.
        val nearestLat = min(box.north, max(box.south, cut.centre.lat))
        // The closest edge may be across the date line, including when the zone's own shift crossed it.
        val delta = Math.IEEEremainder(cut.centre.lon - (box.east + box.west) / 2, 360.0)
        val lonGap = max(0.0, abs(delta) - (box.east - box.west) / 2)
        val north = (nearestLat - cut.centre.lat) * FLAT_M_PER_DEGREE
        val east = lonGap * FLAT_M_PER_DEGREE * cos(Math.toRadians(cut.centre.lat))
        val distance = hypot(north, east)
        return !distance.isFinite() || distance <= cut.radius * 1.05 + 50
    }
}
