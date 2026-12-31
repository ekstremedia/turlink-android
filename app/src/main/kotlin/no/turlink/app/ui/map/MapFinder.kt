package no.turlink.app.ui.map

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.follow.FollowText
import no.turlink.app.map.FinderSearch
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owners
import no.turlink.app.recording.TripNames
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.FinderStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.fieldColors
import no.turlink.app.ui.theme.words
import no.turlink.app.ui.theme.wordsAtStart

/** A trip's name as the lists show it (R16): its own, else the day, in the language of the app. */
@Composable
internal fun rowTitle(
    name: String?,
    startedAtMs: Long,
    utcOffsetS: Int,
): String {
    val months = stringResource(R.string.trip_name_months)
    val pattern = stringResource(R.string.trip_name_day_month)
    return name?.takeIf { it.isNotBlank() }
        ?: TripNames.day(startedAtMs, utcOffsetS, months) { day, month -> String.format(pattern, day, month) }
}

/** How a list writes a trip, in the language of the app. */
internal class TripTexts(
    private val style: NumbersFormat.Style,
    private val months: String,
    private val dayPattern: String,
    private val languageTag: String,
) {
    /** Its own name, else its day (R16), else its sharer's name. */
    fun title(row: FinderRow): String =
        row.name?.takeIf { it.isNotBlank() }
            ?: row.startedAtMs?.let { TripNames.day(it, row.utcOffsetS, months) { day, month -> String.format(dayPattern, day, month) } }
            ?: row.owner.orEmpty()

    fun day(row: FinderRow): String = row.startedAtMs?.let { FinderDates.format(it, row.utcOffsetS, languageTag) }.orEmpty()

    fun distance(metres: Double): String = NumbersFormat.listDistance(metres, style)

    /** How far away it is: in metres under a kilometre, since what lies beside one is not "0 km from you". */
    fun away(metres: Double): String = FollowText.way(metres, style)

    /** The length a row shows (`3,2 km`), or nothing while the trip is being recorded elsewhere. */
    private fun length(row: FinderRow): String = row.distanceM?.let(::distance).orEmpty()

    /** The line under the name: "{place} · {length}". */
    fun detail(
        row: FinderRow,
        place: String,
    ): String = length(row).let { if (it.isEmpty()) place else "$place · $it" }

    /** Whether every word of [query] is in the row: its name and its length, and its day where the list shows that. */
    fun matches(
        query: String,
        row: FinderRow,
        withDay: Boolean,
    ): Boolean = FinderSearch.matches(query, "${title(row)} ${if (withDay) day(row) else ""} ${length(row)}")
}

@Composable
internal fun tripTexts(languageTag: String): TripTexts {
    val months = stringResource(R.string.trip_name_months)
    val pattern = stringResource(R.string.trip_name_day_month)
    return remember(languageTag, months, pattern) { TripTexts(NumbersFormat.style(languageTag), months, pattern, languageTag) }
}

/**
 * The pane of a list of trips over the map: its name, a close button and a search field, then [content]. The ids are [tag] and
 * `-close` and `-search`. "Mine spor" is one of these.
 */
@Composable
internal fun TripsPane(
    title: String,
    search: String,
    tag: String,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** What its ground has round it ([toTheEdges]). */
    around: PaddingValues = NothingAround,
    content: @Composable ColumnScope.() -> Unit,
) {
    Pane(modifier = modifier.fillMaxWidth().testTag(tag), shape = SheetShape, around = around) {
        BoxWithConstraints {
            // Too low for the name over the field (a phone on its side with the keyboard up): the cross stands beside the field, which
            // keeps its place in the composition, and so its focus and its keyboard.
            val low = constraints.hasBoundedHeight && maxHeight < LOW_PANE
            val cross = @Composable { CloseCross(stringResource(R.string.nav_close), "$tag-close", onClose, CrossAtEdge) }
            Column(Modifier.padding(horizontal = SheetInset, vertical = if (low) 4.dp else 12.dp), Arrangement.spacedBy(8.dp)) {
                if (!low) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(title, style = MaterialTheme.typography.titleMedium.words())
                        cross()
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = onQuery,
                        placeholder = { Text(search) },
                        singleLine = true,
                        shape = ButtonShape,
                        colors = fieldColors(),
                        modifier = Modifier.weight(1f).testTag("$tag-search").fieldAutofill(),
                    )
                    if (low) cross()
                }
                content()
            }
        }
    }
}

