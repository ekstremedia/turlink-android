package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.map.Badge
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular

/** From this width the bar stands in the header and the finder beside the map, as on the web (an iPad mini on its end). */
internal const val WIDE_FROM_DP = 744

/** Under this height a narrower screen is a phone on its side, whose bar is lower. */
private const val SIDE_UNDER_DP = 480

/** How the bar of the three actions, and of the walk, is drawn on a screen of this size (the web's "one bar"). */
internal data class BarForm(
    /** In the header, between the brand and the position; else docked under the map. */
    val inHeader: Boolean,
    /** The words beside the icons: on a phone on its side, and in the header from 800 dp. */
    val beside: Boolean,
    /** Words alone: in a narrow header. */
    val wordsOnly: Boolean,
    /** How high its buttons are. */
    val button: Dp,
    /** How high the docked bar is, without the phone's inset. */
    val height: Dp,
    /** How wide it is in the header. */
    val width: Dp,
) {
    /** How high the docked bar of a followed route is (R27): its two halves have a line more than the actions. */
    val pair: Dp get() = if (height < 64.dp) height else 68.dp

    companion object {
        fun of(
            widthDp: Int,
            heightDp: Int,
        ): BarForm {
            val inHeader = widthDp >= WIDE_FROM_DP
            val side = !inHeader && heightDp < SIDE_UNDER_DP
            return BarForm(
                inHeader = inHeader,
                beside = side || (inHeader && widthDp >= 800),
                wordsOnly = inHeader && widthDp < 800,
                button = if (side || inHeader) 44.dp else 48.dp,
                height = if (side) 52.dp else 64.dp,
                width =
                    when {
                        widthDp >= 1100 -> 412.dp
                        widthDp >= 800 -> 394.dp
                        else -> 358.dp
                    },
            )
        }
    }
}

/** The largest text at which Record takes its own width, with its mark beside the words. */
private const val NATURAL_RECORD_UP_TO = 1.3f

/** Find routes, Record trip and Draw route (`map-dock`), the icon over its word. */
@Composable
internal fun Dock(
    form: BarForm,
    /** Trips shared with the account and not yet seen (`map-find-badge`). */
    sharedTrips: Int,
    onFind: () -> Unit,
    onRecord: () -> Unit,
    onDraw: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .testTag("map-dock")
                .fillMaxWidth()
                .heightIn(min = form.height)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DockText(form, stringResource(R.string.nav_find), R.drawable.ic_web_search, "map-find", Modifier.weight(1f), onFind, sharedTrips)
        // As wide as its words on one line, as the site's is, and the two beside it share the rest. With large text that would
        // leave them too narrow for their own words, so there the three share by weight.
        val large = LocalDensity.current.fontScale > NATURAL_RECORD_UP_TO
        RecordButton(
            "map-record",
            onRecord,
            if (large) Modifier.weight(1.4f) else Modifier.widthIn(min = 132.dp, max = 164.dp),
            form.button,
        )
        DockText(form, stringResource(R.string.map_dock_draw), R.drawable.ic_web_pencil, "map-draw", Modifier.weight(1f), onDraw)
    }
}

/** Record trip: the same button in the bar and in a review's controller. */
@Composable
internal fun RecordButton(
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
) {
    Box(
        modifier =
            modifier
                .heightIn(min = height)
                .clip(ButtonShape)
                .background(MapColours.RecordFill)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        // With large text the mark stands over the words, as the two beside it have theirs: at their side it would break a word.
        if (LocalDensity.current.fontScale > NATURAL_RECORD_UP_TO) {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                RecordMark()
                RecordWords()
            }
        } else {
            Row(
                Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RecordMark()
                RecordWords(Modifier.weight(1f, fill = false))
            }
        }
    }
}

@Composable
private fun RecordMark() = WebIcon(R.drawable.ic_record_mark, tint = MapColours.RecordText, size = 18.dp)

