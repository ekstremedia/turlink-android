package no.turlink.app.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.warnings.largeText
import no.turlink.app.weather.AHEAD_MS
import no.turlink.app.weather.Heard
import no.turlink.app.weather.Outlook
import no.turlink.app.weather.Rain
import no.turlink.app.weather.RainBar
import no.turlink.app.weather.outlook
import no.turlink.app.weather.rainBars
import kotlin.math.max
import kotlin.math.roundToInt

private const val HALF_HOUR_MS = 30 * 60_000L

/** A half hour is named under the bar only clear of "Now" at its start and of its end. */
private const val FIRST_MARK = 0.2
private const val LAST_MARK = 0.92

private val BAR_HIGH = 18.dp
private val BAR_OVER = 3.dp
private val TIMES_LINE = 18.sp

/** A step's height and shade by its level: dry is a low line, and where no step is there is nothing on the ground. */
private val HEIGHTS = listOf(3.dp, 7.dp, 12.dp, 18.dp)
private val SHADES = listOf(1f, 0.6f, 0.8f, 1f)

/** What the bar draws: the steps, and the half hours under them. */
private data class Drawn(
    val steps: List<RainBar>,
    val marks: List<Pair<Double, String>>,
)

private fun drawnOf(
    rain: Rain?,
    words: WeatherWords,
    time: Long,
): Drawn? {
    // No bar where the radar does not reach the place, or nothing is to be had.
    if (rain == null) return null
    val radar = outlook(rain, time)
    if (radar == Outlook.Unseen || radar == Outlook.Unavailable) return null
    val first = Math.floorDiv(time + HALF_HOUR_MS - 1, HALF_HOUR_MS) * HALF_HOUR_MS
    val marks =
        generateSequence(first) { it + HALF_HOUR_MS }
            .takeWhile { it < time + AHEAD_MS }
            .map { (it - time).toDouble() / AHEAD_MS to words.format.clock(it) }
            .filter { it.first in FIRST_MARK..LAST_MARK }
            .toList()
    return Drawn(rainBars(rain, time), marks)
}

/** The switch for the radar's pictures on the map (R54), as the forecast has it. */
internal class RadarSwitch(
    val on: Boolean,
    /** There is something to see on the map: the switch is there. Its room is there without it, so that nothing moves when it comes. */
    val offered: Boolean,
    val onPress: () -> Unit,
)

/**
 * The radar's next two hours in the forecast panel (`map-weather-nowcast`, R46), under where and the sun: one sentence and a
 * bar with the times under it. The bar is hidden from a screen reader: the sentence says it. Without coverage there is no
 * bar, and its row is as high all the same, as the words are: the block is equally high in every state. [heard] is null while
 * the answer is on its way, and then the sentence is empty.
 */
@Composable
internal fun WeatherRain(
    heard: Heard?,
    words: WeatherWords,
    time: Long,
    /** The panel was open before this composition: a bar that is here at once is not uncovered again. */
    stands: Boolean = false,
    /** The switch for the radar on the map, beside the sentence; null where the site has no radar. */
    radar: RadarSwitch? = null,
) {
    val colours = MaterialTheme.colorScheme
    val style =
        MaterialTheme.typography.bodyMedium
            .figures()
            .copy(fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 20.sp)
    val said = heard?.let { words.panelSentence(it.rain, time) }.orEmpty()
    val times = with(LocalDensity.current) { TIMES_LINE.toDp() }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp).testTag("map-weather-nowcast")) {
        HorizontalDivider(color = colours.outlineVariant)
        Sentence(radar) {
            // Room for the longest sentence there is at this width and text size, whichever is said now.
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val width = constraints.maxWidth
            val room =
                remember(words, style, width, density) {
                    val high =
                        words.panelSentences().maxOf {
                            measurer
                                .measure(
                                    it,
                                    style,
                                    constraints = Constraints(maxWidth = width),
                                ).size.height
                        }
                    with(density) { high.toDp() }
                }
            Box(Modifier.fillMaxWidth().heightIn(min = room), contentAlignment = Alignment.CenterStart) {
                Text(said, style = style, modifier = Modifier.testTag("map-weather-nowcast-words"))
            }
        }
        Box(Modifier.fillMaxWidth().height(BAR_OVER + BAR_HIGH + times).clearAndSetSemantics {}) {
            val bar = drawnOf(heard?.rain, words, time)
            val standing = remember { Standing(stands && bar != null) }
            MotionPane(bar, Motion.fade(), Motion.fadeAway()) { drawn ->
                // Uncovered from "Now", as time goes (R43), after the block's own wave has set out.
                val uncovered = remember { Animatable(if (standing.first) 1f else 0f).also { standing.first = false } }
                LaunchedEffect(uncovered) { uncovered.animateTo(1f, Motion.screen(waveDelay(1))) }
                Column(Modifier.fillMaxWidth().padding(top = BAR_OVER)) {
                    Bar(
                        drawn.steps,
                        Modifier.drawWithContent {
                            clipRect(right = size.width * uncovered.value) { this@drawWithContent.drawContent() }
                        },
                    )
                    Times(drawn.marks)
                }
            }
        }
    }
}

