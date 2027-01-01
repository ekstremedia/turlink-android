package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RouteFact
import no.turlink.app.routes.RouteNotice
import no.turlink.app.routes.RoutePart
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutePress
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RouteTerrain
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.WalkerNotes
import no.turlink.app.routes.partsInOrder
import no.turlink.app.routes.version
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.breaksAtHyphens
import no.turlink.app.ui.theme.wordsAtStart
import no.turlink.app.ui.warnings.AlongRow
import no.turlink.app.ui.warnings.AlongSaid
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt
import java.time.format.TextStyle as CalendarStyle

/**
 * A route that is looked at (`docs/map-screen.md`, "The preview"), read from what one decides by to what one may want to know: its name and
 * figures, what one must know, "Follow" with one quiet line under it, and then rows that open in place and the source's credit.
 */
@Composable
internal fun RoutePreviewPane(
    open: OpenRoute,
    waitS: Long?,
    position: LonLatPoint?,
    words: RouteWords,
    actions: RouteActions,
    followed: FollowedRoute?,
    wait: String?,
    warnings: AlongSaid?,
    onWarning: (AlongRow) -> Unit,
    report: ReportSlot,
) {
    val preview = open.preview
    val part = open.part?.let { preview?.parts?.getOrNull(it) }
    val summary = preview?.summary ?: (open.pick as? RoutePick.Listed)?.row?.summary
    val details =
        actions.showcase?.takeIf {
            preview != null &&
                it.story.summary.id == preview.summary.id &&
                it.story.revision == preview.revision
        }
    if (preview != null) ReportDialog(preview.version, report, days())
    var everyPart by rememberSaveable { mutableStateOf(false) }
    // A page begins with its rows closed, also when the finder has moved to the side: nothing in it asks for a press on the map.
    LaunchedEffect(Unit) { report.reporting.pick(false) }
    var touched by remember { mutableStateOf(false) }
    // Held here and not in the list's rows: a row is composed when it scrolls into sight, and that is while the finger is down.
    val said = still(warnings) { touched }
    val dry = still(wait) { touched }
    // A delayed terrain answer must not move Follow out from under a finger.
    val terrain = still(details?.terrain?.get(open.part)) { touched }
    val figures = preview?.let { figuresOf(it, part, words, terrain) }.orEmpty()
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val more: () -> Unit = {
        actions.onShowMore()
        if (!actions.compact) scope.launch { scroll.animateScrollToItem((scroll.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
    }
    Box(Modifier.fillMaxSize().semantics { isTraversalGroup = true }.testTag("route-preview")) {
        LazyColumn(Modifier.fillMaxSize().fingerDown { touched = it }, state = scroll, contentPadding = PaddingValues(bottom = 8.dp)) {
            item(key = "name") {
                Column(Modifier.padding(top = if (actions.headingShown) 0.dp else GAP)) {
                    if (!actions.headingShown) {
                        Text(
                            (summary?.let(words::title) ?: words.title(open.pick)).breaksAtHyphens(),
                            style =
                                MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = 18.sp,
                                    lineHeight = 23.sp,
                                    lineBreak = LineBreak.Heading,
                                ),
                            modifier = Modifier.semantics { heading() }.testTag("route-preview-title"),
                        )
                    }
                    val facts =
                        when {
                            part != null && preview != null && (actions.pages != null || preview.partsInOrder().isNotEmpty()) ->
                                listOf(RouteFact(words.part(part)), RouteFact(words.activity(preview.summary.activity)))
                            part != null && preview != null -> words.facts(part, preview.summary)
                            // Once they are known the length is among the figures, and how far off it is under "Follow".
                            summary != null -> words.facts(summary, position.takeIf { preview == null }, withLength = preview == null)
                            else -> emptyList()
                        }
                    if (actions.pages != null) {
                        CardLine(facts.map { it.text }, actions.pages)
                    } else if (facts.isNotEmpty()) {
                        Facts(facts, Modifier.padding(top = 3.dp), MaterialTheme.typography.bodyMedium)
                    }
                    preview?.notice?.takeIf { it.byWalker }?.let { Muted(madeBy(it), "route-author", Modifier.padding(top = 3.dp)) }
                    preview?.notes?.let { SharedDate(it) }
                }
            }
            if (preview == null) {
                item(key = "state") { Coming(open.problem, waitS, words, actions, eased()) }
                return@LazyColumn
            }
            // Keep the selected distance and Follow above even a long route's strip and the elevation profile.
            val length = figures.firstOrNull { it.tag == "route-details-length" }
            val quick = actions.phoneSheet && open.looked?.summary?.follow == true
            val remaining = if (quick && length != null) figures.drop(1) else figures
            val combined = (part?.shape ?: preview.summary.shape).combined && length != null
            item(key = "warned") {
                Eased(
                    said?.first?.let { said to it },
                    eased(),
                ) { (along, first) -> RouteWarned(along, first, Modifier.padding(top = GAP), onWarning) }
            }
            if (quick) {
                item(key = "quick-follow") {
                    Eased(dry) { Text(it, Modifier.padding(top = GAP).testTag("route-preview-wait"), style = plain()) }
                    RouteActionRow(length, eased()) { Following(open, waitS, words, actions, followed, null, more) }
                }
            }
            if (part != null) {
                item(key = "position") { PartOverview(preview, open.part, words, actions.onPart) }
            }
            if (remaining.isNotEmpty()) {
                item(key = "figures") { RouteDetails(remaining, combined && !quick, eased().padding(top = GAP)) }
            }
            if (details != null) {
                item(key = "profile") {
                    val line = if (terrain != null) open.looked?.lines?.singleOrNull() else open.previewed?.lines?.firstOrNull()
                    Eased(details.takeIf { terrain != null || preview.notes?.profile?.isNotEmpty() == true }, eased()) {
                        RouteProfile(line, it, words, terrain)
                    }
                }
            }
            if (combined && quick) {
                item(key = "total") { MappedTotal(eased().padding(top = GAP)) }
            }
            item(key = "about") { About(preview, part, words, eased()) }
            item(key = "follow") {
                Column(eased()) {
                    if (!actions.phoneSheet &&
                        open.looked?.summary?.follow == true
                    ) {
                        Following(open, waitS, words, actions, followed, dry, more)
                    }
                    words.whyNot(preview, part)?.let { Muted(it, "route-preview-reason", Modifier.padding(top = GAP)) }
                    Eased(words.going(open.looked ?: preview, position)) { Muted(it, "route-preview-going", Modifier.padding(top = 8.dp)) }
                    words.start(preview)?.takeIf { part == null }?.let {
                        Text(it, Modifier.padding(top = GAP).testTag("route-preview-start"), style = plain())
                    }
                }
            }
            if (part == null) parts(preview, everyPart, words, actions) { everyPart = true }
            item(key = "rows") {
                Column(eased().padding(top = GAP)) {
                    RouteMessagesRow(open, words, days(), report = report)
                    Eased(said?.takeIf { it.none != null || it.notes.isNotEmpty() }) { RouteWarnings(it) }
                }
            }
            preview.notes?.let { item(key = "told") { Told(it, eased()) } }
            if (details != null) {
                item(key = "photos") {
                    Column(eased().padding(top = GAP)) { RouteCarousel(details, actions.onRetry) }
                }
                item(key = "places") { RoutePlaces(details) }
            }
            item(key = "foot") { Foot(preview, open.looked?.summary?.follow == true, part == null, words, eased()) }
        }
        // There before its words are, so that their coming is heard, once; over the list, for what is covered is kept from a screen reader;
        // and last of what it reads.
        val spoken = warnings?.let { spokenOf(it) }.orEmpty()
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .size(1.dp)
                .semantics {
                    traversalIndex = 1f
                    liveRegion = LiveRegionMode.Polite
                    if (spoken.isNotEmpty()) contentDescription = spoken
                }.testTag("route-warnings-state"),
        )
    }
}

/** Between two things in the panel. */
private val GAP = 14.dp

/** What comes into the list or goes from it fades; where it stands is eased by what is over it. */
@Composable
private fun LazyItemScope.eased(): Modifier =
    Modifier.animateItem(fadeInSpec = Motion.pane(), placementSpec = null, fadeOutSpec = Motion.small())

/** Something in the panel that comes and goes: what is under it makes room for it, and closes up after it. */
@Composable
private fun <T : Any> Eased(
    shown: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) = MotionPane(
    shown,
    enter = expandVertically(Motion.pane(), expandFrom = Alignment.Top) + Motion.fade(),
    exit = shrinkVertically(Motion.pane(), shrinkTowards = Alignment.Top) + Motion.fadeAway(),
    modifier = modifier,
    content = content,
)

/**
 * [now], but as it was while a finger is down on the panel: nothing over "Follow" is to move under a finger, so what is new comes when it is
 * gone.
 */
@Composable
private fun <T> still(
    now: T?,
    touched: () -> Boolean,
): T? {
    // A plain holder: it changes only along with what is read here.
    val held = remember { arrayOfNulls<Any?>(1) }
    if (!touched()) held[0] = now
    @Suppress("UNCHECKED_CAST")
    return held[0] as T?
}

/** Tells [onTouched] whether a finger is down on what this is put on, without taking anything from what is under it. */
internal fun Modifier.fingerDown(onTouched: (Boolean) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) onTouched(awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed })
        }
    }

