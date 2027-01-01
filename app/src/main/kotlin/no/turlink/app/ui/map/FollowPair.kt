package no.turlink.app.ui.map

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.FollowText
import no.turlink.app.follow.OneWay
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.SharingState
import no.turlink.app.trips.DrawnRoute
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.social.sharingWords
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.breaksAtHyphens
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular
import no.turlink.app.ui.theme.wordsAtEnd

/** The walk's colour in a drawing on a pane: its line's on the map, with enough of the text's in it to read on either theme. */
@Composable
internal fun walkInk(): Color = lerp(MaterialTheme.colorScheme.onSurface, MapColours.Walk, 0.72f)

/** Which half of the bar of a followed route has its sheet open (R27). */
enum class PairHalf { ROUTE, WALK }

/** What the route's half of the bar says (R27): beside its name, or in its place once a goal has the line under it. */
internal data class RouteHalf(
    val name: String,
    val value: String,
    /** The nearest point of the route from where the person is, in degrees clockwise from north, where the value says how far away it is. */
    val points: Float? = null,
) {
    companion object {
        /** [name] is what the route goes by; [text] reads a string of the app's. */
        fun of(
            state: FollowState,
            name: String,
            walking: Boolean,
            here: LonLatPoint?,
            style: NumbersFormat.Style,
            text: (Int, List<String>) -> String,
        ): RouteHalf {
            val said = FollowText.of(state, walking, style)
            val nearest = state.seen?.nearest
            return RouteHalf(
                name = if (said.toGoal) text(R.string.map_follow_on_route, emptyList()) else name,
                value = text(said.words, said.args),
                points = if (said.points && here != null && nearest != null) DrawnRoute.bearingTo(here, nearest).toFloat() else null,
            )
        }
    }
}

/** What the walk's half and its sheet show of the walk. */
internal data class WalkHalf(
    val status: WalkStatus,
    val text: NumbersFormat.Text,
    val profile: Numbers.Profile,
)

/** What the route's sheet can be asked for. */
internal class RouteSheetActions(
    val onMinimize: () -> Unit,
    val onAim: (Guide.Goal?) -> Unit,
    val onTell: (Boolean) -> Unit,
    val onWhole: () -> Unit,
    val onStop: () -> Unit,
    val onAbout: () -> Unit,
)

/** What the walk's sheet can be asked for. */
internal class WalkSheetActions(
    val onMinimize: () -> Unit,
    val onPause: () -> Unit,
    val onFinish: () -> Unit,
    val onShare: () -> Unit,
    val onUnshare: () -> Unit,
)

// ----------------------------------------------------------------------------------------------------------------------
// The bar

/** How much wider the walk's half is than the route's: it always has two numbers. */
private const val WALK_SHARE = 1.16f

/**
 * The bar while a route is followed (`map-pair`, R27), in the place of the actions and of the walk's own bar: two halves, each a button with
 * a small sign drawn as its line is on the map, so that the bar is the legend too. The left half is the route (`map-pair-route`), the right
 * one the walk (`map-pair-walk`), or Record trip before there is one. A press on a half opens its sheet, and the same press closes it.
 *
 * A long name is cut, a number never ([FittedValue]). In a header the name stands before the value, and on a phone over it.
 */
@Composable
internal fun FollowPair(
    form: BarForm,
    route: RouteHalf,
    walk: WalkHalf?,
    /** How the walk is shared, for the sign beside its name. */
    shared: SharePhase,
    open: PairHalf?,
    /** How the map is turned, read as it is drawn: the arrow points on the map, and the map turns many times a second. */
    bearing: () -> Double,
    onPress: (PairHalf) -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier
            .testTag("map-pair")
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .heightIn(min = if (form.inHeader) 44.dp else form.pair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Half(form, PairHalf.ROUTE, open, onPress, "map-pair-route", Modifier.weight(1f)) {
            HalfText(form, MapColours.Follow, SignRoute, route.name, route.value, "map-follow-state") {
                if (route.points != null) NearestArrow(route.points, bearing)
            }
        }
        // Record trip and the walk's half have the same place and trade it, so that the route's half stands still.
        Box(Modifier.weight(WALK_SHARE).fillMaxHeight()) {
            MotionPane(walk == null, Motion.fade(), Motion.fadeAway(), Modifier.align(Alignment.Center), leavesUnder = true) {
                RecordButton(
                    "map-record",
                    onRecord,
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = if (form.inHeader) 0.dp else 16.dp, top = 4.dp, bottom = 4.dp),
                    form.button,
                )
            }
            MotionPane(walk, Motion.fade(), Motion.fadeAway(), Modifier.fillMaxSize(), leavesUnder = true) { mine ->
                val name = stringResource(if (mine.status == WalkStatus.PAUSED) mine.status.words else R.string.map_walk_mine)
                val value =
                    if (mine.status == WalkStatus.WAITING) {
                        stringResource(mine.status.words)
                    } else {
                        "${mine.text.time} · ${mine.text.distance}"
                    }
                Half(
                    form,
                    PairHalf.WALK,
                    open,
                    onPress,
                    "map-pair-walk",
                    Modifier.fillMaxSize().drawBehind { drawRect(line, size = Size(1.dp.toPx(), size.height)) },
                ) {
                    HalfText(form, MapColours.Walk, SignWalk, name, value, "map-pair-numbers", shared = shared)
                }
            }
        }
    }
}

