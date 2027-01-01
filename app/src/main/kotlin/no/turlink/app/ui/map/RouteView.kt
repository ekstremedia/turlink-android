package no.turlink.app.ui.map

import no.turlink.app.routes.PathHit
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint

/** One item at the pressed place. A trip in both heat and My tracks is still only one walk (R30). */
sealed interface Trail {
    val dp: Double

    data class Walk(
        val row: FinderRow,
        override val dp: Double,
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
    val walks = sharing.filterIsInstance<Trail.Walk>().distinctBy { it.row.uuid }
    val routes = sharing.filterIsInstance<Trail.Public>().distinctBy { it.hit.id to it.hit.part }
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
            step == Step.CARD && hits.any { current?.matches(it) == true } -> open()
            else -> RouteView(if (hits.size > 5) Step.PICK else Step.CARD, fromList, hits, at = spot)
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
    fun back(): RouteView =
        when {
            full -> height(false)
            step == Step.PICK && pickedFromCard -> page(index)
            (step == Step.OPEN || step == Step.REVIEW) && current != null -> copy(step = Step.CARD)
            fromList && step != Step.LIST -> List
            else -> Map
        }

    /** Forget a page as soon as its layer or sharing permission disappears, including the way back from a review. */
    internal fun withoutMissing(allowed: (Trail) -> Boolean): RouteView {
        if (pages.isEmpty()) return this
        val kept = pages.filter(allowed)
        if (kept.size == pages.size) return this
        val next = kept.indexOf(current)
        if (next < 0) return if (step == Step.REVIEW) RouteView(Step.REVIEW, fromList) else Map
        return copy(pages = kept, index = next)
    }

    companion object {
        val Map = RouteView(Step.MAP)
        val List = RouteView(Step.LIST, fromList = true)
    }
}