/** The sentence with the switch for the radar beside it, or under it where large text needs the width. */
@Composable
private fun Sentence(
    radar: RadarSwitch?,
    words: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    if (radar == null) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 5.dp), content = words)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 5.dp)) {
        // Beside a sentence of two lines there is no room for its words: the icon says it, and the name is there for a reader.
        val named = maxWidth >= SWITCH_NAMED_FROM
        if (largeText()) {
            Column {
                BoxWithConstraints(Modifier.fillMaxWidth(), content = words)
                RadarOnMapSwitch(radar, named = true, Modifier.align(Alignment.End))
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(1f), content = words)
                RadarOnMapSwitch(radar, named)
            }
        }
    }
}

private val SWITCH_NAMED_FROM = 340.dp

/** `map-weather-radar`: turns the radar on the map on and off. While it is not offered it is neither drawn nor there to be pressed. */
@Composable
private fun RadarOnMapSwitch(
    radar: RadarSwitch,
    named: Boolean,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.weather_box_radar_label)
    val spoken = onOffText(radar.on)
    val seen by animateFloatAsState(if (radar.offered) 1f else 0f, Motion.pane(), label = "the radar's switch")
    val pressed =
        if (radar.offered) {
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Switch, onClick = radar.onPress)
                .semantics {
                    contentDescription = label
                    stateDescription = spoken
                }.testTag("map-weather-radar")
        } else {
            Modifier.clearAndSetSemantics {}
        }
    Row(
        modifier
            // The switch ends on the line everything else does, and the ground of a press has its room round it outside.
            .offset(x = 6.dp)
            .graphicsLayer { alpha = seen }
            .then(pressed)
            .heightIn(min = 48.dp)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WebIcon(R.drawable.ic_web_cloud_rain, tint = MaterialTheme.colorScheme.secondary)
        if (named) Text(stringResource(R.string.weather_box_radar), style = MaterialTheme.typography.bodyMedium)
        TurLinkSwitch(checked = radar.on)
    }
}

/** Whether the bar that is composed first stood on the screen already. */
private class Standing(
    var first: Boolean,
)

@Composable
private fun Bar(
    steps: List<RainBar>,
    modifier: Modifier,
) {
    val ground = MaterialTheme.colorScheme.outlineVariant
    val dry = MaterialTheme.colorScheme.onSurfaceVariant
    val between = MaterialTheme.colorScheme.surface
    val rain = WeatherColours.now.rain
    Canvas(modifier.fillMaxWidth().height(BAR_HIGH)) {
        drawRoundRect(ground, cornerRadius = CornerRadius(3.dp.toPx()))
        val top = CornerRadius(2.dp.toPx())
        val line = 1.dp.toPx()
        steps.forEach { step ->
            val left = (step.from * size.width).toFloat()
            val wide = ((step.to - step.from) * size.width).toFloat()
            val high = HEIGHTS[step.level].toPx()
            val corner = if (step.level == 0) CornerRadius.Zero else top
            val body = max(0f, wide - line)
            val shape =
                Path().apply {
                    addRoundRect(
                        RoundRect(
                            left,
                            size.height - high,
                            left + body,
                            size.height,
                            topLeftCornerRadius = corner,
                            topRightCornerRadius = corner,
                        ),
                    )
                }
            drawPath(shape, if (step.level == 0) dry else rain, alpha = SHADES[step.level])
            // What parts one step from the next.
            drawRect(between, Offset(left + body, size.height - high), Size(minOf(line, wide), high))
        }
    }
}

/** "Now" at the start, and each half hour under its place. */
@Composable
private fun Times(marks: List<Pair<Double, String>>) {
    val style =
        MaterialTheme.typography.bodySmall
            .figures()
            .copy(fontSize = 12.sp, lineHeight = TIMES_LINE)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Layout(
        content = {
            Text(stringResource(R.string.weather_box_now), style = style, color = muted, maxLines = 1)
            marks.forEach { Text(it.second, style = style, color = muted, maxLines = 1) }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val labels = measurables.map { it.measure(Constraints()) }
        layout(constraints.maxWidth, labels.maxOf { it.height }) {
            labels.first().place(0, 0)
            // With large text a half hour that would run into the one before it is left out.
            var taken = labels.first().width
            marks.zip(labels.drop(1)).forEach { (mark, label) ->
                val left = (mark.first * constraints.maxWidth - label.width / 2.0).roundToInt()
                if (left > taken && left + label.width <= constraints.maxWidth) {
                    label.place(left, 0)
                    taken = left + label.width
                }
            }
        }
    }
}
