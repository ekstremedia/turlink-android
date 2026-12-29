package no.turlink.app.ui.map

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import no.turlink.app.R
import no.turlink.app.links.LinkedView
import no.turlink.app.map.ScreenPlace
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.ui.social.LinkActions
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/*
 * Translate between the map camera and the shared view format in the server's `docs/map-screen.md`.
 */

/**
 * Share this view: [link] goes to the system's share dialog. Where nothing answers it, the link is copied and [say] tells which of the
 * two happened, as the web does without a share sheet. A view link is an address and no secret, so it stays on the clipboard.
 */
internal fun shareViewLink(
    context: Context,
    link: String,
    title: String,
    say: (res: Int, args: List<Any>, tag: String) -> Unit,
) {
    if (LinkActions.send(context, link, title)) return
    val copied =
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(title, link))
        }.isSuccess
    if (copied) {
        say(R.string.map_tools_share_copied, emptyList(), "map-note-share-copied")
    } else {
        say(R.string.map_tools_share_failed, emptyList(), "map-note-share-failed")
    }
}

/** The camera a link names. */
data class LinkPlace(
    val at: LatLon,
    val zoom: Double,
    val bearing: Double,
)

/** What a link's question (`map-link-walk`) says of the walk: the share's own words, made safe to show ([askedText]). No code. */
data class LinkWalkAsk(
    val name: String?,
    val sharedBy: String?,
)

/**
 * [text] as a question may show it. **Somebody else wrote it**, and it came with a link anyone can send: one line of at most
 * [ASKED_MAX] characters, without the marks that turn the writing's direction, so that it cannot rewrite the words around it,
 * and with no more than [MARKS_MAX] combining marks on one character. Null when nothing of it can be seen.
 */
internal fun askedText(text: String?): String? {
    val line =
        fewMarks(
            text
                .orEmpty()
                .replace(DIRECTION_MARKS, "")
                .replace(BREAKS, " ")
                .trim(),
        )
    val cut = line.codePointCount(0, line.length) > ASKED_MAX
    val kept = if (cut) line.substring(0, line.offsetByCodePoints(0, ASKED_MAX)).trimEnd() else line
    // A name of nothing that can be seen is no name: a blank line would name nothing.
    if (kept.codePoints().noneMatch(::isSeen)) return null
    return if (cut) "$kept…" else kept
}

/** [line] with the combining marks beyond [MARKS_MAX] on one character left out, so that they are not stacked over other lines. */
private fun fewMarks(line: String): String {
    val out = StringBuilder()
    var marks = 0
    line.codePoints().forEach { point ->
        if (isMark(point)) {
            marks++
        } else if (point == ' '.code || isSeen(point)) {
            marks = 0
        }
        if (marks <= MARKS_MAX || !isMark(point)) out.appendCodePoint(point)
    }
    return out.toString()
}

private fun isMark(point: Int): Boolean {
    val type = Character.getType(point).toByte()
    return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
}

/** Whether [point] shows something by itself: no mark, space, control or format character, and not one of [BLANK_POINTS]. */
private fun isSeen(point: Int): Boolean =
    !isMark(point) &&
        !Character.isSpaceChar(point) &&
        !Character.isISOControl(point) &&
        Character.getType(point).toByte() != Character.FORMAT &&
        point !in BLANK_POINTS

