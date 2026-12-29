package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.TrimEnds
import no.turlink.app.trips.TrimNumbers
import no.turlink.app.trips.TrimProblem
import no.turlink.app.trips.TrimProfile
import no.turlink.app.trips.TrimReason
import no.turlink.app.trips.TrimSubject
import no.turlink.app.trips.Trimming
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular
import kotlin.math.roundToInt
import kotlin.math.sign

/** What the trimmer's buttons and handles do. */
internal class TrimActions(
    val onMove: (TrimEnds.End, Int) -> Unit,
    val onCancel: () -> Unit,
    val onAsk: (Boolean) -> Unit,
    val onSave: () -> Unit,
    val onRetry: () -> Unit,
)

/** A handle is as wide as a finger. The profile stands that far in from each side, so that a handle's inner edge is exactly its end. */
private val HandleWidth = 48.dp
private val TrackHeight = 64.dp

/**
 * The trimmer (`map-trim`, map-screen R44), in the place of the review's controller: what is kept, the profile with a handle at each end,
 * a step back and on for each, what each end loses, and Cancel and Save. It cuts nothing itself. [scrolls] is the height that all but the
 * buttons may take: on a low screen the rest is scrolled to.
 */
@Composable
internal fun TrimPanel(
    trimming: Trimming,
    languageTag: String,
    scrolls: Dp,
    actions: TrimActions,
    modifier: Modifier = Modifier,
) {
    val subject = trimming.subject ?: return
    val style = NumbersFormat.style(languageTag)
    val label = stringResource(R.string.trim_label)
    Pane(modifier = modifier.fillMaxWidth().testTag("map-trim")) {
        Column(Modifier.padding(horizontal = SheetInset, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(
                Modifier
                    .heightIn(max = scrolls)
                    .verticalScroll(rememberScrollState())
                    .semantics { contentDescription = label }
                    .testTag("trim"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Kept(trimming, style)
                TrimStrip(trimming, subject, style, actions.onMove)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TrimEnds.End.entries.forEach { end ->
                        EndSteps(end, trimming, subject, style, actions.onMove, Modifier.weight(1f))
                    }
                }
            }
            Column {
                Unfolding(trimming.problem) {
                    Text(
                        stringResource(if (it == TrimProblem.UNKNOWN) R.string.trim_unknown else R.string.trim_refused),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier =
                            Modifier
                                .padding(bottom = 10.dp)
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                                .testTag("map-trim-problem"),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FramedButton(
                        onClick = actions.onCancel,
                        enabled = !trimming.busy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("map-trim-cancel"),
                    ) { Text(stringResource(R.string.trim_cancel)) }
                    if (trimming.problem == TrimProblem.UNKNOWN) {
                        MainButton(
                            onClick = actions.onRetry,
                            enabled = !trimming.busy,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("map-trim-retry"),
                        ) { Text(stringResource(R.string.trim_retry)) }
                    } else {
                        MainButton(
                            onClick = { actions.onAsk(true) },
                            enabled = trimming.maySave,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("map-trim-save"),
                        ) { Text(stringResource(R.string.trim_save)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Kept(
    trimming: Trimming,
    style: NumbersFormat.Style,
) {
    val kept = trimming.measured?.second?.kept
    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text(stringResource(R.string.trim_kept), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(
                Triple(R.string.trim_distance, "distance", kept?.let { NumbersFormat.distanceKm(it.distanceM, style) }),
                Triple(R.string.trim_time, "time", kept?.durationS?.let(::clock)),
                Triple(R.string.trim_ascent, "ascent", kept?.let { NumbersFormat.metres(it.ascentM, style) }),
            ).forEach { (name, tag, text) ->
                Column {
                    Text(stringResource(name), style = MaterialTheme.typography.bodySmall, color = muted)
                    Text(
                        tabular(text ?: NumbersFormat.NONE),
                        style = MaterialTheme.typography.titleMedium.figures(),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("trim-kept-$tag"),
                    )
                }
            }
        }
    }
}

private fun clock(seconds: Double) = NumbersFormat.runningTime((seconds * 1000).toLong())

/**
 * The profile over the slider with what is cut shaded, and the two handles. Each handle lies outside its end (the start's before it, the
 * end's after it), so the two never cover each other. The strip itself reads the finger: a handle that moves under it is not what is asked
 * where it is.
 */
@Composable
private fun TrimStrip(
    trimming: Trimming,
    subject: TrimSubject,
    style: NumbersFormat.Style,
    onMove: (TrimEnds.End, Int) -> Unit,
) {
    val from = subject.axis.share(trimming.ends.at(TrimEnds.End.FROM, subject.last)).toFloat()
    val to = subject.axis.share(trimming.ends.at(TrimEnds.End.TO, subject.last)).toFloat()
    val shares by rememberUpdatedState(from to to)
    val move by rememberUpdatedState(onMove)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(TrackHeight).pointerInput(subject) {
            val handle = HandleWidth.toPx()
            val width = size.width - 2 * handle
            awaitEachGesture {
                val down = awaitFirstDown()
                val x = down.position.x - handle
                val end =
                    when {
                        width <= 0 -> null
                        x in shares.first * width - handle..shares.first * width -> TrimEnds.End.FROM
                        x in shares.second * width..shares.second * width + handle -> TrimEnds.End.TO
                        else -> null
                    } ?: return@awaitEachGesture
                // How far from its end the finger took the handle: it is kept, so that nothing jumps.
                val held = x - (if (end == TrimEnds.End.FROM) shares.first else shares.second) * width

                fun to(at: Float) = move(end, subject.axis.nearest(((at - handle - held) / width).coerceIn(0f, 1f).toDouble()))
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
                to(drag.position.x)
                horizontalDrag(drag.id) {
                    it.consume()
                    to(it.position.x)
                }
            }
        },
    ) {
        val width = maxWidth - HandleWidth * 2
        TrimGraph(subject.profile, from, to, Modifier.padding(horizontal = HandleWidth))
        TrimEnds.End.entries.forEach { end ->
            val share = if (end == TrimEnds.End.FROM) from else to
            Handle(end, trimming, subject, share, style, onMove) {
                val x = width.toPx() * share + if (end == TrimEnds.End.FROM) 0f else HandleWidth.toPx()
                IntOffset(x.roundToInt(), 0)
            }
        }
    }
}

@Composable
private fun TrimGraph(
    profile: TrimProfile,
    from: Float,
    to: Float,
    modifier: Modifier,
) {
    val line = MaterialTheme.colorScheme.primary
    val shade = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    val edge = MaterialTheme.colorScheme.outlineVariant
    val name =
        when (profile.of) {
            TrimProfile.Of.SPEED -> stringResource(R.string.trim_profile_speed)
            TrimProfile.Of.HEIGHT -> stringResource(R.string.trim_profile_height)
            TrimProfile.Of.NONE -> null
        }
    Canvas(
        modifier
            .fillMaxSize()
            .then(
                if (name ==
                    null
                ) {
                    Modifier
                } else {
                    Modifier.semantics { contentDescription = name }
                },
            ).testTag("trim-profile"),
    ) {
        profile.runs.forEach { run ->
            val path = Path()
            run.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(x * size.width, y * size.height) else path.lineTo(x * size.width, y * size.height)
            }
            val area =
                Path().apply {
                    addPath(path)
                    lineTo(run.last().first * size.width, size.height)
                    lineTo(run.first().first * size.width, size.height)
                    close()
                }
            drawPath(area, line, alpha = 0.2f)
            drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawLine(edge, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        listOf(0f to from, to to 1f).forEach { (start, end) -> cut(start, end, listOf(shade, edge.copy(alpha = 0.4f))) }
    }
}

private fun DrawScope.cut(
    from: Float,
    to: Float,
    colours: List<Color>,
) = colours.forEach { drawRect(it, Offset(from * size.width, 0f), Size((to - from) * size.width, size.height)) }

/** A grip on the handle's inner side, as high as the profile, with a mark in it. */
@Composable
private fun Handle(
    end: TrimEnds.End,
    trimming: Trimming,
    subject: TrimSubject,
    share: Float,
    style: NumbersFormat.Style,
    onMove: (TrimEnds.End, Int) -> Unit,
    place: Density.() -> IntOffset,
) {
    val first = end == TrimEnds.End.FROM
    val name = stringResource(if (first) R.string.trim_from_handle else R.string.trim_to_handle)
    val alongM = trimming.measured?.second?.let { it.lostStart.distanceM + if (first) 0.0 else it.kept.distanceM }
    val reading = alongM?.let { stringResource(R.string.trim_at, NumbersFormat.distanceKm(it, style)) }
    val grip = MaterialTheme.colorScheme.primary
    val mark = MaterialTheme.colorScheme.onPrimary
    val now = trimming.ends.at(end, subject.last)
    Canvas(
        Modifier
            .offset(place)
            .size(HandleWidth, TrackHeight)
            .semantics {
                contentDescription = name
                reading?.let { stateDescription = it }
                progressBarRangeInfo = ProgressBarRangeInfo(share, 0f..1f)
                setProgress { asked ->
                    val next = subject.axis.nearest(asked.coerceIn(0f, 1f).toDouble())
                    // A screen reader's own step can be shorter than the way to the next fix: it must still move one.
                    val index = if (next == now) now + sign(asked - share).toInt() else next
                    onMove(end, index)
                    index != now
                }
            }.testTag("trim-handle-${if (first) "from" else "to"}"),
    ) {
        val bar = 14.dp.toPx()
        val left = if (first) size.width - bar else 0f
        drawRoundRect(
            grip,
            Offset(left, 0f),
            Size(bar, size.height),
            CornerRadius(4.dp.toPx()),
        )
        val middle = left + bar / 2
        val half = 9.dp.toPx()
        drawLine(mark, Offset(middle, center.y - half), Offset(middle, center.y + half), 2.dp.toPx(), StrokeCap.Round)
    }
}

/** "Start" or "Slutt": minus and plus, a fix for each press, and what that end loses. */
@Composable
private fun EndSteps(
    end: TrimEnds.End,
    trimming: Trimming,
    subject: TrimSubject,
    style: NumbersFormat.Style,
    onMove: (TrimEnds.End, Int) -> Unit,
    modifier: Modifier,
) {
    val first = end == TrimEnds.End.FROM
    val part = if (first) "from" else "to"
    val now = trimming.ends.at(end, subject.last)
    val limits = trimming.ends.limits(end, subject.last)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (first) R.string.trim_from else R.string.trim_to),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Step(
                R.drawable.ic_web_minus,
                if (first) R.string.trim_from_back else R.string.trim_to_back,
                "trim-$part-back",
                now > limits.first,
            ) {
                onMove(end, now - 1)
            }
            Step(
                R.drawable.ic_web_plus,
                if (first) R.string.trim_from_on else R.string.trim_to_on,
                "trim-$part-on",
                now < limits.last,
            ) { onMove(end, now + 1) }
        }
        Text(
            endLoss(end, trimming, style),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("trim-lost-$part"),
        )
    }
}

@Composable
private fun Step(
    @DrawableRes sign: Int,
    name: Int,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val spoken = stringResource(name)
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .width(48.dp)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = spoken }
                .testTag(tag),
    ) { WebIcon(sign) }
}

/** What [end] loses, in one line; a number the track does not have is left out. */
@Composable
private fun endLoss(
    end: TrimEnds.End,
    trimming: Trimming,
    style: NumbersFormat.Style,
): String {
    if ((if (end == TrimEnds.End.FROM) trimming.ends.from else trimming.ends.to) == null) return stringResource(R.string.trim_nothing)
    val numbers = trimming.measured?.second?.let { if (end == TrimEnds.End.FROM) it.lostStart else it.lostEnd } ?: return NumbersFormat.NONE
    return stringResource(R.string.trim_lost, figures(numbers, style))
}

/** A no-break space stands before each dot: a line that wraps never begins with one. */
private fun figures(
    numbers: TrimNumbers,
    style: NumbersFormat.Style,
) = listOfNotNull(
    NumbersFormat.distanceKm(numbers.distanceM, style),
    numbers.durationS?.let(::clock),
    numbers.ascentM?.let { NumbersFormat.metres(it, style) },
).joinToString("\u00a0· ")

/** The question before the cut (`map-trim-confirm`): what goes, that it cannot be undone, and what this phone keeps. */
@Composable
internal fun TrimConfirmDialog(
    trimming: Trimming,
    languageTag: String,
    actions: TrimActions,
) {
    val style = NumbersFormat.style(languageTag)
    AppDialog(
        tag = "map-trim-confirm",
        title = stringResource(R.string.trim_confirm_title),
        onDismiss = { actions.onAsk(false) },
        answers = {
            DialogAnswer(stringResource(R.string.trim_confirm_yes), "map-trim-confirm-yes", actions.onSave, main = true, danger = true)
            DialogAnswer(stringResource(R.string.trim_cancel), "map-trim-confirm-no", { actions.onAsk(false) })
        },
    ) {
        TrimEnds.End.entries.forEach { end ->
            val first = end == TrimEnds.End.FROM
            if ((if (first) trimming.ends.from else trimming.ends.to) != null) {
                Text(stringResource(if (first) R.string.trim_from else R.string.trim_to), fontWeight = FontWeight.Bold)
                Text(endLoss(end, trimming, style))
            }
        }
        Text(stringResource(R.string.trim_confirm))
        if (trimming.keptHere) Text(stringResource(R.string.trim_kept_here), modifier = Modifier.testTag("map-trim-kept-here"))
    }
}

/** The offer after a walk that ends in a drive or a long standstill (R45). */
data class TrimOffer(
    val uuid: String,
    val reason: TrimReason,
)