/** One half: the whole of it is the button. While its sheet is open it has the chosen ground and a line in the accent towards the sheet. */
@Composable
private fun Half(
    form: BarForm,
    half: PairHalf,
    open: PairHalf?,
    onPress: (PairHalf) -> Unit,
    tag: String,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val chosen = open == half
    val share by animateFloatAsState(if (chosen) 1f else 0f, Motion.small(), label = "a half that is open")
    val ground = LocalLook.current.selected
    val accent = MaterialTheme.colorScheme.secondary
    val inHeader = form.inHeader
    Box(
        modifier
            .fillMaxHeight()
            .then(if (inHeader) Modifier.clip(RoundedCornerShape(10.dp)) else Modifier)
            .drawBehind {
                drawRect(ground, alpha = share)
                if (!inHeader) drawRect(accent, size = Size(size.width, 3.dp.toPx()), alpha = share)
            }.clickable(role = Role.Button) { onPress(half) }
            .semantics(mergeDescendants = true) {
                val act = {
                    onPress(half)
                    true
                }
                if (chosen) collapse(action = act) else expand(action = act)
            }.testTag(tag)
            .padding(start = if (inHeader) 10.dp else 16.dp, end = if (inHeader) 6.dp else 8.dp, top = form.overHalf(), bottom = HalfLeast),
        // On a phone both halves begin at the same height, also where the value of one takes two lines.
        contentAlignment = if (inHeader) Alignment.CenterStart else Alignment.TopStart,
    ) { content() }
}

/** What a half of the bar has over its name: what is left of the bar's height by a name and a value of one line each, in the middle. */
@Composable
private fun BarForm.overHalf(): Dp {
    if (inHeader) return HalfLeast
    val lines =
        with(LocalDensity.current) {
            MaterialTheme.typography.bodySmall.lineHeight
                .toDp() +
                MaterialTheme.typography.titleMedium.lineHeight
                    .toDp()
        }
    return maxOf(HalfLeast, (pair - lines - BetweenLines) / 2)
}

private val HalfLeast = 6.dp

/** Between a half's name and its value. */
private val BetweenLines = 3.dp

private val SignRoute = 9.dp
private val SignWalk = 4.dp

/** A half's sign with its name, and what it says: over each other, or side by side in a header. */
@Composable
private fun HalfText(
    form: BarForm,
    colour: Color,
    sign: Dp,
    name: String,
    value: String,
    tag: String,
    shared: SharePhase = SharePhase.OFF,
    before: @Composable () -> Unit = {},
) {
    val names: @Composable (Modifier) -> Unit = { place ->
        Row(place, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineSign(colour, sign)
            Text(
                name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (shared != SharePhase.OFF) {
                val words = stringResource(sharingWords(shared))
                Box(Modifier.semantics { contentDescription = words }) {
                    WebIcon(R.drawable.ic_web_users, tint = MaterialTheme.colorScheme.secondary, size = 14.dp)
                }
            }
        }
    }
    val values: @Composable (Modifier) -> Unit = { place ->
        Row(place, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            before()
            FittedValue(value, if (form.inHeader) 15.sp else 17.sp, Modifier.weight(1f, fill = false).testTag(tag))
        }
    }
    if (form.inHeader) {
        HeaderHalf(if (shared == SharePhase.OFF) SignWidth else SignWidth + 30.dp, names, values)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(BetweenLines)) {
            names(Modifier)
            values(Modifier)
        }
    }
}

