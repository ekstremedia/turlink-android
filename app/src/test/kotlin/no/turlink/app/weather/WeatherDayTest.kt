package no.turlink.app.weather

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

/** How an answer is read, which days and hours are shown, and how a day is drawn and written (R46). */
class WeatherDayTest {
    private fun forecast(body: JSONObject = answer()) = parseForecast(body)!!

    private fun oslo(
        date: String,
        hour: Int,
    ): Long =
        LocalDate
            .parse(date)
            .atTime(hour, 0)
            .atZone(Oslo)
            .toInstant()
            .toEpochMilli()

    /** A forecast of one hour after the other from [start], as the server writes its times. */
    private fun hourly(
        start: Long,
        count: Int,
        t: (Int) -> Double? = { 2.0 },
    ) = Forecast(
        updated = start,
        fetched = start,
        expires = start + HOUR_MS,
        now = Hour(start, t = t(0)),
        hours = (1 until count).map { Hour(start + it * HOUR_MS, t = t(it)) },
    )

    @Test
    fun `an answer is read with its offsets, and a number it does not have stays unknown`() {
        val read = forecast()
        assertEquals(NOON, read.now.time)
        assertEquals("Mill Lake", read.place?.nameEn)
        assertEquals(1117.0, read.height!!, 0.0)
        assertNull(read.now.feels)
        assertNull(read.days.first().chance)
        assertEquals("06:52", WeatherFormat("nb").clock(read.sun!!.rise!!))
        assertNull(parseForecast(JSONObject().put("now", hourJson(0))))
    }

    @Test
    fun `R46 the hour is the one the clock is in, and the days start today, seven at most`() {
        val read = forecast()
        assertEquals(NOON + 2 * HOUR_MS, currentHour(read, NOON + 2 * HOUR_MS + 1).time)
        assertEquals(NOON + 3 * HOUR_MS, nextHourAt(read, NOON + 2 * HOUR_MS))
        val days = daysFrom(read, oslo("2026-03-11", 0))
        assertEquals(7, days.size)
        assertEquals("2026-03-11", days.first().date)
        assertNull("yesterday's sun is not today's", sunToday(read, oslo("2026-03-11", 0)))
    }

    @Test
    fun `R46 midnight sun and polar night have no times`() {
        for ((state, expected) in listOf("midnight_sun" to SunState.MIDNIGHT_SUN, "polar_night" to SunState.POLAR_NIGHT)) {
            val body = answer().put("sun", JSONObject().put("date", "2026-03-10").put("state", state))
            val sun = sunToday(forecast(body), NOON)!!
            assertEquals(expected, sun.state)
            assertNull(sun.rise)
            assertNull(sun.set)
        }
        assertNull(forecast(answer().put("sun", JSONObject().put("date", "2026-03-10").put("state", "eclipse"))).sun)
    }

    @Test
    fun `R46 today is the next twelve hours, over midnight too`() {
        val start = oslo("2026-03-10", 20)
        val plot = plotOf(hourly(start, 30), "2026-03-10", start)!!
        assertEquals(12, plot.blocks.size)
        assertEquals(start + 11 * HOUR_MS, plot.blocks.last().from)
        assertEquals(0.0, plot.blocks.first().x, 1e-9)
    }

    @Test
    fun `R46 a day the clocks change has 23 or 25 hours`() {
        for ((date, hours) in listOf("2026-03-29" to 23, "2026-10-25" to 25)) {
            val start = oslo(date, 0) - 12 * HOUR_MS
            val plot = plotOf(hourly(start, 48), date, start)!!
            assertEquals(date, hours, plot.blocks.size)
            assertEquals(date, date, osloDate(plot.blocks.last().from))
        }
    }

