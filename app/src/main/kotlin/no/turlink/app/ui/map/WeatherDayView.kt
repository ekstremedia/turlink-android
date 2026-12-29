package no.turlink.app.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.words
import no.turlink.app.weather.Block
import no.turlink.app.weather.Forecast
import no.turlink.app.weather.LINE_HEIGHT
import no.turlink.app.weather.Plot
import no.turlink.app.weather.Tick
import no.turlink.app.weather.arrowTurn
import no.turlink.app.weather.blockAt
import no.turlink.app.weather.osloDate
import no.turlink.app.weather.plotOf
import kotlin.math.max
import kotlin.math.roundToInt

/** How far in from the panel's sides the drawing stands, so that the first and the last number have room; its rows reach out. */
private val PlotInset = 30.dp
private val RowInset = 16.dp

/** The wind's arrow, pointing north: turned to where the wind goes. */
private const val ARROW = "M12 1.5 20 22l-8-4.5L4 22Z"

/** How many degrees an arrow swings into its direction as the drawing comes to it (the web's). */
private const val ARROW_SWING = 40f

/**
 * The chosen day of the forecast panel, drawn on one axis ([plotOf]): the temperature as a line, the rain as bars, the wind as
 * arrows, with the day's sums beside them. A step is read by pointing at it; its numbers then take the day's place in the same
 * rows. A screen reader hears it as one slider over the steps, whose value is the whole reading in a line.
 */
@Composable
internal fun WeatherDayView(
    forecast: Forecast,
    tab: DayTab,
    words: WeatherWords,
    time: Long,
    modifier: Modifier = Modifier,
    /** The day was on the screen before this composition: it is not drawn again. */
    stands: Boolean = true,
    /** The drawing waits for the panel to open first. */
    waits: Boolean = false,
    /** Counts the openings that turned a leaving panel round: each starts with no step picked. */
    opening: Int = 0,
) {
    val plot = remember(forecast, tab.day.date, time) { plotOf(forecast, tab.day.date, time) }
    // The start of the picked step: found by its time, so that a newer answer or a passing hour never moves the choice.
    var picked by rememberSaveable(tab.day.date, opening) { mutableStateOf<Long?>(null) }
    val pick = plot?.blocks?.indexOfFirst { it.from == picked } ?: -1
    val block = plot?.blocks?.getOrNull(pick)
    val reading = words.reading(tab, plot, block, time)
    // One day per composition of this: the caller keys it by the date.
    val draw =
        remember {
            DayDraw(forecast, plot?.blocks?.firstOrNull()?.from, if (waits) Motion.SMALL_MS else 0, whole = stands)
        }
    // What a newer answer or a new hour changes in it is just there.
    if (forecast != draw.forecast || plot?.blocks?.firstOrNull()?.from != draw.from) draw.done = true
    LaunchedEffect(draw) { draw.run() }

    Column(modifier.padding(top = 8.dp)) {
        TitleRow(reading, picked = block != null)
        Drawing(plot, pick, reading, words, today = tab.day.date == osloDate(time), draw) { at ->
            plot?.blocks?.getOrNull(at)?.let { picked = it.from }
        }
    }
}

/**
 * How far the chosen day is drawn (R43): from left to right, as time goes. A mark at [mark]'s place of the axis (0 to 1) comes
 * that much later than the first, and the line is uncovered. Read while drawn, never while composed, but for [done].
 */
@Stable
private class DayDraw(
    val forecast: Forecast,
    val from: Long?,
    private val beginMs: Int,
    whole: Boolean,
) {
    private val clock = Animatable(0f)

    /** All of it is there: nothing is drawn part by part any more. */
    var done by mutableStateOf(whole)

    fun mark(at: Double): Float = if (done) 1f else Motion.part(clock.value, beginMs + Motion.SMALL_MS * at.toFloat(), Motion.SMALL_MS)

    fun line(): Float = if (done) 1f else Motion.part(clock.value, beginMs.toFloat(), Motion.SCREEN_MS)

    suspend fun run() {
        if (done) return
        val whole = beginMs + maxOf(Motion.SCREEN_MS, 2 * Motion.SMALL_MS)
        clock.animateTo(whole.toFloat(), Motion.clock(whole))
        done = true
    }
}

