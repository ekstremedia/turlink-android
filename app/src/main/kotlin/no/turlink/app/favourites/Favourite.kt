package no.turlink.app.favourites

import no.turlink.app.routes.RouteNotice
import no.turlink.app.routes.RouteSummary

/** One favourite marked route or outing, as the lists show it (`docs/map-screen.md` R51). */
data class Favourite(
    /** The id it is kept under ([keptId]), which is what removes it. */
    val id: String,
    /** When it was saved, in milliseconds since 1970. */
    val savedAtMs: Long,
    /** What the catalogue shows of it: none of an account's gone one, while a guest's keeps it to be asked about again. */
    val result: RouteSummary? = null,
    /** The small picture of the row, as a search's. */
    val drawing: List<List<Double>> = emptyList(),
    /** The catalogue shows nothing of it: it cannot be opened, only removed. */
    val gone: Boolean = false,
    /** What a gone one was called, and its number, where it had one. */
    val name: String? = null,
    val number: String? = null,
    /** Of a guest's own: whose data the row is. An account's list says it once for all. */
    val notice: RouteNotice? = null,
) {
    /** What a press on the row opens; null of one that cannot be opened. */
    val opens: RouteSummary? get() = result?.takeUnless { gone }

    /** A walker has made it. What was kept before a row said so has it in its notice alone. */
    val byWalker: Boolean get() = result?.byWalker == true || notice?.byWalker == true

    /** The catalogue's data is shown of it. A walker's that is gone has neither name nor number, and says nothing at all. */
    val ofCatalogue: Boolean get() = !byWalker && (result != null || name != null || number != null)

    /** Whether it is what is under one of [ids], or shows it. */
    fun isOf(ids: Collection<String>): Boolean = id in ids || result?.id in ids
}

/** The id a favourite is kept under: an outing that is all of its route is one with the route (`docs/app-api.md`). */
fun keptId(summary: RouteSummary): String = summary.routeId.takeIf { summary.outing && summary.coversRoute } ?: summary.id

/** What a sign-in's question is about: the guest's favourites the account was not asked about, the newest first. */
data class AskedFavourites(
    val ids: List<String>,
    /** When the newest of them was saved: what "asked about" is kept as. */
    val untilMs: Long,
)

/** The server's limit, which holds for a guest too. Only for taking a new one: what is read is never cut. */
const val MOST_FAVOURITES = 500