    @Test
    fun `six hours stand between their marks, and a day the answer does not have is not drawn`() {
        val start = oslo("2026-03-12", 1)
        val read =
            Forecast(
                updated = NOON,
                fetched = NOON,
                expires = NOON,
                now = Hour(NOON),
                hours = (0 until 4).map { Hour(start + it * 6 * HOUR_MS, t = it - 1.0, rain = 12.0, span = 6) },
            )
        val plot = plotOf(read, "2026-03-12", NOON)!!
        assertEquals(4, plot.blocks.size)
        assertEquals(plot.blocks.first().width / 2, plot.blocks.first().x, 1e-9)
        assertEquals("2 mm an hour fill the bars", 1.0, plot.blocks.first().bar!!, 1e-9)
        assertNotNull("both sides of zero", plot.zero)
        assertNull(plotOf(read, "2026-03-13", NOON))
    }

    @Test
    fun `an unknown temperature breaks the line, and the day's sums are those of its blocks`() {
        val start = oslo("2026-03-10", 8)
        val plot = plotOf(hourly(start, 12) { if (it == 5) null else 1.0 }, "2026-03-10", start)!!
        assertEquals(2, plot.runs.size)
        assertNull(plot.blocks[5].y)
        assertNull(plot.zero)

        val sums = sumOf(plotOf(forecast(), "2026-03-10", NOON)!!.blocks)
        assertEquals(0.3, sums.rain!!, 1e-9)
        assertEquals(4.0, sums.wind!!, 0.0)
        assertEquals(9.0, sums.gust!!, 0.0)
    }

    @Test
    fun `a press takes the hour it is nearest`() {
        val blocks = plotOf(forecast(), "2026-03-10", NOON)!!.blocks
        assertEquals(0, blockAt(blocks, -20.0))
        assertEquals(3, blockAt(blocks, blocks[3].x + 1))
        assertEquals(blocks.lastIndex, blockAt(blocks, 120.0))
    }

    @Test
    fun `numbers, dates and times are written as the web writes them`() {
        assertEquals("−2", WeatherFormat("nb").whole(-2.4))
        assertEquals("0", WeatherFormat("nn").whole(-0.4))
        assertEquals("-2", WeatherFormat("en").whole(-2.4))
        assertEquals("1,3", WeatherFormat("nb").tenths(1.25))
        assertEquals("1.3", WeatherFormat("en").tenths(1.25))
        assertEquals("Fredag 13. mars", WeatherFormat("nb").longDate("2026-03-13"))
        assertEquals("Friday, March 13", WeatherFormat("en").longDate("2026-03-13"))
        assertEquals("Viernes, 13 de marzo", WeatherFormat("es").longDate("2026-03-13"))
        assertEquals("fre", WeatherFormat("nb").shortDay("2026-03-13"))
        val friday = ZonedDateTime.of(2026, 3, 13, 2, 58, 0, 0, Oslo).toInstant().toEpochMilli()
        assertEquals("02:58", WeatherFormat("nb").stamp(friday, friday))
        assertTrue(WeatherFormat("nb").stamp(friday, NOON).endsWith(" kl. 02:58"))
    }

    @Test
    fun `the wind is named for where it comes from, and its arrow points where it goes`() {
        assertEquals(Compass.N, comesFrom(350.0))
        assertEquals(Compass.NE, comesFrom(22.5))
        assertEquals(Compass.W, comesFrom(270.0))
        assertEquals(180.0, arrowTurn(0.0), 0.0)
        assertEquals("lightsleetshowers" to true, symbolKind("lightssleetshowersandthunder_night"))
        assertNull(symbolKind("hail_day"))
    }

    @Test
    fun `R46 the link to Yr names the cell, in a language Yr has`() {
        assertEquals("https://www.yr.no/en/forecast/daily-table/61.62,8.28", yrAddress("es", CELL))
        assertEquals("https://www.yr.no/nn/v%C3%AArvarsel/dagleg-tabell/61.62,8.28", yrAddress("nn", CELL))
    }

    @Test
    fun `an answer without hours or days is still the weather now`() {
        val read = forecast(answer().put("hours", JSONArray()).put("days", JSONArray()))
        assertNull(nextHourAt(read, NOON))
        assertTrue(daysFrom(read, NOON).isEmpty())
    }
}
