package no.turlink.app.warnings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val HOUR_MS = 3_600_000L
private const val LATER_TEXT = "2026-12-24T12:10:00.000Z"

/** The warnings kept through a walk (map-screen R52; the web's `warnings-kept.test.ts`), on virtual time and a real file. */
@OptIn(ExperimentalCoroutinesApi::class)
class WarningsKeptTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Every request that left, in order. */
    private val asked = mutableListOf<String>()

    private var list = answerList(flood = listOf(areaJson(1, 3)))
    private var network = true

    /** The `fetched` of the texts our server answers, or null where they do not come. */
    private var textsAt: String? = NOW_TEXT

    /** An answer of the test's own for an address, before the made-up server's. */
    private var answer: (String) -> Reply? = { null }

    private val online = MutableStateFlow(true)

    /** An answer of the test's own that the next request for an address waits for. */
    private val slow = HashMap<String, CompletableDeferred<Reply>>()

    /** How far the clocks have jumped past the scheduler's: a phone that slept. */
    private var slept = 0L

    private fun elapsed() = scope.testScheduler.currentTime + slept

    private val api =
        object : WarningsApi {
            override suspend fun list(etag: String?) = answered("list")

            override suspend fun shapes(hash: String) = answered("shapes/$hash")

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ) = answered("texts/${source.wire}/${language.wire}")
        }

    private suspend fun answered(address: String): Reply {
        val waits = slow.remove(address) ?: return serve(address)
        asked += address
        return waits.await()
    }

    /** The next request for [address] is not answered before this is completed. */
    private fun holdBack(address: String) = CompletableDeferred<Reply>().also { slow[address] = it }

    private fun serve(address: String): Reply {
        asked += address
        answer(address)?.let { return it }
        if (!network) return Reply(0)
        return when {
            address == "list" -> ok(list)
            address == "shapes/f10d" -> ok(outlinesJson(1 to (10.0 to 60.0)))
            address.startsWith("shapes/") -> ok(shapesJson())
            else -> texts(address)
        }
    }

    private fun texts(address: String): Reply {
        val fetched = textsAt ?: return Reply(503)
        val warning =
            if (address.startsWith("texts/flood")) {
                savedHazard("flood-nb").put("Id", "1")
            } else {
                savedAvalanche()
            }
        return ok(textsJson(warning, fetched = fetched))
    }

    private fun ok(body: JSONObject) = Reply(200, body, maxAgeS = 300)

    private val file: File by lazy { File(folder.root, KEPT_WARNINGS_FILE) }

    /** One process's client over the same file, with a scope of its own that a kill takes along. */
    private inner class Process(
        var language: WarningLanguage = WarningLanguage.NB,
        store: WarningStore = FileWarningStore({ file }, dispatcher),
        network: Flow<Boolean> = online,
    ) {
        // As the graph makes it: nothing gets out of the client's scope.
        val own = CoroutineScope(dispatcher + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
        val client =
            WarningsClient(
                scope = own,
                api = api,
                online = network,
                now = { NOW + elapsed() },
                elapsed = ::elapsed,
                parsing = dispatcher,
                store = store,
                language = { language },
            )
        val shown get() = client.shown.value

        fun walk(): Job = own.launch { client.walk() }.also { scope.runCurrent() }

        /** The map in front with a layer on. */
        fun map() {
            client.use(true)
            client.need()
            scope.runCurrent()
        }

        fun kill() {
            own.cancel()
            scope.runCurrent()
        }
    }

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** [ms] of a phone asleep but for a position every five seconds: no coroutine's timer moves. */
    private fun asleep(
        process: Process,
        ms: Long,
    ) {
        repeat((ms / 5_000).toInt()) {
            slept += 5_000
            process.client.beat()
            scope.runCurrent()
        }
    }

    private fun lists() = asked.count { it == "list" }

    private fun kept() = JSONObject(file.readText())

    private fun keys(json: JSONObject) = json.keys().asSequence().toSet()

    private fun textLanguage(source: String) = kept().getJSONObject("texts").getJSONObject(source).getString("language")

    private fun keptFetched(source: String) =
        kept()
            .getJSONObject("texts")
            .getJSONObject(source)
            .getJSONObject("body")
            .getString("fetched")

    private fun ended() {
        asked.clear()
        slept = 0
    }

    /** A walk with the network; then another process, without one, [later] on. */
    private fun killedAndOffline(
        later: Long = 60_000,
        language: WarningLanguage = WarningLanguage.NB,
    ): Process {
        val first = Process()
        first.walk()
        first.kill()
        ended()
        network = false
        slept = later - scope.testScheduler.currentTime
        return Process(language).also { it.map() }
    }

    private fun <T> read(block: suspend () -> T): T {
        var result: T? = null
        scope.launch { result = block() }
        scope.runCurrent()
        return result!!
    }

    @Test
    fun `R52 a walk asks for the list, the shapes and the whole warnings with no layer on and the map away, and keeps them`() {
        Process().walk()

        assertEquals(
            listOf("list", "shapes/aaa", "shapes/f10d", "texts/avalanche/nb", "texts/flood/nb"),
            asked,
        )
        val kept = kept()
        // Nothing of the walk and no time of the phone's: the answers and their language.
        assertEquals(setOf("v", "list", "shapes", "texts"), keys(kept))
        assertEquals(list.toString(), kept.getJSONObject("list").toString())
        assertEquals(setOf("avalanche", "flood"), keys(kept.getJSONObject("shapes")))
        assertEquals(setOf("avalanche", "flood"), keys(kept.getJSONObject("texts")))
        assertEquals("nb", textLanguage("avalanche"))
        assertEquals(NOW, file.lastModified())
        assertEquals(listOf(KEPT_WARNINGS_FILE), folder.root.list()!!.toList())
    }

    @Test
    fun `with no walk nothing is asked while the map is away, and the map alone keeps nothing`() {
        val process = Process()
        process.client.need()
        after(HOUR_MS)
        asleep(process, HOUR_MS)
        assertTrue(asked.isEmpty())

        process.map()
        assertEquals(listOf("list", "shapes/aaa", "shapes/f10d"), asked)
        assertFalse(file.exists())
    }

    @Test
    fun `the fetching ends with the walk, and the copy stays until a newer answer with no walk on removes it`() {
        val process = Process()
        val walk = process.walk()
        walk.cancel()
        scope.runCurrent()
        ended()

        after(HOUR_MS)
        asleep(process, HOUR_MS)
        assertTrue(asked.isEmpty())
        assertTrue(file.exists())

        process.map()
        assertEquals("list", asked.first())
        assertFalse(file.exists())
    }

    @Test
    fun `a recording and a followed route are two walks, and the fetching goes on while one of them is on`() {
        val process = Process()
        val recording = process.walk()
        val following = process.walk()
        recording.cancel()
        scope.runCurrent()
        ended()

        asleep(process, 2 * EVERY_MS)
        assertEquals(2, lists())
        following.cancel()
        scope.runCurrent()
        asleep(process, HOUR_MS)
        assertEquals(2, lists())
    }

    @Test
    fun `positions with the screen off ask when the list is due, and never sooner`() {
        var writes = 0
        val process = Process(store = FileWarningStore({ file }, dispatcher) { writes++ })
        process.walk()
        ended()
        val written = writes

        asleep(process, HOUR_MS)

        assertEquals(12, lists())
        // The same list every time: nothing else is asked, and the file is not written again.
        assertEquals(12, asked.size)
        assertEquals(written, writes)
    }

    @Test
    fun `a walk ended and started again with a request out asks anew, and the old answer counts for nothing`() {
        val first = holdBack("list")
        val process = Process()
        val walk = process.walk()
        walk.cancel()
        scope.runCurrent()

        process.walk()

        assertEquals(2, lists())
        assertEquals(SourceState.OK, process.shown.avalanche.state)
        first.complete(Reply(404))
        scope.runCurrent()
        assertEquals(WarningsSite.ON, process.shown.site)
        assertTrue(file.exists())
    }

    @Test
    fun `a network watch that fails does not stop the clock`() {
        val broken = CompletableDeferred<Unit>()
        val process =
            Process(
                network =
                    flow {
                        emit(true)
                        broken.await()
                        error("made up")
                    },
            )
        process.walk()
        broken.complete(Unit)
        scope.runCurrent()
        ended()

        after(EVERY_MS)

        assertEquals(1, lists())
    }

    @Test
    fun `a fault while the list is asked for leaves it old, never current`() {
        val process = Process()
        process.walk()
        answer = { if (it == "list") error("made up") else null }

        asleep(process, EVERY_MS)

        assertEquals(SourceState.OLD, process.shown.avalanche.state)
        assertEquals(SourceState.OLD, process.shown.flood.state)
    }

    @Test
    fun `a fault while the shapes are asked for leaves nothing on its way`() {
        answer = { if (it.startsWith("shapes/")) error("made up") else null }
        val process = Process()

        process.map()

        assertFalse(process.shown.avalanche.pending)
        assertFalse(process.shown.flood.pending)
        assertEquals(SourceState.OLD, process.shown.avalanche.state)
    }

    /** A question from a screen under one list, answered only after a newer list's has been. */
    private fun answeredLate(body: JSONObject) {
        val process = Process()
        process.walk()
        val first = holdBack("texts/avalanche/nb")
        slept = EVERY_MS
        var got: Texts<AvalancheText>? = null
        scope.launch { got = process.client.avalancheTexts(WarningLanguage.NB) }
        scope.runCurrent()
        list.getJSONObject("sources").getJSONObject("avalanche").put("fetched", LATER_TEXT)
        textsAt = LATER_TEXT
        process.client.beat()
        scope.runCurrent()
        assertEquals(LATER_TEXT, keptFetched("avalanche"))

        first.complete(Reply(200, body, maxAgeS = 300))
        scope.runCurrent()

        assertEquals(LATER_TEXT, keptFetched("avalanche"))
        assertEquals(at(LATER_TEXT), got!!.fetched)
        val again = read { process.client.avalancheTexts(WarningLanguage.NB) }
        assertEquals(SourceState.OK, again.state)
        assertEquals(at(LATER_TEXT), again.fetched)
    }

    @Test
    fun `a slow answer of whole warnings never replaces a newer question's`() = answeredLate(textsJson(savedAvalanche()))

    @Test
    fun `a slow answer with no whole warnings never removes a newer question's`() = answeredLate(textsJson(state = "unavailable"))

    @Test
    fun `R52 a walk that starts asks once more for a list that was said to be off`() {
        answer = { if (it == "list") Reply(404) else null }
        val process = Process().also { it.map() }
        assertEquals(WarningsSite.OFF, process.shown.site)
        ended()

        process.walk()
        assertEquals(listOf("list"), asked)
        asleep(process, HOUR_MS)
        assertEquals(listOf("list"), asked)

        answer = { null }
        process.walk()
        assertEquals(WarningsSite.ON, process.shown.site)
        assertEquals(SourceState.OK, process.shown.avalanche.state)
        assertTrue(file.exists())
    }

    @Test
    fun `a request that hung as the phone fell asleep is given up after a minute, and asked again`() {
        val process = Process()
        process.walk()
        ended()
        holdBack("list")
        asleep(process, EVERY_MS)
        asleep(process, 50_000)
        assertEquals(1, lists())

        asleep(process, 15_000)

        assertEquals(2, lists())
        assertEquals(SourceState.OK, process.shown.avalanche.state)
    }

    @Test
    fun `whole warnings that hung are given up too, and asked again`() {
        holdBack("texts/flood/nb")
        val process = Process()
        process.walk()
        ended()

        asleep(process, 70_000)

        assertEquals(listOf("texts/flood/nb"), asked)
        assertTrue(kept().getJSONObject("texts").has("flood"))
    }

    @Test
    fun `a newer list taken on the way to the shapes is kept, and its whole warnings asked for`() {
        answer = { if (it == "shapes/aaa") Reply(503) else null }
        val process = Process()
        process.walk()
        ended()
        list = answerList("bbb", flood = listOf(areaJson(1, 3)))
        list.getJSONObject("sources").getJSONObject("avalanche").put("fetched", LATER_TEXT)
        textsAt = LATER_TEXT
        var tries = 0
        answer = {
            when {
                it == "list" && tries++ == 0 -> Reply(503)
                it == "shapes/aaa" -> Reply(404)
                else -> null
            }
        }

        asleep(process, EVERY_MS)

        assertEquals(listOf("list", "shapes/aaa", "list", "shapes/bbb", "texts/avalanche/nb"), asked)
        assertEquals(list.toString(), kept().getJSONObject("list").toString())
        assertEquals("bbb", kept().getJSONObject("shapes").getJSONObject("avalanche").getString("hash"))
    }

    @Test
    fun `a change of language keeps the whole warnings there are until the new ones have come`() {
        val process = Process()
        process.walk()
        process.language = WarningLanguage.EN
        answer = { if (it.startsWith("texts/") && it.endsWith("/en")) Reply(503) else null }
        ended()

        asleep(process, EVERY_MS)

        assertTrue("texts/avalanche/en" in asked)
        assertEquals(setOf("avalanche", "flood"), keys(kept().getJSONObject("texts")))
        assertEquals("nb", textLanguage("avalanche"))

        // Read back, they are still Norwegian and nothing else.
        val before = file.readText()
        network = false
        val other = Process(WarningLanguage.EN).also { it.map() }
        assertEquals(SourceState.UNAVAILABLE, read { other.client.hazardTexts(Source.FLOOD, WarningLanguage.EN) }.state)
        assertEquals(SourceState.OLD, read { other.client.hazardTexts(Source.FLOOD, WarningLanguage.NB) }.state)
        other.kill()
        assertEquals(before, file.readText())

        network = true
        answer = { null }
        asleep(process, EVERY_MS)
        assertEquals("en", textLanguage("avalanche"))
        assertEquals("en", textLanguage("flood"))
    }

    @Test
    fun `an hour without coverage is twelve tries, and a 429 is waited out`() {
        val process = Process()
        process.walk()
        ended()
        network = false
        asleep(process, HOUR_MS)
        assertEquals(12, asked.size)

        ended()
        answer = { Reply(429, retryAfterS = 1_200) }
        slept = 2 * HOUR_MS
        asleep(process, 1_200_000)
        assertEquals(1, asked.size)
        asleep(process, 10_000)
        assertEquals(2, asked.size)
    }

    @Test
    fun `the network back during a walk with the screen off asks again at once`() {
        network = false
        val process = Process()
        process.walk()
        ended()

        online.value = false
        scope.runCurrent()
        network = true
        online.value = true
        scope.runCurrent()

        assertEquals("list", asked.first())
        assertEquals(SourceState.OK, process.shown.avalanche.state)
        assertTrue(file.exists())
    }

    @Test
    fun `the map seen again during a walk reads the list again`() {
        val process = Process()
        process.walk()
        process.client.use(true)
        scope.runCurrent()
        process.client.use(false)
        scope.runCurrent()
        ended()

        slept = EVERY_MS
        process.client.use(true)
        scope.runCurrent()

        assertEquals(listOf("list"), asked)
    }

    @Test
    fun `whole warnings are asked anew for a source whose list is newer, and again at the next look where one did not come`() {
        val process = Process()
        process.walk()
        ended()
        list.getJSONObject("sources").getJSONObject("avalanche").put("fetched", LATER_TEXT)
        textsAt = null
        asleep(process, EVERY_MS)
        assertEquals(listOf("list", "texts/avalanche/nb"), asked)
        // Not again before the next look.
        asleep(process, EVERY_MS - 5_000)
        assertEquals(2, asked.size)

        ended()
        textsAt = LATER_TEXT
        slept = 3 * EVERY_MS
        process.client.beat()
        scope.runCurrent()
        assertEquals(listOf("list", "texts/avalanche/nb"), asked)
        assertEquals(
            LATER_TEXT,
            kept()
                .getJSONObject("texts")
                .getJSONObject("avalanche")
                .getJSONObject("body")
                .getString("fetched"),
        )
    }

    @Test
    fun `the whole warnings are kept in the language of the app`() {
        Process(WarningLanguage.EN).walk()

        assertTrue("texts/avalanche/en" in asked && "texts/flood/en" in asked)
        assertEquals("en", textLanguage("avalanche"))
    }

    @Test
    fun `a newer answer replaces the copy, without what a source no longer warns of`() {
        val process = Process()
        process.walk()
        list = answerList()
        asleep(process, EVERY_MS)

        assertEquals(0, kept().getJSONObject("list").getJSONArray("flood").length())
        assertEquals(setOf("avalanche"), keys(kept().getJSONObject("shapes")))
        assertEquals(setOf("avalanche"), keys(kept().getJSONObject("texts")))
        assertEquals(listOf(KEPT_WARNINGS_FILE), folder.root.list()!!.toList())
    }

    @Test
    fun `a newer list in which nothing holds removes the copy, through a walk too`() {
        val process = Process()
        process.walk()
        list = answerList()
        list.getJSONObject("sources").getJSONObject("avalanche").put("state", "unavailable")
        asleep(process, EVERY_MS)

        assertFalse(file.exists())
    }

    @Test
    fun `R52 with no network after a kill the copy is taken as old, with its time, and never says no warning`() {
        network = true
        val first = Process()
        first.walk()
        first.kill()
        ended()
        network = false
        val before = file.readText()
        val process = Process()
        val states = mutableListOf<SourceState>()
        process.own.launch { process.client.shown.collect { states += it.avalanche.state } }
        process.map()

        assertEquals(SourceState.OLD, process.shown.avalanche.state)
        assertEquals(NOW, process.shown.avalanche.fetched)
        assertTrue(process.shown.avalanche.areas)
        assertEquals(SourceState.OLD, process.shown.flood.state)
        assertEquals(1, process.shown.flood.warnings.size)
        assertTrue(process.shown.flood.areas)
        // Nothing of an old list says that nothing is warned.
        assertEquals(SourceState.UNAVAILABLE, process.shown.landslide.state)
        assertFalse(SourceState.OK in states)

        assertEquals(SourceState.OLD, read { process.client.avalancheTexts(WarningLanguage.NB) }.state)
        assertEquals(NOW, read { process.client.avalancheTexts(WarningLanguage.NB) }.fetched)
        assertEquals(SourceState.OLD, read { process.client.hazardTexts(Source.FLOOD, WarningLanguage.NB) }.state)
        assertEquals(SourceState.UNAVAILABLE, read { process.client.hazardTexts(Source.LANDSLIDE, WarningLanguage.NB) }.state)
        // A walk on over a copy that was taken writes nothing: there is nothing newer to write.
        process.walk()
        asleep(process, 2 * EVERY_MS)
        assertEquals(before, file.readText())

        // The network is back: what our server says takes over, and is kept for the walk.
        network = true
        list = answerList()
        asleep(process, EVERY_MS)
        assertEquals(SourceState.OK, process.shown.avalanche.state)
        assertEquals(SourceState.OK, process.shown.flood.state)
        assertTrue(
            process.shown.flood.warnings
                .isEmpty(),
        )
        assertEquals(0, kept().getJSONObject("list").getJSONArray("flood").length())
    }

    @Test
    fun `a newer answer with no walk on removes a copy that was taken`() {
        val process = killedAndOffline()
        assertEquals(SourceState.OLD, process.shown.avalanche.state)
        network = true
        after(EVERY_MS)

        assertEquals(SourceState.OK, process.shown.avalanche.state)
        assertFalse(file.exists())
    }

    @Test
    fun `a text from before its list is not shown`() {
        val first = Process()
        first.walk()
        // The list moves on and its texts do not come: the ones kept are of the list before.
        list.getJSONObject("sources").getJSONObject("avalanche").put("fetched", LATER_TEXT)
        textsAt = null
        asleep(first, EVERY_MS)
        first.kill()
        ended()
        network = false
        val process = Process().also { it.map() }

        assertEquals(SourceState.UNAVAILABLE, read { process.client.avalancheTexts(WarningLanguage.NB) }.state)
        assertEquals(SourceState.OLD, read { process.client.hazardTexts(Source.FLOOD, WarningLanguage.NB) }.state)
    }

    @Test
    fun `a kept text is never given in another language`() {
        val process = killedAndOffline(language = WarningLanguage.EN)

        assertEquals(SourceState.UNAVAILABLE, read { process.client.hazardTexts(Source.FLOOD, WarningLanguage.EN) }.state)
    }

    @Test
    fun `what has run out is dropped from the copy`() {
        // Past the 24th: the avalanche's second day holds, the flood warning until 05:59 on the 25th.
        val process = killedAndOffline(12 * HOUR_MS)

        assertEquals(
            listOf(TOMORROW),
            process.shown.avalanche.days
                .map { it.date },
        )
        assertEquals(1, process.shown.flood.warnings.size)
        assertEquals(SourceState.UNAVAILABLE, read { process.client.avalancheTexts(WarningLanguage.NB) }.state)
        assertTrue(file.exists())

        // Both run out while the map stays open.
        slept += 36 * HOUR_MS
        after(TICK_MS)
        assertEquals(SourceState.UNAVAILABLE, process.shown.avalanche.state)
        assertTrue(
            process.shown.flood.warnings
                .isEmpty(),
        )
        assertFalse(file.exists())
    }

    @Test
    fun `a copy that had run out before it was read is removed`() {
        val process = killedAndOffline(48 * HOUR_MS)

        assertEquals(SourceState.UNAVAILABLE, process.shown.avalanche.state)
        assertEquals(WarningsSite.UNKNOWN, process.shown.site)
        assertFalse(file.exists())
    }

    @Test
    fun `a half-written copy is dropped, and the warnings are as without it`() {
        val first = Process()
        first.walk()
        first.kill()
        file.writeText(file.readText().dropLast(40))
        network = false
        val process = Process().also { it.map() }

        assertEquals(SourceState.UNAVAILABLE, process.shown.avalanche.state)
        assertFalse(file.exists())
    }

    @Test
    fun `a 404 for the list removes the copy, and nothing more is asked`() {
        val process = Process()
        process.walk()
        answer = { Reply(404) }
        asleep(process, EVERY_MS)

        assertEquals(WarningsSite.OFF, process.shown.site)
        assertFalse(file.exists())
        ended()
        asleep(process, HOUR_MS)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a store that cannot write leaves the warnings as they are`() {
        val notAFolder = folder.newFile("full")
        val process = Process(store = FileWarningStore({ File(notAFolder, KEPT_WARNINGS_FILE) }, dispatcher))
        process.walk()

        assertEquals(SourceState.OK, process.shown.avalanche.state)
        assertTrue(process.shown.avalanche.areas)
        assertEquals(SourceState.OK, read { process.client.avalancheTexts(WarningLanguage.NB) }.state)
        asleep(process, EVERY_MS)
        assertEquals(SourceState.OK, process.shown.flood.state)
    }

    @Test
    fun `a copy that is slow to read holds nothing up`() {
        val first = Process()
        first.walk()
        first.kill()
        network = false
        val gate = CompletableDeferred<Unit>()
        val real = FileWarningStore({ file }, dispatcher)
        val slow =
            object : WarningStore by real {
                override suspend fun read(): KeptWarnings? {
                    gate.await()
                    return real.read()
                }
            }
        val process = Process(store = slow).also { it.map() }

        // The call returned and the thread is free: what there is says so.
        assertEquals(SourceState.UNAVAILABLE, process.shown.avalanche.state)
        gate.complete(Unit)
        scope.runCurrent()
        assertNotNull(process.shown.avalanche.fetched)
    }
}