/** With less room than this a name that has to be cut says nothing: the sign alone stands for it. */
private val NameLeast = 72.dp

/** In a header the value is laid out first, and the name has what that leaves of the room: the [sign] always, and as much as says something. */
@Composable
private fun HeaderHalf(
    sign: Dp,
    names: @Composable (Modifier) -> Unit,
    values: @Composable (Modifier) -> Unit,
) = Layout({
    names(Modifier.clipToBounds())
    values(Modifier)
}) { measurables, constraints ->
    val gap = 9.dp.roundToPx()
    val least = sign.roundToPx()
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val value = measurables[1].measure(loose.copy(maxWidth = (constraints.maxWidth - least - gap).coerceAtLeast(0)))
    val room = (constraints.maxWidth - value.width - gap).coerceAtLeast(0)
    val whole = measurables[0].maxIntrinsicWidth(constraints.maxHeight) <= room
    val name = measurables[0].measure(loose.copy(maxWidth = if (whole || room >= NameLeast.roundToPx()) room else least))
    val height = maxOf(name.height, value.height, constraints.minHeight)
    layout(name.width + gap + value.width, height) {
        name.placeRelative(0, (height - name.height) / 2)
        value.placeRelative(name.width + gap, (height - value.height) / 2)
    }
}

/** How long a half's sign is. */
private val SignWidth = 23.dp

/** A half's line as it is on the map, in small: its colour and how wide it is, with the casing's edge round it. */
@Composable
private fun LineSign(
    colour: Color,
    thick: Dp,
) = Canvas(Modifier.size(width = SignWidth, height = 12.dp)) {
    val edge = 1.5.dp.toPx()
    val high = thick.toPx()
    val top = (size.height - high) / 2
    val round = { extra: Float -> CornerRadius(high / 2 + extra) }
    drawRoundRect(Color.White, Offset(0f, top - edge), Size(size.width, high + 2 * edge), round(edge))
    drawRoundRect(colour, Offset(edge, top), Size(size.width - 2 * edge, high), round(0f))
}

/** Turns the short way round to what it is given: past north it goes on, and not back all the way. */
private class Turning {
    private var at = 0f

    fun to(next: Float): Float {
        at += (((next - at + HALF_TURN) % TURN) + TURN) % TURN - HALF_TURN
        return at
    }

    private companion object {
        const val TURN = 360f
        const val HALF_TURN = 180f
    }
}

/** Points to the nearest place of the route, on the map as it is turned. */
@Composable
private fun NearestArrow(
    degrees: Float,
    bearing: () -> Double,
) {
    val turning = remember { Turning() }
    val to by animateFloatAsState(turning.to(degrees), Motion.small(), label = "the way to the route")
    val accent = MaterialTheme.colorScheme.secondary
    Canvas(Modifier.size(width = 12.dp, height = 16.dp).graphicsLayer { rotationZ = to - bearing().toFloat() }) {
        val arrow =
            Path().apply {
                moveTo(size.width / 2, 0f)
                lineTo(size.width, size.height)
                lineTo(size.width / 2, size.height * 0.75f)
                lineTo(0f, size.height)
                close()
            }
        drawPath(arrow, accent)
    }
}

/** The smallest share of its size a value is written in before it goes to a second line instead. */
private const val SMALLEST_VALUE = 0.7f

/** A number of a half, which is never cut: as large as there is room for on one line, and with very large text on two. */
@Composable
private fun FittedValue(
    text: String,
    size: TextUnit,
    modifier: Modifier = Modifier,
) = WordsText(
    tabular(text),
    MaterialTheme.typography.titleMedium
        .figures()
        .copy(fontSize = size, fontWeight = FontWeight.Bold),
    modifier,
    MaterialTheme.colorScheme.onSurface,
    TextAlign.Start,
    smallestLine = SMALLEST_VALUE,
)

// ----------------------------------------------------------------------------------------------------------------------
// The sheets

/** Between the rows of a sheet. */
private val SheetGap = 12.dp

/** R27. Only the sheet above the bar has a handle. Its contents can scroll without moving the handle. */
@Composable
private fun PairSheet(
    title: String,
    tag: String,
    card: Boolean,
    modifier: Modifier,
    onMinimize: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val named = modifier.semantics { paneTitle = title }.testTag(tag)
    Pane(if (card) named else named.fillMaxWidth(), if (card) RoundedCornerShape(14.dp) else SheetShape) {
        Column {
            if (!card) SheetHandle(onMinimize)
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = SheetInset)
                    .padding(top = if (card) 14.dp else 0.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(SheetGap),
                content = content,
            )
        }
    }
}

