package no.turlink.app.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import no.turlink.app.stats.Peak
import no.turlink.app.stats.Period
import no.turlink.app.stats.period
import no.turlink.app.ui.theme.LocalLook
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** One adjustable control for all occupied buckets. Horizontal drags follow the ridge while a vertical swipe scrolls the page. */
@Composable
internal fun Ridge(
    peaks: List<Peak>,
    date: String,
    metric: Int,
    words: StatsWords,
    picked: Int,
    hint: String,
    pick: (Int) -> Unit,
    open: () -> Unit,
) {
    val kind = period(date)
    val active = remember(peaks) { peaks.indices.filter { peaks[it].values != null } }
    if (active.isEmpty()) return
    val current = active.indexOf(picked)
    val name = words.metric(metric)
    val spoken =
        if (current == -1) {
            hint
        } else {
            words.peak(kind, peaks[picked]) + " · " + words.format(metric, peaks[picked].values?.get(metric))
        }
    val controls =
        Modifier
            .testTag("stats-ridge")
            .semantics {
                contentDescription = name
                stateDescription = spoken
                // The first step is the total. Even a calendar with one walk has two distinct readings.
                progressBarRangeInfo = ProgressBarRangeInfo((current + 1).toFloat(), 0f..active.size.toFloat(), active.size - 1)
                setProgress { to ->
                    // With one peak Android advertises a continuous range and asks for fractional changes.
                    val index =
                        when {
                            active.size > 1 -> to.roundToInt().coerceIn(0, active.size) - 1
                            to > current + 1 -> 0
                            to < current + 1 -> -1
                            else -> current
                        }
                    pick(active.getOrNull(index) ?: -1)
                    true
                }
            }.onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.DirectionUp -> pick(active[(current + 1).coerceAtMost(active.lastIndex)])
                    Key.DirectionLeft, Key.DirectionDown -> {
                        val previous = if (current < 0) active.lastIndex else (current - 1).coerceAtLeast(0)
                        pick(active[previous])
                    }
                    Key.MoveHome -> pick(active.first())
                    Key.MoveEnd -> pick(active.last())
                    Key.Escape -> pick(-1)
                    Key.Enter -> open()
                    else -> return@onKeyEvent false
                }
                true
            }.focusable()
            .pointerInput(peaks) {
                detectTapGestures { pick(nearestPeak(active, peaks.size, it.x / size.width)) }
            }.pointerInput(peaks) {
                detectHorizontalDragGestures(
                    onDragStart = { pick(nearestPeak(active, peaks.size, it.x / size.width)) },
                ) { change, _ -> pick(nearestPeak(active, peaks.size, change.position.x / size.width)) }
            }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Mountains(peaks, active, metric, date.takeIf { kind == Period.DAY }, picked, controls)
        Ticks(peaks, kind, words)
    }
}

/** Screen edges select the outermost occupied bucket. Ties go to the earlier reading. */
internal fun nearestPeak(
    active: List<Int>,
    count: Int,
    fraction: Float,
): Int = active.minBy { abs(it + 0.5f - fraction * count) }

