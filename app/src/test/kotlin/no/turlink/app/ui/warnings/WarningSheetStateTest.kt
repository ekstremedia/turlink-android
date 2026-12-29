package no.turlink.app.ui.warnings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.sync.Reply
import no.turlink.app.warnings.EVERY_MS
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.NOW_TEXT
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.answerList
import no.turlink.app.warnings.areaJson
import no.turlink.app.warnings.savedAvalanche
import no.turlink.app.warnings.savedHazard
import no.turlink.app.warnings.shapesJson
import no.turlink.app.warnings.textsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the warnings' dialog is told to open, what it asks for and when a text may be shown (map-screen R52, "Asking"). */
@OptIn(ExperimentalCoroutinesApi::class)
class WarningSheetStateTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Every request for whole warnings, as `source/language`. */
    private val asked = mutableListOf<String>()

    /** From when the list our made-up server gives is. */
    private var listed = NOW_TEXT

    /** What each request for texts is answered with, in turn; the last one again after them. */
    private val answers = mutableListOf<CompletableDeferred<Reply>>()

    private val api =
        object : WarningsApi {
            override suspend fun list(etag: String?): Reply {
                val list = answerList(flood = listOf(areaJson(1, level = 2)), landslide = listOf(areaJson(2, level = 3)))
                val sources = list.getJSONObject("sources")
                sources.keys().forEach { sources.getJSONObject(it).put("fetched", listed) }
                return Reply(200, list, maxAgeS = 0)
            }

            override suspend fun shapes(hash: String) = Reply(200, shapesJson(), maxAgeS = 0)

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ): Reply {
                asked += "${source.wire}/${language.wire}"
                val next = answers.getOrNull(asked.size - 1) ?: answers.lastOrNull()
                return next?.await() ?: Reply(503)
            }
        }

    private val client =
        WarningsClient(
            scope = scope,
            api = api,
            now = { NOW + scope.testScheduler.currentTime },
            elapsed = { scope.testScheduler.currentTime },
            parsing = dispatcher,
        )

    private val state = WarningSheetState(scope, client)

    private fun answered(fetched: String = NOW_TEXT) =
        CompletableDeferred(Reply(200, textsJson(savedAvalanche(), fetched = fetched), maxAgeS = 0))

    private fun texts() = state.texts(client.shown.value)

    private fun settle() = scope.runCurrent()

    /** The map in front with its list, and the dialog in Bokmål. */
    private fun front() {
        client.use(true)
        client.need()
        settle()
        state.speak(WarningLanguage.NB)
        settle()
    }

    private fun newerList(at: String) {
        listed = at
        scope.advanceTimeBy(EVERY_MS)
        settle()
    }

    private val flood = Item(Source.FLOOD, "1")
    private val landslide = Item(Source.LANDSLIDE, "2")
    private val region = Item(Source.AVALANCHE, "3003")
    private val untold = Item(Source.AVALANCHE, "9999")

    @Test
    fun `R52 nothing is asked until something is opened, and then the source of the view at each opening`() {
        front()
        assertTrue(asked.isEmpty())

        answers += answered()
        state.open(SheetView.All)
        settle()
        state.close()
        state.open(SheetView.All)
        settle()
        state.open(SheetView.One(flood))
        settle()

        assertEquals(listOf("avalanche/nb", "avalanche/nb", "flood/nb"), asked)
    }

    @Test
    fun `the list of those at a place asks for no texts`() {
        front()
        state.open(SheetView.Here(listOf(flood, region)))
        settle()
        assertTrue(asked.isEmpty())
        assertNull(texts())
    }

    @Test
    fun `R52 a text from before a list that arrives while the dialog is open is not shown, and is asked for again`() {
        front()
        answers += answered()
        val late = CompletableDeferred<Reply>()
        answers += late
        state.open(SheetView.One(region))
        settle()
        assertEquals(NOW, texts()?.fetched)

        newerList("2026-12-24T12:04:00.000Z")

        assertEquals(listOf("avalanche/nb", "avalanche/nb"), asked)
        assertNull("the older text stands while the new one is fetched", texts())

        late.complete(Reply(200, textsJson(savedAvalanche(), fetched = "2026-12-24T12:04:00.000Z"), maxAgeS = 0))
        settle()
        assertEquals(NOW + 240_000, texts()?.fetched)
    }

    @Test
    fun `an answer that is itself older than the list is given when it was asked under that list`() {
        front()
        // NVE's English is a copy of its own and can be older: the dialog then has the list's level over it.
        answers += answered(fetched = "2026-12-24T11:00:00.000Z")
        state.open(SheetView.One(region))
        settle()
        assertEquals(NOW - 3_600_000, texts()?.fetched)
    }

    @Test
    fun `an earlier question that is answered late writes nothing`() {
        front()
        val first = CompletableDeferred<Reply>()
        answers += first
        answers += answered()
        state.open(SheetView.One(region))
        settle()
        state.open(SheetView.One(region))
        settle()

        first.complete(Reply(503))
        settle()

        assertEquals(SourceState.OK, texts()?.state)
    }

    @Test
    fun `a text that cannot be had is not said to be while it is asked for again`() {
        front()
        answers += CompletableDeferred(Reply(503))
        val second = CompletableDeferred<Reply>()
        answers += second
        state.open(SheetView.One(region))
        settle()
        assertEquals(SourceState.UNAVAILABLE, texts()?.state)

        state.open(SheetView.One(region))
        settle()

        assertNull(texts())
    }

    @Test
    fun `a closed dialog asks nothing when a newer list arrives`() {
        front()
        answers += answered()
        state.open(SheetView.One(region))
        settle()
        state.close()

        newerList("2026-12-24T12:04:00.000Z")

        assertEquals(1, asked.size)
        assertNull(state.view)
    }

    @Test
    fun `Back returns to the list a warning was opened from, and then closes`() {
        state.open(SheetView.All)
        val list = state.trail.single()
        state.show(SheetView.One(flood))
        state.back()
        // The very same visit, so that it is scrolled where it was.
        assertEquals(listOf(list), state.trail)
        state.back()
        assertNull(state.view)
    }

    @Test
    fun `all warnings is where one starts again`() {
        state.open(SheetView.Here(listOf(flood, landslide)))
        state.show(SheetView.One(flood))
        state.show(SheetView.All)
        assertEquals(listOf(SheetView.All), state.trail.map { it.view })
        state.back()
        assertNull(state.view)
    }

    @Test
    fun `R52 a press lists several the most serious first, and leaves out a region with no level`() {
        front()
        state.openAt(listOf(flood, untold, landslide, region))
        // Level 3 both, in the order given, then the flood warning's 2.
        assertEquals(SheetView.Here(listOf(landslide, region, flood)), state.view)

        state.openAt(listOf(untold, flood))
        assertEquals(SheetView.One(flood), state.view)

        state.openAt(listOf(untold))
        assertEquals(SheetView.One(untold), state.view)
    }

    @Test
    fun `the day row has three days, and what opens at one day sets it`() {
        state.open(SheetView.All, day = 2)
        assertEquals(2, state.day)
        state.open(SheetView.All)
        assertEquals("the day chosen before stays", 2, state.day)
        state.open(SheetView.All, day = 5)
        assertEquals(2, state.day)
    }

    @Test
    fun `a flood warning's texts are asked for as flood's`() {
        front()
        answers += CompletableDeferred(Reply(200, textsJson(savedHazard("flood-nb")), maxAgeS = 0))
        state.open(SheetView.One(flood))
        settle()
        assertEquals(listOf("flood/nb"), asked)
        assertEquals(SourceState.OK, texts()?.state)
    }
}
