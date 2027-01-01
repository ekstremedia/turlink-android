package no.turlink.app.map

import no.turlink.app.recording.LatLon
import java.text.Normalizer
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh

/** Where the map goes when Fit is pressed: the points to frame and the closest the camera may come. */
data class FitTarget(
    val points: List<LatLon>,
    val maxZoom: Double,
)

/**
 * The Fit tool (R38): the walk being recorded first, else every track shown (with the position), else the position, else nowhere.
 * A single point has no extent, so the zoom never goes past [MAX_ZOOM] whatever is framed.
 */
object Fit {
    const val MAX_ZOOM = 16.0

    fun target(
        walk: List<List<LatLon>>,
        tracks: List<List<LatLon>>,
        position: LatLon?,
    ): FitTarget? {
        val walked = walk.flatten()
        if (walked.isNotEmpty()) return FitTarget(walked, MAX_ZOOM)
        val shown = tracks.flatten()
        if (shown.isNotEmpty()) return FitTarget(shown + listOfNotNull(position), MAX_ZOOM)
        return position?.let { FitTarget(listOf(it), MAX_ZOOM) }
    }

    /** What of the screen's top is not the map's: the header's [headDp], and while a trip is trimmed the review's card under it. */
    fun topTaken(
        headDp: Double,
        trimming: Boolean,
    ): Double = if (trimming) headDp + CARD_DP else headDp

    /**
     * What is kept clear around something framed on a screen [heightDp] high, so that none of it lies under a pane (R38). [coveredDp] is
     * what a panel takes of the foot (0 without one), [besideDp] what a column takes of the left side (0 without one) and [headDp] what the
     * phone's own bar and the header take of the top. Beside a column the foot has no panel, only the phone's bar ([footDp]).
     * In a landscape review [playbackDp] includes the tools on the right, [besideDp] is just the left inset and [coveredDp] the credits.
     * With no panel open [leastTopDp] is kept at the top whatever the header, and at the right there is always room for the tools.
     *
     * Over a panel the air goes in, too, for the names at a route's ends and for the words at the map's foot. Where a low screen has little
     * between the header and the panel, the air gives way before what is framed does.
     */
    fun margins(
        coveredDp: Double,
        besideDp: Double,
        headDp: Double,
        footDp: Double,
        leastTopDp: Double,
        heightDp: Double,
        publicRoute: Boolean = false,
        playbackDp: Double = 0.0,
        creditsDp: Double = 0.0,
    ): FrameMargins {
        val top = maxOf(leastTopDp, headDp + UNDER_HEADER_DP)
        if (besideDp > 0 && playbackDp == 0.0) return FrameMargins(besideDp + SIDE_DP, top, TOOLS_DP, footDp + SIDE_DP)
        if (coveredDp <= 0) return FrameMargins(SIDE_DP, top, TOOLS_DP, BOTTOM_DP)
        val seen = (heightDp - headDp - coveredDp).coerceAtLeast(0.0)
        // Keep the Start/Finish label clear of the forecast chip on a phone. On a very short map
        // the reserve shrinks too. A side column already leaves the corner of the map clear.
        val above =
            if (publicRoute) minOf(ROUTE_TOP_DP, seen * OVER_PANEL_SHARE) else minOf(UNDER_HEADER_DP, seen * UNDER_HEADER_SHARE)
        // Wrapped credits can be taller than the usual clearance for the lower endpoint and its label.
        val below = if (publicRoute) maxOf(OVER_PANEL_DP, creditsDp + ROUTE_END_DP) else OVER_PANEL_DP
        return FrameMargins(
            left = besideDp + SIDE_DP,
            top = headDp + above,
            right = if (playbackDp > 0) playbackDp + SIDE_DP else TOOLS_DP,
            bottom = coveredDp + minOf(below, seen * OVER_PANEL_SHARE),
        )
    }

    /**
     * The place in the middle of the **screen** when [framed] is in the middle of what is left inside [margins], at [zoom]. The camera
     * is moved there with no padding of its own: MapLibre keeps a padding it is given, and its "target" is then no longer the middle of
     * the screen, which is where the camera is kept for the way back and where the crosshair of a hidden zone stands
     * (R20).
     */
    fun screenCentre(
        framed: LatLon,
        zoom: Double,
        margins: FrameMargins,
    ): LatLon {
        // Web Mercator, with y growing southwards from 0 to 1 over the whole world, which is 512 dp wide at zoom 0.
        val sin = sin(Math.toRadians(framed.lat))
        val y = 0.5 - ln((1 + sin) / (1 - sin)) / (4 * PI)
        val world = WORLD_DP * 2.0.pow(zoom)
        val centreY = y + (margins.bottom - margins.top) / 2 / world
        val lon = framed.lon - (margins.left - margins.right) / 2 / world * 360
        return LatLon(Math.toDegrees(atan(sinh(PI * (1 - 2 * centreY)))), lon)
    }

    private const val SIDE_DP = 48.0
    private const val BOTTOM_DP = 260.0

    /** The tools with the edge of the map beside them, and a little air: a line that ends there is not under them. */
    private const val TOOLS_DP = 72.0

