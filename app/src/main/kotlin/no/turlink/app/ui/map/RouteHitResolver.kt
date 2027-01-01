package no.turlink.app.ui.map

import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePick

/** A lifted line is drawn with preview indices. Tile hits and card pages use stable geometry section ids. */
internal class RouteHitResolver(
    private val route: OpenRoute,
    private val card: PathHit?,
) {
    /** Decode the feature that was actually touched, even when a different part is currently lifted. */
    fun hit(
        index: Int?,
        dp: Double,
    ): PathHit? {
        val preview = route.preview ?: return null
        val summary = preview.summary
        val tile = (route.pick as? RoutePick.Unlisted)?.hit
        // A new tile with no section expressly represents the whole route, including routes over the part limit.
        val whole = card != null && tile?.parts != null && tile.part == null
        val part = index?.takeUnless { whole }?.let { preview.parts.getOrNull(it) ?: return null }
        return PathHit(
            id = route.pick.id,
            dp = dp,
            name = summary.name,
            number = summary.number,
            activity = summary.activity.code,
            boat = summary.boat,
            part = part?.section,
            parts = summary.sections,
            position = part?.position,
            lengthM = part?.lengthM ?: summary.lengthM,
            grade = summary.grade,
            place = summary.place,
        )
    }

    /** Legacy tiles repeat the whole trail behind each lifted section. A second press opens only the same section. */
    fun paths(
        hits: List<PathHit>,
        reach: Double,
    ): List<PathHit> {
        val id = route.pick.id
        if (hits.none { it.id == id && it.part != null && it.dp <= reach }) return hits
        val active =
            route.part?.let {
                route.preview
                    ?.parts
                    ?.getOrNull(it)
                    ?.section
            }
        return hits.mapNotNull { hit ->
            when {
                hit.id != id -> hit
                hit.part == null -> null
                card != null && hit.part == active -> card.copy(dp = hit.dp)
                else -> hit
            }
        }
    }

    /** An open route changes part only when its line wins the same local distance test as all other layers. */
    fun nearestPart(hits: List<Trail>): Int? {
        val closest = hits.minByOrNull { it.dp } as? Trail.Public ?: return null
        if (closest.hit.id != route.pick.id) return null
        val section = closest.hit.part ?: return null
        return route.preview
            ?.parts
            ?.indexOfFirst { it.section == section }
            ?.takeIf { it >= 0 }
    }
}
