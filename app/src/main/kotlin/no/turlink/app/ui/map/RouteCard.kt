package no.turlink.app.ui.map

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.displayNumber
import no.turlink.app.routes.partsInOrder
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.social.requestFocusIfAttached
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.WebIcon

/** Same name and actions at every height, including the head of an opened walk. */
@Composable
internal fun RouteCardHead(
    name: String,
    onOpen: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    star: @Composable (() -> Unit)? = null,
    singleLine: Boolean = false,
    walkInfo: Boolean = false,
    titleTag: String = "route-preview-title",
    closeTag: String = "map-finder-close",
    closeLabel: String = stringResource(R.string.nav_close),
) {
    val title = remember { FocusRequester() }
    val style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
    val measure = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Keep both touch targets full size without breaking the name across the last few letters.
        val stack =
            with(LocalDensity.current) {
                !singleLine &&
                    star != null &&
                    fontScale >= 1.5f &&
                    measure.measure(name, style, softWrap = false).size.width > constraints.maxWidth - 96.dp.roundToPx()
            }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val heading =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .focusRequester(title)
                    .then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier.focusable())
                    .wrapContentHeight()
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }.testTag(titleTag)
            if (walkInfo) {
                // The circle belongs to the same 48 dp action, even when the name is truncated.
                Row(heading, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
                    WebIcon(R.drawable.ic_web_info, tint = MaterialTheme.colorScheme.secondary)
                }
            } else {
                Text(
                    name,
                    modifier = heading,
                    maxLines = if (singleLine) 1 else 2,
                    softWrap = !singleLine,
                    overflow = TextOverflow.Ellipsis,
                    style = style,
                )
            }
            if (stack) {
                Column {
                    star?.invoke()
                    CloseCross(closeLabel, closeTag, onClose)
                }
            } else {
                star?.invoke()
                CloseCross(closeLabel, closeTag, onClose)
            }
        }
    }
    // Also return here when Back folds the details into a card. A late preview change only updates the live name.
    if (LocalInFront.current) {
        LaunchedEffect(title) {
            withFrameNanos { }
            title.requestFocusIfAttached()
        }
    }
}

/** The title can be painted from the tile before the catalogue answers, also with the preceding tile format. */
private fun Trail.name(
    words: RouteWords,
    trips: TripTexts,
): String =
    when (this) {
        is Trail.Walk -> trips.title(row)
        is Trail.Public -> words.titleOnMap(hit.name, hit.number, hit.activity, hit.boat, hit.place)
    }

@Composable
private fun Trail.facts(
    words: RouteWords,
    trips: TripTexts,
    open: OpenRoute?,
    pages: Boolean = false,
    minutes: Int? = null,
): List<String> =
    when (this) {
        is Trail.Walk ->
            listOfNotNull(
                row.owner ?: stringResource(
                    R.string.routes_yours,
                ),
                row.distanceM?.let(trips::distance),
                trips.day(row).ifBlank {
                    null
                },
            )
        is Trail.Public -> {
            val preview = open?.preview
            val part = open?.part?.let { preview?.parts?.getOrNull(it) }
            val length = if (preview == null) hit.lengthM?.let(words::distance) else words.previewLength(preview, part)
            val time = minutes?.let { stringResource(R.string.routes_time_about, routeDuration(it, words)) }
            val number =
                when {
                    part != null && preview != null && !pages && preview.partsInOrder().isEmpty() ->
                        stringResource(R.string.routes_parts_of, words.count(part.displayNumber), words.count(preview.summary.sections))
                    part != null -> words.part(part)
                    preview != null -> null
                    hit.position != null && (hit.parts ?: 0) > 1 -> stringResource(R.string.routes_parts_one, words.count(hit.position))
                    else -> null
                }
            val grade =
                when (preview?.summary?.grade ?: hit.grade) {
                    "easy" -> R.string.routes_grade_easy
                    "medium" -> R.string.routes_grade_medium
                    "demanding" -> R.string.routes_grade_demanding
                    "expert" -> R.string.routes_grade_expert
                    else -> null
                }
            when {
                number != null -> listOfNotNull(number, length)
                preview?.summary?.byWalker == true -> listOfNotNull(length, stringResource(R.string.routes_community_walkers))
                else -> listOfNotNull(length, time, grade?.let { stringResource(it) })
            }
        }
    }

/** Drop trailing facts, never a fraction of a word or a digit. */
@Composable
private fun CardFacts(
    facts: List<String>,
    modifier: Modifier = Modifier,
) {
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 19.sp)
    val measure = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val fits =
            (facts.size downTo 1).firstOrNull { n ->
                measure.measure(facts.take(n).joinToString(" · "), style, softWrap = false).size.width <= constraints.maxWidth
            }
        if (fits !=
            null
        ) {
            Text(facts.take(fits).joinToString(" · "), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Travelling between nearby routes keeps the same press and page order at both heights. */
@Composable
internal fun RoutePages(
    view: RouteView,
    words: RouteWords,
    onPage: (Int) -> Unit,
    onPick: () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale >= 1.35f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
        // At large sizes give both arrows their full targets before measuring the localized count.
        val count = if (stacked) Modifier.weight(1f, fill = false) else Modifier
        Box(
            count
                .clickable(
                    role = Role.Button,
                    onClick = onPick,
                ).testTag("route-pages")
                .heightIn(min = 48.dp)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.routes_page, words.count(view.index + 1), words.count(view.pages.size)),
                style = MaterialTheme.typography.bodyMedium,
                modifier =
                    Modifier.semantics {
                        liveRegion =
                            LiveRegionMode.Polite
                    },
            )
        }
        for (next in listOf(false, true)) {
            val label = stringResource(if (next) R.string.routes_next else R.string.routes_previous)
            IconButton(
                onClick = { onPage(view.index + if (next) 1 else -1) },
                modifier =
                    Modifier
                        .size(
                            48.dp,
                        ).testTag(if (next) "route-next" else "route-previous")
                        .semantics { contentDescription = label },
            ) {
                WebIcon(R.drawable.ic_web_chevron_right, Modifier.rotate(if (next) 0f else 180f), size = 22.dp)
            }
        }
    }
}

