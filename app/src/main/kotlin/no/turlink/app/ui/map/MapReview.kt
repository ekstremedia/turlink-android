package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.MenuEntry
import no.turlink.app.trips.Review
import no.turlink.app.trips.ReviewMenu
import no.turlink.app.trips.ReviewStatus
import no.turlink.app.trips.ReviewTrip
import no.turlink.app.trips.Trimming
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import kotlin.math.min

/** What the review's buttons do; the screen decides (the permissions are its). */
internal class ReviewActions(
    val onClose: () -> Unit,
    val onProgress: (Double) -> Unit,
    val onPlay: () -> Unit,
    val onFollow: () -> Unit,
    val onEdit: () -> Unit,
    val onRecord: () -> Unit,
    val onGpx: (ReviewTrip) -> Unit,
    val onRename: (ReviewTrip) -> Unit,
    val onDelete: (ReviewTrip) -> Unit,
    val onShare: (ReviewTrip) -> Unit,
    val onOpenPage: (ReviewTrip) -> Unit,
    val onTrim: (ReviewTrip) -> Unit,
    val onStats: () -> Unit = {},
    val onSuggest: ((ReviewTrip) -> Unit)? = null,
)

/**
 * The review's top card (`map-review`, R41): the trip's name, a way back to the map, its menu and its three numbers. While the trip is
 * being read it says so (`map-review-loading`), and when it could not be read it says that (`map-review-failed`). The trimmer ([trimming],
 * R44) says what is kept and needs the room on the map: the numbers are away while it is shown. [trim] is the menu's row for it.
 */
