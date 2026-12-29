package no.turlink.app.warnings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is asked and when, and what is shown (map-screen R52, "Asking" and "Never a silent blank"), on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class WarningsClientTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Every request that left, in order; `^` marks one that sent an `ETag`. */
    private val asked = mutableListOf<String>()

    private var hash = "aaa"
    private var flood = emptyList<JSONObject>()
    private var landslide = emptyList<JSONObject>()
    private var met: List<JSONObject>? = null
    private var listFails = false

    /** Hashes our server answers `404` for. */
    private val gone = mutableSetOf<String>()

    /** An answer of the test's own for an address, before the made-up server's. */
    private var answer: suspend (String) -> Reply? = { null }

    private val online = MutableStateFlow(true)

    /** How far the clocks have jumped past the scheduler's: a phone that slept. */
    private var slept = 0L

    /** How far the clock moves the next time the time of day is read. */
    private var lag = 0L

    private fun elapsed() = scope.testScheduler.currentTime + slept

    private val api =
        object : WarningsApi {
            override suspend fun list(etag: String?) = serve("list", etag)

            override suspend fun shapes(hash: String) = serve("shapes/$hash", null)

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ) = serve("texts/${source.wire}/${language.wire}", etag)
        }

    private suspend fun serve(
        address: String,
        etag: String?,
    ): Reply {
        asked += if (etag == null) address else "$address^"
        answer(address)?.let { return it }
        return when {
            address == "list" -> if (listFails) Reply(0) else ok(list(), "\"list\"")
            address.removePrefix("shapes/") in gone -> Reply(404)
            address == "shapes/f10d" -> ok(outlinesJson(1 to (10.0 to 60.0)))
            address == "shapes/511de" -> ok(outlinesJson(2 to (12.0 to 60.0)))
            address == "shapes/e7" -> ok(outlinesJson("a" to (10.0 to 60.0)))
            address.startsWith("shapes/") -> ok(shapesJson())
            else -> Reply(503)
        }
    }

    private fun list() = answerList(hash, flood, landslide).let { list -> met?.let { withMet(it, list = list) } ?: list }

    private fun ok(
        body: JSONObject,
        etag: String? = null,
    ) = Reply(200, body, etag = etag, maxAgeS = 300)

    private val client =
        WarningsClient(
            scope = scope,
            api = api,
            online = online,
            now = {
                slept += lag
                lag = 0
                NOW + elapsed()
            },
            elapsed = ::elapsed,
            parsing = dispatcher,
        )

    private val shown get() = client.shown.value

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** The map in front with something that needs the warnings, and everything answered. */
    private fun open() {
        client.use(true)
        client.need()
        scope.runCurrent()
    }

    private fun away() {
        client.use(false)
        scope.runCurrent()
    }

    private fun back() {
        client.use(true)
        scope.runCurrent()
    }

    @Test
    fun `nothing is asked before a need, or while the map is not in front`() {
        client.use(true)
        after(EVERY_MS * 3)
        assertTrue(asked.isEmpty())
        assertEquals(WarningsSite.UNKNOWN, shown.site)
        assertEquals(SourceState.UNAVAILABLE, shown.avalanche.state)
        assertEquals(false, shown.avalanche.pending)

        client.use(false)
        client.need()
        after(EVERY_MS * 3)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `R52 the list and its shapes, then every five minutes while in front, and never behind`() {
        open()
        assertEquals(listOf("list", "shapes/aaa"), asked)
        assertEquals(WarningsSite.ON, shown.site)
        assertEquals(SourceState.OK, shown.avalanche.state)
        assertEquals(NOW, shown.avalanche.fetched)
        assertTrue(shown.avalanche.areas)

        // Every five minutes the list again, with its ETag, and the shapes that are here are not.
        after(EVERY_MS)
        assertEquals(listOf("list", "shapes/aaa", "list^"), asked)
        away()
        after(EVERY_MS * 4)
        assertEquals(3, asked.size)
        // In front again: asked at once.
        back()
        assertEquals("list^", asked.last())
        assertEquals(4, asked.size)
    }

    @Test
    fun `a 304 keeps the list, and counts as read`() {
        open()
        answer = { if (it == "list") Reply(304, maxAgeS = 300) else null }
        after(EVERY_MS * 4)

        assertEquals(List(4) { "list^" }, asked.drop(2))
        assertEquals(SourceState.OK, shown.avalanche.state)
        assertEquals(SourceState.OK, shown.flood.state)
    }

    @Test
    fun `within max-age a second look reads no list, only the shapes that are missing`() {
        answer = { if (it.startsWith("shapes/")) Reply(503) else null }
        open()
        assertEquals(false, shown.avalanche.areas)
        away()
        answer = { null }
        after(60_000)
        back()

        assertEquals(listOf("list", "shapes/aaa", "shapes/aaa"), asked)
        assertTrue(shown.avalanche.areas)
    }

    @Test
    fun `R52 after shapes that are gone the list is read once more, and its hash asked for`() {
        gone += "aaa"
        answer = {
            if (it == "shapes/aaa") hash = "bbb"
            null
        }
        open()

        assertEquals(listOf("list", "shapes/aaa", "list^", "shapes/bbb"), asked)
        assertTrue(shown.avalanche.areas)
    }

    @Test
    fun `R52 the same hash again, and it stops and does not ask for those shapes again`() {
        gone += "aaa"
        open()

        assertEquals(listOf("list", "shapes/aaa", "list^"), asked)
        // The list is there, the areas are not: said, never an empty map.
        assertEquals(SourceState.OK, shown.avalanche.state)
        assertEquals(false, shown.avalanche.areas)
        assertEquals(false, shown.avalanche.pending)
        assertNull(shown.avalanche.regions)
        assertNull(warnedAt(shown, 10.5, 60.5).avalanche)
        after(EVERY_MS)
        away()
        back()
        assertEquals(listOf("list^"), asked.drop(3))
    }

    @Test
    fun `R52 a second failure, and it stops`() {
        gone += listOf("aaa", "bbb")
        answer = {
            if (it == "shapes/aaa") hash = "bbb"
            null
        }
        open()
        assertEquals(4, asked.size)
        assertEquals(false, shown.avalanche.areas)

        after(EVERY_MS)
        assertEquals(listOf("list^"), asked.drop(4))
    }

    @Test
    fun `a second failure that is no 404 is not taken for shapes that are gone`() {
        gone += "aaa"
        var status = 503
        answer = {
            if (it == "shapes/aaa") hash = "bbb"
            if (it == "shapes/bbb" && status != 200) Reply(status) else null
        }
        open()
        assertEquals(false, shown.avalanche.areas)
        status = 200
        after(EVERY_MS)
        away()
        back()

        assertTrue(shown.avalanche.areas)
    }

    @Test
    fun `R52 a list that cannot be had leaves the last one, old, until its days run out`() {
        open()
        listFails = true
        after(EVERY_MS)
        assertEquals(SourceState.OLD, shown.avalanche.state)
        assertEquals(NOW, shown.avalanche.fetched)
        assertEquals(2, shown.avalanche.days.size)
        assertTrue(shown.avalanche.areas)

        // The first day ends at 23:00 UTC, the second a day later.
        slept = at("2026-12-24T23:30:00Z") - NOW - scope.testScheduler.currentTime
        after(TICK_MS)
        assertEquals(listOf(TOMORROW), shown.avalanche.days.map { it.date })
        slept += at("2026-12-26T00:00:00Z") - at("2026-12-24T23:30:00Z")
        after(TICK_MS)
        assertEquals(ShownAvalanche(SourceState.UNAVAILABLE), shown.avalanche)
    }

    @Test
    fun `R52 a first list that cannot be had is not available, not on its way, and is asked again`() {
        listFails = true
        open()
        for (source in listOf(shown.flood, shown.landslide)) {
            assertEquals(SourceState.UNAVAILABLE, source.state)
            assertEquals(false, source.pending)
        }
        assertNull(shown.weather)
        assertEquals(listOf("list"), asked)

        listFails = false
        after(EVERY_MS)
        assertEquals(SourceState.OK, shown.flood.state)
    }

    @Test
    fun `the first list is on its way, and then told before its shapes are here`() {
        val list = CompletableDeferred<Unit>()
        answer = {
            if (it == "list") list.await()
            if (it.startsWith("shapes/")) CompletableDeferred<Reply>().await() else null
        }
        open()
        assertEquals(true, shown.avalanche.pending)
        assertEquals(true, shown.flood.pending)

        list.complete(Unit)
        scope.runCurrent()
        assertEquals(SourceState.OK, shown.avalanche.state)
        assertEquals(2, shown.avalanche.days.size)
        assertEquals(false, shown.avalanche.areas)
        assertEquals(true, shown.avalanche.pending)
    }

    @Test
    fun `R52 shapes that failed with no 404 are asked for again when the network is back`() {
        var down = true
        answer = { if (down && it.startsWith("shapes/")) Reply(0) else null }
        open()
        assertEquals(false, shown.avalanche.areas)
        down = false
        online.value = false
        scope.runCurrent()
        online.value = true
        scope.runCurrent()

        assertEquals(listOf("list", "shapes/aaa", "shapes/aaa"), asked)
        assertTrue(shown.avalanche.areas)
    }

    @Test
    fun `a network that is back while a request is out on the dead one asks once more`() {
        val dead = CompletableDeferred<Reply>()
        answer = { if (it == "list" && asked.size == 1) dead.await() else null }
        open()
        online.value = false
        scope.runCurrent()
        online.value = true
        scope.runCurrent()
        assertEquals(1, asked.size)
        dead.complete(Reply(0))
        scope.runCurrent()

        assertEquals(listOf("list", "list", "shapes/aaa"), asked)
        assertEquals(SourceState.OK, shown.avalanche.state)
    }

    @Test
    fun `a request that was out when the map went away is made again when it is back`() {
        answer = { if (it == "list" && asked.size == 1) CompletableDeferred<Reply>().await() else null }
        open()
        away()
        back()

        assertEquals(listOf("list", "list", "shapes/aaa"), asked)
        assertTrue(shown.avalanche.areas)
    }

    @Test
    fun `R52 a phone that slept over midnight shows Norway's next day before anything is answered`() {
        open()
        away()
        // 00:30 on the 25th in Norway, and no tick has come.
        slept = at("2026-12-24T23:30:00Z") - NOW
        answer = { CompletableDeferred<Reply>().await() }
        client.use(true)

        assertEquals(listOf(TOMORROW), shown.avalanche.days.map { it.date })
        assertEquals(at("2026-12-24T23:30:00Z"), shown.at)
        assertEquals(SourceState.OLD, shown.avalanche.state)
    }

    @Test
    fun `R52 a woken phone's list is old, and its empty flood list says nothing`() {
        flood = listOf(areaJson(1))
        open()
        assertEquals(SourceState.OK, shown.flood.state)
        away()

        slept = STALE_MS + 60_000
        answer = { CompletableDeferred<Reply>().await() }
        client.use(true)

        assertEquals(SourceState.OLD, shown.avalanche.state)
        assertTrue(shown.avalanche.areas)
        assertEquals(SourceState.OLD, shown.flood.state)
        assertEquals(1, shown.flood.warnings.size)
        // The empty list is not said to be anything.
        assertEquals(SourceState.UNAVAILABLE, shown.landslide.state)
        assertEquals(true, shown.landslide.pending)
        assertNull(warnedAt(shown, 10.5, 60.5).landslide)
    }

    @Test
    fun `R52 an old empty flood list is not no warnings`() {
        open()
        assertEquals(SourceState.OK, shown.flood.state)
        assertTrue(shown.flood.warnings.isEmpty())
        listFails = true
        after(EVERY_MS)

        assertEquals(SourceState.UNAVAILABLE, shown.flood.state)
        assertEquals(false, shown.flood.pending)
    }

    @Test
    fun `R52 an old flood warning is kept as old until it runs out`() {
        flood = listOf(areaJson(1))
        open()
        listFails = true
        after(EVERY_MS)
        assertEquals(SourceState.OLD, shown.flood.state)
        assertTrue(shown.flood.areas)
        assertEquals(1, shown.flood.warnings.size)

        slept = at("2026-12-25T07:00:00Z") - NOW
        after(TICK_MS)
        assertEquals(SourceState.UNAVAILABLE, shown.flood.state)
    }

    @Test
    fun `each source's shapes are asked for, and one is drawn though another's are not to be had`() {
        flood = listOf(areaJson(1, 3))
        landslide = listOf(areaJson(2))
        gone += "511de"
        open()

        assertEquals(listOf("list", "list^", "shapes/511de", "shapes/aaa", "shapes/f10d"), asked.sorted())
        assertTrue(shown.flood.areas)
        // The warning is there without its area, and then it counts everywhere.
        assertEquals(SourceState.OK, shown.landslide.state)
        assertEquals(false, shown.landslide.areas)
        assertEquals(listOf(true), warnedAt(shown, 8.0, 59.0).landslide!!.map { it.everywhere })
    }

    @Test
    fun `the list is read past the cache once when two sources' shapes are gone`() {
        flood = listOf(areaJson(1))
        gone += listOf("aaa", "f10d")
        open()

        assertEquals(1, asked.count { it == "list^" })
        assertEquals(false, shown.flood.areas)
        assertEquals(false, shown.avalanche.areas)
        assertEquals(false, shown.flood.pending)
    }

    @Test
    fun `R52 an outline held serves while a new set is on its way, and not after it failed`() {
        flood = listOf(areaJson(1, 3))
        val second = CompletableDeferred<Reply>()
        var renamed = false
        answer = {
            when {
                it == "list" && renamed ->
                    ok(list().also { list -> list.getJSONObject("sources").getJSONObject("flood").put("shapes", "f10e") })
                it == "shapes/f10e" -> second.await()
                else -> null
            }
        }
        open()
        assertTrue(shown.flood.areas)

        // The same warning number with a new set of outlines: its area may have grown.
        renamed = true
        after(EVERY_MS)
        assertTrue(shown.flood.areas)
        assertEquals(true, shown.flood.pending)
        assertEquals(setOf("1"), shown.flood.outlines!!.keys)

        second.complete(Reply(503))
        scope.runCurrent()
        assertEquals(false, shown.flood.areas)
        assertEquals(false, shown.flood.pending)
        assertNull(shown.flood.outlines)
    }

    @Test
    fun `R52 a 404 for the list is warnings that are off, and nothing more is asked`() {
        answer = { if (it == "list") Reply(404) else null }
        open()
        assertEquals(WarningsSite.OFF, shown.site)
        after(EVERY_MS * 3)
        away()
        back()
        client.need()
        scope.runCurrent()
        val texts = scope.async { client.avalancheTexts(WarningLanguage.NB) }
        scope.runCurrent()

        assertEquals(Texts.unavailable<AvalancheText>(), texts.getCompleted())
        // Once more when the map comes to the front, and never by the clock.
        assertEquals(listOf("list", "list"), asked)
    }

    @Test
    fun `R52 warnings that were off are asked for once when the map comes back, and shown when they are on again`() {
        answer = { if (it == "list") Reply(404) else null }
        open()
        val asking = CompletableDeferred<Reply>()
        answer = { if (it == "list") asking.await() else null }
        away()
        back()
        assertEquals(listOf("list", "list"), asked)
        // Off until a list says otherwise, with nothing shown to be on its way.
        assertEquals(WarningsSite.OFF, shown.site)
        assertEquals(false, shown.avalanche.pending)

        // No answer: still off, and left alone until the map comes back again.
        asking.complete(Reply(0))
        scope.runCurrent()
        after(EVERY_MS * 3)
        assertEquals(listOf("list", "list"), asked)
        assertEquals(WarningsSite.OFF, shown.site)

        answer = { null }
        away()
        back()
        assertEquals(WarningsSite.ON, shown.site)
        assertEquals(SourceState.OK, shown.avalanche.state)
        after(EVERY_MS)
        assertEquals(4, asked.count { it.startsWith("list") })
    }

    @Test
    fun `a look that is due goes to the server, also where the list held would still serve`() {
        // The clock moves on between the look and the request that leaves for it.
        lag = 10
        open()
        away()
        slept = EVERY_MS - scope.testScheduler.currentTime

        back()

        assertEquals(2, asked.count { it.startsWith("list") })
    }

    @Test
    fun `a site that switches the warnings off takes them away`() {
        open()
        answer = { if (it == "list") Reply(404) else null }
        after(EVERY_MS)

        assertEquals(WarningsSite.OFF, shown.site)
        assertEquals(SourceState.UNAVAILABLE, shown.avalanche.state)
        assertNull(shown.avalanche.regions)
    }

    @Test
    fun `a 429 leaves the list alone for as long as it says`() {
        answer = { if (it == "list") Reply(429, retryAfterS = 900) else null }
        open()
        after(EVERY_MS)
        away()
        back()
        assertEquals(listOf("list"), asked)

        answer = { null }
        after(EVERY_MS * 2)
        assertEquals("list", asked[1])
        assertEquals(SourceState.OK, shown.avalanche.state)
    }

    @Test
    fun `R52 MET's are asked about where the list names them, by the same names for every place`() {
        open()
        assertNull(shown.weather)
        met = listOf(metJson("a"))
        after(EVERY_MS)

        assertEquals(listOf("list", "shapes/aaa", "list^", "shapes/e7"), asked)
        assertEquals(SourceState.OK, shown.weather!!.state)
        assertTrue(shown.weather!!.areas)
    }

    private fun wholes(fetched: String = NOW_TEXT) =
        json(
            "state" to "ok",
            "fetched" to fetched,
            "warnings" to
                array(
                    json(
                        "RegionId" to 3003,
                        "ValidFrom" to "2026-12-23T23:00:00.000Z",
                        "ValidTo" to "2026-12-24T22:59:59.000Z",
                        "MainText" to "Vær varsom.",
                    ),
                ),
        )

    private fun texts(language: WarningLanguage = WarningLanguage.NB): Texts<AvalancheText> {
        val texts = scope.async { client.avalancheTexts(language) }
        scope.runCurrent()
        return texts.getCompleted()
    }

    @Test
    fun `R52 the whole warnings are asked for in their language, and a failure is not available`() {
        open()
        assertEquals(Texts.unavailable<AvalancheText>(), texts(WarningLanguage.EN))
        for (hazard in listOf(Source.FLOOD, Source.LANDSLIDE)) scope.async { client.hazardTexts(hazard, WarningLanguage.NB) }
        scope.async { client.metTexts(WarningLanguage.NB) }
        scope.runCurrent()

        assertEquals(
            listOf("texts/avalanche/en", "texts/flood/nb", "texts/landslide/nb", "texts/weather/nb"),
            asked.drop(2),
        )
    }

    @Test
    fun `a whole warning is kept within its max-age, and asked for again past it or past a newer list`() {
        var fetched = NOW_TEXT
        answer = {
            when {
                it.startsWith("texts/") -> ok(wholes(), "\"text\"")
                it == "list" -> ok(list().apply { sources("avalanche").put("fetched", fetched) })
                else -> null
            }
        }
        open()
        assertEquals(
            "Vær varsom.",
            texts()
                .warnings
                .single()
                .fields
                .getString("MainText"),
        )
        texts()
        assertEquals(listOf("texts/avalanche/nb"), asked.drop(2))

        // A newer list: the text held is from before it.
        fetched = "2026-12-24T12:05:00.000Z"
        after(EVERY_MS)
        texts()
        assertEquals("texts/avalanche/nb^", asked.last())
    }

    private fun JSONObject.sources(name: String) = getJSONObject("sources").getJSONObject(name)

    @Test
    fun `R52 without a network the text held serves, old, unless it is from before the list shown`() {
        var down = false
        var fetched = NOW_TEXT
        answer = {
            when {
                it.startsWith("texts/") -> if (down) Reply(0) else ok(wholes(), "\"text\"")
                it == "list" -> ok(list().apply { sources("avalanche").put("fetched", fetched) })
                else -> null
            }
        }
        open()
        texts()
        down = true
        after(EVERY_MS)
        assertEquals(SourceState.OLD, texts().state)

        fetched = "2026-12-24T12:10:00.000Z"
        after(EVERY_MS)
        assertEquals(Texts.unavailable<AvalancheText>(), texts())
    }

    @Test
    fun `a text answered as unavailable takes the one held away`() {
        var gone = false
        answer = {
            when {
                !it.startsWith("texts/") -> null
                gone -> ok(json("state" to "unavailable"))
                else -> ok(wholes())
            }
        }
        open()
        assertNotNull(texts().warnings.single())
        gone = true
        after(EVERY_MS)
        assertEquals(SourceState.UNAVAILABLE, texts().state)
        answer = { Reply(0) }
        after(EVERY_MS)
        assertEquals(Texts.unavailable<AvalancheText>(), texts())
    }
}