/** A tap or a deliberate downward pull returns to the bar. Leave drags in the body to scrolling. */
@Composable
private fun SheetHandle(onMinimize: () -> Unit) {
    val minimize by rememberUpdatedState(onMinimize)
    val label = stringResource(R.string.map_sheet_minimize)
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("map-sheet-minimize")
            .semantics { contentDescription = label }
            .pointerInput(Unit) {
                var travel = 0f
                detectVerticalDragGestures(
                    onDragStart = { travel = 0f },
                    onDragEnd = { if (travel >= 24.dp.toPx()) minimize() },
                ) { _, delta -> travel += delta }
            }.clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onMinimize),
        contentAlignment = Alignment.Center,
    ) {
        val ink = MaterialTheme.colorScheme.onSurfaceVariant
        Box(Modifier.size(40.dp, 4.dp).background(if (pressed || focused) ink else ink.copy(alpha = 0.8f), CircleShape))
    }
}

@Composable
private fun SheetTitle(
    text: String,
    modifier: Modifier = Modifier,
) = Text(
    text,
    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
    color = MaterialTheme.colorScheme.onSurface,
    modifier = modifier.semantics { heading() },
)

/** A [SheetLink] in a row that wraps. It keeps its end of the line there too, whole, since a box that fills the line is what goes down. */
@Composable
private fun FlowRowScope.SheetLinkAtEnd(content: @Composable () -> Unit) = Box(Modifier.weight(1f), Alignment.CenterEnd) { content() }

/** Words that do something, in the accent, at the right end of their row. */
@Composable
private fun SheetLink(
    text: String,
    tag: String,
    onClick: () -> Unit,
    icon: Int? = null,
) = TextButton(onClick, Modifier.wordsAtEnd().heightIn(min = 48.dp).testTag(tag)) {
    if (icon != null) WebIcon(icon, tint = MaterialTheme.colorScheme.secondary, size = 18.dp)
    Text(
        text,
        color = MaterialTheme.colorScheme.secondary,
        fontWeight = FontWeight.Bold,
        softWrap = false,
        modifier = Modifier.padding(start = if (icon != null) 7.dp else 0.dp),
    )
}

/**
 * The route's sheet (`map-route-sheet`, R27): the route as a bar with the person on it, how far it is along it to each end, and what they
 * may want of it. A press on an end makes it the goal, and the same press again takes that away; while this is open a press on the route on
 * the map does the same for that place. One that branches has no ends and no goal, and nothing of it here.
 */
@Composable
internal fun RouteSheet(
    state: FollowState,
    name: String,
    languageTag: String,
    /** False where there is nothing to look at, or not now: a link's route, and any while a walk is recorded (R26). */
    about: Boolean,
    actions: RouteSheetActions,
    card: Boolean,
    showcase: RouteShowcase? = null,
    modifier: Modifier = Modifier,
) {
    val style = NumbersFormat.style(languageTag)
    PairSheet(name, "map-route-sheet", card, modifier, actions.onMinimize) {
        Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle(name.breaksAtHyphens(), Modifier.weight(1f).testTag("map-follow-name"))
            if (about) SheetLink(stringResource(R.string.map_follow_about), "map-follow-about", actions.onAbout)
        }
        if (showcase != null) FollowedDetails(state, showcase, languageTag)
        state.way?.let {
            AlongBar(state, it)
            Ends(state, it, style, actions.onAim)
            GoalLine(state.aim.goal) { actions.onAim(null) }
        }
        Column {
            HorizontalDivider()
            TellRow(state.aim.tell) { actions.onTell(!state.aim.tell) }
            HorizontalDivider()
        }
        SheetActions(
            { SheetButton(stringResource(R.string.map_follow_whole), "map-follow-whole", actions.onWhole, it) },
            { SheetButton(stringResource(R.string.map_follow_stop), "map-follow-stop", actions.onStop, it, R.drawable.ic_web_x) },
        )
    }
}

