package no.turlink.app.ui.map

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import no.turlink.app.R
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RouteFact
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RouteFinderState.Rest
import no.turlink.app.routes.RouteFinderState.Status
import no.turlink.app.routes.RoutePart
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RouteRow
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.breaksAtHyphens
import no.turlink.app.ui.theme.fieldColors
import no.turlink.app.ui.theme.words
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart
import no.turlink.app.ui.warnings.AlongRow
import no.turlink.app.ui.warnings.AlongSaid
import kotlin.math.hypot

/** What the public view asks of the finder. */
internal class RouteActions(
    val onType: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onToggle: (RouteActivity) -> Unit = {},
    val onEvery: () -> Unit = {},
    val onSelect: (RoutePick) -> Unit = {},
    val onPart: (Int) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onRest: () -> Unit = {},
    val onWiden: () -> Unit = {},
    val onSearchEvery: () -> Unit = {},
    val onNearEnd: () -> Unit = {},
    val onFollow: () -> Unit = {},
    val showcase: RouteShowcase? = null,
)

/** What is followed while the finder is open. [id] is null for a trip. */
internal data class FollowedRoute(
    val id: String?,
    val part: Int?,
    val name: String?,
)

/** How many steps in from the list a route is, after the chooser's one; a part of it is one more. The page and the head move by it alike. */
private val OpenRoute.depth get() = if (part != null) 3 else 2

/** What stands in the view: the list, the routes on one spot of the map, or a route. */
private sealed interface Page {
    data class Listed(
        val state: RouteFinderState,
    ) : Page

    data class Choices(
        val picks: List<RoutePick>,
    ) : Page

    data class Preview(
        val open: OpenRoute,
    ) : Page

    val depth: Int
        get() =
            when (this) {
                is Listed -> 0
                is Choices -> 1
                is Preview -> open.depth
            }

    val key: Any get() = if (this is Preview) open.pick.id to open.part else depth
}

/** "Turruter": the marked routes where the map is, and the one that is looked at (`docs/map-screen.md`, "As built (the web's route finder)"). */
@Composable
internal fun RoutePane(
    state: RouteFinderState,
    position: LonLatPoint?,
    words: RouteWords,
    actions: RouteActions,
    /** The way to report a route that is looked at. */
    report: ReportSlot,
    followed: FollowedRoute? = null,
    /** Which rows have the small star (R51). */
    favourites: FavouritesState = FavouritesState(),
    /** How long to wait for dry weather at the start of the outing on show, in words; null for nothing to say (R46). */
    wait: String? = null,
    /** What the previewed route runs into (R52); null for nothing to show. It is shown in the preview it is of alone. */
    warnings: AlongSaid? = null,
    onWarning: (AlongRow) -> Unit = {},
) {
    val open = state.open
    val choices = state.choices
    val page =
        when {
            open != null -> Page.Preview(open)
            choices != null -> Page.Choices(choices)
            else -> Page.Listed(state)
        }
    // Kept over a look at a route, so that Back finds the list where it was.
    val scroll = rememberLazyListState()
    // Another name or other activities is another list. The first one read here is the one the scroll is of.
    var seen by remember { mutableStateOf(state.asked) }
    LaunchedEffect(state.asked) {
        if (state.asked != null && state.asked != seen) {
            if (seen != null) scroll.scrollToItem(0)
            seen = state.asked
        }
    }
    AnimatedContent(
        targetState = page,
        modifier = Modifier.fillMaxSize(),
        contentKey = Page::key,
        transitionSpec = { stepping(targetState.depth - initialState.depth) },
        label = "a step in the finder",
    ) { shown ->
        Leaving(shown.key != page.key, Modifier.fillMaxSize()) {
            when (shown) {
                is Page.Listed -> RouteList(shown.state, words, scroll, actions, favourites)
                is Page.Choices -> Choices(shown.picks, position, words, actions, favourites)
                is Page.Preview -> {
                    // A page on its way out keeps what was said of its own route.
                    val own = remember { arrayOfNulls<AlongSaid>(1) }
                    if (shown.key == page.key) own[0] = warnings?.takeIf { it.isOf(shown.open) }
                    RoutePreviewPane(
                        shown.open,
                        state.waitS,
                        position,
                        words,
                        actions,
                        followed,
                        wait.takeIf { shown.key == page.key },
                        own[0],
                        onWarning,
                        report,
                    )
                }
            }
        }
    }
}