private const val ASKED_MAX = 80
private const val MARKS_MAX = 4
private val DIRECTION_MARKS = Regex("[\\u061C\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
private val BREAKS = Regex("[\\p{Cc}\\p{Z}]+")

/** The Hangul fillers and the empty Braille cell: letters and a sign that show nothing. */
private val BLANK_POINTS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

/**
 * The layer and details a link shows the map with, over the person's own settings and never written to them or to the account. A
 * switch the person presses is saved as any press is, and goes back to being theirs.
 */
internal data class LinkLayers(
    val layer: MapLayer? = null,
    val paths: Boolean? = null,
    val contours: Boolean? = null,
    val huts: Boolean? = null,
    val peaks: Boolean? = null,
) {
    /** The settings as the map shows them. */
    fun over(stored: DeviceSettings): DeviceSettings =
        stored.copy(
            layer = layer ?: stored.layer,
            paths = paths ?: stored.paths,
            contours = contours ?: stored.contours,
            huts = huts ?: stored.huts,
            peaks = peaks ?: stored.peaks,
        )

    /** The account's keys (`MapChoices`) of what is laid here and no longer in [kept]: what a press took over from the link. */
    fun goneIn(kept: LinkLayers): Set<String> =
        setOfNotNull(
            "layer".takeIf { layer != null && kept.layer == null },
            "paths".takeIf { paths != null && kept.paths == null },
            "contours".takeIf { contours != null && kept.contours == null },
            "huts".takeIf { huts != null && kept.huts == null },
            "peaks".takeIf { peaks != null && kept.peaks == null },
        )

    /**
     * Without what [change] sets whatever stood there before: that was pressed, and is the person's from then on, by whatever row or
     * switch. A change of another setting leaves a field as it finds it, and the link's stays. [change] must do nothing but copy.
     */
    fun without(change: (DeviceSettings) -> DeviceSettings): LinkLayers {
        // Made on two settings that differ in every such field: what comes out the same of both, the change has set.
        val low = change(DeviceSettings(layer = MapLayer.OUTDOOR, paths = false, contours = false, huts = false, peaks = false))
        val high = change(DeviceSettings(layer = MapLayer.SATELLITE, paths = true, contours = true, huts = true, peaks = true))
        return LinkLayers(
            layer.takeIf { low.layer != high.layer },
            paths.takeIf { low.paths != high.paths },
            contours.takeIf { low.contours != high.contours },
            huts.takeIf { low.huts != high.huts },
            peaks.takeIf { low.peaks != high.peaks },
        )
    }

    companion object {
        /** All of what the link's format says, its defaults too: a link means the same whatever the person has chosen. */
        fun of(view: LinkedView) =
            LinkLayers(
                if (view.satellite) MapLayer.SATELLITE else MapLayer.OUTDOOR,
                view.details.paths,
                view.details.contours,
                view.details.huts,
                view.details.peaks,
            )
    }
}

/**
 * How far the middle of what of the map no pane covers is from the middle of the map itself, in dp, to the right and down: with a list
 * beside the map ([beside], under a header of [head]) or a panel over its foot ([covered]), all in pixels. Without either, nothing: the
 * same middle as the weather's (`MapCanvas`, `seen`).
 */
data class FreeMiddle(
    val dx: Double = 0.0,
    val dy: Double = 0.0,
) {
    companion object {
        fun of(
            beside: Int,
            head: Int,
            covered: Int,
            density: Float,
        ): FreeMiddle =
            if (beside <= 0 && covered <= 0) {
                FreeMiddle()
            } else {
                FreeMiddle(beside / 2.0 / density, (head - covered) / 2.0 / density)
            }
    }
}

/**
 * The middle of what of the map no pane covers, as the map draws it: the canvas, which has the projection, says how to read it, and
 * Share this view asks. Null while nothing covers the map, or there is none.
 */
class VisibleMiddle {
    /** Reads it now. */
    var read: () -> LatLon? = { null }
}

/** How the camera takes a view link. */
internal data class LinkMove(
    val aim: CameraAim,
    /** The centre preserved by a zoom or rotation. Null if the link moves to a new place (R46). */
    val keeps: LatLon? = null,
)

/** The camera a view link asks for. */
internal object LinkAim {
    /**
     * Where the camera at [now] goes for [link], with [free] the middle of what can be seen of the map: the link's place comes there,
     * flat and with its zoom held to the map's range. [seen] is the place the map draws in that middle, which on a tilted map is not
     * where flat arithmetic puts it; null where nothing covers the map. [had] is what stood there before a finder that the link
     * opens took its part.
     *
     * A link within half a pixel of either centre keeps the same location, even when zoom or bearing changes.
     * [LinkMove.keeps] prevents that movement from triggering a weather request (R46).
     */
    fun of(
        now: CameraInfo,
        link: LinkPlace,
        free: FreeMiddle,
        seen: LatLon? = null,
        had: LatLon? = null,
    ): LinkMove {
        val middle = seen ?: ScreenPlace.at(now.centre, now.zoom, now.bearing, free.dx, free.dy)
        val halfPixel = 180 / (512 * 2.0.pow(now.zoom))

        fun named(place: LatLon) = hypot(place.lat - link.at.lat, place.lon - link.at.lon) < halfPixel
        val here = named(middle)
        val stands = here || had?.let(::named) == true
        val zoom = link.zoom.coerceIn(MapDefaults.MIN_ZOOM, MapDefaults.MAX_ZOOM)
        val unturned = abs(zoom - now.zoom) < SAME && abs(link.bearing - now.bearing) < SAME
        val flat = now.tilt < SAME
        // A tilted map under a pane lies down about another middle than its camera: then the camera has to move to keep it.
        val centre =
            if (here && unturned && (flat || seen == null)) {
                now.centre
            } else {
                val place = if (here) middle else LatLon(link.at.lat.coerceIn(-EDGE_LAT, EDGE_LAT), link.at.lon)
                ScreenPlace.at(place, zoom, link.bearing, -free.dx, -free.dy)
            }
        val moves = centre != now.centre || !unturned || !flat
        return LinkMove(CameraAim(centre, zoom, link.bearing, 0.0), keeps = centre.takeIf { stands && moves })
    }

    /** Under this much a zoom or a bearing is the one the map has. */
    private const val SAME = 0.01

    /** As far north and south as a Web Mercator map goes. */
    private const val EDGE_LAT = 85.05
}
