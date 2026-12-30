package no.turlink.app.trips

import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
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

/** One square of the heat, drawn as a closed ring of five places, with how many trips went through it. */
data class HeatSquare(
    val n: Int,
    val ring: List<LonLatPoint>,
)

/** The heat cells of a view: three arrays as long as one another, the cells' centres and how many trips went through each. */
data class HeatCells(
    /** The cell's edge in metres of the Web Mercator plane. */
    val cellM: Double,
    val lon: List<Double>,
    val lat: List<Double>,
    val n: List<Int>,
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

    private fun latOf(y: Double): Double = ((2 * atan(exp(y / RADIUS_M)) - PI / 2) * 180) / PI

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

    /** Whether the middle of [view] lies in the middle half (a quarter in from each edge) of [box]. */
    fun inMiddle(
        view: Box,
        box: Box,
    ): Boolean {
        val lon = (view.west + view.east) / 2
        val lat = (view.south + view.north) / 2
        val width = box.east - box.west
        val height = box.north - box.south
        return lon >= box.west + width / 4 && lon <= box.east - width / 4 && lat >= box.south + height / 4 && lat <= box.north - height / 4
    }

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
     * The box a heat request asks for at the integer zoom [z]: the view's own, **held to 64 tiles a side** round its middle (a pitched
     * view's box, or a map at a fractional zoom rounded down, can be wider than the server allows and would be refused: R30). A small
     * margin under the limit keeps rounding from tipping a box over it. At zoom 5 and below this is the world.
     */
    fun heatBox(
        view: Box,
        z: Int,
    ): Box {
        val widest = min(360.0, (HEAT_MAX_TILES * 360.0 / 2.0.pow(z)) * 0.99)
        val tallest = min(PLANE_M, (HEAT_MAX_TILES * PLANE_M / 2.0.pow(z)) * 0.99)
        val (west, east) = narrow(view.west.coerceIn(-180.0, 180.0), view.east.coerceIn(-180.0, 180.0), widest, -180.0, 180.0)
        val (low, high) = narrow(planeY(view.south), planeY(view.north), tallest, planeY(-MAX_LAT), planeY(MAX_LAT))
        return Box(west, latOf(low), east, latOf(high))
    }

    /** `[low, high]` held to [most] wide round its middle, and inside `[lowest, highest]`. */
    private fun narrow(
        low: Double,
        high: Double,
        most: Double,
        lowest: Double,
        highest: Double,
    ): Pair<Double, Double> {
        if (high - low <= most) return low to high
        val middle = (low + high) / 2
        val start = min(highest - most, max(lowest, middle - most / 2))
        return start to (start + most)
    }

    /**
     * The squares of heat cells with the number of trips in each. A cell is a square of the plane, `cellM` on a side, round the
     * centre the server gave, so its corners are found on the plane and turned back into degrees.
     */
    fun heatSquares(cells: HeatCells): List<HeatSquare> {
        val half = cells.cellM / 2
        val degrees = (half / RADIUS_M) * (180 / PI)
        return cells.lon.indices.map { i ->
            val lon = cells.lon[i]
            val y = planeY(cells.lat[i])
            val south = latOf(y - half)
            val north = latOf(y + half)
            val west = lon - degrees
            val east = lon + degrees
            HeatSquare(
                cells.n[i],
                listOf(
                    LonLatPoint(west, south),
                    LonLatPoint(east, south),
                    LonLatPoint(east, north),
                    LonLatPoint(west, north),
                    LonLatPoint(west, south),
                ),
            )
        }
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
 * that place, as when the map follows the person's own position). The port of `boxForServer`. Every request that carries a box goes
 * through [forServer] (the ghosts of a view, the finder's box round the position, the heat): there is no other way to a box here.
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