@Composable
internal fun ReviewTop(
    review: Review,
    languageTag: String,
    actions: ReviewActions,
    modifier: Modifier = Modifier,
    trimming: Trimming? = null,
    trim: MenuEntry? = null,
    choices: (@Composable () -> Unit)? = null,
) {
    val trip = review.trip
    val style = NumbersFormat.style(languageTag)
    Pane(modifier = modifier.fillMaxWidth().testTag("map-review")) {
        Column(Modifier.padding(horizontal = SheetInset, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            var menu by remember { mutableStateOf(false) }
            Box {
                RouteCardHead(
                    name =
                        when {
                            trip == null -> ""
                            trip.running -> stringResource(R.string.map_trips_unfinished)
                            else -> rowTitle(trip.name, trip.startedAtMs, trip.utcOffsetS)
                        },
                    onOpen = null,
                    onClose = actions.onClose,
                    star = {
                        if (trip != null && ReviewMenu.entries(trip).isNotEmpty()) TripMenuButton(trip, CrossAtEdge) { menu = true }
                    },
                    titleTag = "map-review-title",
                    closeTag = "map-review-close",
                    closeLabel = stringResource(R.string.map_review_close),
                )
                // It hangs from the card, not from its button, so that it ends where the card's words do and the map's tools stay in sight.
                if (trip != null) {
                    Box(Modifier.align(Alignment.BottomEnd)) {
                        TripMenu(trip, trim.takeIf { trimming == null }, actions, menu) { menu = false }
                    }
                }
            }
            if (trimming == null && trip != null && !trip.running && (trip.onDevice || trip.onServer) && trip.startedAtMs > 0) {
                val whenWalked =
                    remember(trip.startedAtMs, trip.endedAtMs, trip.utcOffsetS, languageTag) {
                        FinderDates.review(trip.startedAtMs, trip.endedAtMs, trip.utcOffsetS, languageTag)
                    }
                Text(
                    whenWalked,
                    modifier = Modifier.testTag("map-review-date"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (trimming == null) choices?.invoke()
            val failed = review.status == ReviewStatus.FAILED || (review.status == ReviewStatus.READY && trip == null)
            val loading = !failed && (review.status == ReviewStatus.LOADING || (trimming != null && trimming.subject == null))
            val open = expandVertically(Motion.pane()) + Motion.fade()
            val fold = shrinkVertically(Motion.pane()) + Motion.fadeAway()
            MotionPane(loading, open, fold) {
                Text(
                    stringResource(R.string.map_review_loading),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("map-review-loading"),
                )
            }
            if (failed) {
                Text(
                    stringResource(R.string.map_review_failed),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("map-review-failed").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // A friend's trip says whose it is, and that the ends the sharer chose to hide are not in it.
            MotionPane(trip?.owner?.takeIf { review.status == ReviewStatus.READY }, open, fold) {
                Text(
                    stringResource(R.string.map_review_shared_by, it),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("map-review-owner"),
                )
            }
            MotionPane(trip?.takeIf { review.status == ReviewStatus.READY && trimming == null }, open, fold) { ReviewNumbers(it, style) }
        }
    }
}

/** Keep the recorded distance, ascent and elapsed time, with the same wrapping figures as an opened route. */
@Composable
private fun ReviewNumbers(
    trip: ReviewTrip,
    style: NumbersFormat.Style,
) {
    RouteFigures(
        listOf(
            RouteFigure(
                "map-review-distance",
                stringResource(R.string.map_numbers_distance),
                trip.distanceM?.let { NumbersFormat.distanceKm(it, style) } ?: DASH,
            ),
            RouteFigure(
                "map-review-ascent",
                stringResource(R.string.map_numbers_ascent),
                NumbersFormat.metres(trip.ascentM, style),
            ),
            RouteFigure(
                "map-review-time",
                stringResource(R.string.map_numbers_time),
                trip.durationS?.let { NumbersFormat.runningTime((it * MS).toLong()) } ?: DASH,
            ),
        ),
    )
}

private const val DASH = "–"
private const val MS = 1000.0

/** The three dots of the trip's menu (`map-trip-menu-{uuid}`). */
@Composable
private fun TripMenuButton(
    trip: ReviewTrip,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    val more = stringResource(R.string.map_review_menu)
    IconButton(
        onClick = onOpen,
        modifier = modifier.size(48.dp).semantics { contentDescription = more }.testTag("map-trip-menu-${trip.uuid}"),
    ) { WebIcon(R.drawable.ic_web_ellipsis, size = 22.dp) }
}

/** How wide the trip's menu is with letters of the usual size, and how much larger ones may widen it: no wider than the card. */
private val TripMenuWide = 208.dp
private const val TRIP_MENU_GROWS_TO = 1.45f

/**
 * The rows [ReviewMenu] says the trip has. A synced walk starts with its owner's statistics.
 * A friend's trip offers the GPX alone where the share allows it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TripMenu(
    trip: ReviewTrip,
    trim: MenuEntry?,
    actions: ReviewActions,
    open: Boolean,
    onClose: () -> Unit,
) {
    val wide = TripMenuWide * LocalDensity.current.fontScale.coerceIn(1f, TRIP_MENU_GROWS_TO)
    DropdownMenu(
        // A window of its own: it is not to float over another screen.
        expanded = open && LocalInFront.current,
        onDismissRequest = onClose,
        offset = DpOffset(-wide, 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        // A menu is its own window: the root's testTagsAsResourceId does not reach into it, and the rows would have no id to test by.
        modifier = Modifier.width(wide).semantics { testTagsAsResourceId = true },
    ) {
        if (ReviewMenu.mayEdit(trip) && actions.onSuggest != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.contribute_suggest)) },
                leadingIcon = { WebIcon(R.drawable.ic_web_route, tint = MaterialTheme.colorScheme.secondary) },
                onClick = {
                    onClose()
                    actions.onSuggest(trip)
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("walk-suggest"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.contribute_edit)) },
                leadingIcon = { WebIcon(R.drawable.ic_web_pencil, tint = MaterialTheme.colorScheme.secondary) },
                onClick = {
                    onClose()
                    actions.onEdit()
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("walk-edit"),
            )
        }
        ReviewMenu.entries(trip, trim).forEach { entry ->
            val row = rowOf(entry, actions)
            DropdownMenuItem(
                text = { Text(stringResource(row.label)) },
                leadingIcon = { WebIcon(row.icon, tint = MaterialTheme.colorScheme.secondary) },
                onClick = {
                    onClose()
                    row.act(trip)
                },
                enabled = entry != MenuEntry.TRIM_WAITING,
                modifier = Modifier.heightIn(min = 48.dp).testTag("map-trip-${row.tag}-${trip.uuid}"),
            )
        }
    }
}

/** One row of the trip's menu. */
private class MenuRow(
    @StringRes val label: Int,
    val tag: String,
    @DrawableRes val icon: Int,
    val act: (ReviewTrip) -> Unit,
)

private fun rowOf(
    entry: MenuEntry,
    actions: ReviewActions,
): MenuRow =
    when (entry) {
        MenuEntry.STATS -> MenuRow(R.string.nav_stats, "stats", R.drawable.ic_web_chart_spline) { actions.onStats() }
        MenuEntry.GPX -> MenuRow(R.string.map_trips_gpx, "gpx", R.drawable.ic_web_download, actions.onGpx)
        MenuEntry.SHARE -> MenuRow(R.string.map_trips_share, "share", R.drawable.ic_web_eye, actions.onShare)
        MenuEntry.OPEN_PAGE -> MenuRow(R.string.map_trips_open_page, "page", R.drawable.ic_web_route, actions.onOpenPage)
        MenuEntry.RENAME -> MenuRow(R.string.map_trips_rename, "rename", R.drawable.ic_web_pen_line, actions.onRename)
        MenuEntry.TRIM -> MenuRow(R.string.map_trips_trim, "trim", R.drawable.ic_web_scissors, actions.onTrim)
        MenuEntry.TRIM_WAITING -> MenuRow(R.string.map_trips_trim_waiting, "trim-waiting", R.drawable.ic_web_scissors, actions.onTrim)
        MenuEntry.DELETE -> MenuRow(R.string.map_trips_delete, "delete", R.drawable.ic_web_trash_2, actions.onDelete)
    }

/**
 * The review's foot (`map-review-controller`): the height profile with its handle, the distance so far, play, Follow, the pencil and
 * Record trip. Follow is what the pane is for and is the filled button; Record is as big as in the dock and stands beside it
 * or below it when the labels need more width. Touching the slider pauses playback (R41).
 */
@Composable
internal fun ReviewController(
    review: Review,
    languageTag: String,
    actions: ReviewActions,
    modifier: Modifier = Modifier,
    /** Not on a low screen, as on the web: the map keeps the room. */
    showProfile: Boolean = true,
) {
    val trip = review.trip?.takeIf { review.status == ReviewStatus.READY } ?: return
    val style = NumbersFormat.style(languageTag)
    val heights = trip.samples.mapNotNull { it.ele }
    val total = trip.samples.lastOrNull()?.alongM ?: 0.0
    val so =
        trip.samples.takeIf { it.isNotEmpty() }?.let { s -> s[(review.progress * (s.size - 1)).toInt().coerceIn(0, s.lastIndex)].alongM }
            ?: 0.0
    val progress = stringResource(R.string.map_review_progress, kilometres(so, style), kilometres(total, style))
    val slider = stringResource(R.string.map_review_slider)
    Pane(modifier = modifier.fillMaxWidth().testTag("map-review-controller")) {
        FoldingRouteSheet(progress) {
            // Scrolled where large text on a low screen leaves it less room than it needs: it never lies over the review's card.
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SheetInset, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (showProfile) {
                    Profile(
                        if (heights.size >= 2) Numbers.Profile.Drawn(heights) else Numbers.Profile.Waiting,
                        line = MaterialTheme.colorScheme.secondary,
                        filled = true,
                        tag = "map-review-profile",
                    )
                }
                Slider(
                    value = review.progress.toFloat(),
                    onValueChange = { actions.onProgress(it.toDouble()) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = slider
                                stateDescription = progress
                            }.testTag("map-review-handle"),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val play = stringResource(if (review.playing) R.string.map_review_pause else R.string.map_review_play)
                    FramedButton(
                        onClick = actions.onPlay,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = play }
                                .testTag("map-review-play"),
                    ) { WebIcon(if (review.playing) R.drawable.ic_web_pause else R.drawable.ic_web_play, size = 18.dp) }
                    Text(
                        progress,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).testTag("map-review-progress"),
                    )
                    // The pencil edits places and photos: it is the owner's, never a friend's or a link's.
                    if (ReviewMenu.mayEdit(trip)) {
                        val edit = stringResource(R.string.map_review_edit)
                        FramedButton(
                            onClick = actions.onEdit,
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = edit }.testTag("map-review-edit"),
                        ) { WebIcon(R.drawable.ic_web_pencil, size = 18.dp) }
                    }
                }
                val follow: @Composable (Modifier) -> Unit = { place ->
                    MainButton(
                        onClick = actions.onFollow,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = place.heightIn(min = 52.dp).testTag("map-review-follow"),
                    ) { Text(stringResource(R.string.map_follow_start), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
                }
                if (LocalDensity.current.fontScale >= STACK_FROM_FONT_SCALE) {
                    follow(Modifier.fillMaxWidth())
                    RecordButton("map-review-record", actions.onRecord, Modifier.fillMaxWidth(), 52.dp)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        follow(Modifier.weight(1f))
                        RecordButton("map-review-record", actions.onRecord, Modifier.ownWidth(RECORD_AT_MOST), 52.dp)
                    }
                }
            }
        }
    }
}

/** From text this large on, two buttons side by side would break their words on a narrow phone. */
private const val STACK_FROM_FONT_SCALE = 1.5f

/** The part of the row that Record may have: Follow is the main button of the two, also where Record's words are long. */
private const val RECORD_AT_MOST = 0.43f

/** As wide as what is in it needs for one line, and at most [share] of what there is. */
private fun Modifier.ownWidth(share: Float): Modifier =
    layout { measurable, room ->
        val width = min(measurable.maxIntrinsicWidth(room.maxHeight), (room.maxWidth * share).toInt())
        val placeable = measurable.measure(room.copy(minWidth = width, maxWidth = width))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

private fun kilometres(
    metres: Double,
    style: NumbersFormat.Style,
): String = NumbersFormat.distanceKm(metres, style).substringBefore('\u00a0')
