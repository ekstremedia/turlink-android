package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.favourites.Favourite
import no.turlink.app.routes.RouteFact
import no.turlink.app.routes.RouteNotice
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.wordsAtStart

/** One row of "Favoritter": what it says, and the favourite that a press opens or removes. */
internal data class FavouriteRow(
    val favourite: Favourite,
    val title: String,
    val facts: List<RouteFact>,
) {
    val id: String get() = favourite.id

    /** The searchable words of this favourite (R39). */
    val searched: String get() = (listOfNotNull(title, favourite.opens?.number) + facts.map { it.text }).joinToString(" ")
}

/**
 * The rows of [favourites]: one that can be opened as a row of the public list says it, with how far its start is from [position];
 * one that the catalogue shows nothing of with the name it had and [goneText].
 */
internal fun favouriteRows(
    favourites: List<Favourite>,
    words: RouteWords,
    position: LonLatPoint?,
    goneText: String,
): List<FavouriteRow> =
    favourites.sortedByDescending { it.savedAtMs }.map { favourite ->
        val route = favourite.opens
        if (route != null) {
            val title = route.name?.let(RouteWords::shownName)?.takeIf { it.isNotBlank() } ?: words.title(route)
            FavouriteRow(favourite, title, words.favourite(route, position))
        } else {
            FavouriteRow(favourite, words.gone(favourite.name, favourite.number), listOf(RouteFact(goneText)))
        }
    }

/** What the group "Favoritter" shows (`map-finder-favourites`, `docs/map-screen.md` R51). */
internal class FavouritesGroup(
    /** Those the search leaves. */
    val rows: List<FavouriteRow>,
    /** The account's list could not be read. */
    val unread: Boolean,
    /** A guest's are kept on this phone alone, which is said under them. */
    val guest: Boolean,
    val notice: RouteNotice?,
    val onOpen: (FavouriteRow) -> Unit,
    val onRemove: (String) -> Unit,
    val onRetry: () -> Unit,
)

/** One list across all sources. Only unavailable favourites have a separate removal action. */
internal fun LazyListScope.favouritesGroup(group: FavouritesGroup) {
    if (group.rows.isEmpty() && !group.unread) return
    item(key = "favourites") {
        Text(
            stringResource(R.string.routes_favourite_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .moving(this)
                    .padding(top = 6.dp)
                    .semantics { heading() }
                    .testTag("map-finder-favourites"),
        )
    }
    if (group.unread) {
        item(key = "favourites-unread") {
            Column(Modifier.moving(this)) {
                PaneLine(R.string.routes_favourite_unread, "route-favourites-unread")
                TextButton(
                    onClick = group.onRetry,
                    modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("route-favourites-retry"),
                ) { Text(stringResource(R.string.routes_retry)) }
            }
        }
    }
    items(group.rows, key = { "favourite-${it.id}" }) { row ->
        Column(Modifier.moving(this)) {
            if (row.favourite.opens != null) {
                RouteRowView(
                    row.title,
                    row.facts,
                    row.favourite.drawing,
                    "route-kept-${row.id}",
                    walkers = row.id.takeIf { row.favourite.byWalker },
                    trail = row.favourite.opens?.trail(),
                ) { group.onOpen(row) }
            } else {
                Lost(row, group.onRemove)
            }
            HorizontalDivider()
        }
    }
    if (group.guest && group.rows.isNotEmpty()) {
        item(key = "favourites-guest") {
            Text(
                stringResource(R.string.routes_favourite_guest),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.moving(this).padding(top = 6.dp).testTag("route-favourites-guest"),
            )
        }
    }
    val notice = group.notice
    if (notice != null && group.rows.isNotEmpty()) {
        item(key = "favourites-credit") { Box(Modifier.moving(this)) { Credit(notice) } }
    }
}

/** A list item eases in and out, and the others close up with the same curve. */
@Composable
internal fun Modifier.moving(scope: LazyItemScope): Modifier =
    with(scope) { animateItem(fadeInSpec = Motion.small(), placementSpec = Motion.pane(), fadeOutSpec = Motion.small()) }

/** One that the catalogue shows nothing of is no button; it keeps its name, and has its own button to remove it. */
@Composable
private fun Lost(
    row: FavouriteRow,
    onRemove: (String) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(vertical = 6.dp)
            .testTag("route-lost-${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            WebIcon(R.drawable.ic_web_route, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text(row.title, fontWeight = FontWeight.Bold)
            Text(
                row.facts.joinToString(" · ") { it.text },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val label = stringResource(R.string.routes_favourite_remove) + ": " + row.title
        CloseCross(label, "route-remove-${row.id}", { onRemove(row.id) })
    }
}
