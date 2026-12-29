package no.turlink.app.routes

import no.turlink.app.recording.Geodesy
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

/** What a search of the map's view asks about. */
data class RouteArea(
    val box: Box,
    /** It is the middle of a view that is too large as a whole. */
    val middle: Boolean = false,
    /** It is asked only because a name is typed: without one this view asks nothing. */
    val forName: Boolean = false,
)

/** The arithmetic of which area is asked about and when the map shows another one: a port of the same in `resources/js/routes/finder.ts`. */
object RouteAreas {
    /** How far of a view it takes for another area; and how far while the map follows the position, whose moves are a walk's. */
    const val NEAR_SHARE = 1.0 / 20
    const val FOLLOWED_SHARE = 1.0 / 2

    /** Of a view too large for one search: this far each way from its middle, when no side of it is over [MIDDLE_OF_M]. */
    private const val MIDDLE_M = 90_000.0
    private const val MIDDLE_OF_M = 400_000.0

    /** A wider area is offered only while twice the side stays under this, so that it is one the server takes (200 km). */
    private const val WIDEST_M = 150_000.0
    private const val DEGREE_M = Geodesy.METRES_PER_DEGREE

    /** From where the scale bar says this many metres, no path of an area is drawn. */
    private const val FAR_M = 20_000.0
    private const val SCALE_BAR_DP = 92.0
    private const val EARTH_M = 6_371_008.8

    /**
     * The view itself when it can be searched as it is; else its middle, when the view is not very large or a name is searched; else the
     * view again, which the gate refuses. A refusal never makes it another or a smaller area.
     */
    fun of(
        view: Box,
        named: Boolean,
    ): RouteArea {
        val fits = RouteGate.fits(view)
        val huge = !fits && RouteGate.longestSideM(view) > MIDDLE_OF_M
        if (fits || (huge && !named)) return RouteArea(view)
        val lat = (view.south + view.north) / 2
        val lon = (view.west + view.east) / 2
        val dLat = MIDDLE_M / DEGREE_M
        val dLon = MIDDLE_M / (DEGREE_M * max(cos(Math.toRadians(lat)), MIN_COS))
        val box = Box(max(-180.0, lon - dLon), max(-90.0, lat - dLat), min(180.0, lon + dLon), min(90.0, lat + dLat))
        return RouteArea(box, middle = true, forName = huge)
    }

    private const val MIN_COS = 0.01

    /** Whether [view] is clearly another one than [asked]: its middle or its scale more than [share] of it away. */
    fun movedAway(
        asked: Box,
        view: Box,
        share: Double = NEAR_SHARE,
    ): Boolean {
        val width = asked.east - asked.west
        val scale = (view.east - view.west) / width
        return abs(view.west + view.east - asked.west - asked.east) / 2 > width * share ||
            abs(view.south + view.north - asked.south - asked.north) / 2 > (asked.north - asked.south) * share ||
            scale > 1 + share ||
            scale < 1 / (1 + share)
    }

    /** Whether [view] has been zoomed in from [asked], however little. */
    fun smaller(
        view: Box,
        asked: Box,
    ): Boolean =
        view.east - view.west < (asked.east - asked.west) * ALMOST && view.north - view.south < (asked.north - asked.south) * ALMOST

    private const val ALMOST = 0.999

    /** One zoom level out doubles both sides. Leave room for rounding and the map projection. */
    fun canWiden(box: Box): Boolean = RouteGate.longestSideM(box) * 2 <= WIDEST_M

    fun middle(box: Box): LonLatPoint = LonLatPoint((box.west + box.east) / 2, (box.south + box.north) / 2)

    /** Metres between two places, flat: exact enough for "800 m to the start". */
    fun metresBetween(
        from: LonLatPoint,
        to: LonLatPoint,
    ): Double {
        val east = (to.lon - from.lon) * cos(Math.toRadians((from.lat + to.lat) / 2))
        return hypot(east, to.lat - from.lat) * DEGREE_M
    }

    /**
     * The zoom that is too far out for the paths at [lat]: where a scale bar 92 dp wide says 20 km, so that the change is at the same
     * distance on the ground in the north and the south. Nearer than that they are drawn. The server's tiles of zooms 6 to 8 leave out
     * a route under four of their pixels both ways, which is under [tiny]'s size on the screen: such a route of the list has a dot.
     */
    fun farZoom(lat: Double): Double = log2(SCALE_BAR_DP * 2 * PI * EARTH_M * cos(Math.toRadians(lat)) / (TILE_DP * FAR_M))

    private const val TILE_DP = 512.0

    /** Whether [bounds] is too small on the screen, at [metresPerDp], to be seen as a line. */
    fun tiny(
        bounds: Box,
        metresPerDp: Double,
    ): Boolean {
        val high = (bounds.north - bounds.south) * DEGREE_M
        val wide = (bounds.east - bounds.west) * DEGREE_M * cos(Math.toRadians((bounds.south + bounds.north) / 2))
        return max(high, wide) < SMALL_DP * metresPerDp
    }

    private const val SMALL_DP = 8.0
}