/** A pane lower than this has no room for its name over its search field. */
private val LOW_PANE = 200.dp

/** A line of a list's pane that says how it is: nothing found, still reading, could not be read. */
@Composable
internal fun PaneLine(
    @StringRes text: Int,
    tag: String,
) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 4.dp).testTag(tag),
    )
}

/** How tall a list of trips gets before it scrolls: the map stays in view over it. */
internal const val LIST_MAX_DP = 360

/**
 * "Mine og delte", the finder's other view (R39, D48): the person's own and shared routes to walk. "Shared with me" is what friends shared;
 * "Own trips nearby" are the person's own within 10 km, said to be their own. All of their own trips are in "Mine spor", which a button
 * here opens. A group without rows says why, and never that nobody shared anything when the list could not be read. "Add GPX tracks"
 * answers "not ready yet". Before those groups stand the favourite marked routes (R51), which the field filters too; its search key
 * opens the first row that can be opened.
 */
@Composable
internal fun MineAndShared(
    groups: FinderGroups?,
    query: String,
    status: FinderStatus,
    /** The list of what friends shared was read. */
    sharedKnown: Boolean,
    signedIn: Boolean,
    languageTag: String,
    onQuery: (String) -> Unit,
    onOpen: (FinderRow) -> Unit,
    onMine: () -> Unit,
    onSignIn: () -> Unit,
    onAdd: () -> Unit,
    /** Null where there are none to show. */
    favourites: FavouritesUi? = null,
    modifier: Modifier = Modifier,
    scroll: LazyListState = rememberLazyListState(),
) {
    val texts = tripTexts(languageTag)
    val shared = remember(groups, query, texts) { groups?.shared.orEmpty().filter { texts.matches(query, it, withDay = false) } }
    val nearby = remember(groups, query, texts) { groups?.nearby.orEmpty().filter { texts.matches(query, it, withDay = true) } }
    val searching = query.isNotBlank()
    // Where the person was when the view was shown: how far a start is, as a row of the list says it.
    val from = remember { favourites?.position }
    val goneText = stringResource(R.string.routes_favourite_gone)
    val state = favourites?.state ?: FavouritesState()
    val words = favourites?.words
    val kept =
        remember(state.list, words, from, goneText) {
            if (words == null) emptyList() else favouriteRows(state.list.orEmpty(), words, from, goneText)
        }.filter { FinderSearch.matches(query, it.searched) }
    val group =
        favourites?.let {
            FavouritesGroup(
                rows = kept,
                unread = state.unread != null && signedIn,
                guest = state.owner == Owners.GUEST,
                notice = state.notice,
                onOpen = it.onOpen,
                onRemove = it.onRemove,
                onRetry = it.onRetry,
            )
        }
    val keyboard = LocalSoftwareKeyboardController.current
    Column(modifier.fillMaxWidth().testTag("map-finder-mine-view")) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            placeholder = { Text(stringResource(R.string.map_finder_search)) },
            singleLine = true,
            shape = ButtonShape,
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(onSearch = {
                    keyboard?.hide()
                    // The first row that can be opened, the favourites before the trips.
                    val favourite = kept.firstOrNull { it.favourite.opens != null }
                    if (favourite != null) {
                        favourites?.onOpen?.invoke(favourite)
                    } else {
                        (shared + nearby).firstOrNull { it.openable }?.let(onOpen)
                    }
                }),
            modifier = Modifier.fillMaxWidth().testTag("map-finder-search").fieldAutofill(),
        )
        // All of it scrolls together: the panel is as high as it is, also on a low screen.
        LazyColumn(Modifier.weight(1f, fill = false).testTag("map-finder-list"), state = scroll) {
            // A list keeps what is first in sight where it is when something is put before it: a group that is read after the others
            // would come in above the top. This stays first.
            item(key = "top") { Spacer(Modifier.height(1.dp)) }
            if (!signedIn &&
                shared.isEmpty() &&
                !searching
            ) {
                item(key = "guest") { Box(Modifier.moving(this)) { SignInForShared(onSignIn) } }
            }
            group?.let { favouritesGroup(it) }
            groupOf(shared, "map-finder-shared", R.string.map_finder_shared, texts, onOpen) {
                // The sharer's name stands where the place does (the web's row).
                val by = stringResource(R.string.map_review_shared_by, it.owner.orEmpty())
                when {
                    it.openable -> by
                    // Called by its sharer already: it has no name, and no day to be named by.
                    it.name.isNullOrBlank() -> stringResource(R.string.map_finder_unavailable)
                    else -> by + " · " + stringResource(R.string.map_finder_unavailable)
                }
            }
            if (signedIn && shared.isEmpty() && !searching) {
                item(key = "none-shared") {
                    Box(Modifier.moving(this)) {
                        when {
                            sharedKnown -> PaneLine(R.string.map_finder_none_shared, "map-finder-none-shared")
                            status == FinderStatus.READY -> PaneLine(R.string.map_finder_shared_failed, "map-finder-shared-failed")
                        }
                    }
                }
            }
            groupOf(nearby, "map-finder-nearby", R.string.map_finder_own_nearby, texts, onOpen) {
                val date = texts.day(it)
                val away = it.awayM?.let { metres -> stringResource(R.string.map_finder_away, texts.away(metres)) }
                if (away == null) date else "$date · $away"
            }
            // The sign of a position with nothing near it, said only when nobody searched (the web's `none_nearby`).
            if (nearby.isEmpty() && !searching && groups?.hasPosition == true) {
                item(key = "none-nearby") {
                    Box(Modifier.moving(this)) {
                        if (status == FinderStatus.LOADING) {
                            Text(stringResource(R.string.map_mine_loading))
                        } else {
                            PaneLine(R.string.map_finder_own_none_nearby, "map-finder-none-nearby")
                        }
                    }
                }
            }
            if (searching && shared.isEmpty() && nearby.isEmpty() && kept.isEmpty()) {
                item(key = "empty") { Box(Modifier.moving(this)) { PaneLine(R.string.map_finder_empty, "map-finder-empty") } }
            }
            item(key = "more") {
                Column(Modifier.moving(this)) {
                    TextButton(onClick = onMine, modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("map-finder-to-mine")) {
                        Text(stringResource(R.string.map_finder_to_mine))
                    }
                    FramedButton(
                        onClick = onAdd,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("map-finder-add"),
                    ) {
                        Text(stringResource(R.string.map_finder_add))
                    }
                    Text(
                        stringResource(R.string.map_finder_add_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp).testTag("map-finder-add-note"),
                    )
                }
            }
        }
    }
}

