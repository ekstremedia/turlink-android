package no.turlink.app.trips

import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a trip's menu offers and to whom (the web's 7b and 7c, R31): the owner's rows are the owner's alone. */
class ReviewMenuTest {
    private fun trip(
        onDevice: Boolean = false,
        onServer: Boolean = false,
        access: String? = null,
        owner: String? = null,
        gpx: Boolean = false,
    ) = ReviewTrip(
        "u1",
        "Tur",
        1000,
        0,
        1200.0,
        40.0,
        600.0,
        emptyList(),
        emptyList(),
        onDevice,
        onServer,
        ServerTrack(emptyList(), emptyList(), emptyList(), emptyList()),
        access,
        owner,
        gpx,
    )

    @Test
    fun `an own trip that the server holds has all five rows, share and the page first after the file`() {
        assertEquals(
            listOf(MenuEntry.GPX, MenuEntry.SHARE, MenuEntry.OPEN_PAGE, MenuEntry.RENAME, MenuEntry.DELETE),
            ReviewMenu.entries(trip(onServer = true, access = "owner")),
        )
        assertEquals(
            listOf(MenuEntry.GPX, MenuEntry.SHARE, MenuEntry.OPEN_PAGE, MenuEntry.RENAME, MenuEntry.DELETE),
            ReviewMenu.entries(trip(onDevice = true, onServer = true)),
        )
    }

    @Test
    fun `a trip that only the device holds cannot be shared or opened as a page`() {
        assertEquals(listOf(MenuEntry.GPX, MenuEntry.RENAME, MenuEntry.DELETE), ReviewMenu.entries(trip(onDevice = true)))
    }

    @Test
    fun `a friend's trip has the GPX only where the share allows it and nothing of the owner's`() {
        assertEquals(
            listOf(MenuEntry.GPX),
            ReviewMenu.entries(trip(access = "friend", owner = "Ola", gpx = true)),
        )
        assertEquals(emptyList<MenuEntry>(), ReviewMenu.entries(trip(access = "friend", owner = "Ola", gpx = false)))
    }

    @Test
    fun `an answer that says nothing of access, or something unknown, is not the owner's`() {
        assertEquals(emptyList<MenuEntry>(), ReviewMenu.entries(trip()))
        assertEquals(emptyList<MenuEntry>(), ReviewMenu.entries(trip(access = "stranger")))
        assertEquals(emptyList<MenuEntry>(), ReviewMenu.entries(trip(access = "link")))
    }

    @Test
    fun `even a friend's trip that claims to be on the server is not offered the owner's rows`() {
        // The kept copy of an own trip says onServer from its `access`; this is the belt for a state that should not exist.
        val odd = trip(onServer = true, access = "friend", owner = "Ola", gpx = true)
        assertEquals(listOf(MenuEntry.GPX), ReviewMenu.entries(odd))
    }

    private val walk = Walk("u1", "a1", 1000, endedAtMs = 2000, running = false, putSent = true, created = true, endSent = true)

    @Test
    fun `an own finished trip can be trimmed, and its row waits while the walk is being sent`() {
        val device = trip(onDevice = true, onServer = true)
        assertEquals(MenuEntry.TRIM, ReviewMenu.trim(device, walk, signedIn = true))
        assertEquals(MenuEntry.TRIM, ReviewMenu.trim(trip(onServer = true, access = "owner"), null, signedIn = true))
        assertEquals(MenuEntry.TRIM_WAITING, ReviewMenu.trim(device, walk.copy(endSent = false), signedIn = true))
        assertEquals(
            listOf(MenuEntry.RENAME, MenuEntry.TRIM, MenuEntry.DELETE),
            ReviewMenu.entries(device, MenuEntry.TRIM).takeLast(3),
        )
    }

    @Test
    fun aReviewOpenedBeforeAOneOffUploadGetsTheAccountActionsAsSoonAsItFinishes() {
        val opened = trip(onDevice = true)
        val ready = ReviewMenu.entries(opened, ReviewMenu.trim(opened, walk, signedIn = true))
        assertTrue(MenuEntry.SHARE in ready && MenuEntry.OPEN_PAGE in ready)
        assertFalse(MenuEntry.SHARE in ReviewMenu.entries(opened, MenuEntry.TRIM_WAITING))
        assertFalse(MenuEntry.SHARE in ReviewMenu.entries(trip(onDevice = true, access = "friend"), MenuEntry.TRIM))
    }

    @Test
    fun `R41 statistics needs a completed owner upload`() {
        val device = trip(onDevice = true, onServer = true)
        assertTrue(MenuEntry.STATS in ReviewMenu.entries(device, MenuEntry.TRIM))
        assertFalse(MenuEntry.STATS in ReviewMenu.entries(device, MenuEntry.TRIM_WAITING))
        assertFalse(MenuEntry.STATS in ReviewMenu.entries(trip(access = "friend", gpx = true), MenuEntry.TRIM))
        assertFalse(MenuEntry.STATS in ReviewMenu.entries(trip(onDevice = true)))
    }

    @Test
    fun `nobody trims a friend's trip, a guest's, or one the server does not have`() {
        assertNull(ReviewMenu.trim(trip(access = "friend", owner = "Ola", gpx = true), null, signedIn = true))
        assertNull(ReviewMenu.trim(trip(onDevice = true), walk, signedIn = false))
        assertNull(ReviewMenu.trim(trip(onDevice = true), walk.copy(failed = UploadFailure.GONE), signedIn = true))
        assertNull(ReviewMenu.trim(trip(access = "link"), null, signedIn = true))
    }

    @Test
    fun `the pencil is the owner's and the device's own, never a friend's or a link's`() {
        assertTrue(ReviewMenu.mayEdit(trip(onDevice = true)))
        assertTrue(ReviewMenu.mayEdit(trip(onServer = true, access = "owner")))
        assertFalse(ReviewMenu.mayEdit(trip(access = "friend", owner = "Ola")))
        assertFalse(ReviewMenu.mayEdit(trip(access = "link")))
    }

    @Test
    fun `a trip that is neither on the device nor the server's own is never edited, whatever its access says or does not say`() {
        // The kept copies of routes from before Room version 4 have no access (NULL after the migration) and are not the device's own.
        assertFalse(ReviewMenu.mayEdit(trip()))
        assertFalse(ReviewMenu.mayEdit(trip(onServer = true)))
        assertFalse(ReviewMenu.mayEdit(trip(onDevice = true, access = "friend", owner = "Ola")))
    }
}
