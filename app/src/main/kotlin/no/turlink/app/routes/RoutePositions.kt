package no.turlink.app.routes

import no.turlink.app.recording.Geodesy
import no.turlink.app.trips.LonLatPoint
import kotlin.math.cos

/** The display order may change without renumbering the section used to ask for geometry. */
internal val RoutePart.displayNumber: Int get() = position ?: section + 1

/** Only a complete, unambiguous ordering along an axis can show a strip. The first 50 of a longer trail are incomplete. */
internal fun RoutePreview.partsInOrder(): List<RoutePart> {
    if (axis == null || parts.size < 2 || parts.size != summary.sections) return emptyList()
    val ordered = parts.sortedBy { it.position }
    return ordered.takeIf { list -> list.indices.all { list[it].position == it + 1 } }.orEmpty()
}

/**
 * Index in the unsorted preview, for drawing, framing and following. A search row's marker is a different kind of part.
 * Legacy tiles know only a route id. Match their press to its simplified preview locally, leaving the choice to the
 * walker where the parts overlap, the trail is incomplete or the press is far from what the preview shows.
 */
internal fun RoutePreview.pressedPart(
    section: Int?,
    at: LonLatPoint?,
): Int? {
    if (section != null) return parts.indexOfFirst { it.section == section }.takeIf { it >= 0 }
    if (at == null || parts.size < 2 || parts.size != summary.sections) return null
    val east = Geodesy.METRES_PER_DEGREE * cos(Math.toRadians(at.lat))
    val north = Geodesy.METRES_PER_DEGREE
    val nearest =
        parts
            .mapIndexedNotNull { index, part ->
                part.lines
                    .minOfOrNull { line ->
                        PathHits.distance(0.0, 0.0, line.map { (it.lon - at.lon) * east to (it.lat - at.lat) * north })
                    }?.let { index to it }
            }.sortedBy { it.second }
    val (index, distance) = nearest.firstOrNull() ?: return null
    val next = nearest.getOrNull(1)?.second ?: Double.POSITIVE_INFINITY
    return index.takeIf { distance <= MAX_PRESS_M && next - distance > AMBIGUOUS_M }
}

// A coarse picture may cut across bends. Prefer the part list to a guess hundreds of metres from the press.
private const val MAX_PRESS_M = 150.0
private const val AMBIGUOUS_M = 20.0
