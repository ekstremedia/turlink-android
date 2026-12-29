package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.FinderStatus
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.WebIcon

/**
 * "Mine spor" (`map-mine`, D48): every trip of the person's own, the near ones too, the newest first, each with the drawing of its
 * route. It is searched by name, day and length. A row opens the review and changes nothing else; the eye beside it shows or hides that
 * one trip on the map, and the switch over the list shows or hides them all.
 */
@Composable
internal fun MyTracks(
    /** Null until the device was read. */
    rows: List<FinderRow>?,
    visibility: TrackVisibility,
    query: String,
    status: FinderStatus,
    /** Every page of the account's list was read; a guest has none to read. */
    complete: Boolean,
    signedIn: Boolean,
    languageTag: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    onOpen: (FinderRow) -> Unit,
    onShow: (FinderRow, Boolean) -> Unit,
    onShowAll: (Boolean) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    /** What its ground has round it ([toTheEdges]). */
    around: PaddingValues = NothingAround,
) {
    val texts = tripTexts(languageTag)
    val found = remember(rows, query, texts) { rows.orEmpty().filter { texts.matches(query, it, withDay = true) } }
    TripsPane(
        title = stringResource(R.string.map_tracks_switch),
        search = stringResource(R.string.map_mine_search),
        tag = "map-mine",
        query = query,
        onQuery = onQuery,
        onClose = onClose,
        modifier = modifier,
        around = around,
    ) {
        val reading = rows == null || (signedIn && !complete && status != FinderStatus.READY)
        // The switch and the lines under the rows scroll with them: in a short pane (a phone on its side, large text) they would
        // otherwise take all the room, and no row could be reached.
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = LIST_MAX_DP.dp).testTag("map-mine-list")) {
            item { ShowAll(rows.orEmpty().filter { it.openable }, visibility, onShowAll) }
            items(found, key = { it.uuid }) { row ->
                val title = texts.title(row)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TripRowView(row, title, texts.detail(row, texts.day(row)), onOpen, Modifier.weight(1f))
                    // A walk being recorded is on the map as itself, or on another device.
                    if (row.openable) ShowOne(row.uuid, title, visibility.shows(row.uuid)) { onShow(row, it) }
                }
                HorizontalDivider()
            }
            item {
                when {
                    found.isEmpty() && query.isNotBlank() && !reading -> PaneLine(R.string.map_finder_empty, "map-mine-none-found")
                    reading -> PaneLine(R.string.map_mine_loading, "map-mine-loading")
                    // The list of the account did not come: what is shown may not be all of it, and an empty list means nothing.
                    signedIn && !complete -> PaneLine(R.string.map_mine_failed, "map-mine-failed")
                    found.isEmpty() -> PaneLine(R.string.map_mine_empty, "map-mine-empty")
                }
            }
            if (!signedIn) {
                item { PaneLine(R.string.map_trips_guest_note, "map-mine-guest") }
                item {
                    FramedButton(
                        onClick = onSignIn,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("map-mine-signin"),
                    ) {
                        Text(stringResource(R.string.map_trips_signin))
                    }
                }
            }
        }
    }
}

/**
 * All tracks on the map, or none (`map-tracks`). The switch is on only when every one is shown; the count under the words says how it
 * is when some are.
 */
@Composable
private fun ShowAll(
    trips: List<FinderRow>,
    visibility: TrackVisibility,
    onShowAll: (Boolean) -> Unit,
) {
    val shown = trips.count { visibility.shows(it.uuid) }
    val all = if (trips.isEmpty()) visibility.all else shown == trips.size
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = all, role = Role.Switch, onValueChange = onShowAll)
                .testTag("map-tracks"),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.map_mine_show_all), style = MaterialTheme.typography.bodyLarge)
            if (trips.isNotEmpty()) {
                Text(
                    stringResource(R.string.map_mine_shown, shown, trips.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("map-tracks-count"),
                )
            }
        }
        TurLinkSwitch(checked = all)
    }
}

/** One trip on the map or off it (`map-trip-show-{uuid}`): an open eye, or one with a line through it. */
@Composable
private fun ShowOne(
    uuid: String,
    title: String,
    shown: Boolean,
    onShow: (Boolean) -> Unit,
) {
    val name = stringResource(R.string.map_mine_show_one, title)
    val spoken = onOffText(shown)
    IconToggleButton(
        checked = shown,
        onCheckedChange = onShow,
        modifier =
            Modifier.size(48.dp).testTag("map-trip-show-$uuid").semantics {
                contentDescription = name
                stateDescription = spoken
            },
    ) {
        WebIcon(
            if (shown) R.drawable.ic_web_eye else R.drawable.ic_web_eye_off,
            tint = if (shown) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
