package no.turlink.app.warnings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The warnings' days, which are Norway's, and what runs out when (map-screen R52). */
class WarningDaysTest {
    private fun date(day: Int) = LocalDate.of(2026, 12, day)

    @Test
    fun `R52 a flood warning is one of every day it holds on for any part, until it runs out`() {
        val warning = flood(1)
        val days = listOf(date(23), TODAY, TOMORROW, AFTER)

        // 07:00 on the 24th to 06:59 on the 25th: also a warning of the 25th, whose morning it is.
        assertEquals(listOf(false, true, true, false), days.map { coversDay(warning, it, NOW) })
        assertFalse(coversDay(warning, TODAY, at("2026-12-25T06:00:00Z")))
        val long = warning.copy(to = at("2026-12-26T05:59:00Z"))
        assertEquals(listOf(false, true, true, true), days.map { coversDay(long, it, NOW) })
        // A day it ends on has it until that moment only.
        assertEquals(listOf(null, null, warning.to, null), days.map { endingOn(warning, it) })
        // The most serious first, then by number and not by its text.
        val sorted = warningsOn(listOf(flood(10), flood(6, 4), flood(9)), TODAY, NOW)
        assertEquals(listOf("6", "9", "10"), sorted.map { it.id })
    }

    @Test
    fun `R52 no warning is said of a day only from a current list, up to two days after it was read`() {
        val days = listOf(TODAY, AFTER, date(27))
        assertEquals(listOf(true, true, false), days.map { tellsNone(SourceState.OK, NOW, it) })
        // Norway's date of the reading: 23:30 UTC on the 24th is the 25th there.
        assertTrue(tellsNone(SourceState.OK, at("2026-12-24T23:30:00Z"), date(27)))
        assertFalse(tellsNone(SourceState.OLD, NOW, TODAY))
        assertFalse(tellsNone(SourceState.UNAVAILABLE, NOW, TODAY))
        assertFalse(tellsNone(SourceState.OK, null, TODAY))
    }

    @Test
    fun `R52 a day that has run out is dropped, at midnight in Norway`() {
        assertNotNull(levelsOn(days(), TODAY, at("2026-12-24T22:59:59.000Z")))
        assertNull(levelsOn(days(), TODAY, at("2026-12-24T23:00:00.000Z")))
    }

    @Test
    fun `R52 days are counted in Norway, also across a change of the clocks`() {
        // 00:30 on the 25th in Norway.
        assertEquals(TOMORROW, dayDate(0, at("2026-12-24T23:30:00Z")))
        // The night the clocks go forward: 23:30 on the 27th, and 24 hours on it is 00:30 on the 29th.
        assertEquals(LocalDate.of(2027, 3, 28), dayDate(1, at("2027-03-27T22:30:00Z")))
        assertEquals(LocalDate.of(2027, 1, 2), dayDate(2, at("2026-12-31T12:00:00Z")))
    }

    @Test
    fun `R52 MET's holds from its beginning to its end, and where neither is named it holds`() {
        val rain = met("a", from = "2026-12-26T06:00:00Z", to = "2026-12-26T18:00:00Z")
        val days = listOf(TODAY, TOMORROW, AFTER, date(27))
        assertEquals(listOf(false, false, true, false), days.map { coversDay(rain, it, NOW) })
        val open = met("b", from = null, to = null)
        assertEquals(listOf(true, true, true, true), days.map { coversDay(open, it, NOW) })
        assertFalse(coversDay(rain, AFTER, at("2026-12-26T19:00:00Z")))
        // A colour nobody here knows last.
        val all = listOf(met("a", 0), met("b", 3), met("c"))
        assertEquals(listOf("b", "c", "a"), warningsOn(all, TODAY, NOW).map { it.id })
        // One that begins after the third day is listed apart, so that nothing in force is out of reach.
        val later = met("z", from = "2026-12-28T06:00:00Z", to = "2026-12-29T06:00:00Z")
        assertEquals(listOf(later), laterWarnings(listOf(rain, open, later), NOW))
    }

    @Test
    fun `R52 one with no end runs out in a list that is not current, on the third date from its reading`() {
        val open = met("b", from = null, to = null)
        // A current list calls off what is over: it holds.
        assertEquals(listOf(open), running(listOf(open), NOW, false, at("2027-01-30T12:00:00Z")))
        val last = running(listOf(open), NOW, true, at("2026-12-26T22:00:00Z")).single()
        assertEquals(open.copy(lapses = AFTER), last)
        assertEquals(listOf(true, false), listOf(AFTER, date(27)).map { coversDay(last, it, NOW) })
        assertTrue(running(listOf(open), NOW, true, at("2026-12-26T23:00:00Z")).isEmpty())
        assertTrue(running(listOf(open), null, true, NOW).isEmpty())
        // One with an end is told by its end, whatever the list.
        val ending = met("a", to = "2027-01-02T12:00:00Z")
        assertEquals(listOf(ending), running(listOf(ending), NOW, true, at("2026-12-30T12:00:00Z")))

        val read = WarningRead.list(withMet(listOf(json("id" to "b", "level" to 2))))!!
        val after = at("2026-12-27T12:00:00Z")
        assertTrue(holds(read, Source.WEATHER, after))
        assertFalse(holds(read, Source.WEATHER, after, failed = true))
    }

    @Test
    fun `NVE and MET have two languages`() {
        assertEquals(
            listOf("nb", "nb", "en", "en"),
            listOf("nb", "nn", "en", "es").map { WarningLanguage.of(it).wire },
        )
    }
}
