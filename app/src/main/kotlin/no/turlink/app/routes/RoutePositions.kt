package no.turlink.app.routes

/** The display order may change without renumbering the section used to ask for geometry. */
internal val RoutePart.displayNumber: Int get() = position ?: section + 1

/** Only a complete, unambiguous ordering along an axis can show a strip. The first 50 of a longer trail are incomplete. */
internal fun RoutePreview.partsInOrder(): List<RoutePart> {
    if (axis == null || parts.size < 2 || parts.size != summary.sections) return emptyList()
    val ordered = parts.sortedBy { it.position }
    return ordered.takeIf { list -> list.indices.all { list[it].position == it + 1 } }.orEmpty()
}

/** Only the tile's section selects geometry. A missing or expired section means the whole route. */
internal fun RoutePreview.pressedPart(section: Int?): Int? =
    section?.let { id -> parts.indexOfFirst { it.section == id }.takeIf { it >= 0 } }
