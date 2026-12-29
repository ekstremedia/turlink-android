package no.turlink.app.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GET stats and stats/months/{month}. Cross-client examples from the web's tests/unit/stats.test.ts. */
class CalendarTest {
    private fun walk(
        date: String,
        metres: Long = 500,
        starts: Int = 1,
    ): Day = Day(date, Values(metres, 300, 600, 12), starts, Coverage(starts, starts, starts))

    private val days = listOf(walk("2023-12-30"), walk("2024-02-29"), walk("2024-05-01"), walk("2024-05-21"))
    private val now = "2024-06-01"

    @Test
    fun `restore accepts only complete dates and falls back to the newest occupied month`() {
        assertEquals(Period.entries, listOf("2024-02-29", "2024-02", "2024", "all").map(::period))
        for (key in listOf("2024-02-29", "2024-03", "2023", "all")) {
            assertEquals(key, initial("#$key", days, now))
            assertEquals(key, initial(key, days, now))
        }
        for (key in listOf("", "2024-02-30", "2024-13", "2022", "2024-06-02", "2024-5", "other")) {
            assertEquals("2024-05", initial(key, days, now))
        }
        assertEquals("2024-06", initial("", emptyList(), now))
    }

    @Test
    fun `only day arrows skip gaps and no arrow goes past the calendar`() {
        assertEquals("2024-02-29", adjacent("2023-12-30", 1, days, now))
        assertEquals("2024-02-29", adjacent("2024-05-01", -1, days, now))
        assertNull(adjacent("2024-05-21", 1, days, now))
        assertEquals("2024-01", adjacent("2023-12", 1, days, now))
        assertNull(adjacent("2023-12", -1, days, now))
        assertNull(adjacent("2024-06", 1, days, now))
        assertEquals("2023", adjacent("2024", -1, days, now))
        assertNull(adjacent("all", -1, days, now))
        assertNull(adjacent("2024", 1, emptyList(), now))
    }

    @Test
    fun `zooming keeps the walked date or finds the latest real walk in the selection`() {
        val anchor = "2024-02-29"
        assertEquals("2024", changePeriod(Period.YEAR, anchor, anchor, days))
        assertEquals("2024-02", changePeriod(Period.MONTH, "2024", anchor, days))
        assertEquals(anchor, changePeriod(Period.DAY, "all", anchor, days))
        assertEquals("2024-05-21", changePeriod(Period.DAY, "2024-05", anchor, days))
        assertEquals("2024-05", changePeriod(Period.MONTH, "2024", "2024-03-01", days))
        assertEquals("2023-12-30", changePeriod(Period.DAY, "2023", "", days))
    }

    @Test
    fun `tomorrow across the date line remains reachable`() {
        val walks = listOf(walk("2024-12-31"), walk("2025-01-01"))
        val here = "2024-12-31"
        assertEquals("2025-01-01", initial("2025-01-01", walks, here))
        assertEquals("2025-01", adjacent("2024-12", 1, walks, here))
        assertEquals("2025", adjacent("2024", 1, walks, here))
        assertEquals(listOf("2024-12-31", "2025-01-01"), peaks("all", walks, null, here).map { it.target })
    }

    @Test
    fun `missing sensors do not become zero and the optional fifth measure adds up`() {
        val missing = Day("2024-02-02", Values(250, 200, null, null), 1, Coverage(1, 0, 0))
        val flat = Day("2024-02-03", Values(500, 350, 0, 0, 45), 1, Coverage(1, 1, 1))
        val last = Day("2024-02-04", Values(300, 250, 40, 8, 32), 1, Coverage(1, 1, 1))
        assertEquals(missing.values, totals(listOf(missing)))
        assertEquals(Values(750, 550, 0, 0, 45), totals(listOf(missing, flat)))
        val week = peaks("2024", listOf(missing, flat, last), null, now).single { it.target.isNotEmpty() }
        assertEquals(Values(1050, 800, 40, 8, 77), week.values)
        assertEquals(4_000_000_000L, totals(listOf(walk(now, 2_000_000_000), walk(now, 2_000_000_000))).distance)
    }

    @Test
    fun `24 hourly slots keep their gaps without a deeper target`() {
        val key = "2024-02-29"
        val values = Values(800, 720, null, 0, 64)
        val detail = Detail("2024-02", mapOf(key to DayDetail(mapOf(23 to values), emptyList())))
        val graph = peaks(key, emptyList(), detail, key)
        assertEquals(24, graph.size)
        assertNull(graph.first().values)
        assertEquals(Peak("23", "", "", values), graph.last())
    }