    /** Over a panel stand the scale and the credits, and a name under the end of a route is to be clear of them. */
    private const val OVER_PANEL_DP = 64.0
    private const val ROUTE_END_DP = 40.0
    private const val OVER_PANEL_SHARE = 0.25

    /** The review's card while its trip is trimmed: 12 dp under the header, and 64 dp high. */
    private const val CARD_DP = 76.0

    /** The name of a route's northern end stands over it, and has room under the header. */
    private const val ROUTE_TOP_DP = 84.0
    private const val UNDER_HEADER_DP = 36.0
    private const val UNDER_HEADER_SHARE = 0.14
}

/** Web Mercator's world is this many dp wide at zoom 0. */
private const val WORLD_DP = 512.0

/** Places of a flat map by where they are on the screen. */
object ScreenPlace {
    /**
     * The place [dxDp] to the right of and [dyDp] below [centre] on the screen, at [zoom], where the screen's up is [bearing] degrees
     * from north: what is in the middle of the part of the map that no pane covers, and, the other way round, where the camera has to
     * be for a place to be there.
     */
    fun at(
        centre: LatLon,
        zoom: Double,
        bearing: Double,
        dxDp: Double,
        dyDp: Double,
    ): LatLon {
        if (dxDp == 0.0 && dyDp == 0.0) return centre
        val world = WORLD_DP * 2.0.pow(zoom)
        val turn = Math.toRadians(bearing)
        val sin = sin(Math.toRadians(centre.lat))
        val y = 0.5 - ln((1 + sin) / (1 - sin)) / (4 * PI) + (dxDp * sin(turn) + dyDp * cos(turn)) / world
        val lon = centre.lon + (dxDp * cos(turn) - dyDp * sin(turn)) / world * 360
        return LatLon(Math.toDegrees(atan(sinh(PI * (1 - 2 * y)))), lon)
    }
}

/** What is kept clear at each side of the screen, in dp, around something framed on the map. */
data class FrameMargins(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
)

/**
 * How the saved tracks are drawn (My tracks, R41). Over a photograph a thin dark green line is lost in trees and shadows, so there it is
 * stronger and has a light outline, still thinner than a chosen route or the walk (5, outlined with 8), which stay
 * the ones that stand out. The outdoor map keeps a slimmer light edge under the solid green track.
 */
data class TrackPaint(
    val width: Float,
    val opacity: Float,
    val outlineWidth: Float,
    val outlineOpacity: Float,
) {
    companion object {
        fun over(satellite: Boolean): TrackPaint = if (satellite) TrackPaint(4f, 1f, 7f, 0.8f) else TrackPaint(3f, 1f, 5f, 0.85f)
    }
}

/** Where the camera is in relation to the person (decision 38); [FACING] follows and turns the map the way they face (D49). */
enum class LocateMode { OFF, FOLLOW, FACING, RELEASED }

/**
 * Transitions of [LocateMode]: a press follows, the next one turns the map with the person and the one after puts north up again; a pan, a
 * pinch, a rotation or Fit lets go of it, and nothing else does.
 */
object Locate {
    /** [canFace] is whether the phone has a compass: without one a press only follows. */
    fun press(
        mode: LocateMode,
        canFace: Boolean,
    ): LocateMode = if (mode == LocateMode.FOLLOW && canFace) LocateMode.FACING else LocateMode.FOLLOW

    /** Whether the camera keeps the person in the middle. */
    fun following(mode: LocateMode): Boolean = mode == LocateMode.FOLLOW || mode == LocateMode.FACING

    fun gesture(mode: LocateMode): LocateMode = if (following(mode)) LocateMode.RELEASED else mode

    fun fit(mode: LocateMode): LocateMode = gesture(mode)

    /** Something started that is to be followed (a walk, a route): a map that turns with the person goes on doing so. */
    fun start(mode: LocateMode): LocateMode = if (mode == LocateMode.FACING) mode else LocateMode.FOLLOW

    /** North is to stay up: following goes on, turning does not. */
    fun north(mode: LocateMode): LocateMode = if (mode == LocateMode.FACING) LocateMode.FOLLOW else mode
}

/** The menu's badge: nothing at zero, the number up to nine, `9+` above (the web's `badgeText`). */
object Badge {
    fun text(count: Int): String? =
        when {
            count <= 0 -> null
            count > 9 -> "9+"
            else -> count.toString()
        }
}

/**
 * Whether a row of the finder matches what was typed (R39), the web's `matchesSearch`: the search is split on spaces and a row stays
 * when **every** word is in it, ignoring case and accents, with `ø` read as `o` and `æ` as `ae`. An empty search matches everything.
 */
object FinderSearch {
    private val PLAIN = mapOf('ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'đ' to "d", 'ł' to "l")
    private val MARKS = Regex("\\p{M}+")
    private val SPACES = Regex("\\s+")

    private fun plain(text: String): String =
        Normalizer
            .normalize(text, Normalizer.Form.NFD)
            .replace(MARKS, "")
            .lowercase()
            .map { PLAIN[it] ?: it.toString() }
            .joinToString("")

    fun matches(
        query: String,
        row: String,
    ): Boolean {
        val words = plain(query).split(SPACES).filter { it.isNotEmpty() }
        val text = plain(row)
        return words.all { text.contains(it) }
    }
}