/** A mark of the drawing at [at] (0 to 1) of its axis: it fades in as the drawing comes to it. */
private fun Modifier.drawnAt(
    draw: DayDraw,
    at: Double,
): Modifier = if (draw.done) this else graphicsLayer { alpha = draw.mark(at) }

/** The day or the picked step, and its words to the right: two lines of each at most, on one height at every step. */
@Composable
private fun TitleRow(
    reading: Reading,
    picked: Boolean,
) {
    val height = with(LocalDensity.current) { 44.sp.toDp() }
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = RowInset)
            .padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            reading.title,
            style =
                MaterialTheme.typography.titleMedium
                    .words()
                    .copy(fontSize = 16.sp, lineHeight = 20.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("map-weather-title"),
        )
        Text(
            reading.words.orEmpty(),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 17.sp),
            fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal,
            color = if (picked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag("map-weather-reading"),
        )
    }
}

@Composable
private fun Drawing(
    plot: Plot?,
    pick: Int,
    reading: Reading,
    words: WeatherWords,
    today: Boolean,
    draw: DayDraw,
    onPick: (Int) -> Unit,
) {
    val hours = stringResource(R.string.weather_box_hours)
    val band = MaterialTheme.colorScheme.outlineVariant
    val block = plot?.blocks?.getOrNull(pick)
    val choose by rememberUpdatedState(onPick)
    val blocks = plot?.blocks.orEmpty()

    Column(
        Modifier
            .fillMaxWidth()
            .testTag("map-weather-hours")
            .semantics {
                contentDescription = hours
                if (blocks.isNotEmpty()) {
                    stateDescription = reading.said
                    progressBarRangeInfo =
                        ProgressBarRangeInfo(max(0, pick).toFloat(), 0f..(blocks.size - 1).toFloat(), max(0, blocks.size - 2))
                    setProgress { to ->
                        choose(to.roundToInt().coerceIn(0, blocks.lastIndex))
                        true
                    }
                }
            }.drawBehind {
                // The pale band over the picked step, never thinner than a finger can follow.
                if (block != null) {
                    val inner = size.width - PlotInset.toPx() * 2
                    val wide = max(14.dp.toPx(), (block.width / 100 * inner).toFloat())
                    val middle = PlotInset.toPx() + (block.x / 100 * inner).toFloat()
                    drawRect(band, Offset(middle - wide / 2, -3.dp.toPx()), Size(wide, size.height + 3.dp.toPx()))
                }
            }.pointerInput(blocks) {
                if (blocks.isEmpty()) return@pointerInput

                fun pickAt(x: Float) {
                    val inner = size.width - PlotInset.toPx() * 2
                    choose(blockAt(blocks, ((x - PlotInset.toPx()) / inner * 100).toDouble()))
                }
                detectTapGestures { pickAt(it.x) }
            }.pointerInput(blocks) {
                if (blocks.isEmpty()) return@pointerInput

                fun pickAt(x: Float) {
                    val inner = size.width - PlotInset.toPx() * 2
                    choose(blockAt(blocks, ((x - PlotInset.toPx()) / inner * 100).toDouble()))
                }
                // A finger along the drawing reads the hours; up and down it still moves what scrolls.
                detectHorizontalDragGestures(onDragStart = { pickAt(it.x) }) { change, _ -> pickAt(change.position.x) }
            },
    ) {
        val ticks = plot?.ticks.orEmpty()
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val small =
            MaterialTheme.typography.bodySmall
                .figures()
                .copy(fontSize = 13.sp, lineHeight = 18.sp)
        val now = stringResource(R.string.weather_box_now)

        // The clock and the symbols are read with the slider's value.
        Marks(ticks.map { it.x }, Modifier.padding(horizontal = PlotInset).clearAndSetSemantics {}) {
            ticks.forEachIndexed { i, tick ->
                Text(
                    if (i == 0 && today) now else words.format.hourOf(tick.hour.time),
                    style = small,
                    color = muted,
                    maxLines = 1,
                    modifier = Modifier.drawnAt(draw, tick.x / 100),
                )
            }
        }
        val skies = ticks.filter { it.sky != null }
        Marks(skies.map { it.sky ?: 0.0 }, Modifier.padding(horizontal = PlotInset).heightIn(min = 32.dp)) {
            skies.forEach {
                // By its time: a passing hour moves a symbol, and does not turn it into its neighbour.
                key(it.hour.time) { WeatherSymbol(it.hour.sym, 30.dp, Modifier.drawnAt(draw, it.x / 100).padding(top = 1.dp)) }
            }
        }
        if (plot == null) {
            Box(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp).heightIn(min = LINE_HEIGHT.dp)) {
                Text(
                    stringResource(R.string.weather_box_no_hours),
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp).testTag("map-weather-none"),
                )
            }
        } else {
            Warmth(plot, block, words, draw)
        }
        ReadingRow(R.string.weather_box_rain, reading.rain, "map-weather-rain", if (reading.wet) WeatherColours.now.rain else null)
        Bars(plot, block, draw)
        ReadingRow(R.string.weather_box_wind, reading.wind, "map-weather-wind", null)
        Winds(ticks, words, draw)
    }
}