/** The two ends of the route, how far it is to each, and which of them is the goal. */
@Composable
private fun Ends(
    state: FollowState,
    way: OneWay,
    style: NumbersFormat.Style,
    onAim: (Guide.Goal?) -> Unit,
) {
    val start = stringResource(R.string.map_follow_end_start)
    // The two ends of a round trip are one place, and the buttons are the two ways round to it.
    val finish = if (way.closed) start else stringResource(R.string.map_follow_end_finish)
    val goal = state.aim.goal
    val along = state.seen?.along
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val half = Modifier.weight(1f).fillMaxHeight()
        End(along?.toStartM, start, goal == Guide.Goal.Start, Alignment.Start, "map-goal-start", style, half) {
            onAim(Guide.Goal.Start.takeIf { goal != it })
        }
        End(along?.toEndM, finish, goal == Guide.Goal.End, Alignment.End, "map-goal-end", style, half) {
            onAim(Guide.Goal.End.takeIf { goal != it })
        }
    }
}

/** What the goal is, or how one is chosen. */
@Composable
private fun GoalLine(
    goal: Guide.Goal?,
    onClear: () -> Unit,
) = FlowRow(
    Modifier.fillMaxWidth().heightIn(min = 28.dp).animateContentSize(Motion.pane()),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalArrangement = Arrangement.Center,
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    val said =
        when (goal) {
            null -> R.string.map_follow_goal_pick
            is Guide.Goal.At -> R.string.map_follow_goal_point
            else -> R.string.map_follow_goal_end
        }
    Text(
        stringResource(said),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("map-goal-line"),
    )
    // The weight is for the row's own child: at the right end also when it has gone down to a line of its own.
    MotionPane(goal != null, Motion.fade(), Motion.fadeAway(), Modifier.weight(1f)) {
        Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
            SheetLink(stringResource(R.string.map_follow_goal_clear), "map-goal-clear", onClear)
        }
    }
}

/** The route from its start to its end, with the person on it and the goal. A picture of the two numbers under it, so not read out. */
@Composable
private fun AlongBar(
    state: FollowState,
    way: OneWay,
) {
    fun share(metres: Double?) = metres?.let { (it / way.lengthM).coerceIn(0.0, 1.0).toFloat() }
    val here = share(state.seen?.along?.alongM)
    val goal = share(state.toGoal?.atM)
    Box(Modifier.fillMaxWidth().height(22.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .height(10.dp)
                .background(MapColours.Follow, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        )
        if (goal != null) {
            Box(
                Modifier
                    .align(BiasAlignment(goal * 2 - 1, 0f))
                    .size(22.dp)
                    .background(Color.White, CircleShape)
                    .padding(2.dp),
            ) {
                Box(Modifier.size(18.dp).border(4.dp, MapColours.Follow, CircleShape))
            }
        }
        if (here != null) {
            val at by animateFloatAsState(here, Motion.pane(), label = "along the route")
            Box(
                Modifier
                    .align(BiasAlignment(at * 2 - 1, 0f))
                    .size(22.dp)
                    .background(Color.White, CircleShape)
                    .padding(3.dp)
                    .background(MapColours.Walk, CircleShape),
            )
        }
    }
}

/** An end of the route, how far it is along it to there, and whether it is the goal. */
@Composable
private fun End(
    metres: Double?,
    words: String,
    chosen: Boolean,
    side: Alignment.Horizontal,
    tag: String,
    style: NumbersFormat.Style,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val share by animateFloatAsState(if (chosen) 1f else 0f, Motion.small(), label = "an end that is the goal")
    val ground = LocalLook.current.selected
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .drawBehind { drawRect(ground, alpha = share) }
            .border(1.dp, lerp(MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.secondary, share), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = chosen }
            .testTag(tag)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = side,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            metres?.let { FollowText.way(it, style) } ?: "–",
            style =
                MaterialTheme.typography.titleMedium
                    .figures()
                    .copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
        )
        Text(words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Tell me if I leave the route". */
@Composable
private fun TellRow(
    on: Boolean,
    onClick: () -> Unit,
) {
    val spoken = onOffText(on)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Switch, onClick = onClick)
            .semantics { stateDescription = spoken }
            .testTag("map-follow-tell"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.map_follow_tell), Modifier.weight(1f))
        TurLinkSwitch(checked = on)
    }
}

/**
 * The walk's sheet (`map-walk-sheet`, R27 and R36): the time without the pauses, the distance, the ascent, the height now and the profile
 * so far, sharing it live, Pause and Finish. Nothing in it is about the route.
 */