/** A local page change keeps the camera still and the memory of this spot intact. */
@Composable
internal fun RouteCard(
    view: RouteView,
    open: OpenRoute?,
    words: RouteWords,
    star: PaneStar?,
    showcase: RouteShowcase?,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onPage: (Int) -> Unit,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
    onPart: (Int) -> Unit = { onOpen() },
    onBodyHeight: (Int) -> Unit = {},
) {
    val item = view.current ?: return
    val trips = tripTexts(AppLocale.of(LocalConfiguration.current).tag)
    val pages = view.pages.size > 1
    val swipes =
        if (!pages) {
            Modifier
        } else {
            Modifier.pointerInput(view) {
                var across = 0f
                detectHorizontalDragGestures(
                    onDragStart = { across = 0f },
                    onDragEnd = {
                        if (kotlin.math.abs(across) >= 32.dp.toPx()) onPage(view.index + if (across < 0) 1 else -1)
                    },
                ) { _, dx -> across += dx }
            }
        }
    Pane(modifier.fillMaxWidth().onGloballyPositioned { showcase?.cardBounds = it.boundsInRoot() }) {
        val name = open?.preview?.summary?.let(words::title) ?: open?.pick?.let(words::title) ?: item.name(words, trips)
        val inset = Modifier.padding(start = 16.dp, end = 4.dp)
        val heading: @Composable () -> Unit = {
            RouteCardHead(
                name,
                onOpen,
                onClose,
                star = star?.let { { Star(it) } },
                singleLine = true,
                walkInfo = item is Trail.Walk && item.row.owner == null,
            )
        }
        FoldingRouteSheet(name, openDetails = onOpen, foldedTitle = { Box(inset) { heading() } }) {
            Column(
                Modifier
                    .animateContentSize(Motion.pane())
                    // Report the destination size, including a newly loaded section strip, before the animation finishes.
                    .onSizeChanged { onBodyHeight(it.height) }
                    .then(swipes)
                    .testTag("route-card")
                    .clickable(role = Role.Button, onClick = onOpen)
                    .then(inset),
            ) {
                heading()
                val preview = open?.preview
                val minutes =
                    showcase
                        ?.takeIf { preview != null && it.story.summary.id == preview.summary.id && it.story.revision == preview.revision }
                        ?.terrain
                        ?.get(open?.part)
                        ?.minutes
                val facts = item.facts(words, trips, open, pages, minutes)
                val pager: (@Composable () -> Unit)? = if (pages) ({ RoutePages(view, words, onPage, onPick) }) else null
                CardLine(facts, pager)
                if (preview != null && open.part != null) {
                    PartStrip(preview, open.part, opened = false, modifier = Modifier.padding(end = 12.dp), onPart = onPart)
                }
            }
        }
    }
}

/** The same page controls sit below the two heading actions on a card and in its details. */
@Composable
internal fun CardLine(
    facts: List<String>,
    pages: (@Composable () -> Unit)?,
) {
    val stacked = LocalDensity.current.fontScale >= 1.35f
    if (pages == null || stacked) {
        CardFacts(facts, Modifier.fillMaxWidth().padding(end = 12.dp, bottom = if (pages == null) 16.dp else 0.dp, top = 4.dp))
        if (pages != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { pages() }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CardFacts(facts, Modifier.weight(1f))
            pages()
        }
    }
}

/** A direct review can still offer every route at the original crossing. */
internal fun reviewChoices(
    view: RouteView,
    words: RouteWords,
    show: () -> Unit,
): (@Composable () -> Unit)? =
    if (!view.hasAlternatives) {
        null
    } else {
        {
            TextButton(onClick = show, modifier = Modifier.heightIn(min = 48.dp).testTag("map-review-choices")) {
                Text(stringResource(R.string.routes_here, words.count(view.pages.size)))
            }
        }
    }

/** More than five hits start here. The chooser reads no previews of its own. */
@Composable
internal fun RoutePicker(
    view: RouteView,
    words: RouteWords,
    onPage: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trips = tripTexts(AppLocale.of(LocalConfiguration.current).tag)
    Pane(modifier.fillMaxWidth().heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.54f).testTag("route-pick")) {
        val heading = stringResource(R.string.routes_here, words.count(view.pages.size))
        FoldingRouteSheet(heading, close = onClose) {
            Column {
                RouteCardHead(
                    heading,
                    null,
                    onClose,
                    Modifier.padding(start = 16.dp, end = 4.dp),
                    titleTag = "route-pick-title",
                )
                LazyColumn {
                    itemsIndexed(view.pages) { index, item ->
                        val current = view.marksChoice && view.index == index
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = current,
                                    interactionSource =
                                        rememberTrailSource(
                                            item,
                                        ),
                                    indication = LocalIndication.current,
                                    onClick = {
                                        onPage(index)
                                    },
                                ).testTag("route-choice-$index")
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name(words, trips), style = MaterialTheme.typography.titleSmall)
                                CardFacts(item.facts(words, trips, null))
                            }
                            if (current) {
                                // Selectable already announces the current row.
                                Text(
                                    "✓",
                                    modifier = Modifier.clearAndSetSemantics { },
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
