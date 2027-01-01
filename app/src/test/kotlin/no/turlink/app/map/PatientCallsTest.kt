package no.turlink.app.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** What MapLibre is told of a piece of the map that failed, which it would never ask for again while the piece stays in view. */
@OptIn(ExperimentalCoroutinesApi::class)
class PatientCallsTest {
    private val retry = MapRetry().apply { seen(true) }
    private var photographs = true
    private val gone = mutableListOf<String>()

    /** The network: what it answers from now on, and what was asked of it at which second. */
    private var answer: (Request) -> Response = { it.answered(206, "ground") }
    private val asked = mutableListOf<Pair<Long, String>>()
    private val cut = mutableListOf<String>()

    /** What MapLibre was told. */
    private val told = mutableListOf<String>()
    private var client: PatientCalls? = null

    private fun Request.answered(
        code: Int,
        body: String,
    ) = answered(code, body.toResponseBody("application/octet-stream".toMediaType()))

    private fun Request.answered(
        code: Int,
        body: ResponseBody,
    ) = Response
        .Builder()
        .request(this)
        .protocol(Protocol.HTTP_1_1)
        .message("")
        .code(code)
        .body(body)
        .build()

    private fun TestScope.network() =
        Call.Factory { request ->
            object : Call by OkHttpClient().newCall(request) {
                override fun enqueue(responseCallback: Callback) {
                    asked += currentTime / 1000 to request.url.encodedPath
                    try {
                        responseCallback.onResponse(this, answer(request))
                    } catch (error: IOException) {
                        responseCallback.onFailure(this, error)
                    } catch (_: NotImplementedError) {
                        // It hangs.
                    }
                }

                override fun cancel() {
                    cut += request.url.encodedPath
                }
            }
        }

    /** The client of the map, one for each test. */
    private fun TestScope.map() = client ?: PatientCalls(network(), retry, { photographs }, backgroundScope, gone::add).also { client = it }