@Composable
internal fun WalkSheet(
    walk: WalkHalf,
    /** The live sharing as the bar over the map shows it without a route; null for a guest, who has none. */
    sharing: SharingState?,
    actions: WalkSheetActions,
    card: Boolean,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(R.string.map_walk_mine)
    PairSheet(title, "map-walk-sheet", card, modifier, actions.onMinimize) {
        FlowRow(
            Modifier.fillMaxWidth().heightIn(min = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val words = stringResource(walk.status.words)
                // Recording is what a walk does: that is said to a screen reader alone.
                if (walk.status == WalkStatus.RECORDING) {
                    SheetTitle(title, Modifier.semantics { stateDescription = words }.testTag("map-status"))
                } else {
                    SheetTitle(title)
                    Text(
                        words,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("map-status"),
                    )
                }
            }
            if (sharing?.running == true) {
                SheetLinkAtEnd {
                    SheetLink(stringResource(sharingWords(sharing.phase)), "map-live-share", actions.onShare, R.drawable.ic_web_share_2)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), itemVerticalAlignment = Alignment.Bottom) {
            Text(
                tabular(walk.text.time),
                style =
                    MaterialTheme.typography.headlineLarge
                        .figures()
                        .copy(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.testTag("map-time"),
            )
            Text(
                stringResource(R.string.map_walk_no_pauses),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        // With large text the third goes to a line of its own.
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(6.dp)) {
            SheetNumber(walk.text.distance, stringResource(R.string.map_numbers_distance), "map-distance")
            SheetNumber(walk.text.ascent, stringResource(R.string.map_numbers_ascent), "map-ascent")
            SheetNumber(walk.text.height, stringResource(R.string.map_walk_height_now), "map-height-now")
        }
        Profile(walk.profile, walkInk(), Modifier.height(44.dp), filled = true)
        val paused = walk.status == WalkStatus.PAUSED
        Column {
            SheetActions(
                {
                    SheetButton(
                        stringResource(if (paused) R.string.map_pause_continue else R.string.map_pause_pause),
                        "map-pause",
                        actions.onPause,
                        it,
                        if (paused) R.drawable.ic_web_play else R.drawable.ic_web_pause,
                    )
                },
                { FinishWords(actions.onFinish, it) },
            )
            MotionPane(
                sharing != null && sharing.phase != SharePhase.OFF,
                expandVertically(Motion.pane()) + Motion.fade(),
                shrinkVertically(Motion.pane()) + Motion.fadeAway(),
            ) {
                SheetButton(
                    stringResource(R.string.map_live_stop),
                    "map-live-stop",
                    actions.onUnshare,
                    // The sheet's own room between its rows, inside what comes and goes.
                    Modifier.fillMaxWidth().padding(top = SheetGap),
                    ink = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SheetNumber(
    value: String,
    words: String,
    tag: String,
) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(
        tabular(value),
        style =
            MaterialTheme.typography.titleMedium
                .figures()
                .copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.testTag(tag),
    )
    Text(words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** From text this large a sheet's two buttons stand under each other. */
private const val STACK_FROM = 1.5f

/** Two buttons of a sheet beside each other, or under each other where large text would break their words. */
@Composable
private fun SheetActions(
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (LocalDensity.current.fontScale >= STACK_FROM) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val half = Modifier.weight(1f).fillMaxHeight()
            first(half)
            second(half)
        }
    }
}

/** The web's outlined button. */
@Composable
private fun SheetButton(
    text: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: Int? = null,
    ink: Color = MaterialTheme.colorScheme.onSurface,
) = Row(
    modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .testTag(tag)
        .padding(horizontal = 8.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
) {
    if (icon != null) WebIcon(icon, tint = ink, size = 19.dp)
    ButtonWords(text, ink, Modifier.weight(1f, fill = false))
}

@Composable
private fun ButtonWords(
    text: String,
    ink: Color,
    modifier: Modifier,
) = WordsText(text, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold), modifier, ink)

/** Finish, in the red of recording with a white square. */
@Composable
private fun FinishWords(
    onClick: () -> Unit,
    modifier: Modifier,
) = Row(
    modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(MapColours.Recording)
        .clickable(role = Role.Button, onClick = onClick)
        .testTag("map-finish")
        .padding(horizontal = 8.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
) {
    Box(Modifier.size(12.dp).background(Color.White, RoundedCornerShape(2.dp)))
    ButtonWords(stringResource(R.string.map_finish_open), Color.White, Modifier.weight(1f, fill = false))
}

/** The card of a wide screen, as wide as the web's. */
internal val PairSheetWidth = 372.dp