/** Whether it was worked out along the line of [open], of this part and this publication. */
private fun AlongSaid.isOf(open: OpenRoute) = of.id == open.pick.id && of.part == open.part && of.revision == open.preview?.revision

/** Inwards the new page comes from the right, and Back brings the old one from the left. */
internal fun stepping(depth: Int): ContentTransform {
    val way = if (depth < 0) -1 else 1
    return (Motion.fade() + slideInHorizontally(Motion.pane()) { way * it / STEP }) togetherWith
        (Motion.fadeAway() + slideOutHorizontally(Motion.pane()) { -way * it / STEP })
}

private const val STEP = 6

// --------------------------------------------------------------------------------------------------------------------
// The list

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RouteList(
    state: RouteFinderState,
    words: RouteWords,
    scroll: LazyListState,
    actions: RouteActions,
    favourites: FavouritesState,
) {
    // Only hidden, and the field keeps the focus: it would else go to the map, which zooms in at the Enter of a real keyboard.
    val keyboard = LocalSoftwareKeyboardController.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = choosing) { choosing = false }
    Column(Modifier.fillMaxSize().testTag("route-public")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = state.text,
                onValueChange = actions.onType,
                placeholder = { Text(stringResource(R.string.routes_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                shape = ButtonShape,
                colors = fieldColors(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions =
                    KeyboardActions(onSearch = {
                        actions.onSubmit()
                        keyboard?.hide()
                    }),
                modifier = Modifier.weight(1f).testTag("route-search").fieldAutofill(),
            )
            val label = stringResource(R.string.routes_activities_label)
            val chosen = words.chosen(state.activities)
            val spoken = "$label: $chosen"
            FramedButton(
                onClick = {
                    keyboard?.hide()
                    choosing = !choosing
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(max = 150.dp)
                        .testTag("route-activities")
                        .semantics { contentDescription = spoken },
            ) { Text(chosen, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Box(Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize()) {
                StateLine(state, words, actions)
                Rows(state, words, scroll, actions, favourites)
            }
            MotionPane(choosing, Motion.fade(), Motion.fadeAway()) {
                // Its press closes the sheet and reaches nothing under it.
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { choosing = false } }.testTag("route-shade"))
            }
            MotionPane(
                choosing,
                Motion.fade() + expandVertically(Motion.pane(), Alignment.Top),
                Motion.fadeAway() + shrinkVertically(Motion.pane(), Alignment.Top),
            ) { ActivitySheet(state, words, actions) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivitySheet(
    state: RouteFinderState,
    words: RouteWords,
    actions: RouteActions,
) {
    // Not a [Pane]: those let what is under them through a little, and here that is text.
    Surface(
        Modifier.fillMaxWidth().padding(top = 4.dp).testTag("route-chips"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.everyActivity,
                onClick = actions.onEvery,
                label = { Text(stringResource(R.string.routes_activities_every)) },
                modifier = Modifier.testTag("route-all"),
            )
            RouteActivity.entries.forEach { activity ->
                FilterChip(
                    selected = !state.everyActivity && activity in state.activities,
                    onClick = { actions.onToggle(activity) },
                    label = { Text(words.activity(activity)) },
                    modifier = Modifier.testTag("route-activity-${activity.code}"),
                )
            }
        }
    }
}

/** How the search goes: how many there are, or why there are none. One line that is always there, so that nothing under it moves. */
@Composable
private fun StateLine(
    state: RouteFinderState,
    words: RouteWords,
    actions: RouteActions,
) {
    val problem = state.problem.takeUnless { state.status == Status.SEARCHING && state.late }
    val searching = state.widening || (state.status == Status.SEARCHING && (state.late || (state.rows == null && problem == null)))
    val heading = words.heading(state).takeIf { !searching && problem == null }
    val said =
        when {
            searching -> stringResource(R.string.routes_state_searching)
            problem != null -> words.problem(problem, state.waitS, state.text.isNotBlank())
            else -> heading ?: words.nothing(state)
        }
    val coming = if (heading != null && state.rest == Rest.COMING) " · " + stringResource(R.string.routes_coming) else ""
    val button = lineButton(state, actions)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("route-line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            said + coming,
            fontWeight = if (heading != null) FontWeight.Bold else null,
            color = if (heading != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier =
                Modifier
                    .weight(1f)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        if (heading != null) heading()
                    }.testTag(if (heading != null) "route-area" else "route-line-state"),
        )
        MotionPane(button, Motion.fade(), Motion.fadeAway()) {
            TextButton(onClick = it.onPress, enabled = it.enabled, modifier = Modifier.wordsAtEnd().heightIn(min = 48.dp).testTag(it.tag)) {
                Text(stringResource(it.text))
            }
        }
    }
}

private class LineButton(
    val text: Int,
    val tag: String,
    val enabled: Boolean,
    val onPress: () -> Unit,
)

/** The one thing to do about how the search went, or null where there is nothing but to move the map. */
private fun lineButton(
    state: RouteFinderState,
    actions: RouteActions,
): LineButton? {
    val problem = state.problem
    return when {
        problem != null ->
            LineButton(R.string.routes_retry, "route-retry", state.waitS == null && state.status != Status.SEARCHING, actions.onRetry)
                .takeUnless { problem in ZOOM_FIRST }
        state.widening || state.status != Status.ANSWERED || state.rows?.isEmpty() != true -> null
        state.canWiden -> LineButton(R.string.routes_widen, "route-widen", true, actions.onWiden)
        state.named && !state.everyActivity -> everyButton(actions)
        else -> null
    }
}

private fun everyButton(actions: RouteActions) =
    LineButton(R.string.routes_search_every, "route-every-activity", true, actions.onSearchEvery)

/** What another try does not help. */
private val ZOOM_FIRST =
    setOf(RouteProblem.INVALID, RouteProblem.TOO_WIDE, RouteProblem.TOO_BROAD, RouteProblem.RECORDING, RouteProblem.UNREAD)

@Composable
private fun Rows(
    state: RouteFinderState,
    words: RouteWords,
    scroll: LazyListState,
    actions: RouteActions,
    favourites: FavouritesState,
) {
    val rows = state.rows.orEmpty()
    val near by rememberUpdatedState(actions.onNearEnd)
    if (state.rest == Rest.COMING) {
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) > totalItemsCount - NEAR_END } }
                .distinctUntilChanged()
                .collect { if (it) near() }
        }
    }
    val headed = remember(rows) { headings(rows) }
    LazyColumn(Modifier.fillMaxSize().testTag("route-results"), state = scroll) {
        if (rows.isEmpty() && state.status == Status.ANSWERED && state.canWiden && !state.widening && state.named && !state.everyActivity) {
            item(key = "every") {
                val every = everyButton(actions)
                TextButton(onClick = every.onPress, modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag(every.tag)) {
                    Text(stringResource(every.text))
                }
            }
        }
        itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
            Column {
                if (index in headed) {
                    val away = row.awayM != null
                    val inside = if (state.middle) R.string.routes_area_middle else R.string.routes_area_view
                    Text(
                        stringResource(if (away) R.string.routes_elsewhere else inside),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(top = 12.dp, bottom = 4.dp)
                                .semantics { heading() }
                                .testTag(if (away) "route-elsewhere" else "route-inside"),
                    )
                }
                RouteRowView(
                    words.title(row.summary),
                    words.facts(row, state.from),
                    row.drawing,
                    "route-row-${row.id}",
                    starred = favourites.has(row.summary),
                    walkers = row.id.takeIf { row.summary.byWalker },
                ) { actions.onSelect(RoutePick.Listed(row)) }
                HorizontalDivider()
            }
        }
        if (rows.isNotEmpty() && state.rest == Rest.STOPPED && state.status != Status.SEARCHING) {
            item(key = "stopped") {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(
                        words.stopped(state),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("route-stopped"),
                    )
                    FramedButton(
                        onClick = actions.onRest,
                        enabled = state.waitS == null,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("route-rest"),
                    ) {
                        val again = state.restProblem == RouteProblem.STALE
                        Text(stringResource(if (again) R.string.routes_search_again else R.string.routes_rest))
                    }
                }
            }
        }
        // A walker's row says itself whose it is.
        val catalogue = rows.isEmpty() || rows.any { !it.summary.byWalker }
        state.notice?.takeIf { catalogue && !it.byWalker }?.let { item(key = "credit") { Credit(it) } }
    }
}

