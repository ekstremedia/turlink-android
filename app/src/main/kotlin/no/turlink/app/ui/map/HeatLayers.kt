package no.turlink.app.ui.map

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
private const val GLOW = "tl-heat-glow"
private const val INNER = "tl-heat-inner"
private const val LIGHT_EDGE = 0xfffbfdf8.toInt()
internal val HEAT_STRENGTHS = mapOf(GLOW to 0.15f, INNER to 0.20f, HEAT_EDGE to 0.85f, HEAT_LINE to 1f, HEAT_DOT to 1f)

/** R30. Sort strong stretches last within each stroke. Only the core and dot take presses. */
internal fun Style.addHeatLayers() {
    val count = Expression.get("n")
    val colour =
        Expression.interpolate(
            Expression.linear(),
            count,
            *HEAT_STOPS.map { Expression.stop(it.visits, Expression.color(it.colour)) }.toTypedArray(),
        )

    fun stroke(
        id: String,
        ink: Expression = colour,
        spread: (HeatStop) -> Float,
    ) {
        // MapLibre requires zoom at the outermost level of a composite expression.
        fun width(factor: Float) =
            Expression.interpolate(
                Expression.linear(),
                count,
                *HEAT_STOPS.map { Expression.stop(it.visits, (it.width + spread(it)) * factor) }.toTypedArray(),
            )
        val width =
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                Expression.stop(6, width(0.55f)),
                Expression.stop(11, width(1f)),
                Expression.stop(16, width(1.7f)),
            )
        addTrail(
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
    stroke(GLOW) { it.glow }
    stroke(INNER) { it.glow / 2 }
    stroke(HEAT_EDGE, Expression.color(LIGHT_EDGE)) { 1.8f }
    stroke(HEAT_LINE) { 0f }
    addTrail(
        CircleLayer(HEAT_DOT, SRC_HEAT).withFilter(Expression.raw("""["==",["geometry-type"],"Point"]""")).withProperties(
            PropertyFactory.circleColor(colour),
            PropertyFactory.circleSortKey(count),
            PropertyFactory.circleRadius(3f),
            PropertyFactory.circleStrokeColor(LIGHT_EDGE),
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
