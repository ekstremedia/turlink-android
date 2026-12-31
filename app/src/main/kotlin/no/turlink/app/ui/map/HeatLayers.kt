package no.turlink.app.ui.map

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import no.turlink.app.trips.HeatTrail
import no.turlink.app.trips.LonLatPoint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory

internal const val SRC_HEAT = "tl-heat"
internal const val SRC_HEAT_FOCUS = "tl-heat-focus"
internal const val HEAT_LINE = "tl-heat-line"
internal const val HEAT_DOT = "tl-heat-dot"
private const val HEAT_EDGE = "tl-heat-edge"
internal val HEAT_STRENGTHS = mapOf(HEAT_EDGE to 0.62f, HEAT_LINE to 0.94f, HEAT_DOT to 0.94f)

/** R30. Colour depends only on distinct walks per stretch. Draw the warmest parts last. */
internal fun Style.addHeatLayers(purple: Int) {
    val count = Expression.get("n")
    val colour =
        Expression.interpolate(
            Expression.linear(),
            count,
            Expression.stop(1, Expression.color(ColorUtils.setAlphaComponent(purple, 184))),
            Expression.stop(4, Expression.color(0xfff76720.toInt())),
            Expression.stop(12, Expression.color(0xffffdf31.toInt())),
        )

    val edge =
        Expression.switchCase(
            Expression.lt(count, Expression.literal(3)),
            Expression.color(Color.WHITE),
            Expression.color(0xff522047.toInt()),
        )

    fun width(
        far: Float,
        near: Float,
    ) = Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        Expression.stop(6, far),
        Expression.stop(16, near),
    )

    fun stroke(
        id: String,
        width: Expression,
        ink: Expression,
    ) {
        addLayer(
            LineLayer(id, SRC_HEAT).withFilter(Expression.raw("""["==",["geometry-type"],"LineString"]""")).withProperties(
                PropertyFactory.lineColor(ink),
                PropertyFactory.lineSortKey(count),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineOpacity(0f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            ),
        )
    }
    stroke(HEAT_EDGE, width(2.2f, 4f), edge)
    stroke(HEAT_LINE, width(1.1f, 2.4f), colour)
    addLayer(
        CircleLayer(HEAT_DOT, SRC_HEAT).withFilter(Expression.raw("""["==",["geometry-type"],"Point"]""")).withProperties(
            PropertyFactory.circleColor(colour),
            PropertyFactory.circleSortKey(count),
            PropertyFactory.circleRadius(3f),
            PropertyFactory.circleStrokeColor(edge),
            PropertyFactory.circleStrokeWidth(1f),
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeOpacity(0f),
        ),
    )
}

/** One feature per independent part, with no name or account metadata in the map. Build off the UI thread. */
internal fun heatLines(
    trails: List<HeatTrail>,
    generation: Int,
): String =
    buildString {
        append("""{"type":"FeatureCollection","features":[""")
        var first = true
        trails.forEachIndexed { index, trail ->
            for (part in trail.parts) {
                if (!first) append(',')
                first = false
                append("""{"type":"Feature","properties":{"generation":""").append(generation)
                append(""","trail":""").append(index).append(""","n":""").append(part.n)
                append("""},"geometry":""")
                geometry(part.line)
                append('}')
            }
        }
        append("]}")
    }

/** A separate source makes highlighting independent of the number of walks on screen. */
internal fun heatHighlight(lines: List<List<LonLatPoint>>): String =
    buildString {
        append("""{"type":"FeatureCollection","features":[""")
        lines.forEachIndexed { index, line ->
            if (index > 0) append(',')
            append("""{"type":"Feature","properties":{},"geometry":""")
            geometry(line)
            append('}')
        }
        append("]}")
    }

private fun StringBuilder.geometry(line: List<LonLatPoint>) {
    val dot = line.size == 1
    append(if (dot) """{"type":"Point","coordinates":""" else """{"type":"LineString","coordinates":[""")
    line.forEachIndexed { i, point ->
        if (i > 0) append(',')
        append('[')
            .append(point.lon)
            .append(',')
            .append(point.lat)
            .append(']')
    }
    if (!dot) append(']')
    append('}')
}
