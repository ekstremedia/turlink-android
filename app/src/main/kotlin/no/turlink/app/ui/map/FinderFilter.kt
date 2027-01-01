package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import no.turlink.app.R
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.map.FinderSearch
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.HeatTrail
import no.turlink.app.trips.TracksView

/** Only a visible list filters its layer. Null means all lines and an empty set means no matches. */
internal data class FinderFilter(
    val dim: Boolean = false,
    val mine: Set<String>? = null,
    val favourites: Set<String>? = null,
    val searching: Boolean = false,
) {
    fun paths(all: RoutePaths): RoutePaths {
        if (favourites == null) return all
        // The public activity control belongs to Routes. A favourite search already limits the visible set by id.
        return all.copy(front = favourites, filtering = searching, activities = if (searching) RouteActivity.entries else all.activities)
    }

    fun tracks(all: TracksView): TracksView {
        if (mine == null) return all
        val rows = all.owners.indices.filter { all.owners[it] in mine }
        return TracksView(rows.map(all.lines::get), rows.map(all.owners::get), all.markers.filter { it.uuid in mine })
    }

    fun heat(all: List<HeatTrail>): List<HeatTrail> {
        if (mine == null) return all
        return all.mapNotNull { trail ->
            val kept = trail.walks.filter { it.uuid in mine }
            trail.copy(walks = kept).takeIf { kept.isNotEmpty() }
        }
    }
}

/** Use the same localised names, dates and distances as the rows and keep all searches on private walks local. */
@Composable
internal fun finderFilter(
    ui: MapUi,
    groups: FinderGroups?,
    saved: FavouritesState,
    language: String,
): FinderFilter {
    if (ui.routesView.step != RouteView.Step.LIST || ui.finderTab == FinderTab.PUBLIC) return FinderFilter()
    val query = ui.query
    if (ui.finderTab == FinderTab.MINE) {
        if (query.isBlank()) return FinderFilter(dim = true)
        val texts = tripTexts(language)
        return remember(groups, query, texts) {
            val ids =
                groups?.nearby.orEmpty().filter { texts.matches(query, it, withDay = true) } +
                    groups?.shared.orEmpty().filter { texts.matches(query, it, withDay = false) }
            FinderFilter(dim = true, mine = ids.mapTo(mutableSetOf()) { it.uuid })
        }
    }
    val resources = LocalResources.current
    return remember(saved, language, resources, query) {
        val words = RouteWords(NumbersFormat.style(language)) { id, args -> resources.getString(id, *args) }
        val matches =
            favouriteRows(saved.list.orEmpty(), words, null, resources.getString(R.string.routes_favourite_gone))
                .filter { FinderSearch.matches(query, it.searched) }
                .mapNotNull { it.favourite.opens?.run { routeId ?: id } }
                .toSet()
        FinderFilter(dim = query.isBlank(), favourites = matches, searching = query.isNotBlank())
    }
}
