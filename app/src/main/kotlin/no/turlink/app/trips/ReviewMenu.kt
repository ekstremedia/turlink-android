package no.turlink.app.trips

import no.turlink.app.recording.Walk

/** An entry of a trip's menu in the review (`map-trip-menu-{uuid}`). */
enum class MenuEntry { GPX, STATS, SHARE, OPEN_PAGE, RENAME, TRIM, TRIM_WAITING, DELETE }

/**
 * What a trip's menu offers (R31, R29, the web's 7b and 7c). The owner's rows (Share, Open page, Rename, Delete) are offered **only on
 * the server's word that the trip is the account's own**: a friend's trip, a link's and an answer that says nothing else get none of
 * them, and a friend's gets the GPX only where the share allows it (the server refuses it otherwise, and the menu does not ask).
 */
object ReviewMenu {
    /** [trim] is the row of [trim], where the trip has one; it stands before Delete. */
    fun entries(
        trip: ReviewTrip,
        trim: MenuEntry? = null,
    ): List<MenuEntry> {
        if (trip.running) return emptyList()
        // The live walk can finish uploading while this review still holds the device-only snapshot.
        val uploaded = trim == MenuEntry.TRIM && trip.onDevice && mayEdit(trip)
        val rows = rows(if (uploaded && !trip.onServer) trip.copy(onServer = true) else trip)
        if (trim == null || MenuEntry.DELETE !in rows) return rows
        // Only a finished upload can be counted. A recording whose end is still queued must wait.
        val stats = trim == MenuEntry.TRIM && mayEdit(trip)
        return buildList {
            if (stats) add(MenuEntry.STATS)
            addAll(rows - MenuEntry.DELETE)
            add(trim)
            add(MenuEntry.DELETE)
        }
    }

    /**
     * "Trim turen" (R44): for the account's own finished trip that the server has, never a friend's or a guest's. [walk] is this device's
     * copy of it as it is now: with points still to send the row waits, for the server would not know of them.
     */
    fun trim(
        trip: ReviewTrip,
        walk: Walk?,
        signedIn: Boolean,
    ): MenuEntry? =
        when {
            trip.running || !signedIn || (trip.access != null && trip.access != "owner") -> null
            walk == null -> MenuEntry.TRIM.takeIf { trip.onServer && !trip.onDevice }
            walk.running || walk.failed != null -> null
            !walk.endSent -> MenuEntry.TRIM_WAITING
            else -> MenuEntry.TRIM.takeIf { walk.created }
        }

    private fun rows(trip: ReviewTrip): List<MenuEntry> =
        when (trip.access) {
            "friend" -> if (trip.gpx) listOf(MenuEntry.GPX) else emptyList()
            null, "owner" ->
                when {
                    !trip.onDevice && !trip.onServer -> emptyList()
                    // Sharing and the page are the server's: a walk that only the device holds has neither.
                    trip.onServer -> listOf(MenuEntry.GPX, MenuEntry.SHARE, MenuEntry.OPEN_PAGE, MenuEntry.RENAME, MenuEntry.DELETE)
                    else -> listOf(MenuEntry.GPX, MenuEntry.RENAME, MenuEntry.DELETE)
                }
            // A link's trip (opened from an address) and anything unknown: no menu.
            else -> emptyList()
        }

    /**
     * The pencil (R40) is the owner's and the device's own, never a friend's or a link's. A trip that says nothing of its access is the
     * device's own only if the device holds it: an old kept copy of another's route has no access and is not.
     */
    fun mayEdit(trip: ReviewTrip): Boolean = !trip.running && (trip.access == "owner" || (trip.access == null && trip.onDevice))
}