@Composable
private fun RecordWords(modifier: Modifier = Modifier) =
    WordsText(
        stringResource(R.string.map_record_start),
        MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
        modifier,
        MapColours.RecordText,
    )

@Composable
private fun DockText(
    form: BarForm,
    label: String,
    @DrawableRes icon: Int,
    tag: String,
    modifier: Modifier,
    onClick: () -> Unit,
    count: Int = 0,
) {
    val counted = Badge.text(count)
    val spoken = if (counted != null) stringResource(R.string.map_menu_badge, count) else null
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Box(modifier) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = form.button)
                    .clip(ButtonShape)
                    .clickable(role = Role.Button, onClick = onClick)
                    .semantics { if (spoken != null) stateDescription = spoken }
                    .testTag(tag),
            contentAlignment = Alignment.Center,
        ) {
            // The web's: the icon in the accent over its word, or beside it where the bar is low.
            val mark: @Composable () -> Unit = { WebIcon(icon, tint = MaterialTheme.colorScheme.secondary, size = 21.dp) }
            when {
                form.wordsOnly -> WordsText(label, style, Modifier.padding(horizontal = 4.dp))
                form.beside ->
                    Row(
                        Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        mark()
                        WordsText(label, style, Modifier.weight(1f, fill = false))
                    }
                else ->
                    Column(
                        Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        mark()
                        WordsText(label, style)
                    }
            }
        }
        if (counted != null) CountBadge(counted, "map-find-badge", Modifier.align(Alignment.TopEnd))
    }
}

/** A count on a button: a number to the eye; the button itself says "{count} waiting" to a screen reader. */
@Composable
internal fun CountBadge(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onError,
        modifier =
            modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.error)
                .padding(horizontal = 6.dp, vertical = 1.dp)
                .testTag(tag),
    )
}

/** One number of the walk: its label over it. */
private data class WalkFigure(
    val label: String,
    val value: AnnotatedString,
    val tag: String,
)

/** The smallest share of their size the walk's numbers are written in before they get a line of their own. */
private const val SMALLEST_NUMBERS = 0.75f

private val FigureGap = 12.dp

/**
 * The walk in the bar (`map-controller`), in the actions' place: the dot that says how it stands, time, distance and ascent, then Pause
 * (Continue while paused) and Finish (R13). A number never makes the row wider: the type is as large as there is room for, and with very
 * large text the numbers get a line of their own over the buttons. Height and the profile are the finish dialog's.
 */