/** What "Mine and shared" is told of the favourites, and what it asks of them. */
internal class FavouritesUi(
    val state: FavouritesState,
    val words: RouteWords,
    val position: LonLatPoint?,
    val onOpen: (FavouriteRow) -> Unit,
    val onRemove: (String) -> Unit,
    val onRetry: () -> Unit,
)

/** What a guest has in place of "Shared with me": friends share with an account. */
@Composable
private fun SignInForShared(onSignIn: () -> Unit) {
    Column {
        PaneLine(R.string.map_finder_guest, "map-finder-guest")
        FramedButton(
            onClick = onSignIn,
            modifier = Modifier.heightIn(min = 48.dp).testTag("map-finder-signin"),
        ) {
            Text(stringResource(R.string.map_trips_signin))
        }
    }
}

/** One group of the finder: its heading (`tag`) and its rows, nothing at all when it has none. [place] is what a row says before its length. */
private fun LazyListScope.groupOf(
    rows: List<FinderRow>,
    tag: String,
    @StringRes heading: Int,
    texts: TripTexts,
    onOpen: (FinderRow) -> Unit,
    place: @Composable (FinderRow) -> String,
) {
    if (rows.isEmpty()) return
    item(key = tag) {
        Text(
            stringResource(heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.moving(this).padding(top = 6.dp).testTag(tag),
        )
    }
    items(rows, key = { "$tag-${it.uuid}" }) { trip ->
        Column(Modifier.moving(this)) {
            TripRowView(trip, texts.title(trip), texts.detail(trip, place(trip)), onOpen)
            HorizontalDivider()
        }
    }
}

/**
 * One row (`map-trip-{uuid}`): the drawing of its route, its name, its date and distances. A trip being recorded on
 * another device is drawn dim and cannot be opened (`map.trips.recording_elsewhere`). Once nothing was heard of it for ten minutes the row
 * says instead that it is not finished, and when it was last heard from: it may be paused, forgotten or on a phone that is off.
 */
@Composable
internal fun TripRowView(
    row: FinderRow,
    title: String,
    detail: String,
    onOpen: (FinderRow) -> Unit,
    modifier: Modifier = Modifier,
    tag: String = "map-trip-${row.uuid}",
) {
    val locale = LocalConfiguration.current.locales[0]
    val quiet =
        row.heardAtMs?.let {
            val heard = remember(it, locale) { FinderDates.moment(it, locale) }
            stringResource(R.string.map_trips_unfinished) + " · " + stringResource(R.string.map_trips_last_heard, heard)
        }
    val spoken =
        stringResource(
            when {
                quiet != null -> R.string.map_trips_unfinished
                row.recording -> R.string.map_status_recording
                else -> R.string.map_state_done
            },
        )
    // A walk of this device is "Recording"; only a trip the account lists and this device does not hold is on another device.
    val subtitle =
        when {
            quiet != null -> quiet
            row.recording && row.onDevice -> stringResource(R.string.map_trips_recording)
            row.recording -> stringResource(R.string.map_trips_recording_elsewhere)
            else -> detail
        }
    // The theme's and not the map's track colour, which is dark green and cannot be seen on a dark pane.
    val line = MaterialTheme.colorScheme.primary
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (row.openable) 1f else 0.55f)
            .clickable(enabled = row.openable, role = Role.Button) { onOpen(row) }
            .semantics { stateDescription = spoken }
            .padding(vertical = 4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.size(48.dp).testTag("map-trip-drawing-${row.uuid}")) {
            val drawn = Boxes.routeDrawing(row.lines.orEmpty(), DRAWING_UNITS, DRAWING_PAD)
            val scale = size.width / DRAWING_UNITS.toFloat()
            for (segment in drawn) {
                val path = Path()
                segment.forEachIndexed { i, p ->
                    val at = Offset(p.x.toFloat() * scale, p.y.toFloat() * scale)
                    if (i == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
                }
                drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Let the date and both distances wrap on narrow phones and at larger text sizes.
                maxLines =
                    when {
                        quiet != null || row.startedAtMs == null -> 2
                        row.awayM != null || row.owner != null -> Int.MAX_VALUE
                        else -> 1
                    },
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (row.openable) WebIcon(R.drawable.ic_web_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val DRAWING_UNITS = 48.0
private const val DRAWING_PAD = 4.0

/** The rename dialog (`map-trip-rename`): a field with the name now and Save; an empty name once tidied is not saved. */
@Composable
internal fun RenameTripDialog(
    trip: TripAsk,
    onSave: (String) -> Unit,
    onBack: () -> Unit,
) {
    var text by remember(trip.uuid) { mutableStateOf(trip.title) }
    AppDialog(
        tag = "map-trip-rename",
        title = stringResource(R.string.map_trips_rename),
        onDismiss = onBack,
        answers = {
            DialogAnswer(stringResource(R.string.map_trips_rename_save), "map-trip-rename-save", { onSave(text) }, main = true)
            DialogAnswer(stringResource(R.string.map_trips_rename_cancel), "map-trip-rename-cancel", onBack)
        },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.map_trips_rename_label)) },
            singleLine = true,
            shape = ButtonShape,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth().testTag("map-trip-rename-field").fieldAutofill(),
        )
    }
}
