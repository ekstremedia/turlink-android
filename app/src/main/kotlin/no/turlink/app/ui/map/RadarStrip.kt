package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.radar.RadarNote
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.weather.WeatherFormat
import kotlin.math.roundToInt
import kotlin.math.sign

/** Between two pictures. */
private const val EVERY_MS = 5 * 60_000L

/** The strip at its widest: on a phone it is as wide as the map, less the insets, as everything else at the foot is. */
internal val STRIP_WIDTH = 420.dp

/** The one line that the strip's words, its key and, by their round ground, its Play button begin at. */
private val Inset = 14.dp

private val Touch = 48.dp

/** Play's round ground, which a finger's [Touch] is round. */
private val PlayGround = 40.dp
private val AroundPlay = (Touch - PlayGround) / 2

private val Dot = 14.dp

/** From the edge of what takes a finger to the handle's line. */
private val HandleInset = 8.dp
private val Line = 4.dp

/** What the colours mean, as the server's pictures have them (`--radar-*` of the web's `map-tokens.css`). */
private enum class KeyColour(
    @StringRes val words: Int,
    val colour: Color,
) {
    LIGHT(R.string.radar_key_light, Color(0xBF3D9BE0)),
    MODERATE(R.string.radar_key_moderate, Color(0xD11A54A6)),
    HEAVY(R.string.radar_key_heavy, Color(0xE07A1F9C)),
}

/** What lies under the colours in the key: a light ground, or a photograph's dark one. */
private val LightGround = Color.White
private val PhotoGround = Color(0xFF16271E)

/** What can be done on the strip. */
internal class RadarStripActions(
    val onPlay: () -> Unit,
    val onPick: (time: Long) -> Unit,
    val onOff: () -> Unit,
    val onHide: () -> Unit,
    val yrAddress: suspend () -> String,
    val onWide: () -> Unit,
)

/**
 * The radar's strip at the foot of the map (`map-radar`, map-screen R54), from the top: what there is to say of the pictures (the strip's
 * own name where there is nothing), with the way to a wider map and the button that takes the radar off; Play, when the picture on the map
 * is from, and a handle for the last hour under it; and what the colours mean, with whose pictures they are. The handle has a step for
 * every five minutes and glides while the hour plays ([at], read as it is drawn); a time MET has no picture of is a longer step.
 * [compact] leaves out the name and key. Where the time and buttons fit, they share one row.
 *
 * It says what [MapRadar] has found out, and does nothing by itself.
 */
@Composable
internal fun RadarStrip(
    shown: RadarStripShown,
    at: () -> Long,
    compact: Boolean,
    format: WeatherFormat,
    actions: RadarStripActions,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(R.string.map_radar_switch)
    val lines = shown.notes.map { radarLine(it, format) }
    val open = expandVertically(Motion.pane()) + Motion.fade()
    val fold = shrinkVertically(Motion.pane()) + Motion.fadeAway()
    Pane(modifier.testTag("map-radar").semantics { paneTitle = name }) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Keep a finger's room around every control. A narrow map or large letters move the actions above the clock.
            val scale = LocalDensity.current.fontScale
            val actionWidth = Touch * (if (shown.close) 4 else 3)
            val together = compact && maxWidth >= actionWidth + Touch + 32.dp + 128.dp * scale
            val above = !together && maxWidth < actionWidth + 28.dp + 112.dp * scale
            val words = if (compact) lines else lines.ifEmpty { listOf(name) }
            Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 4.dp else 0.dp)) {
                MotionPane(words.takeIf { it.isNotEmpty() && (together || above) }, enter = open, exit = fold) {
                    Said(it, Modifier.padding(start = Inset, end = Inset, top = 10.dp))
                }
                if (!together) {
                    Row(
                        Modifier.fillMaxWidth().padding(end = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!above && words.isNotEmpty()) {
                            Said(words, Modifier.weight(1f).padding(start = Inset, top = 10.dp, bottom = 10.dp))
                        }
                        StripActions(shown.close, actions)
                    }
                }
                Row(
                    Modifier.padding(start = Inset - AroundPlay, end = if (together) 4.dp else Inset - HandleInset),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val hour = shown.hour
                    if (hour != null) PlayButton(hour.playing, actions.onPlay)
                    Hour(shown, at, format, actions.onPick, Modifier.weight(1f))
                    if (together) StripActions(shown.close, actions)
                }
                MotionPane(visible = !compact, enter = open, exit = fold) { Key(shown.photo) }
            }
        }
    }
}

