package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.ui.theme.tabular
import kotlin.math.roundToInt

/** One figure of a route: what it is of, and its measure. [tag] is the measure's id. */
internal data class RouteFigure(
    val tag: String,
    val label: String,
    val value: String,
)

/**
 * The figures of a route beside each other (`docs/map-screen.md`, "The preview"), with a hairline between them and no box. Each has the
 * room its words need and an even share of the rest. Where there is no room for that, long names go on two lines; and where not even the
 * figures are whole, as in large text, they go on under one another.
 */
@Composable
internal fun RouteFigures(
    figures: List<RouteFigure>,
    modifier: Modifier = Modifier,
) {
    val hairline = MaterialTheme.colorScheme.outlineVariant
    Layout(
        // Each has its hairline and the room after it in front. Those of the first on a line are moved out of sight.
        content = {
            figures.forEach { figure ->
                One(
                    figure,
                    Modifier
                        .drawBehind { drawLine(hairline, Offset(0.5.dp.toPx(), 0f), Offset(0.5.dp.toPx(), size.height), 1.dp.toPx()) }
                        .padding(start = BEFORE, end = 8.dp),
                )
            }
        },
        modifier = modifier.fillMaxWidth().clipToBounds(),
    ) { measurables, constraints ->
        val before = BEFORE.roundToPx()
        val between = 10.dp.roundToPx()
        val room = constraints.maxWidth + before
        val rows = figureRows(measurables, room)
        var y = 0
        val placed =
            rows.flatMap { row ->
                val high = row.maxOf { (figure, wide) -> figure.minIntrinsicHeight(wide) }
                var x = -before
                val own =
                    row.map { (figure, wide) ->
                        Triple(figure.measure(Constraints.fixed(wide, high)), x, y).also { x += wide }
                    }
                y += high + between
                own
            }
        layout(constraints.maxWidth, (y - between).coerceAtLeast(0)) { placed.forEach { (figure, x, top) -> figure.place(x, top) } }
    }
}

/** What stands on each line, with how wide it is, in [room] pixels. */
private fun <T : IntrinsicMeasurable> figureRows(
    figures: List<T>,
    room: Int,
): List<List<Pair<T, Int>>> {
    if (figures.isEmpty()) return emptyList()
    val wide = figures.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    if (wide.sum() <= room) return listOf(shared(figures, wide, room))
    val least = figures.map { it.minIntrinsicWidth(Constraints.Infinity) }
    if (least.sum() <= room) {
        // Those with long words to spare give of their width, as much as each has to give.
        val given = (room - least.sum()).toDouble() / (wide.sum() - least.sum())
        return listOf(figures.mapIndexed { at, figure -> figure to least[at] + ((wide[at] - least[at]) * given).toInt() })
    }
    val rows = mutableListOf(mutableListOf<Int>())
    figures.indices.forEach { at ->
        val row = rows.last()
        if (row.isEmpty() || row.sumOf { wide[it] } + wide[at] <= room) row += at else rows += mutableListOf(at)
    }
    return rows.map { row -> shared(row.map { figures[it] }, row.map { wide[it].coerceAtMost(room) }, room) }
}

/** Each as wide as it needs, and what is left of [room] in even shares. */
private fun <T> shared(
    figures: List<T>,
    wide: List<Int>,
    room: Int,
): List<Pair<T, Int>> {
    val more = (room - wide.sum()).toDouble() / figures.size
    return figures.mapIndexed { at, figure -> figure to wide[at] + more.roundToInt().coerceAtLeast(0) }
}

@Composable
private fun One(
    figure: RouteFigure,
    modifier: Modifier,
) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(
            measure(figure.value),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 27.sp, letterSpacing = (-0.6).sp),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag(figure.tag),
        )
        Text(
            figure.label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A measure with its units smaller than its figures: "1 t 20 min". */
private fun measure(value: String): AnnotatedString =
    buildAnnotatedString {
        append(tabular(value))
        UNITS.findAll(value).forEach { addStyle(SpanStyle(fontSize = 16.sp, letterSpacing = (-0.3).sp), it.range.first, it.range.last + 1) }
    }

/** Everything but the figures, and what stands inside one: "1 234,5". */
private val UNITS = Regex("""(?:(?!\d|(?<=\d)[.,\s\u00a0\u202f]\d).)+""")
private val BEFORE = 14.dp
