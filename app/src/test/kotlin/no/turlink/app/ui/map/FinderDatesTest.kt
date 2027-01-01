package no.turlink.app.ui.map

import no.turlink.app.recording.NumbersFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/** A row's day is the trip's own (its offset from UTC when it began), as the trip's name has it, whatever zone the phone is in. */
class FinderDatesTest {
    private val zone = TimeZone.getDefault()

    @Before
    fun setUp() = TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))

    @After
    fun tearDown() = TimeZone.setDefault(zone)

    // 2026-12-18 23:30:00 UTC.
    private val lateOnThe18th = 1_797_636_600_000L

    @Test
    fun `the day is read at the trip's own offset, east of UTC and west of it`() {
        assertEquals("Dec 19, 2026", FinderDates.format(lateOnThe18th, 3_600, "en"))
        assertEquals("Dec 18, 2026", FinderDates.format(lateOnThe18th, -7_200, "en"))
    }

    @Test
    fun `the phone's own zone has no say`() {
        // In Los Angeles it is the 18th at 15:30; the trip was walked in a zone where it was the 19th.
        assertEquals("Dec 19, 2026", FinderDates.format(lateOnThe18th, 7_200, "en"))
    }

    @Test
    fun `review uses the recorded offset and shows the second date only across midnight`() {
        val start = lateOnThe18th
        val end = start + 3_600_000
        assertEquals("Dec 19, 2026 · 00:30–01:30", FinderDates.review(start, end, 3600, "en"))
        assertEquals("Dec 18, 2026 · 23:30 – Dec 19, 2026 · 00:30", FinderDates.review(start, end, 0, "en"))
        assertEquals("Dec 18, 2026 · 23:30", FinderDates.review(start, null, 0, "en"))
        assertEquals("Dec 18, 2026 · 23:30", FinderDates.review(start, start - 1, 0, "en"))
    }

    /** A trip that lay beside one was "0 km from you" (the walk of 2026-12-27). */
    @Test
    fun `how far away a trip is, is told in metres under a kilometre`() {
        val texts = TripTexts(NumbersFormat.style("en"), "", "", "en")
        assertEquals("40\u00a0m", texts.away(40.0))
        assertEquals("820\u00a0m", texts.away(823.0))
        assertEquals("3.2\u00a0km", texts.away(3_200.0))
        // Its own length keeps the list's way of writing.
        assertEquals("0.8\u00a0km", texts.distance(823.0))
    }
}