    @Test
    fun `the leap month and the months after it keep their empty slots`() {
        val walks = listOf(walk("2024-02-29"))
        val month = peaks("2024-02", walks, null, now)
        assertEquals(29, month.size)
        assertNull(month.first().values)
        assertEquals("2024-02-29", month.last().target)
        val all = peaks("all", walks, null, "2024-04-01")
        assertEquals(listOf("2024-02-01", "2024-03-01", "2024-04-01"), all.map { it.date })
        assertEquals(listOf("2024-02-29", "", ""), all.map { it.target })
    }

    @Test
    fun `Monday weeks clip to the year and open the month of the last walked date`() {
        val sparse = listOf(walk("2020-01-31"), walk("2020-12-31"))
        val year = peaks("2020", sparse, null, now)
        assertEquals(53, year.size)
        assertEquals(Peak("2020-01-01", "2020-01-05", "", null), year.first())
        assertEquals(Peak("2020-01-27", "2020-02-02", "2020-01-31", sparse.first().values), year[4])
        assertEquals(Peak("2020-12-28", "2020-12-31", "2020-12-31", sparse.last().values), year.last())
        val both = peaks("2020", listOf(sparse.first(), walk("2020-02-01")), null, now)
        assertEquals("2020-02-01", both[4].target)
        assertEquals(1000L, both[4].values?.distance)
    }

    @Test
    fun `comparison clamps short months and leap day to the same elapsed period`() {
        val walks = listOf(walk("2023-02-28", 900, 2), walk("2023-03-01", 9000), walk("2024-02-29", 600, 2), walk("2024-03-31", 800, 2))
        assertEquals(Comparison(200, "2024-02", "2024-02-29", true), comparison("2024-03", walks, 0, "2024-03-31"))
        assertEquals(Comparison(-300, "2023", "2023-02-28", true), comparison("2024", walks.take(3), 0, "2024-02-29"))
    }

    @Test
    fun `the previous full month counts as soon as this one is over`() {
        val walks = listOf(walk("2024-01-05", 200, 2), walk("2024-01-31", 400), walk("2024-02-09", 500, 2))
        assertEquals(Comparison(300, "2024-01", "2024-01-10", true), comparison("2024-02", walks, 0, "2024-02-10"))
        assertEquals(Comparison(-100, "2024-01", "2024-01-31", false), comparison("2024-02", walks, 0, "2024-03-01"))
        assertEquals(0L, comparison("2024-02", walks, 1, "2024-02-10")?.delta)
    }

    @Test
    fun `compare only months and years with at least two starts on both sides`() {
        val walks = listOf(walk("2024-01-01", 500, 2), walk("2024-02-01"), walk("2024-03-01", 500, 2))
        for (key in listOf("2024-01", "2024-02", "2024-03", "2024-03-01", "all")) assertNull(comparison(key, walks, 0, now))
    }

    @Test
    fun `partial coverage withholds comparisons for just that measure`() {
        val jan = Day("2024-01-01", Values(800, 600, 300, 10, 50), 2, Coverage(2, 1, 2))
        val feb = Day("2024-02-01", Values(900, 800, 800, 12, 80), 2, Coverage(2, 2, 1))
        val walks = listOf(jan, feb)
        assertEquals(100L, comparison("2024-02", walks, 0, now)?.delta)
        assertNull(comparison("2024-02", walks, 2, now))
        assertNull(comparison("2024-02", walks, 3, now))
        assertEquals(30L, comparison("2024-02", walks, 4, now)?.delta)
        val missing = jan.copy(values = jan.values.copy(calories = null))
        assertNull(comparison("2024-02", listOf(missing, feb), 4, now))
    }

    @Test
    fun `habits require five starts and break ties by the earlier weekday`() {
        val walks = listOf(walk("2024-01-01", 600, 3), walk("2024-01-07", 600, 2))
        val clock = List(24) { if (it in 17..18) 600L else 0L }
        val months = mapOf("2024-01" to clock, "2024-02" to List(24) { if (it == 0) 2000L else 0L })
        assertNull(habits("2024-01", walks.take(1), months, null))
        assertEquals(Habits(17, 0), habits("2024-01", walks, months, null))
        assertEquals(Habits(0, 0), habits("all", walks, months, null))
    }

    @Test
    fun `a day's own two-hour window can span midnight`() {
        val key = "2024-01-07"
        val hours = mapOf(0 to Values(400, 300, null, null), 23 to Values(600, 400, null, null))
        val detail = Detail("2024-01", mapOf(key to DayDetail(hours, emptyList())))
        val walks = listOf(walk(key, 1000, 5))
        assertNull(habits(key, walks, emptyMap(), null))
        assertEquals(Habits(23, 6), habits(key, walks, emptyMap(), detail))
    }

    @Test
    fun `the line starts again exactly at Nordkapp`() {
        assertEquals(Norway(0, 2_517_999, 2_518_000), norway(2_517_999))
        assertEquals(Norway(1, 0, 2_518_000), norway(2_518_000))
        assertEquals(Norway(2, 250, 2_518_000), norway(5_036_250))
    }
}