/** Children each centred on their own place across the width, given in percent. */
@Composable
private fun Marks(
    at: List<Double>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints()) }
        val height = max(constraints.minHeight, placeables.maxOfOrNull { it.height } ?: 0)
        layout(constraints.maxWidth, height) {
            placeables.forEachIndexed { i, placeable ->
                placeable.place((at[i] / 100 * constraints.maxWidth - placeable.width / 2.0).roundToInt(), 0)
            }
        }
    }
}

/** The temperature's line, with its numbers over it. */
@Composable
private fun Warmth(
    plot: Plot,
    block: Block?,
    words: WeatherWords,
    draw: DayDraw,
) {
    val accent = MaterialTheme.colorScheme.secondary
    val surface = MaterialTheme.colorScheme.surface
    val edge = MaterialTheme.colorScheme.outline
    val style =
        MaterialTheme.typography.bodyMedium
            .figures()
            .copy(fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
    val unknown = stringResource(R.string.weather_box_unknown)

    Layout(
        content = {
            Canvas(Modifier.clearAndSetSemantics {}) {
                val unit = size.height / LINE_HEIGHT.toFloat()
                val across = size.width / 100f

                fun x(v: Double) = (v * across).toFloat()

                fun y(v: Double) = (v * unit).toFloat()
                plot.zero?.let {
                    val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                    val reach = PlotInset.toPx() - RowInset.toPx() / 2
                    drawLine(edge, Offset(-reach, y(it)), Offset(size.width + reach, y(it)), 1.dp.toPx(), pathEffect = dashes)
                }
                // The line is uncovered from the left, its round ends and all.
                val past = 9.dp.toPx()
                val seen = draw.line()
                clipRect(-past, -past, if (seen < 1f) (size.width + past) * seen else size.width + past, size.height + past) {
                    for (run in plot.runs) {
                        val line = Path().apply { moveTo(x(run.start.x), y(run.start.y)) }
                        run.curves.forEach {
                            line.cubicTo(x(it.first.x), y(it.first.y), x(it.second.x), y(it.second.y), x(it.end.x), y(it.end.y))
                        }
                        val ground =
                            Path().apply {
                                addPath(line)
                                lineTo(
                                    x(
                                        run.curves
                                            .last()
                                            .end.x,
                                    ),
                                    size.height,
                                )
                                lineTo(x(run.start.x), size.height)
                                close()
                            }
                        drawPath(ground, accent, alpha = 0.13f)
                        drawPath(line, accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
                // The dot on the line, at an hour whose temperature is known: six hours have no single point on it.
                val at = block?.takeIf { it.hour.span <= 1 }
                val down = at?.y
                if (at != null && down != null) {
                    val centre = Offset(x(at.x), y(down))
                    drawCircle(surface, 6.dp.toPx(), centre)
                    drawCircle(accent, 4.dp.toPx(), centre)
                }
            }
            plot.ticks.forEach { tick ->
                val value = words.format.degrees(tick.hour.t)
                Text(
                    value ?: "–",
                    style = style,
                    maxLines = 1,
                    modifier = Modifier.drawnAt(draw, tick.x / 100).clearAndSetSemantics { contentDescription = value ?: unknown },
                )
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = PlotInset).padding(bottom = 4.dp),
    ) { measurables, constraints ->
        val labels = measurables.drop(1).map { it.measure(Constraints()) }
        val high = LINE_HEIGHT.dp.roundToPx()
        // Room for a number over the highest point, also in large text.
        val over = max(20.dp.roundToPx(), (labels.maxOfOrNull { it.height } ?: 0) + 2.dp.roundToPx())
        val canvas = measurables.first().measure(Constraints.fixed(constraints.maxWidth, high))
        layout(constraints.maxWidth, over + high) {
            canvas.place(0, over)
            labels.forEachIndexed { i, label ->
                val tick = plot.ticks[i]
                val at = (tick.x / 100 * constraints.maxWidth - label.width / 2.0).roundToInt()
                val down = ((tick.y ?: (LINE_HEIGHT / 2)) * high / LINE_HEIGHT).roundToInt()
                label.place(at, over + down - label.height - 4.dp.roundToPx())
            }
        }
    }
}

/** The Precipitation and Wind rows: the day's value, or the picked step's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingRow(
    name: Int,
    value: String?,
    tag: String,
    colour: androidx.compose.ui.graphics.Color?,
) {
    val unknown = stringResource(R.string.weather_box_unknown)
    val style: TextStyle =
        MaterialTheme.typography.bodySmall
            .figures()
            .copy(fontSize = 13.sp, lineHeight = 18.sp)
    Column(Modifier.padding(horizontal = RowInset)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        FlowRow(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(name), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value ?: "–",
                style = style.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
                color = colour ?: MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(tag)
                        .then(if (value == null) Modifier.semantics { contentDescription = unknown } else Modifier),
            )
        }
    }
}

@Composable
private fun Bars(
    plot: Plot?,
    picked: Block?,
    draw: DayDraw,
) {
    val rain = WeatherColours.now.rain
    Canvas(Modifier.fillMaxWidth().padding(horizontal = PlotInset, vertical = 3.dp).height(23.dp)) {
        plot?.blocks.orEmpty().forEach { step ->
            // A dry step has no bar at all, not the least one.
            val bar = step.bar?.takeIf { it > 0 } ?: return@forEach
            // The wide bars of six hours leave less air between them than the thin ones of an hour.
            val wide = (step.width * (if (step.hour.span > 1) 0.76 else 0.62) / 100 * size.width).toFloat()
            // Each grows from the foot as the drawing comes to it.
            val high = max(2.dp.toPx(), (bar * size.height).toFloat()) * draw.mark(step.x / 100)
            val left = (step.x / 100 * size.width).toFloat() - wide / 2
            val corner = CornerRadius(1.5.dp.toPx())
            val shape =
                Path().apply {
                    addRoundRect(RoundRect(left, size.height - high, left + wide, size.height, corner, corner))
                }
            drawPath(shape, rain, alpha = if (picked != null && picked.from != step.from) 0.45f else 1f)
        }
    }
}

@Composable
private fun Winds(
    ticks: List<Tick>,
    words: WeatherWords,
    draw: DayDraw,
) {
    val accent = MaterialTheme.colorScheme.secondary
    val style =
        MaterialTheme.typography.bodyMedium
            .figures()
            .copy(fontSize = 14.sp, lineHeight = 18.sp)
    Marks(ticks.map { it.x }, Modifier.padding(horizontal = PlotInset).heightIn(min = 27.dp).clearAndSetSemantics {}) {
        ticks.forEach { tick ->
            Row(
                Modifier.drawnAt(draw, tick.x / 100).padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tick.hour.dir?.let { dir ->
                    val to = arrowTurn(dir).toFloat()
                    val turn =
                        if (draw.done) {
                            Modifier.rotate(to)
                        } else {
                            Modifier.graphicsLayer { rotationZ = to - ARROW_SWING * (1 - draw.mark(tick.x / 100)) }
                        }
                    Canvas(Modifier.size(13.dp).then(turn)) {
                        val unit = size.width / 24f
                        withTransform({ scale(unit, unit, pivot = Offset.Zero) }) { drawPath(pathOf(ARROW), accent) }
                    }
                }
                Text(tick.hour.wind?.let(words.format::whole) ?: "–", style = style, maxLines = 1)
            }
        }
    }
}
