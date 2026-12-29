package no.turlink.app.ui.map

import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.sync.Reply
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.answerList
import no.turlink.app.warnings.shapesJson
import no.turlink.app.weather.Looked
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

/** The map screen's hold on the warnings (R52): what it tells the client, what applies at the place, and a new graph. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapWarningsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val place = MutableStateFlow<Looked?>(null)

    /** A client whose lists are counted, over a server with `answerList` or, with [status] 404, the warnings off. */
    private inner class Graph(
        private val status: Int = 200,
    ) {
        var lists = 0
        val shapes = mutableListOf<String>()

        /** The clock of the day, and the one that says how old an answer is. */
        var time = NOW
        var passed = 0L

        /** A last change to the list before it is answered. */
        var change: (JSONObject) -> Unit = {}
        val client =
            WarningsClient(
                scope,
                object : WarningsApi by OfflineWarningsApi {
                    override suspend fun list(etag: String?): Reply {
                        lists++
                        return Reply(status, if (status == 200) answerList().also(change) else null)
                    }

                    override suspend fun shapes(hash: String): Reply {
                        shapes += hash
                        return Reply(200, shapesJson())
                    }
                },
                now = { time },
                elapsed = { passed },
                parsing = Dispatchers.Main.immediate,
            )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After
    fun stop() = scope.cancel()

    @Test
    fun `R52 asks only once the map has come close, and says what applies where it looks`() {
        val graph = Graph()
        val map = MapWarnings(scope, graph.client, place)
        map.use(true)
        map.rested(7.9)
        place.value = Looked(60.5, 10.5, 7.9)
        idle()
        assertEquals(0, graph.lists)
        assertNull(map.here.value)

        map.rested(8.0)
        place.value = Looked(60.5, 10.5, 8.0)
        idle()
        assertEquals(1, graph.lists)
        assertEquals(
            listOf("3003"),
            map.here.value
                ?.found
                ?.avalanche
                ?.map { it.id },
        )

        place.value = Looked(60.5, 12.5, 12.0)
        idle()
        assertEquals(
            listOf("3028"),
            map.here.value
                ?.found
                ?.avalanche
                ?.map { it.id },
        )

        place.value = null
        idle()
        assertNull(map.here.value)
        assertEquals("the place changes no request", 1, graph.lists)
    }

    @Test
    fun `R52 where the site has the warnings off there is no here`() {
        val graph = Graph(status = 404)
        val map = MapWarnings(scope, graph.client, place)
        map.use(true)
        map.rested(12.0)
        place.value = Looked(60.5, 10.5, 12.0)
        idle()

        assertEquals(1, graph.lists)
        assertNull(map.here.value)
    }

    @Test
    fun `R52 a graph made again closes the dialog, and its client is the one asked from then on`() {
        val old = Graph()
        val new = Graph()
        val map = MapWarnings(scope, old.client, place)
        map.use(true)
        map.rested(12.0)
        map.sheet.open(SheetView.All)
        idle()
        val sheet = map.sheet

        map.drop()
        assertNull(sheet.view)
        map.bind(new.client)
        idle()
        assertNotSame(sheet, map.sheet)
        assertEquals("nothing is needed of the new one yet", 0, new.lists)

        // The map was in front all along: the new client is told so, and asks at the next stop.
        map.rested(12.0)
        place.value = Looked(60.5, 10.5, 12.0)
        idle()
        assertEquals(1, new.lists)
        assertEquals(1, old.lists)
        assertNotNull(map.here.value)
        assertSame(new.client.shown.value, map.shown.value)

        // The same graph bound again keeps its dialog.
        val kept = map.sheet
        map.bind(new.client)
        assertSame(kept, map.sheet)
    }

    /** A dispatcher that works only when told to, so that the working out can be seen and overtaken. */
    private class Waiting : CoroutineDispatcher() {
        val queue = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            queue += block
        }
    }

    private val working = Waiting()
    private val previewed = MutableStateFlow<PreviewedLine?>(null)

    private fun work() {
        idle()
        while (working.queue.isNotEmpty()) {
            working.queue.removeFirst().run()
            idle()
        }
    }

    /** A made-up line through the western region, or with [lon] elsewhere. */
    private fun line(
        id: String,
        lon: Double = 10.2,
        part: Int? = null,
        whole: Boolean = false,
    ) = PreviewedLine(
        PreviewedLine.Of(id, part, "1", whole),
        listOf(listOf(LonLatPoint(lon, 60.2), LonLatPoint(lon + 0.2, 60.4))),
    )

    private fun regions(map: MapWarnings) =
        map.along.value
            ?.told
            ?.avalanche
            ?.found
            ?.map { it.name }

    @Test
    fun `R52 a previewed route starts the warnings, and which route it is changes nothing that is asked`() {
        val graph = Graph()
        val map = MapWarnings(scope, graph.client, place, previewed, working)
        map.use(true)
        work()
        assertEquals(0, graph.lists)

        previewed.value = line("a")
        work()
        assertEquals(1, graph.lists)
        assertEquals(listOf("aaa"), graph.shapes)
        assertEquals(listOf("Nordenskiöld Land"), regions(map))

        for (next in listOf(line("b", lon = 12.2), null, line("c", lon = 8.0))) {
            previewed.value = next
            work()
        }
        assertEquals(emptyList<String>(), regions(map))
        assertEquals("a request came of another route", 1, graph.lists)
        assertEquals(listOf("aaa"), graph.shapes)
    }

    @Test
    fun `R52 worked out off the main thread, and again only when the line, the part, the answers or the day change`() {
        val graph = Graph()
        val map = MapWarnings(scope, graph.client, place, previewed, working)
        map.use(true)
        previewed.value = line("a")
        idle()
        assertNull("worked out on the main thread", map.along.value)
        work()
        var told = map.along.value!!.told

        fun again(why: String) {
            work()
            assertNotSame("not worked out again for $why", told, map.along.value!!.told)
            told = map.along.value!!.told
        }

        // The clock goes on, and the line comes again as it was: neither is a reason.
        graph.time += 60_000
        map.need()
        previewed.value = line("a")
        idle()
        assertEquals("worked out again for the clock alone", 0, working.queue.size)
        assertSame(told, map.along.value!!.told)
        assertEquals("the words are read by the new time", graph.time, map.along.value!!.now)

        previewed.value = line("a", part = 0)
        again("the part")
        previewed.value = line("a", part = 0, whole = true)
        again("the whole line")

        graph.change = { list ->
            list
                .getJSONArray("avalanche")
                .getJSONObject(0)
                .getJSONObject("levels")
                .put("3003", 4)
        }
        graph.passed += 6 * 60_000L
        map.need()
        map.use(false)
        map.use(true)
        again("a new list")
        assertEquals(
            4,
            map.along.value
                ?.told
                ?.avalanche
                ?.found
                ?.single()
                ?.level,
        )

        graph.time = NOW + 24 * 60 * 60_000L
        map.need()
        again("another day")
    }

    @Test
    fun `R52 a slow result for one route is never given for another`() {
        val graph = Graph()
        val map = MapWarnings(scope, graph.client, place, previewed, working)
        val given = mutableListOf<String?>()
        scope.launch { map.along.collect { given += it?.of?.id } }
        map.use(true)

        previewed.value = line("a")
        idle()
        assertTrue("nothing waits to be worked out", working.queue.isNotEmpty())
        previewed.value = line("b", lon = 12.2)
        work()
        assertEquals(
            "b",
            map.along.value
                ?.of
                ?.id,
        )
        assertEquals(listOf("Jotunheimen"), regions(map))
        assertTrue("the route left behind was still told of: $given", "a" !in given)

        // Worked out and then left: what is held still says whose it is, until the next one is there.
        previewed.value = line("c")
        idle()
        assertEquals(
            "b",
            map.along.value
                ?.of
                ?.id,
        )
        previewed.value = null
        work()
        assertNull(map.along.value)
    }

    @Test
    fun `R52 where the site has the warnings off nothing is said along a route`() {
        val graph = Graph(status = 404)
        val map = MapWarnings(scope, graph.client, place, previewed, working)
        map.use(true)
        previewed.value = line("a")
        work()
        assertEquals(1, graph.lists)
        assertNull(map.along.value)
    }
}