    private fun TestScope.ask(url: String = GROUND): Call {
        val call = map().newCall(Request.Builder().url(url).build())
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    told += "failed"
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    told += "${response.code} ${response.body?.string()}"
                }
            },
        )
        runCurrent()
        return call
    }

    private fun times() = asked.map { it.first }

    private fun offline(): Nothing = throw IOException("no signal")

    @Test
    fun `a piece that comes is handed on as it is`() =
        runTest {
            ask()
            assertEquals(listOf("206 ground"), told)
        }

    @Test
    fun `a piece that failed is asked for again after 5, 15, 45 and then every 60 seconds, and nothing is said meanwhile`() =
        runTest {
            answer = { offline() }
            ask()
            advanceTimeBy(190_000)
            assertEquals(listOf(0L, 5L, 20L, 65L, 125L, 185L), times())
            assertEquals(emptyList<String>(), told)

            answer = { it.answered(206, "ground") }
            advanceTimeBy(60_000)
            assertEquals(listOf("206 ground"), told)
        }

    @Test
    fun `it is asked for at once when the network is back`() =
        runTest {
            answer = { offline() }
            ask()
            advanceTimeBy(30_000)
            answer = { it.answered(206, "ground") }
            retry.networkBack()
            runCurrent()
            assertEquals(listOf(0L, 5L, 20L, 30L), times())
            assertEquals(listOf("206 ground"), told)
        }

    @Test
    fun `a network that came back while the request was out counts too`() =
        runTest {
            answer = {
                if (asked.size == 1) {
                    retry.networkBack()
                    offline()
                }
                it.answered(206, "ground")
            }
            ask()
            assertEquals(listOf(0L, 0L), times())
            assertEquals(listOf("206 ground"), told)
        }

    @Test
    fun `behind a screen nothing is asked for, and in front again it is at once`() =
        runTest {
            answer = { offline() }
            ask()
            retry.seen(false)
            advanceTimeBy(600_000)
            assertEquals(listOf(0L), times())

            retry.seen(true)
            runCurrent()
            assertEquals(listOf(0L, 600L), times())
        }

    @Test
    fun `an answer that breaks off in the middle has failed`() =
        runTest {
            answer = { if (asked.size == 1) it.answered(206, BrokenOff()) else it.answered(206, "ground") }
            ask()
            assertEquals(emptyList<String>(), told)
            advanceTimeBy(5_001)
            assertEquals(listOf("206 ground"), told)
        }

    @Test
    fun `a server that cannot answer now is asked again`() =
        runTest {
            val codes = ArrayDeque(listOf(500, 503, 429, 206))
            answer = { it.answered(codes.removeFirst(), "x") }
            ask()
            advanceTimeBy(70_000)
            assertEquals(listOf(0L, 5L, 20L, 65L), times())
            assertEquals(listOf("206 x"), told)
        }

    @Test
    fun `a map file that is gone is not asked for again, and its style is said to be old`() =
        runTest {
            answer = { it.answered(404, "") }
            ask()
            advanceTimeBy(600_000)
            assertEquals(listOf(0L), times())
            assertEquals(listOf("404 "), told)
            assertEquals(listOf(GROUND), gone)
        }

    @Test
    fun `a piece that left the view is not asked for again`() =
        runTest {
            answer = { offline() }
            ask().cancel()
            advanceTimeBy(600_000)
            assertEquals(listOf(0L), times())
        }

    @Test
    fun `a piece that leaves the view while it is asked for is broken off`() =
        runTest {
            answer = { TODO("no answer") }
            val call = ask()
            call.cancel()
            runCurrent()
            assertEquals(listOf("/tiles/basemap-2026-12.pmtiles"), cut)
            assertTrue(call.isCanceled())
        }

    @Test
    fun `queued route tiles and late answers are withheld while discovery is off`() =
        runTest {
            val url = "http://localhost/api/routes/map/v1/10/500/250"
            ask(url)
            assertTrue(asked.isEmpty())
            val calls = map()
            calls.routes = { true }
            answer = {
                calls.routes = { false }
                it.answered(200, "route")
            }
            ask(url)
            ask(url)
            assertEquals(1, asked.size)
            assertEquals(listOf("failed", "failed", "failed"), told)
            ask(GROUND)
            assertEquals("200 route", told.last())
        }

    @Test
    fun `the finder's routes fail at once, as before, and are asked for by MapLibre alone`() =
        runTest {
            answer = { offline() }
            ask("http://localhost/api/routes/tiles/10/540/280.mvt")
            advanceTimeBy(600_000)
            assertEquals(listOf(0L), times())
            assertEquals(listOf("failed"), told)
        }

    @Test
    fun `a photograph is asked for again while Satellite is chosen, and never after another map was`() =
        runTest {
            answer = { offline() }
            ask(PHOTOGRAPH)
            advanceTimeBy(6_000)
            assertEquals(listOf(0L, 5L), times())

            // Chosen in the settings, behind which the map still holds its old pieces.
            retry.seen(false)
            photographs = false
            retry.seen(true)
            advanceTimeBy(600_000)
            assertEquals(listOf(0L, 5L), times())
            assertEquals(listOf("failed"), told)
        }

    @Test
    fun `only the newest few pieces of an archive are held, and MapLibre is told of the others`() =
        runTest {
            answer = { offline() }
            repeat(20) { ask() }
            assertEquals(List(16) { "failed" }, told)
            // The first sixteen are not asked for again, however long it lasts.
            advanceTimeBy(6_000)
            assertEquals(24, asked.size)
        }

    @Test
    fun `an archive that fails leaves the places of the others alone, and what is asked of it first is held`() =
        runTest {
            answer = { if ("terrain" in it.url.encodedPath || "basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            ask(TERRAIN)
            repeat(20) { ask() }
            ask(LETTERS)
            assertEquals("200 letters", told.last())

            told.clear()
            answer = { it.answered(206, if ("terrain" in it.url.encodedPath) "head" else "ground") }
            advanceTimeBy(5_001)
            assertEquals(listOf("206 ground", "206 ground", "206 ground", "206 ground", "206 head"), told.sorted())
        }

    /** What the map draws when it is to ask again. */
    private var draws = Drew.ALL

    /** Whether there were names to bring, for each time that MapLibre was to ask again. */
    private val named = mutableListOf<Boolean>()

    /** What it asked for then. */
    private val again = mutableListOf<Call>()

    /** MapLibre, which asks for [pieces] of an archive again each time it is to, or for [url], and at which seconds it was. */
    private fun TestScope.rounds(
        pieces: Int,
        url: String = GROUND,
    ): List<Long> {
        val at = mutableListOf<Long>()
        backgroundScope.launch {
            map().rounds { names ->
                at += currentTime / 1000
                named += names
                repeat(pieces) { again += ask(url) }
                draws
            }
        }
        runCurrent()
        return at
    }

    @Test
    fun `MapLibre is to ask again for what it was told has failed after 5, 15, 45 and then every 60 seconds`() =
        runTest {
            val rounds = rounds(6)
            answer = { offline() }
            repeat(6) { ask() }
            advanceTimeBy(127_000)
            assertEquals(listOf(5L, 20L, 65L, 126L), rounds)

            answer = { it.answered(206, "ground") }
            told.clear()
            advanceTimeBy(600_000)
            assertEquals("once more, and then there is nothing left to ask for", 5, rounds.size)
            assertTrue(told.takeLast(6).all { it == "206 ground" })

            // Another time it does not wait as long as it had come to.
            answer = { offline() }
            repeat(6) { ask() }
            val since = currentTime / 1000
            advanceTimeBy(6_000)
            assertEquals(since + 5, rounds.last())
        }

    @Test
    fun `it is to ask at once when the network is back, and not while the map is behind a screen`() =
        runTest {
            val rounds = rounds(0)
            answer = { offline() }
            repeat(6) { ask() }
            retry.seen(false)
            advanceTimeBy(600_000)
            assertEquals(emptyList<Long>(), rounds)

            retry.seen(true)
            advanceTimeBy(1_000)
            assertEquals(listOf(600L), rounds)

            repeat(6) { ask() }
            retry.networkBack()
            advanceTimeBy(1_000)
            assertEquals(listOf(600L, 601L), rounds)
        }

    @Test
    fun `what is on its way comes first, for MapLibre begins anew with it`() =
        runTest {
            val rounds = rounds(0)
            answer = { if ("terrain" in it.url.encodedPath) TODO("no answer yet") else offline() }
            val slow = ask(TERRAIN)
            repeat(6) { ask() }
            advanceTimeBy(20_000)
            assertEquals(emptyList<Long>(), rounds)

            slow.cancel()
            advanceTimeBy(1_000)
            assertEquals(listOf(20L), rounds)
        }

    @Test
    fun `a round that comes due behind a screen waits for the map, which would draw nothing of it`() =
        runTest {
            val rounds = rounds(0)
            answer = { if ("terrain" in it.url.encodedPath) TODO("no answer yet") else offline() }
            val slow = ask(TERRAIN)
            repeat(6) { ask() }
            // The wait has ended, and only what is on its way holds the round back.
            advanceTimeBy(6_000)
            retry.seen(false)
            slow.cancel()
            advanceTimeBy(60_000)
            assertEquals(emptyList<Long>(), rounds)

            retry.seen(true)
            advanceTimeBy(1_000)
            assertEquals(listOf(66L), rounds)
            advanceTimeBy(600_000)
            assertEquals("once is enough", 1, rounds.size)
        }

    @Test
    fun `one or two pieces that failed come without MapLibre asking anew for anything`() =
        runTest {
            val rounds = rounds(0)
            answer = { offline() }
            repeat(4) { ask() }
            advanceTimeBy(600_000)
            assertEquals(emptyList<Long>(), rounds)
            assertEquals(emptyList<String>(), told)
        }

    @Test
    fun `letters that failed are asked for again as often, and the names are written once they are here`() =
        runTest {
            rounds(0)
            answer = { offline() }
            ask(LETTERS)
            assertEquals("a tile waits for its letters, so they are not held", listOf("failed"), told)
            advanceTimeBy(66_000)
            assertEquals(listOf(0L, 5L, 20L, 65L), times())
            assertEquals(listOf(false, false, false), named)

            answer = { it.answered(200, "letters") }
            advanceTimeBy(61_000)
            assertEquals(listOf(false, false, false, true), named)
            advanceTimeBy(600_000)
            assertEquals("once is enough", 5, asked.size)
            assertEquals(4, named.size)
        }

    @Test
    fun `a round that the map did not draw is done again`() =
        runTest {
            val rounds = rounds(0)
            answer = { offline() }
            repeat(6) { ask() }
            draws = Drew.NOTHING
            advanceTimeBy(21_000)
            assertEquals(listOf(5L, 20L), rounds)
            draws = Drew.ALL
            advanceTimeBy(600_000)
            assertEquals("once more, and it is done", listOf(5L, 20L, 65L), rounds)
        }

    @Test
    fun `a round that the map did not draw keeps the names it was to bring`() =
        runTest {
            val rounds = rounds(0)
            answer = { offline() }
            ask(LETTERS)
            answer = { it.answered(200, "letters") }
            draws = Drew.NOTHING
            advanceTimeBy(21_000)
            assertEquals(listOf(5L, 20L), rounds)
            draws = Drew.ALL
            advanceTimeBy(600_000)
            assertEquals("once more, and it is done", listOf(5L, 20L, 65L), rounds)
            assertEquals(listOf(true, true, true), named)
            assertEquals("the letters are here", listOf(0L, 5L), times())
        }

    @Test
    fun `names are brought again while pieces that they are written on fail, though MapLibre is done with those`() =
        runTest {
            val rounds = rounds(6)
            answer = { offline() }
            ask(LETTERS)
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(21_000)
            assertEquals(listOf(5L, 20L), rounds)

            answer = { it.answered(206, "ground") }
            advanceTimeBy(600_000)
            assertEquals("once more, and it is done", listOf(5L, 20L, 65L), rounds)
            assertEquals(listOf(true, true, true), named)
        }

    @Test
    fun `names are brought again when a piece that they are written on was too slow for the map to wait for`() =
        runTest {
            val rounds = rounds(1)
            draws = Drew.SOME
            answer = { offline() }
            ask(LETTERS)
            answer = { if ("basemap" in it.url.encodedPath) TODO("too slow") else it.answered(200, "letters") }
            advanceTimeBy(30_000)
            assertEquals(listOf(5L), rounds)

            answer = { it.answered(206, "ground") }
            again.forEach(Call::cancel)
            advanceTimeBy(600_000)
            assertEquals(listOf(5L, 30L), rounds)
            assertEquals(listOf(true, true), named)
        }

    @Test
    fun `names are brought again until a piece that was held before has come too`() =
        runTest {
            val rounds = rounds(0)
            draws = Drew.SOME
            answer = { offline() }
            ask(LETTERS)
            ask()
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(21_000)
            answer = { it.answered(206, "ground") }
            advanceTimeBy(600_000)
            assertEquals(listOf(5L, 20L, 65L), rounds)
            assertEquals(listOf(true, true, true), named)
        }

    @Test
    fun `names are looked for three times and no more, for each time takes away the photographs in view`() =
        runTest {
            val rounds = rounds(0)
            draws = Drew.SOME
            answer = { offline() }
            ask(LETTERS)
            ask()
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(600_000)
            assertEquals(listOf(5L, 20L, 65L), rounds)
            assertEquals(listOf(true, true, true), named)

            // Letters that are lost later are another matter.
            answer = { offline() }
            ask(MORE_LETTERS)
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(600_000)
            assertEquals(6, named.size)
            assertTrue(named.all { it })
        }

    @Test
    fun `names whose letters came are brought once, though other letters fail still`() =
        runTest {
            rounds(1, MORE_LETTERS)
            answer = { offline() }
            ask(LETTERS)
            ask(MORE_LETTERS)
            answer = { if (it.url.encodedPath in MORE_LETTERS) offline() else it.answered(200, "letters") }
            advanceTimeBy(66_000)
            assertEquals(listOf(true, false, false), named)
        }

    @Test
    fun `names are brought once when the map drew all of its view, though a piece that left it is asked for still`() =
        runTest {
            val rounds = rounds(0)
            answer = { offline() }
            ask(LETTERS)
            ask()
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(600_000)
            assertEquals(listOf(5L), rounds)
            assertEquals(listOf(true), named)
        }

    @Test
    fun `a photograph that is slow does not keep the names from being done, for they are not written on it`() =
        runTest {
            val rounds = rounds(0)
            draws = Drew.SOME
            answer = { offline() }
            ask(LETTERS)
            answer = { if ("arcgis" in it.url.host) offline() else it.answered(200, "letters") }
            ask(PHOTOGRAPH)
            advanceTimeBy(600_000)
            assertEquals(listOf(5L), rounds)
            assertEquals(listOf(true), named)
        }

    @Test
    fun `a map made anew does not go on with what was lost of the last`() =
        runTest {
            answer = { offline() }
            ask(LETTERS)
            repeat(6) { ask() }
            val rounds = rounds(0)
            answer = { if ("basemap" in it.url.encodedPath) offline() else it.answered(200, "letters") }
            advanceTimeBy(60_000)
            assertEquals("nothing is lost of this one", emptyList<Long>(), rounds)

            repeat(6) { ask() }
            advanceTimeBy(6_000)
            assertEquals(listOf(65L), rounds)
            assertEquals("its letters are asked for by MapLibre", listOf(false), named)
        }

    @Test
    fun `no photograph is asked for once another map is chosen, also one that MapLibre had waiting`() =
        runTest {
            photographs = false
            ask(PHOTOGRAPH)
            assertEquals(emptyList<Pair<Long, String>>(), asked)
            assertEquals(listOf("failed"), told)
        }

    @Test
    fun `a photograph that comes after another map was chosen is not handed on, so that it is not kept`() =
        runTest {
            answer = {
                photographs = false
                it.answered(200, "photograph")
            }
            ask(PHOTOGRAPH)
            assertEquals(listOf("failed"), told)
        }

    @Test
    fun `a photograph that comes behind a screen waits for the map to be in front, and for what is chosen then`() =
        runTest {
            answer = { it.answered(200, "photograph") }
            retry.seen(false)
            ask(PHOTOGRAPH)
            assertEquals(emptyList<String>(), told)
            photographs = false
            retry.seen(true)
            runCurrent()
            assertEquals(listOf("failed"), told)
        }

    /** An answer whose bytes stop coming. */
    private class BrokenOff : ResponseBody() {
        override fun contentLength() = 100L

        override fun contentType() = null

        override fun source(): BufferedSource =
            object : ForwardingSource(Buffer().writeUtf8("gro")) {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = super.read(sink, byteCount).also { if (it < 0) throw IOException("the signal went") }
            }.buffer()
    }

    private companion object {
        const val GROUND = "http://localhost/tiles/basemap-2026-12.pmtiles"
        const val TERRAIN = "http://localhost/tiles/terrain-2026-12.pmtiles"
        const val LETTERS = "http://localhost/map/glyphs/Noto%20Sans%20Regular/0-255.pbf"
        const val MORE_LETTERS = "http://localhost/map/glyphs/NotoSansRegular/256-511.pbf"
        const val PHOTOGRAPH = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/14/4500/8700"
    }
}
