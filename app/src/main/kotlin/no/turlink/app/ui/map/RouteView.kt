package no.turlink.app.ui.map

import no.turlink.app.routes.PathHit
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.HeatState
import no.turlink.app.trips.HeatStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TracksView

/** One item at the pressed place. A trip in both heat and My tracks is still only one walk (R30). */
sealed interface Trail {
    val dp: Double

    data class Walk(
        val row: FinderRow,
        override val dp: Double,
        val fromHeat: Boolean = false,
    ) : Trail

    data class Public(
        val hit: PathHit,
    ) : Trail {
        override val dp get() = hit.dp
    }

    /** Different parts of the same route can meet at the same point. */
    fun matches(other: Trail): Boolean =
        when {
            this is Walk && other is Walk -> row.uuid == other.row.uuid
            this is Public && other is Public -> hit.id == other.hit.id && hit.part == other.hit.part
            else -> false
        }
}

/** All hits are resolved on the device, including when a single press spans different layers. */
internal fun trailsHere(
    hits: List<Trail>,
    reach: Double = 18.0,
): List<Trail> {
    val nearest = hits.minOfOrNull { it.dp } ?: return emptyList()
    val sharing = hits.filter { it.dp <= minOf(reach, nearest + 3.0) }
    val walks =
        sharing
            .filterIsInstance<Trail.Walk>()
            .groupingBy { it.row.uuid }
            .reduce { _, a, b -> if (a.dp <= b.dp) a else b }
            .values
    // A shorter section of the same route must not take the press from the one under the finger.
    val routes =
        sharing
            .filterIsInstance<Trail.Public>()
            .groupBy { it.hit.id }
            .values
            .flatMap { parts ->
                val closest = parts.minOf { it.dp }
                parts.filter { it.dp == closest }.distinctBy { it.hit.part }
            }
    return walks.sortedWith(compareBy<Trail.Walk> { it.row.owner != null }.thenByDescending { it.row.startedAtMs }) +
        routes.sortedBy { it.hit.lengthM ?: Double.POSITIVE_INFINITY }
}

/**
 * R39. The only navigation state for the map's finder. A spot and its pages live only for this visit, in memory.
 * A press has no camera effect. Opening a page preserves it as the way back, including the tab behind it.
 */
@ConsistentCopyVisibility
data class RouteView private constructor(
    val step: Step,
    val fromList: Boolean = false,
    val pages: List<Trail> = emptyList(),
    val index: Int = 0,
    val at: LonLatPoint? = null,
    val full: Boolean = false,
    val pickedFromCard: Boolean = false,
) {
    enum class Step { MAP, LIST, PICK, CARD, OPEN, REVIEW }

    val current get() = pages.getOrNull(index)
    val card get() = step == Step.CARD || step == Step.PICK
    val panel get() = step == Step.LIST || step == Step.OPEN
    val active get() = step != Step.MAP
    val selection get() = card || step == Step.OPEN

    /** The second press opens the current page even if other trails are underneath it. */
    fun press(
        hits: List<Trail>,
        spot: LonLatPoint,
    ): RouteView =
        when {
            hits.isEmpty() -> if (selection) Map else this
            step == Step.CARD && pressedAgain(hits) -> open()
            else -> RouteView(if (hits.size > 5) Step.PICK else Step.CARD, fromList, hits, at = spot)
        }

    private fun pressedAgain(hits: List<Trail>): Boolean {
        val nearest = hits.minOf { it.dp }
        return hits.any { it.dp == nearest && current?.matches(it) == true }
    }

    /** Opening a list row and a route link skips the small card. */
    fun open(review: Boolean = current is Trail.Walk): RouteView = copy(step = if (review) Step.REVIEW else Step.OPEN, full = false)

    /** The location and exact card underneath these details also own the pager and short list. */
    internal fun underDetails(): RouteView = if (step == Step.OPEN && current != null) height(false).back() else this

    /** Only a card can open the short list a second time. */
    fun pick(): RouteView = if (step == Step.CARD && pages.size > 1) copy(step = Step.PICK, pickedFromCard = true) else this

    /** Arrows wrap. A short-list row always returns to the card. */
    fun page(next: Int): RouteView =
        if (!card || pages.isEmpty()) this else copy(step = Step.CARD, index = Math.floorMod(next, pages.size), pickedFromCard = false)

    fun height(expanded: Boolean): RouteView = if (step == Step.OPEN) copy(full = expanded) else this

    /** Back commits exactly one step. A cancelled gesture changes nothing. */
    fun back(wide: Boolean = false): RouteView =
        when {
            // A rotated phone can retain its sheet height. The visible column has only one height.
            full && !wide -> height(false)
            step == Step.PICK && pickedFromCard -> page(index)
            (step == Step.OPEN || step == Step.REVIEW) && current != null -> copy(step = Step.CARD, full = false)
            fromList && step != Step.LIST -> List
            else -> Map
        }

    /** A different heat viewport or a failed refresh says nothing about the walks at this press (R30, R39). */
    internal fun onLayers(
        tracks: TracksView,
        heat: HeatState?,
        public: Boolean,
        own: List<FinderRow> = emptyList(),
    ): RouteView {
        if (pages.none { it is Trail.Walk }) return if (public) this else withoutMissing { it !is Trail.Public }
        val rows =
            heat
                ?.trails
                .orEmpty()
                .asSequence()
                .flatMap { it.walks }
                .associateBy { it.uuid }
        val answered = heat?.confirmed?.let { box -> at != null && at.lon in box.west..box.east && at.lat in box.south..box.north } == true
        return updatePages { page ->
            when (page) {
                is Trail.Public -> page.takeIf { public }
                is Trail.Walk -> {
                    val row = rows[page.row.uuid]
                    when {
                        !page.fromHeat && page.row.uuid in tracks.owners -> {
                            val latest = own.firstOrNull { it.uuid == page.row.uuid } ?: page.row
                            page.copy(row = latest.drawnOn(tracks))
                        }
                        row != null -> page.copy(row = row, fromHeat = true)
                        page.fromHeat && heat != null && heat.status != HeatStatus.OFF && !answered -> page
                        else -> null
                    }
                }
            }
        }
    }

    /** Forget a page as soon as its layer or sharing permission disappears, including the way back from a review. */
    internal fun withoutMissing(allowed: (Trail) -> Boolean): RouteView = updatePages { it.takeIf(allowed) }

    private fun updatePages(refresh: (Trail) -> Trail?): RouteView {
        if (pages.isEmpty()) return this
        val kept = pages.mapNotNull(refresh)
        if (kept == pages) return this
        val next = kept.indexOfFirst { current?.matches(it) == true }
        if (next < 0) return if (step == Step.REVIEW) RouteView(Step.REVIEW, fromList) else Map
        return copy(pages = kept, index = next)
    }

    companion object {
        val Map = RouteView(Step.MAP)
        val List = RouteView(Step.LIST, fromList = true)
    }
}

/** A saved walk's map geometry can be more detailed or more recent than the list sketch. */
internal fun FinderRow.drawnOn(tracks: TracksView): FinderRow =
    copy(lines = tracks.lines.filterIndexed { i, _ -> tracks.owners[i] == uuid })