@Composable
private fun Ticks(
    peaks: List<Peak>,
    kind: Period,
    words: StatsWords,
) {
    val ticks =
        remember(peaks, kind, words) {
            when (kind) {
                Period.DAY -> listOf(0, 6, 12, 18, 23).map { it to words.hour(it) }
                Period.MONTH -> listOf(0, 7, 14, 21, peaks.lastIndex).map { it to (it + 1).toString() }
                Period.YEAR ->
                    listOf("01", "04", "07", "10", "12").map { month ->
                        val i = peaks.indexOfFirst { it.end.substring(5, 7) == month }
                        i to words.monthTick(peaks[i].end, false)
                    }
                Period.ALL -> listOf(0, peaks.size / 2, peaks.lastIndex).distinct().map { it to words.monthTick(peaks[it].date, true) }
            }
        }
    // The spoken control already reads the exact date. Keep the visual labels under the
    // actual bucket centres, dropping interior labels when large text leaves no space.
    Layout(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        content = {
            ticks.forEach { (_, text) ->
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) { labels, constraints ->
        val width = constraints.maxWidth
        val placed =
            labels.mapIndexed { index, label ->
                val size = label.measure(constraints.copy(minWidth = 0))
                val center = width * (ticks[index].first + 0.5f) / peaks.size
                val x = (center - size.width / 2f).roundToInt().coerceIn(0, width - size.width)
                x to size
            }
        val gap = 8.dp.roundToPx()
        layout(width, placed.maxOf { it.second.height }) {
            var next = 0
            placed.forEachIndexed { i, (x, label) ->
                val fits = i == placed.lastIndex || x + label.width + gap <= placed.last().first
                if (x >= next && (i == 0 || fits)) {
                    label.place(x, 0)
                    next = x + label.width + gap
                }
            }
        }
    }
}

/** The same two faces and 1000 × 192 drawing coordinates as WalkRidge.vue. Paths are built only when the plot changes. */
private class Summit(
    val index: Int,
    val value: Long?,
    val x: Float,
    val height: Float,
    step: Float,
) {
    val y = 192f - height
    private val width = minOf(214f, step * 1.15f + height * 0.91f)
    private val right = x + width * 0.94f

    private fun Path.face() {
        lineTo(x + width * 0.24f, y + height * 0.32f)
        lineTo(x + width * 0.32f, y + height * 0.36f)
        lineTo(x + width * 0.58f, y + height * 0.72f)
        lineTo(right, 192f)
        close()
    }

    val path =
        Path().apply {
            moveTo(x - width * (1f + 0.13f * sin(index.toFloat())), 192f)
            lineTo(x - width * 0.52f, y + height * 0.62f)
            lineTo(x - width * 0.39f, y + height * 0.55f)
            lineTo(x - width * 0.21f, y + height * 0.23f)
            lineTo(x - width * 0.13f, y + height * 0.18f)
            lineTo(x, y)
            face()
        }
    val shade =
        Path().apply {
            moveTo(x - width * 0.18f, 192f)
            lineTo(x + width * 0.03f, y + height * 0.46f)
            lineTo(x - width * 0.08f, y + height * 0.36f)
            lineTo(x, y)
            face()
        }
}

@Composable
private fun Mountains(
    peaks: List<Peak>,
    active: List<Int>,
    metric: Int,
    day: String?,
    picked: Int,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalLook.current.dark
    val mountains =
        remember(peaks, active, metric) {
            val step = 1000f / peaks.size
            val max = active.maxOf { peaks[it].values?.get(metric) ?: 0L }.coerceAtLeast(1L)
            active
                .map { i ->
                    val value = peaks[i].values?.get(metric)
                    Summit(i, value, step * (i + 0.5f), if (value == null || value <= 0) 0f else 8f + 164f * value / max, step)
                }.sortedBy { it.y }
        }
    val sky =
        remember(day, colors) {
            val dawn = if (dark) colors.secondary else colors.inversePrimary
            if (day == null) {
                Brush.verticalGradient(0f to dawn.copy(alpha = 0f), 0.55f to dawn.copy(alpha = 0.18f), 1f to dawn.copy(alpha = 0.65f))
            } else {
                // Illustrative daylight at 60° N. No position or sensor data is needed.
                val n = LocalDate.parse(day).dayOfYear - 1
                val rise = (0.25 + 0.12 * cos(2 * PI * (n - 355) / 365)).toFloat()
                val night = if (dark) colors.background else colors.onSurfaceVariant
                val noon = if (dark) colors.tertiary else colors.surface
                Brush.horizontalGradient(0f to night, rise to dawn, 0.5f to noon, (1f - rise) to dawn, 1f to night)
            }
        }
    val rock =
        remember(colors) {
            val summit =
                if (dark) {
                    lerp(
                        colors.surfaceVariant,
                        colors.secondary,
                        0.55f,
                    )
                } else {
                    lerp(colors.background, colors.secondary, 0.45f)
                }
            Brush.verticalGradient(listOf(summit, if (dark) colors.surfaceVariant else colors.secondary), endY = 192f)
        }
    Canvas(modifier.fillMaxWidth().height(155.dp).clipToBounds()) {
        drawRect(sky)
        val sx = size.width / 1000f
        val sy = size.height / 192f
        drawContext.canvas.save()
        drawContext.canvas.scale(sx, sy)
        mountains.forEach { m ->
            if (m.height == 0f) {
                val baseline = if (m.value == null) colors.onSurfaceVariant else colors.secondary
                drawLine(
                    baseline,
                    Offset(m.x - 5, 190f),
                    Offset(m.x + 5, 190f),
                    4f,
                )
            } else {
                drawPath(m.path, rock)
                drawPath(m.path, colors.secondary, style = Stroke(1.dp.toPx() / sx))
                drawPath(m.shade, colors.background.copy(alpha = 0.3f))
            }
        }
        drawContext.canvas.restore()
        drawLine(colors.outline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        mountains.firstOrNull { it.index == picked }?.let { m ->
            val r = 6.dp.toPx()
            val point = Offset((m.x * sx).coerceIn(r, size.width - r), (m.y * sy).coerceAtMost(size.height - r))
            val foot = Offset(point.x, size.height)
            drawLine(colors.background, point, foot, 3.dp.toPx())
            drawLine(colors.onBackground, point, foot, 1.dp.toPx())
            drawCircle(colors.onBackground, r, point)
            drawCircle(colors.background, r - 2.dp.toPx(), point)
        }
    }
}