@Composable
private fun plain(): TextStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp)

@Composable
private fun Muted(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
) = Text(
    text,
    modifier.testTag(tag),
    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 19.sp),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** While the answer is on its way, or why there is none. */
@Composable
private fun Coming(
    problem: RouteProblem?,
    waitS: Long?,
    words: RouteWords,
    actions: RouteActions,
    modifier: Modifier,
) {
    Column(modifier.padding(top = GAP)) {
        Text(
            if (problem == null) stringResource(R.string.routes_preview_loading) else words.problem(problem, waitS),
            style = plain(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("route-preview-state"),
        )
        if (problem != null && problem != RouteProblem.NOT_FOUND) {
            FramedButton(
                onClick = actions.onRetry,
                enabled = waitS == null,
                modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).testTag("route-preview-retry"),
            ) { Text(stringResource(R.string.routes_retry)) }
        }
    }
}

/** The figures of the route or chosen part, those that are known. A part has its own length and none of the whole route's. */
@Composable
private fun figuresOf(
    preview: RoutePreview,
    part: RoutePart?,
    words: RouteWords,
    terrain: RouteTerrain?,
): List<RouteFigure> {
    val summary = preview.summary
    val combined = (part?.shape ?: summary.shape).combined
    return buildList {
        words.previewLength(preview, part)?.let {
            val label = if (combined) R.string.routes_details_mapped else R.string.routes_details_length
            add(RouteFigure("route-details-length", stringResource(label), it))
        }
        (preview.notes?.ascentM ?: terrain?.ascentM)?.let {
            add(RouteFigure("route-details-ascent", stringResource(R.string.route_preview_ascent), words.count(it.roundToInt()) + " m"))
        }
        val published =
            preview.notes
                ?.durationS
                ?.takeIf { it > 0 }
                ?.let { (it / 60).roundToInt().coerceAtLeast(1) }
        (published ?: terrain?.minutes)?.let {
            add(RouteFigure("route-details-time", stringResource(R.string.route_preview_time), routeDuration(it, words)))
        }
    }
}

