package no.turlink.app.weather

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the rain of the next two hours is asked, at the map and at a preview's start, and what is said of it (R46). */
class WeatherRainClientTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val store = MemoryWeatherStore()
    private var memory = WeatherMemory(store)
    private var zones: List<Zone>? = emptyList()
    private var walking = false

    /** Every request that left, in order: what was asked, and about which cell. */
    private val asked = mutableListOf<Pair<String, WeatherCell>>()
    private var forecastReply: suspend (WeatherCell) -> Reply = { ok(answer(expires = NOON + 12 * HOUR_MS)) }
    private var rainReply: suspend (WeatherCell) -> Reply = { ok(rainBody()) }

    private val client =
        WeatherClient(
            scope = scope,
            api = {
                object : WeatherApi {
                    override suspend fun forecast(cell: WeatherCell): Reply {
                        asked += "forecast" to cell
                        return forecastReply(cell)
                    }

                    override suspend fun rain(cell: WeatherCell): Reply {
                        asked += "rain" to cell
                        return rainReply(cell)
                    }
                }
            },
            zones = { zones },
            memory = { memory },
            walking = { walking },
            now = { NOON + scope.testScheduler.currentTime },
            parsing = dispatcher,
        )

    private val shown get() = client.shown.value
    private val ahead get() = client.ahead.value
    private val rainAsked get() = asked.filter { it.first == "rain" }.map { it.second }

    private val start = LonLatPoint(8.28, 61.70)
    private val startCell = WeatherCell("61.70", "8.28")
    private val overStart get() = zone(lat = start.lat)

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    private fun look(at: Looked?) {
        client.look(at)
        after(SETTLE_MS)
    }

    private fun preview(at: LonLatPoint? = start) {
        client.start(at)
        after(SETTLE_MS)
    }

    private fun rainBody(
        expires: Long = NOON + HOUR_MS / 2,
        from: Long = NOON,
    ): JSONObject =
        JSONObject()
            .put("radar", "ok")
            .put("expires", iso(expires))
            .put("from", iso(from))
            .put("kind", "rain")
            .put("rates", JSONArray((0..22).map { JSONArray(listOf(it * 5, 0)) }))

    @Test
    fun `R46 the rain is asked for the forecast's cell, the forecast first`() {
        look(SPOT)

        assertEquals(listOf("forecast" to CELL, "rain" to CELL), asked)
        assertEquals(Radar.OK, shown?.heard?.rain?.radar)
    }

    @Test
    fun `R46 the map keeps asking for rain across saved zones but a start in the same cell stays private`() {
        zones = listOf(zone(lat = 61.6260, radius = 300.0))
        look(SPOT)
        preview(LonLatPoint(SPOT.lon, SPOT.lat))

        assertEquals(listOf("forecast" to CELL, "rain" to CELL), asked)
        assertEquals(Radar.OK, shown?.heard?.rain?.radar)
        assertNull(shown?.cell)
        assertNull(ahead)

        after(HOUR_MS / 2)
        assertEquals(listOf(CELL, CELL), rainAsked)
        assertNull(shown?.cell)
    }

    @Test
    fun `R46 nothing is said of the rain while its answer is on its way`() {
        val reply = CompletableDeferred<Reply>()
        rainReply = { reply.await() }
        look(SPOT)
        assertNotNull(shown)
        assertNull("not 'not available' yet", shown?.heard)

        reply.complete(ok(rainBody()))
        scope.runCurrent()
        assertNotNull(shown?.heard?.rain)
    }

    @Test
    fun `R46 rain that is not to be had leaves the forecast as it is, and is asked again after a wait`() {
        rainReply = { Reply(503) }
        look(SPOT)
        assertNotNull("said as not to be had", shown?.heard)
        assertNull(shown?.heard?.rain)
        assertEquals(false, shown?.old)
        assertEquals(CELL, shown?.cell)

        after(RETRY_MS - 2 * SETTLE_MS)
        assertEquals(1, rainAsked.size)
        after(3 * SETTLE_MS)
        assertEquals(2, rainAsked.size)
        assertEquals(1, asked.count { it.first == "forecast" })
    }

    @Test
    fun `R46 a 429 for the rain holds the rain alone, the map's and a start's`() {
        rainReply = { Reply(429, retryAfterS = 600) }
        look(SPOT)
        look(NEXT)
        preview()

        assertEquals(listOf(CELL), rainAsked)
        assertEquals(listOf(CELL, NEXT_CELL), asked.filter { it.first == "forecast" }.map { it.second })
        assertNull(ahead)

        // Once the wait is over, and while the preview is still shown.
        rainReply = { ok(rainBody(expires = NOON + HOUR_MS)) }
        after(10 * 60_000L)
        assertTrue(startCell in rainAsked)
        assertEquals(start, ahead?.at)
    }

    @Test
    fun `R46 a 404 ends the rain, on the map and at a start, and not the forecast`() {
        rainReply = { Reply(404) }
        preview()
        look(SPOT)
        look(NEXT)
        after(HOUR_MS)
        preview(null)
        preview()

        assertEquals(listOf(startCell), rainAsked)
        assertEquals(listOf(CELL, NEXT_CELL), asked.filter { it.first == "forecast" }.map { it.second }.distinct())
        assertNull(shown?.heard?.rain)
    }

    @Test
    fun `R46 an expired nowcast is asked about again, and the panel keeps its link meanwhile`() {
        look(SPOT)
        val never = CompletableDeferred<Reply>()
        rainReply = { never.await() }
        after(HOUR_MS / 2)

        assertEquals(2, rainAsked.size)
        assertEquals(1, asked.count { it.first == "forecast" })
        assertEquals(CELL, shown?.cell)
        assertNotNull("the one in hand stays while the next is fetched", shown?.heard?.rain)
    }

    @Test
    fun `R46 a nowcast is dropped ten minutes past its expiry`() {
        look(SPOT)
        rainReply = { Reply(503) }
        after(HOUR_MS / 2 + RAIN_KEPT_MS - 2 * SETTLE_MS)
        assertNotNull(shown?.heard?.rain)
        after(3 * SETTLE_MS)
        assertNotNull(shown)
        assertNull(shown?.heard?.rain)
    }

    @Test
    fun `R46 a nowcast that came expired is not asked about again within a minute`() {
        rainReply = { ok(rainBody(expires = NOON - 60_000L)) }
        look(SPOT)
        look(SPOT)
        after(RAIN_WAIT_MS - 2 * SETTLE_MS)
        assertEquals(1, rainAsked.size)
        after(4 * SETTLE_MS)
        assertEquals(2, rainAsked.size)
    }

    @Test
    fun `R46 another cell's rain is never said with a forecast`() {
        look(SPOT)
        val never = CompletableDeferred<Reply>()
        rainReply = { never.await() }
        look(NEXT)

        assertEquals(NEXT_CELL, shown?.cell)
        assertNull(shown?.heard)
    }

    @Test
    fun `R46 zone edits keep valid answers and revoke Yr without renewing the rain`() {
        look(SPOT)
        zones = listOf(zone())
        client.zonesChanged()
        after(SETTLE_MS)
        assertEquals(Radar.OK, shown?.heard?.rain?.radar)
        assertNull(shown?.cell)

        zones = emptyList()
        client.zonesChanged()
        after(HOUR_MS)
        assertEquals(1, rainAsked.size)
        assertNotNull(shown)
        assertNull(shown?.heard?.rain)
        assertNull(shown?.cell)
    }

    @Test
    fun `R46 after a restart both map requests resume over the edited zone without releasing the preview`() {
        look(SPOT)
        preview()
        zones = listOf(zone())
        client.zonesChanged()
        after(SETTLE_MS)
        assertEquals(listOf("forecast" to CELL, "rain" to CELL, "rain" to startCell), asked)

        client.moveForgotten()
        memory = WeatherMemory(store)
        asked.clear()
        look(SPOT)
        preview()
        assertEquals(listOf("forecast" to CELL, "rain" to CELL), asked)
        assertNotNull(shown?.heard?.rain)
        assertNull(shown?.cell)
        assertNull(ahead)
    }

    @Test
    fun `R46 a previewed outing's start is asked about on its own, without the forecast`() {
        preview()

        assertEquals(listOf("rain" to startCell), asked)
        assertEquals(start, ahead?.at)
        assertEquals(Radar.OK, ahead?.rain?.radar)
        assertNull("nothing is said of where the map is", shown)
    }

    @Test
    fun `R46 no start is asked under a hidden zone, or without the zones`() {
        zones = listOf(overStart)
        preview()
        zones = null
        preview()
        assertTrue(asked.isEmpty())
        assertNull(ahead)
    }

    @Test
    fun `R46 no start is asked about while a walk is recorded, also with nothing else in its way`() {
        walking = true
        preview()

        assertTrue(asked.isEmpty())
        assertNull(ahead)
    }

    @Test
    fun `R46 a preview rechecks the zones before sending even when the map can ask for that cell`() {
        client.start(start)
        after(SETTLE_MS / 2)
        zones = listOf(overStart)
        after(SETTLE_MS)
        assertTrue(asked.isEmpty())
        assertNull(ahead)
    }

    @Test
    fun `R46 a malformed zone before send withholds the map cell until the zone is readable again`() {
        client.look(SPOT)
        after(SETTLE_MS / 2)
        zones = listOf(zone(radius = 99.0))
        after(SETTLE_MS)
        assertTrue(asked.isEmpty())
        assertTrue(client.unread)
        assertNull(shown)

        zones = emptyList()
        look(SPOT)
        assertEquals(listOf("forecast" to CELL, "rain" to CELL), asked)
    }

    @Test
    fun `R46 unreadable zones at rain renewal withhold both answers and coordinates`() {
        look(SPOT)
        zones = null
        after(HOUR_MS / 2)
        assertEquals(listOf("forecast" to CELL, "rain" to CELL), asked)
        assertNull(shown)
    }

    @Test
    fun `R46 a walk that begins while the start waits to leave stops it`() {
        client.start(start)
        after(SETTLE_MS / 2)
        walking = true
        after(SETTLE_MS)

        assertTrue(asked.isEmpty())
    }

    @Test
    fun `R46 a preview that is gone takes its rain back, and its request`() {
        client.start(start)
        after(SETTLE_MS / 2)
        preview(null)
        assertTrue(asked.isEmpty())

        preview()
        assertNotNull(ahead)
        client.start(null)
        assertNull("at once", ahead)
    }

    @Test
    fun `one start's rain is never said of another`() {
        preview()
        val never = CompletableDeferred<Reply>()
        rainReply = { never.await() }
        client.start(LonLatPoint(8.28, 61.80))

        assertNull(ahead)
    }

    @Test
    fun `R46 a change of the zones never asks for a start, and holds the one on show`() {
        preview()
        zones = listOf(zone(lat = 61.9))
        client.zonesChanged()
        after(HOUR_MS * 2)
        assertEquals(1, asked.size)

        // Taken back again, with the preview opened anew: still held, since the map has not moved.
        zones = emptyList()
        client.zonesChanged()
        preview(null)
        preview()
        assertEquals(1, asked.size)
    }

    @Test
    fun `R46 a zone over the start takes its rain away`() {
        preview()
        zones = listOf(overStart)
        client.zonesChanged()
        after(SETTLE_MS)

        assertNull(ahead)
        assertEquals(1, asked.size)
    }

    @Test
    fun `forgetting takes a start's rain and the map's, and asks nothing by itself`() {
        look(SPOT)
        preview()
        client.forget()
        assertNull(shown)
        assertNull(ahead)
        after(HOUR_MS * 2)
        assertEquals(2, rainAsked.size)
    }

    @Test
    fun `R46 a map thrown away takes what was said of both places with it`() {
        look(SPOT)
        preview()
        client.moveForgotten()

        assertNull(shown)
        assertNull(ahead)
    }
}
