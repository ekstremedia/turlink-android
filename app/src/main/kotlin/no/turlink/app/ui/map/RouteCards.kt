package no.turlink.app.ui.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.HeatTrail
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TracksView

/** Applies the navigation decisions to the existing public catalogue and private trip readers. */
internal class RouteCards(
    private val ui: MutableStateFlow<MapUi>,
    private val routes: RoutesOnMap,
    private val words: () -> RouteWords,
    private val review: (String) -> Unit,
    private val camera: () -> CameraInfo?,
    private val restore: (MapCommand) -> Unit,
) {
    private val current get() = ui.value.routesView
    private val finder get() = routes.finder
    private var beforeReview: CameraInfo? = null

    /** A map press has already been distinguished from a pan, a report pin and a layer control. */
    fun press(
        hits: List<Trail>,
        at: LonLatPoint,
    ): Boolean {
        val previous = current
        val next = previous.press(hits, at)
        if (previous == next) return hits.isNotEmpty()
        when {
            next.step == RouteView.Step.MAP -> close()
            next.step == RouteView.Step.OPEN || next.step == RouteView.Step.REVIEW -> open()
            else -> {
                finder.clearSpot()
                show(next)
            }
        }
        return true
    }

    /** An open page keeps its height, unless the new page is a walk with its own review. */
    fun page(index: Int) {
        val was = current
        val card = was.underDetails().page(index)
        if (!card.card) return
        show(card)
        if (was.step == RouteView.Step.OPEN) {
            open()
            if (was.full && card.current is Trail.Public) expand(true)
        }
    }

    fun pick() = show(current.underDetails().pick())

    /** An explicit list row bypasses the card. */
    fun select(pick: RoutePick) {
        set(current.open(review = false))
        finder.select(pick)
    }

    fun favourite(
        id: String,
        title: String,
    ) {
        set(current.open(review = false))
        finder.openFavourite(id, title)
    }

    fun open() {
        if (current.step != RouteView.Step.CARD) return
        when (val item = current.current) {
            is Trail.Walk -> review(item.row.uuid)
            is Trail.Public -> {
                set(current.open())
                finder.expandCard()
            }
            null -> Unit
        }
    }

    fun expand(full: Boolean) = set(current.height(full))

    /** A review uses its existing panel and owns its camera only until it closes. */
    fun reviewing() {
        beforeReview = if (current.fromList || current.card) camera() else null
        set(if (current.card || current.step == RouteView.Step.LIST) current.open(review = true) else RouteView.Map.open(review = true))
        finder.card(null)
    }

    fun reviewed(back: Boolean) {
        if (current.step != RouteView.Step.REVIEW) return
        beforeReview?.let { restore(MapCommand.Show(it)) }
        beforeReview = null
        if (back) show(current.back()) else close()
    }

    fun back() {
        val next = current.back()
        if (current.full) return set(next)
        show(next)
    }

    fun close() = show(RouteView.Map)

    /** Re-check only when sources change, never on each camera frame. */
    fun visible(
        tracks: TracksView,
        heat: List<HeatTrail>,
        public: Boolean,
    ) {
        val previous = current
        if (previous.pages.isEmpty()) return
        val ids = tracks.owners.toMutableSet()
        for (trail in heat) trail.walks.mapTo(ids) { it.uuid }
        val next =
            previous.withoutMissing {
                when (it) {
                    is Trail.Public -> public
                    is Trail.Walk -> it.row.uuid in ids
                }
            }
        if (previous == next) return
        if (next == RouteView.Map) close() else set(next)
    }

    private fun show(next: RouteView) {
        set(next)
        if (!next.card) {
            finder.clearSpot()
            return
        }
        val route = (next.current as? Trail.Public)?.hit
        val pick =
            if (route == null || next.step == RouteView.Step.PICK && !next.pickedFromCard) {
                null
            } else {
                val row =
                    routes.state.value.rows
                        ?.firstOrNull { it.id == route.id }
                if (row?.summary?.byWalker == true || route.dot && row != null) {
                    RoutePick.Listed(row)
                } else {
                    val title = words().titleOnMap(route.name, route.number, route.activity, route.boat, route.place)
                    RoutePick.Unlisted(route.id, title, itself = true, hit = route, at = next.at)
                }
            }
        finder.card(pick)
    }

    private fun set(view: RouteView) {
        ui.update {
            it.copy(
                routesView = view,
                mine = false,
                menu = false,
                pair = null,
                weather = false,
                fullscreen = false,
                query = if (view.fromList) it.query else "",
            )
        }
    }
}
