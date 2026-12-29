package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Test

/** A walk's name on the device (R16): the server's, else the day as the server would write it, at the walk's own offset from UTC. */
class TripNamesTest {
    private val nbMonths = "jan.|feb.|mars|apr.|mai|juni|juli|aug.|sep.|okt.|nov.|des."
    private val enMonths = "Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec"

    // 23:30 UTC on 17 December 2025.
    private val lateEvening = 1_766_014_200_000L

    @Test
    fun `the day is written as the server writes it, in the language's own pattern`() {
        assertEquals("18. des.", TripNames.day(lateEvening, 3600, nbMonths) { day, month -> "$day. $month" })
        assertEquals("18 Dec", TripNames.day(lateEvening, 3600, enMonths) { day, month -> "$day $month" })
    }

    @Test
    fun `the day is the day at the walk's own offset, not the phone's now`() {
        assertEquals("17. des.", TripNames.day(lateEvening, 0, nbMonths) { day, month -> "$day. $month" })
    }

    @Test
    fun `the person's name wins over the server's, which wins over the day`() {
        val walk = Walk(uuid = "u", owner = Owners.GUEST, startedAtMs = lateEvening)
        assertEquals("day", TripNames.of(walk) { "day" })
        assertEquals("Besseggen 18. des.", TripNames.of(walk.copy(name = "Besseggen 18. des.")) { "day" })
        assertEquals("Min tur", TripNames.of(walk.copy(name = "Server", typedName = "Min tur")) { "day" })
        assertEquals("day", TripNames.of(walk.copy(name = "  ")) { "day" })
    }
}