/** Power forgets the layer. The crossed-out eye leaves the cloud, which brings back the newest picture paused. */
@Composable
private fun StripActions(
    close: Boolean,
    actions: RadarStripActions,
) {
    MotionPane(
        visible = close,
        enter = expandHorizontally(Motion.pane()) + Motion.fade(),
        exit = shrinkHorizontally(Motion.pane()) + Motion.fadeAway(),
    ) {
        StripButton(
            stringResource(R.string.radar_zoom),
            R.drawable.ic_web_minus,
            "map-radar-zoom",
            MaterialTheme.colorScheme.primary,
            actions.onWide,
        )
    }
    YrButton(stringResource(R.string.radar_yr), "map-radar-yr", actions.yrAddress)
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    StripButton(stringResource(R.string.radar_off), R.drawable.ic_web_power, "map-radar-off", ink, actions.onOff)
    StripButton(stringResource(R.string.radar_hide), R.drawable.ic_web_eye_off, "map-radar-hide", ink, actions.onHide)
}

/** What there is to say, read out when it changes. */
@Composable
private fun Said(
    lines: List<String>,
    modifier: Modifier,
) {
    AnimatedContent(
        lines,
        // The row's own size too, and not only that of a change of words: they wrap anew when the button beside them comes or goes.
        modifier.animateContentSize(Motion.pane()).testTag("map-radar-notes").semantics { liveRegion = LiveRegionMode.Polite },
        transitionSpec = { (fadeIn(Motion.pane()) togetherWith fadeOut(Motion.small())) using null },
        label = "what the radar says",
    ) { said ->
        Leaving(said != lines) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                said.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Play and Pause, the strip's one main button: its ground is what the eye finds first. */
@Composable
private fun PlayButton(
    playing: Boolean,
    onPlay: () -> Unit,
) {
    val name = stringResource(if (playing) R.string.radar_pause else R.string.radar_play)
    Box(
        Modifier
            .size(Touch)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onPlay)
            .semantics { contentDescription = name }
            .testTag("map-radar-play"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PlayGround).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            WebIcon(
                if (playing) R.drawable.ic_web_pause else R.drawable.ic_web_play,
                tint = MaterialTheme.colorScheme.onPrimary,
                size = 18.dp,
            )
        }
    }
}

/** What the colours mean, and whose pictures they are: the credits' words at the foot of the map need not say it too. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Key(photo: Boolean) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = Inset, end = Inset, top = 4.dp, bottom = 12.dp).testTag("map-radar-key"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        KeyColour.entries.forEach { KeyWord(it, photo) }
        Text(
            stringResource(R.string.map_radar_credit_short),
            // Whole at the end of the line, or on a line of its own: never a word at a time in what the colours leave.
            Modifier.weight(1f).width(IntrinsicSize.Max),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** One line of what there is to say. */
@Composable
private fun radarLine(
    note: RadarNote,
    format: WeatherFormat,
): String =
    when (note) {
        RadarNote.Unavailable -> stringResource(R.string.radar_unavailable)
        RadarNote.Offline -> stringResource(R.string.radar_offline)
        RadarNote.Fetching -> stringResource(R.string.map_radar_fetching)
        RadarNote.Lost -> stringResource(R.string.radar_lost)
        is RadarNote.Old -> stringResource(R.string.radar_old, format.clock(note.at))
        is RadarNote.Out -> stringResource(R.string.radar_out, note.names.joinToString(", "))
        RadarNote.UnseenHere -> stringResource(R.string.radar_unseen_here)
        RadarNote.UnseenSome -> stringResource(R.string.radar_unseen_some)
        RadarNote.DryHere -> stringResource(R.string.radar_dry_here)
    }

@Composable
private fun StripButton(
    description: String,
    @DrawableRes icon: Int,
    tag: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(Touch)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) { WebIcon(icon, tint = tint) }
}