/**
 * The places in [rows] where those in the area give way to those elsewhere or the other way, which are told by a heading: walkers' routes
 * come first wherever they are, and then the catalogue's. The line over the list tells of the first ones when they are in the area, and
 * of them all when none is.
 */
private fun headings(rows: List<RouteRow>): Set<Int> {
    if (rows.all { it.awayM != null }) return emptySet()
    return rows.indices.filterTo(HashSet()) { at -> (rows[at].awayM != null) != (at > 0 && rows[at - 1].awayM != null) }
}

private const val NEAR_END = 20

// --------------------------------------------------------------------------------------------------------------------
// A row, its facts and the source's credit

/**
 * A route, a part or a choice: the picture of its line, its name and its facts, and the small star of a favourite (R51). One that a walker
 * has made says so, under its name.
 */
@Composable
internal fun RouteRowView(
    title: String,
    facts: List<RouteFact>,
    drawing: List<List<Double>>,
    tag: String,
    modifier: Modifier = Modifier,
    starred: Boolean = false,
    /** The id of a walker's route; null of the catalogue's. */
    walkers: String? = null,
    onPress: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(role = Role.Button, onClick = onPress)
            .padding(vertical = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (remember(drawing) { isSpecks(drawing) }) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                WebIcon(R.drawable.ic_web_route, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Drawing(drawing)
        }
        Column(Modifier.weight(1f)) {
            Text(title.breaksAtHyphens(), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            walkers?.let {
                Text(
                    stringResource(R.string.routes_community_walkers),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("route-source-$it"),
                )
            }
            if (facts.isNotEmpty()) Facts(facts)
        }
        if (starred) {
            Icon(
                painterResource(R.drawable.ic_web_star_filled),
                contentDescription = stringResource(R.string.routes_favourite_row),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** Pieces so short and far apart that a row would show specks: under 60 units of line in all, the route's sign says more (turlink.no's `pictureOf`). */
internal fun isSpecks(drawing: List<List<Double>>): Boolean =
    drawing.sumOf { line -> (2 until line.size - 1 step 2).sumOf { hypot(line[it] - line[it - 2], line[it + 1] - line[it - 1]) } } < SPECKS

private const val SPECKS = 60.0

/** The picture of a row: `[x, y, x, y, …]` in units of 0 to 240, drawn with a little room round it. */
@Composable
private fun Drawing(lines: List<List<Double>>) {
    // The theme's and not the map's colour, which is dark and cannot be seen on a dark pane.
    val colour = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(48.dp)) {
        val scale = size.width / (DRAWN + 2 * ROOM)
        for (line in lines) {
            val path = Path()
            for (at in 0 until line.size - 1 step 2) {
                val x = (line[at].toFloat() + ROOM) * scale
                val y = (line[at + 1].toFloat() + ROOM) * scale
                if (at == 0) path.moveTo(x, y)
                // A pair alone is a dot.
                if (at > 0 || line.size == 2) path.lineTo(x, y)
            }
            drawPath(path, colour, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** The same picture of a part, which the answer has only the line of. */
internal fun drawingOf(part: RoutePart): List<List<Double>> =
    Boxes.routeDrawing(part.lines, DRAWN.toDouble(), 0.0).map { line -> line.flatMap { listOf(it.x, it.y) } }

private const val DRAWN = 240f
private const val ROOM = 30f

/** "Gåtur · ● Middels · 4,2 km". The mark of a grade is for the eye alone. */
@Composable
internal fun Facts(
    facts: List<RouteFact>,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val written =
        buildAnnotatedString {
            facts.forEachIndexed { at, fact ->
                if (at > 0) append(" · ")
                gradeColour(fact.grade, dark)?.let { withStyle(SpanStyle(color = it)) { append("●\u00a0") } }
                append(fact.text)
            }
        }
    val spoken = facts.joinToString(", ") { it.text }
    Text(
        written,
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { contentDescription = spoken },
    )
}

/** The colours the grades have on the signs; black cannot be seen on a dark pane. */
private fun gradeColour(
    grade: String?,
    dark: Boolean,
): Color? =
    when (grade) {
        "easy" -> Color(0xFF2E9E5B)
        "medium" -> Color(0xFF2F7BD9)
        "demanding" -> Color(0xFFD43C32)
        "expert" -> if (dark) Color(0xFFE8EAE9) else Color(0xFF15181A)
        else -> null
    }

// --------------------------------------------------------------------------------------------------------------------
// The routes on one spot, and the route that is left on the map

/** "3 ruter her": what the chooser is of, and what Back from one of them says. */
@Composable
private fun hereWords(
    count: Int,
    words: RouteWords,
): String = if (count == 1) stringResource(R.string.routes_here_one) else stringResource(R.string.routes_here, words.count(count))

/** The finder's head over what one has stepped into, with the word for where Back goes; null over the list, which has the tabs there. */
@Composable
internal fun routeHead(
    state: RouteFinderState,
    words: RouteWords,
    onBack: () -> Unit,
): PaneHead? {
    val open = state.open
    val choices = state.choices
    return when {
        open?.part != null ->
            PaneHead(
                open.depth,
                stringResource(R.string.routes_parts_whole),
                stringResource(R.string.routes_parts_back),
                "route-back",
                onBack,
            )
        open != null -> {
            val from =
                when {
                    open.favourite -> stringResource(R.string.map_finder_tab_mine)
                    choices != null -> hereWords(choices.size, words)
                    else -> stringResource(R.string.routes_community_all)
                }
            PaneHead(open.depth, from, stringResource(R.string.routes_back), "route-back", onBack)
        }
        choices != null ->
            PaneHead(1, stringResource(R.string.routes_community_all), stringResource(R.string.routes_back), "route-chooser-back", onBack)
        else -> null
    }
}

@Composable
private fun Choices(
    picks: List<RoutePick>,
    position: LonLatPoint?,
    words: RouteWords,
    actions: RouteActions,
    favourites: FavouritesState,
) {
    Column(Modifier.fillMaxSize().testTag("route-chooser")) {
        Text(
            hereWords(picks.size, words),
            style = MaterialTheme.typography.titleMedium.words(),
            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp).semantics { heading() }.testTag("route-chooser-title"),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(picks, key = { it.id }) { pick ->
                val row = (pick as? RoutePick.Listed)?.row
                val outing = (pick as? RoutePick.Unlisted)?.outing
                val facts = row?.let { words.facts(it, position) } ?: outing?.let(words::facts).orEmpty()
                RouteRowView(
                    words.title(pick),
                    facts,
                    row?.drawing.orEmpty(),
                    "route-choice-${pick.id}",
                    starred = row?.let { favourites.has(it.summary) } ?: favourites.has(pick.id),
                    walkers = row?.id?.takeIf { row.summary.byWalker },
                ) { actions.onSelect(pick) }
                HorizontalDivider()
            }
        }
    }
}

/** The route left on the map. The name reopens its details and the cross clears just this selection. */
@Composable
internal fun SelectedRoute(
    title: String,
    onOpen: () -> Unit,
    onClear: () -> Unit,
    compact: Boolean,
) {
    Pane(Modifier.widthIn(max = 340.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .testTag("route-selected-open")
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!compact) WebIcon(R.drawable.ic_web_route, tint = MaterialTheme.colorScheme.secondary)
                val name = title.breaksAtHyphens()
                Text(name, style = MaterialTheme.typography.titleSmall.words(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            CloseCross(stringResource(R.string.routes_selection_clear), "route-selected-clear", onClear)
        }
    }
}

/** "Zoom in to see the routes" (`route-zoom-in`), under the top bar while the map is too far out for the paths. */
@Composable
internal fun RouteZoomIn(
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Pane(modifier) {
        TextButton(onClick = onPress, modifier = Modifier.heightIn(min = 48.dp).testTag("route-zoom-in")) {
            Text(stringResource(R.string.routes_zoom_in), textAlign = TextAlign.Center)
        }
    }
}
