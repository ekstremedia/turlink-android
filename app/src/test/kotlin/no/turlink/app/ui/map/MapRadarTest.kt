package no.turlink.app.ui.map

import android.graphics.Bitmap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.radar.MINUTE
import no.turlink.app.radar.NOW
import no.turlink.app.radar.RadarApi
import no.turlink.app.radar.RadarClient
import no.turlink.app.radar.RadarNote
import no.turlink.app.radar.Sky
import no.turlink.app.radar.radarJson
import no.turlink.app.radar.radarPng
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.RadarMode
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.warnings.Source
import no.turlink.app.weather.Rest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The map screen's hold on the precipitation radar (map-screen R54), with a made-up server, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapRadarTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val asked = mutableListOf<String>()
    private val online = MutableStateFlow(true)
    private var list: suspend () -> Reply = { Reply(200, radarJson(next = NOW + elapsed() + 4 * MINUTE)) }
    private var sky: (x: Int, y: Int) -> Sky = { _, _ -> Sky.DRY }
    private var picture: suspend (String) -> ByteArray? = { radarPng(152, 187) { x, y -> sky(x, y) } }
    private var saves = false
    private var still = false
    private var unavailable = 0

    /** How far the phone's clock is ahead of the true time. */
    private var ahead = 0L

    private fun elapsed() = scope.testScheduler.currentTime

    private inner class Server : RadarApi {
        override suspend fun list(etag: String?): Reply {
            asked += "list"
            return list.invoke()
        }

        override suspend fun picture(file: String): ByteArray? {
            asked += file
            return picture.invoke(file)
        }
    }

    private fun client() =
        RadarClient(scope, Server(), online, now = { NOW + elapsed() + ahead }, elapsed = ::elapsed, reading = dispatcher)

    private val saved = mutableListOf<RadarMode>()

    private fun controller(initial: RadarMode = RadarMode.OFF) =
        MapRadar(
            scope,
            client(),
            initial = initial,
            remember = { saved += it },
            saving = { saves },
            unavailable = { unavailable++ },
            elapsed = ::elapsed,
            working = dispatcher,
            frame = {
                delay(20)
                elapsed() * 1_000_000
            },
        ).also { made -> made.motion { still } }

    private var radar = controller()

    /** What the map was given. */
    private inner class Map : RadarSurface {
        var shows = 0
        var box: Box? = null
        val told = mutableListOf<String>()

        override fun show(
            image: Bitmap,
            box: Box,
            fadeMs: Long,
        ) {
            if (told.lastOrNull() != "show") told += "show"
            shows++
            this.box = box
        }

        override fun hide(fadeMs: Long) {
            told += "hide $fadeMs"
        }

        override fun rest() {
            told += "rest"
        }
    }

    private val map = Map()

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** Where the map looks: a view of about a hundred kilometres round [lat] and [lon]. */
    private fun at(
        lat: Double,
        lon: Double,
        zoom: Double = 8.0,
        size: Double = 0.5,
    ) {
        radar.rested(Rest(LatLon(lat, lon), zoom, Box(lon - size, lat - size / 2, lon + size, lat + size / 2)))
        scope.runCurrent()
    }

    private fun open(on: Boolean = true) {
        radar.attach(map)
        radar.use(true)
        at(61.0, 9.0)
        if (on) radar.switch()
        scope.runCurrent()
    }

    private val notes get() = radar.strip!!.notes
    private val pictures get() = asked.count { it != "list" }

    @After
    fun tidy() = scope.cancel()

    @Test
    fun `nothing is asked until it is switched on, and then the newest shows at once and the hour plays through once`() {
        open(on = false)
        after(5 * MINUTE)
        assertTrue(asked.isEmpty())
        assertNull(radar.strip)

        radar.switch()
        scope.runCurrent()
        assertEquals(listOf("show"), map.told)
        assertTrue(radar.strip!!.hour!!.playing)
        val hour = radar.strip!!.hour!!
        assertEquals(60 * MINUTE, hour.to - hour.from)
        after(8_000)
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(hour.to, radar.strip!!.time)
        assertEquals(hour.to, radar.at)
        assertEquals(14, asked.size)
        assertTrue(map.shows > 100)
        // And only once.
        val shows = map.shows
        after(MINUTE)
        assertEquals(shows, map.shows)
        assertEquals(listOf(RadarNote.DryHere), notes)
    }

    @Test
    fun `off, it fades and is taken off, and nothing more is asked`() {
        open()
        after(10_000)
        radar.turnOff()
        assertNull(radar.strip)
        assertEquals("hide 250", map.told.last())
        after(250)
        assertEquals("rest", map.told.last())
        val asks = asked.size
        after(20 * MINUTE)
        assertEquals(asks, asked.size)
    }

    @Test
    fun `switched on again while it fades it is not taken off`() {
        open()
        after(10_000)
        radar.turnOff()
        after(100)
        radar.switch()
        after(1_000)
        assertEquals(listOf("show", "hide 250", "show"), map.told)
    }

    @Test
    fun `R54 returning even after an hour keeps the layer on and the newest paused`() {
        open()
        after(10_000)
        radar.use(false)
        after(60 * MINUTE)
        list = { Reply(200, radarJson(ago = listOf(-48, -53), next = NOW + 64 * MINUTE)) }
        radar.use(true)
        scope.runCurrent()
        assertTrue(radar.on)
        assertEquals(NOW + 53 * MINUTE, radar.strip!!.time)
        assertFalse(radar.strip!!.hour!!.playing)
    }

    @Test
    fun `R54 hide stops playback and polling even under an open forecast, and the cloud restores the newest paused`() {
        open()
        assertTrue(radar.shortcut)
        radar.forecast(true)
        after(500)
        radar.toggleVisibility()
        assertTrue(radar.shortcut)
        assertFalse(radar.on)
        assertFalse(radar.showing)
        assertTrue(radar.offered)
        assertNull(radar.strip)
        val requests = asked.size
        after(6 * MINUTE)
        assertEquals(requests, asked.size)
        assertEquals("rest", map.told.last())
        radar.toggleVisibility()
        scope.runCurrent()
        assertTrue(radar.on)
        assertEquals(radar.strip!!.hour!!.to, radar.strip!!.time)
        assertFalse(radar.strip!!.hour!!.playing)
        radar.turnOff()
        assertFalse(radar.shortcut)
        radar.toggleVisibility()
        assertFalse(radar.on)
        assertEquals(listOf(RadarMode.OPEN, RadarMode.HIDDEN, RadarMode.OPEN, RadarMode.OFF), saved)
        val stopped = asked.size
        after(6 * MINUTE)
        assertEquals(stopped, asked.size)
    }

    @Test
    fun `R54 a restart with the cloud only offers the switch without fetching, then a switch restores at rest`() {
        radar = controller(RadarMode.HIDDEN)
        open(on = false)
        assertTrue(radar.shortcut)
        assertNull(radar.strip)
        radar.forecast(true)
        after(5 * MINUTE)
        assertTrue(radar.offered)
        assertTrue(asked.isEmpty())
        radar.switch()
        scope.runCurrent()
        assertTrue(radar.on)
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(1, pictures)
        radar.switch()
        assertFalse(radar.shortcut)
        assertEquals(listOf(RadarMode.OPEN, RadarMode.OFF), saved)
    }

    @Test
    fun `R54 a restart with the radar open fetches only the latest frame and never plays by itself`() {
        radar = controller(RadarMode.OPEN)
        open(on = false)
        assertTrue(radar.shortcut)
        assertTrue(radar.showing)
        assertEquals(radar.strip!!.hour!!.to, radar.strip!!.time)
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(1, pictures)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `R54 a sheet delays a fresh start, then pauses playback on the latest without changing the choice`() {
        radar.covered(true)
        open()
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(1, pictures)
        radar.covered(false)
        after(500)
        assertTrue(radar.strip!!.hour!!.playing)
        radar.covered(true)
        scope.runCurrent()
        assertEquals(radar.strip!!.hour!!.to, radar.strip!!.time)
        radar.covered(false)
        scope.runCurrent()
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(listOf(RadarMode.OPEN), saved)
    }

    @Test
    fun `R54 a disabled server clears a restored choice and the cloud, without retrying on a stale press`() {
        radar = controller(RadarMode.OPEN)
        list = { Reply(404) }
        open(on = false)
        assertFalse(radar.shortcut)
        assertFalse(radar.offers)
        assertEquals(listOf(RadarMode.OFF), saved)
        radar.switch()
        after(10 * MINUTE)
        assertEquals(listOf("list"), asked)
        assertEquals(1, unavailable)
    }

    @Test
    fun `out of front it does not play on, and asks nothing`() {
        open()
        radar.toggle()
        radar.toggle()
        after(500)
        assertTrue(radar.strip!!.hour!!.playing)
        radar.use(false)
        scope.runCurrent()
        assertFalse(radar.strip!!.hour!!.playing)
        val (asks, shows) = asked.size to map.shows
        after(30 * MINUTE)
        assertEquals(asks to shows, asked.size to map.shows)
    }

    @Test
    fun `a review takes the map, and it comes back without playing`() {
        open()
        after(200)
        radar.away(true)
        scope.runCurrent()
        assertNull(radar.strip)
        assertTrue(radar.on)
        assertFalse(radar.showing)
        after(5_000)
        val asks = asked.size
        after(20 * MINUTE)
        assertEquals(asks, asked.size)
        radar.away(false)
        after(2_000)
        assertFalse(radar.strip!!.hour!!.playing)
        assertNotNull(radar.strip!!.time)
    }

    @Test
    fun `a site without the radar takes it off with one word, and the group is gone until the hour out of front`() {
        list = { Reply(404) }
        open()
        assertFalse(radar.on)
        assertFalse(radar.offers)
        assertEquals(1, unavailable)
        radar.use(false)
        after(60 * MINUTE)
        radar.use(true)
        scope.runCurrent()
        assertTrue(radar.offers)
        assertEquals(1, unavailable)
    }

    @Test
    fun `with Data Saver on only the newest is fetched until Play is pressed`() {
        saves = true
        open()
        after(5_000)
        assertEquals(1, pictures)
        assertFalse(radar.strip!!.hour!!.playing)
        radar.toggle()
        after(1_000)
        assertEquals(13, pictures)
        assertTrue(radar.strip!!.hour!!.playing)
    }

    @Test
    fun `with the animations removed, or too close, nothing plays by itself`() {
        still = true
        open()
        after(5_000)
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(1, pictures)
        still = false
        radar.turnOff()
        at(61.0, 9.0, zoom = 11.0)
        radar.switch()
        after(5_000)
        assertTrue(radar.strip!!.close)
        assertFalse(radar.strip!!.hour!!.playing)
        assertEquals(1, pictures)
        // Once the map is far enough out there is something to see of it.
        at(61.0, 9.0, zoom = 8.0)
        assertTrue(radar.strip!!.hour!!.playing)
    }

    @Test
    fun `no precipitation here is said again for where the map comes to rest, and never where it is not seen`() {
        // Rain in the east, and in the south nothing is seen.
        sky = { x, y ->
            if (y > 165) {
                Sky.UNSEEN
            } else if (x > 80) {
                Sky.LIGHT
            } else {
                Sky.DRY
            }
        }
        still = true
        open()
        after(1_000)
        assertEquals(listOf(RadarNote.DryHere), notes)
        at(61.0, 25.0)
        assertTrue(notes.isEmpty())
        at(58.0, 8.0)
        assertEquals(listOf(RadarNote.UnseenHere), notes)
        // Outside the pictures altogether.
        at(45.0, 9.0)
        assertEquals(listOf(RadarNote.UnseenHere), notes)
        at(61.0, 9.0)
        assertEquals(listOf(RadarNote.DryHere), notes)
    }

    @Test
    fun `a radar that is out is named where it would have seen the view`() {
        still = true
        val out = JSONArray().put(JSONObject().put("name", "Hafjell").put("at", JSONArray(listOf(10.44, 61.24))))
        list = { Reply(200, radarJson(out = out)) }
        open()
        after(1_000)
        assertEquals(listOf(RadarNote.Out(listOf("Hafjell"))), notes)
        at(69.5, 19.0)
        assertEquals(listOf(RadarNote.DryHere), notes)
    }

    @Test
    fun `the forecast finds out whether there is something to see, and keeps its switch until it closes`() {
        open(on = false)
        radar.forecast(true)
        after(1_000)
        // Dry, and seen: nothing to see.
        assertFalse(radar.offered)
        assertEquals(1, pictures)
        assertTrue(map.told.isEmpty())
        radar.forecast(false)
        sky = { _, _ -> Sky.LIGHT }
        after(6 * MINUTE)
        list = { Reply(200, radarJson(ago = listOf(2))) }
        radar.forecast(true)
        after(1_000)
        assertTrue(radar.offered)
        at(45.0, 9.0)
        radar.switch()
        radar.switch()
        scope.runCurrent()
        assertTrue(radar.offered)
        radar.forecast(false)
        assertTrue(radar.offered)
        // Nothing is fetched to find out with Data Saver on: it is there.
        val asks = asked.size
        saves = true
        radar.forecast(true)
        after(1_000)
        assertTrue(radar.offered)
        assertEquals(asks, asked.size)
    }

    @Test
    fun `without a network it says so, and the pictures are asked for as soon as it is back`() {
        val works = list
        list = { Reply(0) }
        online.value = false
        still = true
        open()
        assertEquals(listOf(RadarNote.Offline), notes)
        assertNull(radar.strip!!.time)
        list = works
        online.value = true
        after(1_000)
        assertEquals(listOf(RadarNote.DryHere), notes)
        // What Play asks for is not here.
        online.value = false
        val had = picture
        picture = { null }
        radar.toggle()
        after(1_000)
        assertEquals(listOf(RadarNote.Offline), notes - RadarNote.DryHere)
        picture = had
        online.value = true
        after(100)
        radar.toggle()
        after(1_000)
        assertTrue(radar.strip!!.hour!!.playing)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `it grows old by the clock alone, and is then taken off the map`() {
        still = true
        open()
        after(1_000)
        list = { Reply(0) }
        after(16 * MINUTE)
        assertEquals(listOf(RadarNote.Old(NOW - 7 * MINUTE)), notes)
        assertEquals(23, radar.strip!!.minutesAgo)
        after(18 * MINUTE)
        assertEquals(listOf(RadarNote.Unavailable), notes)
        assertNull(radar.strip!!.time)
        assertNull(radar.strip!!.hour)
        assertEquals("rest", map.told.last())
    }

    @Test
    fun `what takes long is said to be fetched`() {
        list = {
            delay(3_000)
            Reply(200, radarJson())
        }
        still = true
        open()
        assertTrue(notes.isEmpty())
        after(700)
        assertEquals(listOf(RadarNote.Fetching), notes)
        after(3_000)
        assertEquals(listOf(RadarNote.DryHere), notes)
    }

    @Test
    fun `another style is drawn on at once, and what is cut reaches past the view`() {
        still = true
        open()
        after(1_000)
        radar.detach(map)
        val other = Map()
        radar.attach(other)
        scope.runCurrent()
        assertEquals(1, other.shows)
        val box = other.box!!
        assertTrue(box.west <= 8.0 && box.east >= 10.0 && box.south <= 60.6 && box.north >= 61.4)
    }

    @Test
    fun `everything removed, nothing is held or asked, and the new graph's client is another`() {
        open()
        after(500)
        radar.forecast(true)
        radar.drop()
        assertFalse(radar.on)
        assertFalse(radar.shortcut)
        assertFalse(radar.offered)
        assertEquals("the erase must not write to the file being deleted", listOf(RadarMode.OPEN), saved)
        val asks = asked.size
        radar.bind(client())
        after(10 * MINUTE)
        assertEquals(asks, asked.size)
        radar.switch()
        scope.runCurrent()
        assertTrue(asked.size > asks)
        assertNotNull(radar.strip!!.time)
    }

    @Test
    fun `the image lies under the warned areas that are there, else under the contours, roads and paths`() {
        val base = setOf("contour-minor", "road-service-casing", "steps", "tl-zones-fill")
        assertEquals("contour-minor", radarUnder { it in base })
        assertEquals("road-service-casing", radarUnder { it in base - "contour-minor" })
        assertEquals("tl-zones-fill", radarUnder { it == "tl-zones-fill" })
        assertEquals(warningFillId(Source.FLOOD), radarUnder { it in base + warningFillId(Source.FLOOD) + warningFillId(Source.LANDSLIDE) })
        // An area that comes later goes under the contours, and so over the image.
        assertEquals("contour-minor", areasUnder(Source.AVALANCHE) { it in base + RADAR_LAYER })
    }

    @Test
    fun `the time is the drawn picture's while the one that was picked is on its way`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val had = picture
        saves = true
        open()
        after(1_000)
        val hour = radar.strip!!.hour!!
        picture = {
            gate.await()
            had(it)
        }
        radar.pick(hour.from)
        after(1_000)
        assertEquals("the handle is where it was put", hour.from, radar.strip!!.hour!!.says)
        assertEquals("and the time is the map's", hour.to, radar.strip!!.time)
        assertTrue(RadarNote.Fetching in notes)
        gate.complete(Unit)
        after(1_000)
        assertEquals(hour.from, radar.strip!!.time)
        // One that was picked stays when a newer list comes.
        after(5 * MINUTE)
        assertEquals(hour.from, radar.strip!!.time)
        assertTrue("of the newest alone", RadarNote.DryHere !in notes)
    }

    @Test
    fun `with a picture picked the map may move to where nothing was cut`() {
        open()
        after(8_000)
        radar.pick(radar.strip!!.hour!!.from)
        after(1_000)
        picture = { null }
        after(12 * MINUTE)
        at(66.0, 14.0)
        after(100)
        val box = map.box!!
        assertTrue("$box", box.south < 66.0 && box.north > 66.0)
        assertTrue(radar.strip!!.time != null)
    }

    @Test
    fun `a phone whose clock is ahead plays the hour all the same, and asks no more often`() {
        ahead = 9 * MINUTE
        list = { Reply(200, radarJson(next = NOW + elapsed() + 4 * MINUTE), maxAgeS = 240) }
        open()
        assertTrue(radar.strip!!.hour!!.playing)
        after(3 * MINUTE)
        assertEquals(1, asked.count { it == "list" })
    }

    @Test
    fun `another base map changes the key's ground, and nothing is asked or painted anew`() {
        still = true
        open()
        after(1_000)
        val shows = map.shows
        val asks = asked.size
        radar.base(satellite = true)
        after(100)
        assertTrue(radar.strip!!.photo)
        assertEquals(shows to asks, map.shows to asked.size)
    }

    @Test
    fun `a screen that is made anew does not take the forecast's switch away`() {
        sky = { x, _ -> if (x > 80) Sky.DRY else Sky.LIGHT }
        open(on = false)
        radar.forecast(true)
        after(1_000)
        assertTrue(radar.offered)
        at(61.0, 27.0)
        after(1_000)
        radar.forecast(true)
        after(1_000)
        assertTrue(radar.offered)
        // Opened anew it is found out anew.
        radar.forecast(false)
        radar.forecast(true)
        after(1_000)
        assertFalse(radar.offered)
    }

    @Test
    fun `pictures that are laid elsewhere from now on are drawn there`() {
        still = true
        open()
        after(1_000)
        val before = map.box!!
        list =
            {
                Reply(
                    200,
                    radarJson(ago = listOf(0), next = NOW + elapsed() + 4 * MINUTE).put("bounds", JSONArray(listOf(0.0, 55.0, 35.0, 73.0))),
                )
            }
        after(5 * MINUTE)
        val box = map.box!!
        assertTrue("$box", box != before && box.south < 61.0 && box.north > 61.0 && box.west < 9.0 && box.east > 9.0)
    }
}