/** The figures in one row. A mapped total always says what it includes. */
@Composable
private fun RouteDetails(
    figures: List<RouteFigure>,
    combined: Boolean,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("route-details"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RouteFigures(figures)
        if (combined) MappedTotal()
    }
}

@Composable
private fun MappedTotal(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.routes_details_all),
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What the shape means where one length cannot say it, and what one must know of the way. */
@Composable
private fun About(
    preview: RoutePreview,
    part: RoutePart?,
    words: RouteWords,
    modifier: Modifier,
) {
    val about = words.about(preview)?.takeIf { part == null }
    val restrictions = words.restrictions(preview)
    if (about == null && restrictions.isEmpty()) return
    Column(modifier.padding(top = GAP), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        about?.let { Text(it, Modifier.testTag("route-preview-about"), style = plain()) }
        if (restrictions.isNotEmpty()) {
            Column(Modifier.testTag("route-preview-restrictions"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                restrictions.forEach { Text(it, style = plain()) }
            }
        }
    }
}

/** The author decides how much of the walk date to publish. Do not invent a day for a shared month. */
@Composable
internal fun SharedDate(notes: WalkerNotes) {
    val label =
        when {
            notes.walkedOn != null -> stringResource(R.string.route_preview_walked_on, days()(notes.walkedOn))
            notes.month != null -> {
                val locale = Locale.forLanguageTag(AppLocale.of(LocalConfiguration.current).tag)
                val month = YearMonth.parse(notes.month).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
                stringResource(R.string.route_preview_walked, month)
            }
            else -> return
        }
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What the walker who has made the route tells of it, and of how to get to it. */
@Composable
internal fun Told(
    notes: WalkerNotes,
    modifier: Modifier,
) {
    val locale = Locale.forLanguageTag(AppLocale.of(LocalConfiguration.current).tag)
    val season = notes.months.joinToString(" · ") { Month.of(it).getDisplayName(CalendarStyle.SHORT, locale) }
    val suitable =
        notes.suitable
            .mapNotNull {
                when (it) {
                    "children" -> stringResource(R.string.route_preview_children)
                    "stroller" -> stringResource(R.string.route_preview_stroller)
                    "wheelchair" -> stringResource(R.string.route_preview_wheelchair)
                    else -> null
                }
            }.joinToString(" · ")
    if (notes.description == null && notes.access == null && suitable.isEmpty() && season.isEmpty()) return
    Column(modifier.padding(top = GAP), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        notes.description?.let { Text(it, Modifier.testTag("route-description"), style = plain()) }
        notes.access?.let {
            val said =
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(stringResource(R.string.routes_community_access)) }
                    append(" $it")
                }
            Text(said, Modifier.testTag("route-access"), style = plain())
        }
        if (season.isNotEmpty()) {
            Text(
                stringResource(R.string.route_preview_season) + " · " + season,
                Modifier.testTag("route-season"),
                style = plain(),
            )
        }
        if (suitable.isNotEmpty()) {
            Text(
                stringResource(R.string.route_preview_suitable) + " · " + suitable,
                Modifier.testTag("route-suitable"),
                style = plain(),
            )
        }
    }
}

