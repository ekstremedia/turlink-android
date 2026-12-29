package no.turlink.app.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    private fun TestScope.ask(url: String = GROUND): Call {
        val call = PatientCalls(network(), retry, { photographs }, backgroundScope, gone::add).newCall(Request.Builder().url(url).build())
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
    fun `letters and the finder's routes fail at once, as before`() =
        runTest {
            answer = { offline() }
            ask("http://localhost/map/glyphs/Noto%20Sans%20Regular/0-255.pbf")
            ask("http://localhost/api/routes/tiles/10/540/280.mvt")
            advanceTimeBy(600_000)
            assertEquals(listOf(0L, 0L), times())
            assertEquals(listOf("failed", "failed"), told)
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
        const val PHOTOGRAPH = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/14/4500/8700"
    }
}
