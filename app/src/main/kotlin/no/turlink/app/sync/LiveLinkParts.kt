package no.turlink.app.sync

import no.turlink.app.recording.Zone
import no.turlink.app.trips.Box
import no.turlink.app.trips.BoxPrivacy
import no.turlink.app.trips.LonLatPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What a live link can show, one bit for each choice. `public_mask` is their sum (`docs/app-api.md`, "Public live walks"). */
object LiveLinkParts {
    const val TRAIL = 1
    const val POSITION = 2
    const val SUMMARY = 4
    const val GRAPHS = 8
    const val NAME = 16
    const val USERNAME = 32

    /** The picture in link previews. It needs the trail, and a link without a password. */
    const val PICTURE = 64

    /** What shows something of the walk. A link needs at least one of them. */
    const val WALK = TRAIL or POSITION or SUMMARY or GRAPHS

    private const val ALL = WALK or NAME or USERNAME or PICTURE

    /** Every choice on offer for such a link. */
    fun all(protected: Boolean): Int = if (protected) ALL and PICTURE.inv() else ALL

    /** [mask] without a picture that may not be there: choosing the trail again must not bring that consent back. */
    fun settled(
        mask: Int,
        protected: Boolean,
    ): Int = if (protected || mask and TRAIL == 0) mask and PICTURE.inv() else mask

    /** Whether the server takes [mask] for such a link. */
    fun valid(
        mask: Int,
        protected: Boolean,
    ): Boolean = mask and ALL.inv() == 0 && mask and WALK != 0 && settled(mask, protected) == mask
}

/** The route the person follows and has chosen to show with a link. Only its line may leave the phone. */
class PlannedRoute(
    /** Names the route on this phone. Never sent. */
    val id: String,
    val segments: List<List<LonLatPoint>>,
) {
    override fun toString(): String = "PlannedRoute(<redacted>)"

    /**
     * The `public_route` of a link: the stretches that no hidden zone reaches, as the port of `publicRoute` on the web. Null when
     * nothing is left, a place is no place, or the route is larger than the server takes.
     */
    fun encoded(zones: List<Zone>): String? {
        if (segments.sumOf { it.size } > MAX_POINTS) return null
        val lines = mutableListOf<MutableList<LonLatPoint>>()
        for (segment in segments) {
            var line: MutableList<LonLatPoint>? = null
            segment.forEachIndexed { i, point ->
                if (!point.lon.isFinite() || abs(point.lon) > 180 || !point.lat.isFinite() || abs(point.lat) > 90) return null
                if (i == 0) return@forEachIndexed
                val from = segment[i - 1]
                if (hidden(from, point, zones)) {
                    // Never bridge the gap after a cut.
                    line = null
                } else {
                    (line ?: mutableListOf(from).also { lines += it }.also { line = it }) += point
                }
            }
        }
        if (lines.isEmpty()) return null
        val text = lines.joinToString(",", "[", "]") { line -> line.joinToString(",", "[", "]") { "[${it.lon},${it.lat}]" } }
        return text.takeIf { it.length <= MAX_BYTES }
    }

    /** Two safe ends can still cross a zone, so the whole stretch between them is looked at. */
    private fun hidden(
        from: LonLatPoint,
        to: LonLatPoint,
        zones: List<Zone>,
    ): Boolean {
        val box = Box(min(from.lon, to.lon), min(from.lat, to.lat), max(from.lon, to.lon), max(from.lat, to.lat))
        return zones.isNotEmpty() && (box.east - box.west > 180 || BoxPrivacy.reached(zones, box))
    }

    companion object {
        /** The server's limits (`public_route.rs`). */
        const val MAX_POINTS = 8_000
        const val MAX_BYTES = 256_000
    }
}