/** Show the first eight along the trail, retaining each original index for the geometry action. */
private fun LazyListScope.parts(
    preview: RoutePreview,
    every: Boolean,
    words: RouteWords,
    actions: RouteActions,
    onEvery: () -> Unit,
) {
    if (preview.parts.isEmpty()) return
    item(key = "parts") {
        Text(
            stringResource(R.string.routes_parts_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = eased().padding(top = GAP).semantics { heading() }.testTag("route-parts"),
        )
    }
    val order = preview.partsInOrder().ifEmpty { preview.parts }
    items(if (every) order else order.take(PARTS_FIRST), key = { "part-${it.section}" }) { one ->
        Column(eased()) {
            RouteRowView(words.part(one), words.facts(one), remember(one) { drawingOf(one) }, "route-part-${one.section}") {
                actions.onPart(preview.parts.indexOf(one))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
    if (every || preview.parts.size <= PARTS_FIRST) return
    item(key = "every-part") {
        // Where the answer has only the longest of them, that is said.
        val some = preview.parts.size < preview.summary.sections
        val text = if (some) R.string.routes_parts_longest else R.string.routes_parts_all
        TextButton(onClick = onEvery, eased().wordsAtStart().heightIn(min = 48.dp).testTag("route-parts-all")) {
            Text(stringResource(text, words.count(preview.parts.size)))
        }
    }
}

private const val PARTS_FIRST = 8

/** The way to follow what is looked at: the one main button and how the press goes. [wait] is what one had better know before pressing. */
@Composable
private fun Following(
    open: OpenRoute,
    waitS: Long?,
    words: RouteWords,
    actions: RouteActions,
    followed: FollowedRoute?,
    wait: String?,
    onMore: () -> Unit,
) {
    val looked = open.looked ?: return
    val outing = looked.summary.outing
    val press = open.press
    if (followed?.id == looked.summary.id && followed.part == open.part) {
        Text(
            stringResource(if (outing) R.string.routes_follow_now else R.string.routes_follow_now_route),
            style = plain(),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = GAP).testTag("route-following"),
        )
        return
    }
    // That dry weather is near.
    Eased(wait) { Text(it, Modifier.padding(top = GAP).testTag("route-preview-wait"), style = plain()) }
    // Why the server says it may not be followed after all comes in the button's place.
    val refused = (press as? RoutePress.Failed)?.why == RouteProblem.NOT_FOLLOWABLE
    val asks =
        Asks(
            loading = press == RoutePress.Loading,
            rests =
                press == RoutePress.Loading || (press is RoutePress.Failed && waitS != null),
        )
    Eased(asks.takeUnless { refused }) { now ->
        Row(
            Modifier.fillMaxWidth().padding(top = if (actions.phoneSheet) 0.dp else GAP),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainButton(
                onClick = actions.onFollow,
                enabled = !now.rests,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("route-follow"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                // On its way, the button itself says so, and nothing under it moves.
                AnimatedContent(
                    now.loading,
                    transitionSpec = { fadeIn(Motion.small()) togetherWith fadeOut(Motion.small()) using SizeTransform(clip = false) },
                    contentAlignment = Alignment.Center,
                    label = "the words of Follow",
                ) { loading ->
                    Leaving(loading != now.loading) {
                        if (loading) {
                            Text(
                                words.press(RoutePress.Loading, outing, waitS, followed?.name),
                                Modifier.pressSaid(),
                                style = ButtonWords(),
                            )
                        } else {
                            Text(
                                stringResource(if (outing) R.string.routes_follow_start else R.string.routes_follow_start_route),
                                style = ButtonWords(),
                            )
                        }
                    }
                }
            }
            val more = stringResource(R.string.nav_more)
            FramedButton(
                onClick = onMore,
                modifier = Modifier.size(48.dp).semantics { contentDescription = more }.testTag("route-more"),
                contentPadding = PaddingValues(0.dp),
            ) { WebIcon(R.drawable.ic_web_ellipsis, size = 22.dp) }
        }
    }
    // Why it did not go, or that the route was updated meanwhile and the press has to be made again.
    Eased(press?.takeUnless { it == RoutePress.Loading }?.let { words.press(it, outing, waitS, followed?.name) }) {
        Text(it, Modifier.padding(top = 8.dp).pressSaid(), style = plain())
    }
}

/** What the button shows, kept while it leaves: it [loading] the line, and it [rests] when a press would do nothing. */
private data class Asks(
    val loading: Boolean,
    val rests: Boolean,
)

@Composable
private fun ButtonWords() = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, lineHeight = 21.sp)

private fun Modifier.pressSaid() = semantics { liveRegion = LiveRegionMode.Polite }.testTag("route-follow-state")

// --------------------------------------------------------------------------------------------------------------------
// The foot

/** The panel's last words, small and quiet: when an outing was checked, what the app does not do, and whose the route is. */
@Composable
private fun Foot(
    preview: RoutePreview,
    follow: Boolean,
    whole: Boolean,
    words: RouteWords,
    modifier: Modifier,
) {
    Column(modifier) {
        // The last row's line, as each row has one over it.
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val checked = preview.reviewedOn?.let { stringResource(R.string.routes_follow_reviewed, days()(it)) }
        val note = listOfNotNull(checked, stringResource(R.string.routes_follow_note_app).takeIf { follow }).joinToString(" ")
        if (note.isNotEmpty()) {
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp).testTag("route-follow-note"),
            )
        }
        val summary = preview.summary
        if (whole && !summary.boat && !summary.outing && summary.activity == RouteActivity.WALKING) {
            preview.roadM?.let { metres ->
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.routes_details_road), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(
                        words.distance(metres.toDouble()),
                        Modifier.testTag("route-details-road"),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        if (preview.notice.byWalker) {
            WalkerCredit(preview.notice, preview.notes)
        } else {
            Credit(preview.notice, dated = true, addedOn = preview.addedOn)
        }
    }
}

/** Who has made a walker's route, or that walkers have where not even that is known. Never the catalogue. */
@Composable
internal fun madeBy(notice: RouteNotice): String {
    if (notice.author == null && notice.licence == null) return stringResource(R.string.routes_community_walkers)
    return "${notice.author ?: stringResource(R.string.routes_community_anonymous)}, ${stringResource(R.string.routes_preview_walker)}"
}

/** What the licence of a walker's route asks for beside their name: what it was made from, what was changed, and the licence itself. */
@Composable
private fun WalkerCredit(
    notice: RouteNotice,
    notes: WalkerNotes?,
) {
    val browser = LocalUriHandler.current
    Column(Modifier.padding(vertical = 12.dp).testTag("route-credit"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        notes?.original?.let {
            val whose = listOfNotNull(it.author, it.licence.replace('-', ' ')).joinToString(", ")
            Small("${stringResource(R.string.routes_community_original, it.title)} · $whose", "route-original")
        }
        notes?.changes?.let { Small(it, "route-changes") }
        notice.licence?.let { CreditLink(it.label, "route-licence") { browser.openUri(it.url) } }
    }
}

/**
 * What the licence asks for wherever anything of the catalogue is shown: the source, the licence, and that the data has been processed. A
 * link is there only when the answer names exactly the known address, and opens only when pressed. A [dated] one also has the days of it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Credit(
    notice: RouteNotice,
    dated: Boolean = false,
    addedOn: String? = null,
) {
    val browser = LocalUriHandler.current
    val style = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.padding(vertical = 12.dp).testTag("route-credit")) {
        if (dated) {
            val day = days()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                addedOn?.let { Dated(R.string.routes_details_added, day(it), "route-details-added") }
                notice.sourceDay?.let { Dated(R.string.routes_details_updated, day(it), "route-details-updated") }
            }
        }
        Text(
            (if (dated) "${stringResource(R.string.routes_details_source)} · " else "") +
                "Turrutebasen ${notice.attribution}, ${stringResource(R.string.routes_credit_processed)}.",
            style = style,
            color = muted,
            modifier = if (dated) Modifier.testTag("route-details-source") else Modifier,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            notice.licence?.let { CreditLink(it.label, "route-licence") { browser.openUri(it.url) } }
            if (notice.sourceUrl == DATASET_URL) CreditLink("Turrutebasen", "route-data") { browser.openUri(DATASET_URL) }
        }
    }
}

/** A `YYYY-MM-DD` as it is written in the app's language: "29. feb. 2024". */
@Composable
internal fun days(): (String) -> String {
    val language = AppLocale.of(LocalConfiguration.current).tag
    return remember(language) {
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.forLanguageTag(language))
        return@remember { day: String -> format.format(LocalDate.parse(day)) }
    }
}

/** "Lagt til i TurLink 29. feb. 2024", on one line. */
@Composable
private fun Dated(
    label: Int,
    day: String,
    tag: String,
) = Small("${stringResource(label)} $day", tag)

@Composable
private fun Small(
    text: String,
    tag: String,
) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.testTag(tag),
)

@Composable
private fun CreditLink(
    text: String,
    tag: String,
    onPress: () -> Unit,
) = TextButton(
    onClick = { runCatching(onPress) },
    modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag(tag),
) { Text(text) }

private const val DATASET_URL = "https://data.norge.no/nb/datasets/7872ef3d-f9b7-3743-9efe-42fff216133d/turrutebasen"