@Composable
internal fun WalkBar(
    form: BarForm,
    status: WalkStatus,
    numbers: NumbersFormat.Text,
    onPause: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val paused = status == WalkStatus.PAUSED
    val words = stringResource(status.words)
    val label = MaterialTheme.typography.labelSmall
    val value =
        MaterialTheme.typography.titleMedium
            .figures()
            .copy(fontSize = if (form.inHeader) 17.sp else 19.sp, fontWeight = FontWeight.Bold)
    val figures =
        listOf(
            WalkFigure(if (paused) words else stringResource(R.string.map_numbers_time), tabular(numbers.time), "map-time"),
            WalkFigure(stringResource(R.string.map_numbers_distance), tabular(numbers.distance), "map-distance"),
            WalkFigure(stringResource(R.string.map_numbers_ascent), tabular(numbers.ascent), "map-ascent"),
        )
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.testTag("map-controller").fillMaxWidth().heightIn(min = form.height), Alignment.Center) {
        val wide =
            figures.sumOf {
                maxOf(measurer.measure(it.label, label).size.width, measurer.measure(it.value, value).size.width)
            }
        val density = LocalDensity.current
        val gaps = with(density) { (FigureGap * (figures.size - 1)).roundToPx() }
        // Beside them: the edges, the dot and its gap, and the two buttons with theirs.
        val room = constraints.maxWidth - with(density) { (16.dp + 20.dp + form.button * 2 + 16.dp).roundToPx() } - gaps
        val waiting = status == WalkStatus.WAITING
        val stacked = !waiting && room < wide * SMALLEST_NUMBERS
        val free = if (stacked) room + with(density) { (form.button * 2 + 16.dp).roundToPx() } else room
        val share = if (free < wide) maxOf(free, 0).toFloat() / wide else 1f

        val dot: @Composable () -> Unit = {
            // While numbers show, the status is the dot's to say: a screen reader is told when it changes.
            val said =
                if (waiting) {
                    Modifier
                } else {
                    Modifier
                        .semantics {
                            contentDescription = words
                            stateDescription = words
                            liveRegion = LiveRegionMode.Polite
                        }.testTag("map-status")
                }
            // The web's `.map-dot`: a plain dot, red, the accent's while paused, an empty ring while waiting.
            val colour =
                when (status) {
                    WalkStatus.RECORDING -> MaterialTheme.colorScheme.error
                    WalkStatus.PAUSED -> MaterialTheme.colorScheme.secondary
                    WalkStatus.WAITING -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            val drawn =
                if (status == WalkStatus.WAITING) {
                    Modifier.border(2.dp, colour, CircleShape)
                } else {
                    Modifier.background(colour, CircleShape)
                }
            Box(said.size(10.dp).then(drawn))
        }
        val read: @Composable (Modifier) -> Unit = { place ->
            Box(place.testTag("map-numbers"), contentAlignment = Alignment.CenterStart) {
                if (waiting) {
                    Text(
                        words,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("map-status"),
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(FigureGap)) {
                        figures.forEach { Numbered(it, label.scaled(share), value.scaled(share)) }
                    }
                }
            }
        }
        val buttons: @Composable () -> Unit = {
            PauseButton(form.button, paused, words, onPause)
            FinishButton(form.button, onFinish)
        }
        val edges = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
        if (stacked) {
            Column(edges, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    dot()
                    read(Modifier.weight(1f))
                }
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
            }
        } else {
            Row(edges, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dot()
                read(Modifier.weight(1f).padding(start = 2.dp))
                buttons()
            }
        }
    }
}

private fun TextStyle.scaled(share: Float): TextStyle =
    if (share < 1f) copy(fontSize = fontSize * share * 0.98f, lineHeight = lineHeight * share) else this

/** The walk's numbers are never animated (R43): they change where they stand. */
@Composable
private fun Numbered(
    figure: WalkFigure,
    label: TextStyle,
    value: TextStyle,
) {
    Column {
        Text(figure.label, style = label, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        Text(figure.value, style = value, maxLines = 1, softWrap = false, modifier = Modifier.testTag(figure.tag))
    }
}

/** The web's pause: an outline with a solid mark. */
@Composable
private fun PauseButton(
    size: Dp,
    paused: Boolean,
    walk: String,
    onPause: () -> Unit,
) {
    val name = stringResource(if (paused) R.string.map_pause_continue else R.string.map_pause_pause)
    Box(
        Modifier
            .size(size)
            .clip(ButtonShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, ButtonShape)
            .clickable(role = Role.Button, onClick = onPause)
            .semantics {
                contentDescription = name
                stateDescription = walk
            }.testTag("map-pause"),
        contentAlignment = Alignment.Center,
    ) { WebIcon(if (paused) R.drawable.ic_web_play else R.drawable.ic_web_pause, size = 18.dp) }
}

/** The web's Stop: the red of recording with a white square. */
@Composable
private fun FinishButton(
    size: Dp,
    onFinish: () -> Unit,
) {
    val name = stringResource(R.string.map_finish_open)
    Box(
        Modifier
            .size(size)
            .clip(ButtonShape)
            .background(MapColours.Recording)
            .clickable(role = Role.Button, onClick = onFinish)
            .semantics { contentDescription = name }
            .testTag("map-finish"),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(14.dp).clip(RoundedCornerShape(2.dp)).background(Color.White)) }
}
