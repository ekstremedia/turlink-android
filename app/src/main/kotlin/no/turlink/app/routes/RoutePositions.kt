package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint

/** Resolve a tile's geometry id only within the returned publication. Legacy tiles have no section. */
internal fun RoutePreview.pressedPart(
    section: Int?,
    touched: LonLatPoint?,
): Int? = parts.indexOfFirst { it.section == section }.takeIf { it >= 0 }
