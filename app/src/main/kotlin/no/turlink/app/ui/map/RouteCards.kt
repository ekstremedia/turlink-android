package no.turlink.app.ui.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.HeatState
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
            next.direct && next.step != RouteView.Step.PICK -> {
                if (previous.step == RouteView.Step.OPEN) routes.movedElsewhere()
                finder.clearSpot()
                set(next)
                when (val item = checkNotNull(next.current)) {
                    is Trail.Public -> finder.select(pickFor(item))
                    is Trail.Walk -> review(item.row.uuid)
                }
            }
            next.step == RouteView.Step.OPEN || next.step == RouteView.Step.REVIEW -> open()
            else -> {
                // A press on a different line starts a new card at this camera, even over an opened route.
                if (previous.step == RouteView.Step.OPEN) routes.movedElsewhere()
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
        if (card.step == RouteView.Step.REVIEW && was.step == RouteView.Step.PICK) {
            set(card)
            review((card.current as Trail.Walk).row.uuid)
            return
        }
        if (!card.card) return
        show(card)
        if (was.step == RouteView.Step.OPEN) {
            open()
            if (card.current is Trail.Public) resize(was.level)
        } else if (was.step == RouteView.Step.CARD && was.index != card.index) {
            card.current?.let(routes::fitPage)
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

    fun resize(level: FinderLevel) = set(current.height(level))

    /** A review uses its existing panel and owns its camera only until it closes. */
    fun reviewing() {
        val pressed = current.direct && current.step == RouteView.Step.REVIEW
        beforeReview = if (current.fromList || current.card || pressed) camera() else null
        if (!pressed) {
            set(
                if (current.card ||
                    current.step == RouteView.Step.LIST
                ) {
                    current.open(review = true)
                } else {
                    RouteView.Map.open(review = true)
                },
            )
        }
        finder.card(null)
    }

    fun reviewed(
        back: Boolean,
        alternatives: Boolean = false,
    ) {
        if (current.step != RouteView.Step.REVIEW) return
        beforeReview?.let { restore(MapCommand.Show(it)) }
        beforeReview = null
        when {
            alternatives && current.hasAlternatives -> show(current.alternatives())
            back -> show(current.back())
            else -> close()
        }
    }

    fun back(wide: Boolean = false) {
        val next = current.back(wide)
        if (current.full && !wide) return set(next)
        show(next)
    }

    fun close() = show(RouteView.Map)

    /** Re-check only when sources change, never on each camera frame. */
    fun visible(
        tracks: TracksView,
        heat: HeatState?,
        public: Boolean,
        own: List<FinderRow>,
    ) {
        val previous = current
        val next = previous.onLayers(tracks, heat, public, own)
        if (previous == next) return
        if (next == RouteView.Map) close() else set(next)
    }

    private fun show(next: RouteView) {
        set(next)
        if (!next.card) {
            finder.clearSpot()
            return
        }
        val item = next.current as? Trail.Public
        finder.card(item?.takeUnless { next.step == RouteView.Step.PICK && !next.pickedFromCard }?.let(::pickFor))
    }

    private fun pickFor(item: Trail.Public): RoutePick {
        val route = item.hit
        val row =
            routes.state.value.rows
                ?.firstOrNull { it.id == route.id }
        if (row != null && (row.summary.byWalker || route.dot)) return RoutePick.Listed(row)
        val title = words().titleOnMap(route.name, route.number, route.activity, route.boat, route.place)
        return RoutePick.Unlisted(route.id, title, itself = true, hit = route)
    }

    private fun set(view: RouteView) {
        if (current.current != view.current || view.step != RouteView.Step.CARD) routes.cancelPageFit()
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
