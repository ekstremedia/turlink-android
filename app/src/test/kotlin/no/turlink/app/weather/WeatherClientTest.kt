package no.turlink.app.weather

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the server is asked and what is shown (R46), on virtual time. */
class WeatherClientTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val store = MemoryWeatherStore()
    private var memory = WeatherMemory(store)
    private var zones: List<Zone>? = emptyList()

    /** Every cell that left, in order. */
    private val asked = mutableListOf<WeatherCell>()
    private var reply: suspend (WeatherCell) -> Reply = { ok() }
    private var zoneReads = 0
    private var reading: suspend () -> Unit = {}

    private val client = client()

    private fun client() =
        WeatherClient(
            scope = scope,
            api = {
                WeatherApi { cell ->
                    asked += cell
                    reply(cell)
                }
            },
            zones = {
                zoneReads++
                reading()
                zones
            },
            memory = { memory },
            walking = { false },
            now = { NOON + scope.testScheduler.currentTime },
            parsing = dispatcher,
        )

    private val shown get() = client.shown.value

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** Looks, and lets the map stand until the answer is in. */
    private fun look(at: Looked?) {
        client.look(at)
        after(SETTLE_MS)
    }

    @Test
    fun `R46 a place is asked once the map has stood on it, as a cell of two decimals`() {
        client.look(Looked(61.62499, 8.2751, 12.0))
        after(SETTLE_MS - 1)
        assertTrue(asked.isEmpty())
        after(1)
        assertEquals(listOf(WeatherCell("61.62", "8.28")), asked)
        assertEquals(CELL, shown?.cell)
        assertFalse(shown!!.old)
    }

    @Test
    fun `R46 a run of moves asks once, for where the map stops`() {
        client.look(SPOT)
        after(SETTLE_MS / 2)
        client.look(NEXT)
        after(SETTLE_MS)

        assertEquals(listOf(NEXT_CELL), asked)
    }

    @Test
    fun `looking at the same cell again does not start the wait over, or ask again`() {
        client.look(SPOT)
        after(SETTLE_MS / 2)
        client.look(SPOT.copy(zoom = 13.0))
        after(SETTLE_MS / 2)
        assertEquals(1, asked.size)

        look(SPOT)
        look(SPOT.copy(zoom = 9.0))
        assertEquals(1, asked.size)
    }

    @Test
    fun `nothing is asked while the zones are not known`() {
        zones = null
        look(SPOT)
        after(RETRY_MS * 3)

        assertTrue(asked.isEmpty())
        assertNull(shown)
    }

    @Test
    fun `R46 a saved zone keeps the forecast for the same rounded cell but withholds it from Yr`() {
        zones = listOf(zone())
        for (at in listOf(SPOT, SPOT.copy(lat = 61.6249), SPOT.copy(lon = 8.2751))) {
            look(at)
            assertNotNull(shown)
            assertNull(shown?.cell)
        }
        assertEquals(listOf(CELL), asked)
    }

    @Test
    fun `R46 and R54 both Yr links use only the current cleared forecast cell and check again at the press`() =
        runBlocking {
            val map = MapWeather(client)
            assertEquals("https://www.yr.no/nn/kart/radar", map.yrRadarAddress("nn"))
            look(SPOT)
            assertEquals("https://www.yr.no/nb/kart/radar/61.62,8.28", map.yrRadarAddress("nb"))
            assertEquals("https://www.yr.no/en/map/radar/61.62,8.28", map.yrRadarAddress("es"))
            assertEquals("https://www.yr.no/en/forecast/daily-table/61.62,8.28", map.yrForecastAddress("en"))

            // A write or read failure may precede the screen hearing of it.
            val before = store.read()
            for (changed in listOf(listOf(zone()), listOf(zone(lat = 61.9)), null)) {
                zones = changed
                assertEquals("https://www.yr.no/nb", map.yrForecastAddress("nb"))
                assertEquals("https://www.yr.no/en", map.yrForecastAddress("es"))
                assertEquals("https://www.yr.no/en/map/radar", map.yrRadarAddress("en"))
            }
            assertEquals(before, store.read())
            assertEquals(listOf(CELL), asked)
        }

    @Test
    fun `R54 a slow zone read cannot pass a previous cell to Yr after a move`() {
        look(SPOT)
        val waiting = CompletableDeferred<Unit>()
        reading = { waiting.await() }
        val link = scope.async { MapWeather(client).yrRadarAddress("nn") }
        scope.runCurrent()
        assertFalse(link.isCompleted)
        client.look(NEXT)
        waiting.complete(Unit)
        scope.runCurrent()
        assertTrue(link.isCompleted)
        assertEquals("https://www.yr.no/nn/kart/radar", runBlocking { link.await() })
    }

    @Test
    fun `a zone that comes while the request waits stops it`() {
        client.look(SPOT)
        after(SETTLE_MS / 2)
        zones = listOf(zone())
        after(SETTLE_MS)

        assertTrue(asked.isEmpty())
        assertNull(shown)
    }

    @Test
    fun `R46 adding a zone over the forecast keeps the answer and revokes the Yr link`() {
        look(SPOT)
        zones = listOf(zone())
        client.zonesChanged()
        after(SETTLE_MS)

        assertNotNull(shown)
        assertNull(shown?.cell)
        assertEquals(1, asked.size)
        // Removing it again sends nothing: the request would say that there was a zone.
        zones = emptyList()
        client.zonesChanged()
        after(RETRY_MS * 20)
        assertEquals(1, asked.size)
    }

    @Test
    fun `R46 returning to an edited zone refreshes the map forecast without giving Yr its coordinates`() {
        look(SPOT)
        zones = listOf(zone())
        client.zonesChanged()
        after(SETTLE_MS)
        look(NEXT)
        assertEquals(NEXT_CELL, shown?.cell)

        look(SPOT)
        assertEquals(listOf(CELL, NEXT_CELL, CELL), asked)
        assertNotNull(shown)
        assertNull(shown?.cell)
    }

    @Test
    fun `R46 a change of the zones sends nothing until the map has moved`() {
        zones = listOf(zone(lat = 61.7))
        look(SPOT)
        assertEquals(1, asked.size)
        zones = emptyList()
        client.zonesChanged()
        // The answer expires: still nothing leaves for the cell looked at when the zones changed.
        after(HOUR_MS * 2)
        assertEquals(1, asked.size)
        assertNotNull("what is kept of the held cell stays", shown)
        assertNull("the held cell has no coordinates for Yr", shown?.cell)

        look(NEXT)
        assertEquals(listOf(CELL, NEXT_CELL), asked)
    }

    @Test
    fun `a late answer for a place left behind is not shown for the new one`() {
        val late = CompletableDeferred<Reply>()
        reply = { if (it == CELL) late.await() else Reply(503) }
        look(SPOT)
        look(NEXT)
        late.complete(ok())
        scope.runCurrent()

        assertEquals(listOf(CELL, NEXT_CELL), asked)
        assertNull(shown)
    }

    @Test
    fun `a map out of use takes the request back and asks nothing, and looking again shows what is kept`() {
        val never = CompletableDeferred<Reply>()
        reply = { never.await() }
        client.look(SPOT)
        client.look(null)
        after(HOUR_MS)
        assertTrue(asked.isEmpty())

        reply = { ok(answer(expires = NOON + 10 * HOUR_MS)) }
        look(SPOT)
        client.look(null)
        after(HOUR_MS * 3)
        look(SPOT)
        assertEquals(1, asked.size)
        assertEquals(CELL, shown?.cell)
    }

    @Test
    fun `R46 an expired answer is asked about again, and shown as old while no newer one is to be had`() {
        look(SPOT)
        reply = { Reply(0) }
        after(HOUR_MS / 2)
        after(SETTLE_MS)

        assertEquals(2, asked.size)
        assertTrue(shown!!.old)
        // Not before five minutes are over.
        after(RETRY_MS - 2 * SETTLE_MS)
        assertEquals(2, asked.size)
        after(3 * SETTLE_MS)
        assertEquals(3, asked.size)
    }

    @Test
    fun `R46 a forecast is gone six hours after it expired`() {
        look(SPOT)
        reply = { Reply(503) }
        after(HOUR_MS / 2 + KEPT_AFTER_MS - 2 * SETTLE_MS)
        assertTrue(shown!!.old)
        after(3 * SETTLE_MS)
        assertNull(shown)
    }

    @Test
    fun `an answer the server calls stale is old, and asked again after a wait`() {
        reply = { ok(answer(stale = true)) }
        look(SPOT)
        assertTrue(shown!!.old)
        after(RETRY_MS - 2 * SETTLE_MS)
        assertEquals(1, asked.size)
        after(3 * SETTLE_MS)
        assertEquals(2, asked.size)
    }

    @Test
    fun `a failed cell is left alone for five minutes, and another one is asked at once`() {
        reply = { Reply(503) }
        look(SPOT)
        look(SPOT)
        assertEquals(1, asked.size)
        look(NEXT)
        assertEquals(2, asked.size)
        assertNull(shown)
    }

    @Test
    fun `R46 429 holds every cell for what the server says, at least five minutes`() {
        reply = { Reply(429, retryAfterS = 600) }
        look(SPOT)
        look(NEXT)
        after(10 * 60_000L - 3 * SETTLE_MS)
        assertEquals(1, asked.size)
        reply = { ok() }
        after(4 * SETTLE_MS)
        assertEquals(listOf(CELL, NEXT_CELL), asked)
    }

    @Test
    fun `404 means the weather is switched off, and the asking ends`() {
        reply = { Reply(404) }
        look(SPOT)
        look(NEXT)
        after(HOUR_MS * 24)
        assertEquals(1, asked.size)
    }

    @Test
    fun `a request that takes longer than ten seconds is given up`() {
        reply = { CompletableDeferred<Reply>().await() }
        look(SPOT)
        after(TIMEOUT_MS)
        assertNull(shown)
        reply = { ok() }
        after(RETRY_MS + SETTLE_MS)
        assertEquals(2, asked.size)
        assertEquals(CELL, shown?.cell)
    }

    @Test
    fun `forgetting takes the answer and the waits away`() {
        look(SPOT)
        client.forget()
        assertNull(shown)
        after(HOUR_MS * 2)
        assertEquals(1, asked.size)
    }

    @Test
    fun `R46 nothing is asked while everything is being removed`() {
        memory.erasing()
        look(SPOT)
        after(HOUR_MS)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a map that moves within its cell, as one that follows a walk does, reads the zones once`() {
        val map = MapWeather(client)

        fun rest(
            lat: Double,
            zoom: Double = 14.0,
        ) = map.rested(Rest(LatLon(lat, 8.28), zoom, Box(8.2, lat - 0.01, 8.36, lat + 0.01)), following = true)

        map.use(true)
        rest(61.6200)
        after(SETTLE_MS)
        val reads = zoneReads
        (1..20).forEach { rest(61.6200 + it * 0.0001) }
        after(SETTLE_MS)
        assertEquals(reads, zoneReads)

        rest(61.6400)
        after(SETTLE_MS)
        assertEquals(listOf(CELL, NEXT_CELL), asked)
        rest(61.6401, zoom = 7.0)
        after(SETTLE_MS)
        assertNull(shown)
    }

    @Test
    fun `each new hour is shown without asking again`() {
        reply = { ok(answer(expires = NOON + 10 * HOUR_MS)) }
        look(SPOT)
        val first = shown!!
        after(HOUR_MS)
        assertEquals(1, asked.size)
        assertEquals(currentHour(first.forecast, shown!!.at).time, NOON + HOUR_MS)
    }
}
