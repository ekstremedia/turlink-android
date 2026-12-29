package no.turlink.app.ui.map

import no.turlink.app.trips.TrimEnds
import no.turlink.app.trips.TrimFix
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.ceil
import kotlin.math.max

/** The cut of a trip as the map shows it: the whole track and its two ends (map-screen R44). */
data class TrimShown(
    val track: TrimLine,
    val ends: TrimEnds,
) {
    /** Where the end is that was moved since [before], or null where none was. */
    fun movedFrom(before: TrimShown?): LatLng? {
        if (before == null || before.track !== track) return null
        val end = TrimEnds.End.entries.firstOrNull { ends.at(it, track.last) != before.ends.at(it, track.last) } ?: return null
        return track.place(ends.at(end, track.last)).let { LatLng(it.lat, it.lon) }
    }
}

/**
 * The line of a track that is trimmed. Dragging must stay smooth with 20,000 fixes, and MapLibre takes a source's whole data each time: at
 * most about [DRAWN] fixes are drawn (every n-th, with each segment's ends), the two ends exactly. A port of the web's `trim-layers.ts`.
 */
class TrimLine(
    private val fixes: List<TrimFix>,
) {
    val last: Int = fixes.lastIndex

    private val drawn: List<Int> =
        max(1, ceil(fixes.size / DRAWN.toDouble()).toInt()).let { every ->
            fixes.indices.filter { it % every == 0 || fixes[it].gap || it == last || fixes[it + 1].gap }
        }

    fun place(index: Int): TrimFix = fixes[index]

    /** The lines through the fixes [first] to [end], one for each segment. */
    internal fun lines(
        first: Int,
        end: Int,
    ): List<List<Int>> {
        val found = mutableListOf<List<Int>>()
        var line = mutableListOf<Int>()

        fun add(index: Int) {
            if (fixes[index].gap && index > first) {
                if (line.size > 1) found += line
                line = mutableListOf()
            }
            line += index
        }
        add(first)
        // From the first drawn one after `first`: a drag asks this many times a second.
        var at = drawn.binarySearch(first).let { if (it >= 0) it + 1 else -it - 1 }
        while (at < drawn.size && drawn[at] < end) add(drawn[at++])
        if (end > first) add(end)
        if (line.size > 1) found += line
        return found
    }

    /** The cut as GeoJSON: the kept line, the cut ends, and a point at each new end. */
    fun geoJson(ends: TrimEnds): String {
        val start = ends.at(TrimEnds.End.FROM, last)
        val end = ends.at(TrimEnds.End.TO, last)
        // A cut end reaches its new end's fix, so that the two lines meet there, unless a break lies between.
        val cut = (if (start > 0) lines(0, start) else emptyList()) + (if (end < last) lines(end, last) else emptyList())
        return buildString {
            append("""{"type":"FeatureCollection","features":[""")
            line(CUT, cut)
            append(',')
            line(KEPT, lines(start, end))
            append(',')
            point(FROM, start)
            append(',')
            point(TO, end)
            append("]}")
        }
    }

    private fun StringBuilder.line(
        part: String,
        lines: List<List<Int>>,
    ) {
        append("""{"type":"Feature","properties":{"part":"$part"},"geometry":{"type":"MultiLineString","coordinates":[""")
        lines.forEachIndexed { i, line ->
            if (i > 0) append(',')
            append('[')
            line.forEachIndexed { k, index ->
                if (k > 0) append(',')
                place(this, index)
            }
            append(']')
        }
        append("]}}")
    }

    private fun StringBuilder.point(
        part: String,
        index: Int,
    ) {
        append("""{"type":"Feature","properties":{"part":"$part"},"geometry":{"type":"Point","coordinates":""")
        place(this, index)
        append("}}")
    }

    private fun place(
        to: StringBuilder,
        index: Int,
    ) {
        to
            .append('[')
            .append(fixes[index].lon)
            .append(',')
            .append(fixes[index].lat)
            .append(']')
    }

    internal companion object {
        /** About how many fixes of a long track are drawn. */
        const val DRAWN = 4_000

        const val CUT = "cut"
        const val KEPT = "kept"
        const val FROM = "from"
        const val TO = "to"
    }
}

/** The trimmer's lines on the map: the kept part solid, the cut ends faint and dashed, and a dot at the new start and end. */
internal class TrimLayers(
    private val style: Style,
    colours: OverlayColours,
) {
    init {
        style.addSource(GeoJsonSource(SOURCE, EMPTY))

        fun line(
            id: String,
            part: String,
            colour: Int,
            width: Float,
            opacity: Float,
        ) = LineLayer(id, SOURCE)
            .withFilter(Expression.eq(Expression.get("part"), Expression.literal(part)))
            .withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineOpacity(opacity),
                PropertyFactory.lineJoin("round"),
            )
        style.addLayer(line("tl-trim-cut-casing", TrimLine.CUT, WHITE, 6f, 0.55f))
        style.addLayer(
            line("tl-trim-cut", TrimLine.CUT, colours.track, 3f, 0.6f)
                .withProperties(PropertyFactory.lineDasharray(arrayOf(1.5f, 1.5f))),
        )
        style.addLayer(line("tl-trim-kept-casing", TrimLine.KEPT, WHITE, 8f, 1f))
        style.addLayer(line("tl-trim-kept", TrimLine.KEPT, colours.track, 5f, 1f))
        listOf(TrimLine.FROM to colours.start, TrimLine.TO to colours.end).forEach { (part, colour) ->
            style.addLayer(
                CircleLayer("tl-trim-$part", SOURCE)
                    .withFilter(Expression.eq(Expression.get("part"), Expression.literal(part)))
                    .withProperties(
                        PropertyFactory.circleColor(colour),
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleStrokeColor(WHITE),
                        PropertyFactory.circleStrokeWidth(3f),
                    ),
            )
        }
    }

    /** Draws [geoJson] ([TrimLine.geoJson]), or with null takes the cut off the map. */
    fun show(geoJson: String?) {
        // Another style has been asked for: MapLibre throws at whoever touches this one after that.
        if (style.isFullyLoaded) style.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(geoJson ?: EMPTY)
    }

    private companion object {
        const val SOURCE = "tl-trim"
        const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
        const val WHITE = android.graphics.Color.WHITE
    }
}