/** The picture's time over the handle: together as high as the buttons beside them, and the handle is taken hold of anywhere in it. */
@Composable
private fun Hour(
    shown: RadarStripShown,
    at: () -> Long,
    format: WeatherFormat,
    onPick: (Long) -> Unit,
    modifier: Modifier,
) {
    val hour = shown.hour
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val said =
        shown.time?.let { time ->
            val ago = stringResource(R.string.radar_ago, shown.minutesAgo)
            buildAnnotatedString {
                withStyle(SpanStyle(color = ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)) { append(format.clock(time)) }
                append("  ")
                append(ago)
            }
        }
    Column(
        modifier
            .heightIn(min = Touch)
            .then(if (hour == null) Modifier else Modifier.handle(hour, at, format, onPick))
            .padding(horizontal = HandleInset),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            said ?: buildAnnotatedString {},
            Modifier.testTag("map-radar-time"),
            color = muted,
            style = MaterialTheme.typography.bodySmall.figures(),
        )
        if (hour != null) Track(hour, at)
    }
}

/** What moves the handle: a finger anywhere on it, the arrow keys, and a screen reader, which hears the time. */
@Composable
private fun Modifier.handle(
    hour: RadarHour,
    at: () -> Long,
    format: WeatherFormat,
    onPick: (Long) -> Unit,
): Modifier {
    val label = stringResource(R.string.radar_at)
    val time = format.clock(hour.says)
    val now by rememberUpdatedState(hour)
    val pick by rememberUpdatedState(onPick)
    var focused by remember { mutableStateOf(false) }
    val steps = ((hour.to - hour.from) / EVERY_MS).toInt()
    val step = ((hour.says - hour.from) / EVERY_MS).toInt()

    fun to(next: Int): Boolean {
        val wished = next.coerceIn(0, ((now.to - now.from) / EVERY_MS).toInt())
        pick(now.from + wished * EVERY_MS)
        return true
    }
    return this
        .testTag("map-radar-at")
        .semantics {
            contentDescription = label
            stateDescription = time
            progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 0f..steps.toFloat(), (steps - 1).coerceAtLeast(0))
            setProgress {
                val wished = it.roundToInt()
                // A screen reader moves by a twentieth where there are few steps, which would round back to where the handle is.
                to(if (wished == step) step + sign(it - step).toInt() else wished)
            }
        }.onKeyEvent {
            if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
            val here = ((at() - now.from) / EVERY_MS.toDouble()).roundToInt()
            when (it.key) {
                Key.DirectionLeft -> to(here - 1)
                Key.DirectionRight -> to(here + 1)
                else -> false
            }
        }.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
        .focusable()
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var last = -1

                fun follow(x: Float) {
                    val inset = HandleInset.toPx() + Dot.toPx() / 2
                    val share = ((x - inset) / (size.width - 2 * inset)).coerceIn(0f, 1f)
                    val wished = (share * ((now.to - now.from) / EVERY_MS)).roundToInt()
                    if (wished == last) return
                    last = wished
                    to(wished)
                }
                follow(down.position.x)
                drag(down.id) {
                    it.consume()
                    follow(it.position.x)
                }
            }
        }
}

/** The line and its dot. Where it is is read here, as it is drawn: nothing is composed while it glides. */
@Composable
private fun Track(
    hour: RadarHour,
    at: () -> Long,
) {
    val gone = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(Dot)) {
        val dot = Dot.toPx()
        val line = Line.toPx()
        val share = ((at() - hour.from).toFloat() / (hour.to - hour.from)).coerceIn(0f, 1f)
        val x = dot / 2 + (size.width - dot) * share
        val top = (size.height - line) / 2
        drawRoundRect(rest, Offset(0f, top), Size(size.width, line), CornerRadius(line / 2))
        drawRoundRect(gone, Offset(0f, top), Size(x, line), CornerRadius(line / 2))
        drawCircle(gone, dot / 2, Offset(x, size.height / 2))
    }
}

/** A colour of the key as it looks on the map, over what it lies on there. */
@Composable
private fun KeyWord(
    of: KeyColour,
    photo: Boolean,
) {
    val ground = if (photo) PhotoGround else LightGround
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        val shape = RoundedCornerShape(3.dp)
        Box(
            Modifier
                .size(12.dp)
                .clip(shape)
                .background(ground)
                .background(of.colour)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        )
        Text(
            stringResource(of.words),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
