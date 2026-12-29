package no.turlink.app.radar

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is asked of our server and when, and what is held (map-screen R54), on virtual time: the web's `radar.test.ts` and what is the app's own. */
@OptIn(ExperimentalCoroutinesApi::class)
class RadarClientTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Every request that left, in order; `^` marks a list asked for with an `ETag`. */
    private val asked = mutableListOf<String>()
    private var list: suspend () -> Reply = { ok(radarJson()) }
    private var picture: suspend (String) -> ByteArray? = { PNG }
    private val online = MutableStateFlow(true)

    /** How far the phone's clock has been set from the true time. */
    private var set = 0L

    private val api =
        object : RadarApi {
            override suspend fun list(etag: String?): Reply {
                asked += if (etag == null) "list" else "list^"
                return list.invoke()
            }

            override suspend fun picture(file: String): ByteArray? {
                asked += file
                return picture.invoke("/api/radar/$file")
            }
        }

    private fun elapsed() = scope.testScheduler.currentTime

    private val client =
        RadarClient(scope, api, online, now = { NOW + elapsed() + set }, elapsed = ::elapsed, reading = dispatcher)

    private val shown get() = client.shown.value
    private val lists get() = asked.count { it.startsWith("list") }
    private val state get() = shown.list?.stateAt(client.clock())

    private fun ok(
        body: JSONObject,
        etag: String? = null,
    ) = Reply(200, body, etag = etag)

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    private fun open() {
        client.use(true)
        client.want(true)
        scope.runCurrent()
    }

    @After
    fun tidy() = scope.cancel()

    @Test
    fun `nothing is asked until somebody looks at a map in front, and a list is none without its newest picture`() {
        after(MINUTE)
        client.want(true)
        after(MINUTE)
        client.want(false)
        client.use(true)
        after(MINUTE)
        assertTrue(asked.isEmpty())

        client.want(true)
        scope.runCurrent()
        assertEquals(listOf("list", "20261226T020500Z.png"), asked)
        assertEquals(RadarState.OK, state)
    }

    @Test
    fun `it is asked again when the answer says so, never out of front or with nobody looking`() {
        open()
        after(4 * MINUTE - 1)
        assertEquals(1, lists)
        after(1)
        assertEquals("next has passed", 2, lists)
        after(1_999)
        assertEquals("no more often than every two seconds", 2, lists)
        after(1)
        assertEquals(3, lists)

        client.use(false)
        after(10 * MINUTE)
        assertEquals(3, lists)
        client.use(true)
        scope.runCurrent()
        assertEquals(4, lists)
        client.want(false)
        after(10 * MINUTE)
        assertEquals(4, lists)
    }

    @Test
    fun `it is asked again within minutes also with a clock that is far behind`() {
        list = { ok(radarJson(next = NOW + 35 * MINUTE)) }
        open()
        after(RadarClient.MOST_MS)
        assertEquals(2, lists)
    }

    @Test
    fun `a failure is left alone for a minute, or until the network is back`() {
        list = { Reply(500) }
        open()
        assertEquals(RadarShown(failed = true), shown)
        after(RadarClient.AGAIN_MS - 1)
        assertEquals(1, lists)
        after(1)
        assertEquals(2, lists)

        online.value = false
        scope.runCurrent()
        assertEquals(2, lists)
        list = { ok(radarJson()) }
        online.value = true
        scope.runCurrent()
        assertEquals(RadarState.OK, state)
        assertFalse(shown.failed)

        // Back while all is well, it asks no more than it would.
        online.value = false
        scope.runCurrent()
        online.value = true
        scope.runCurrent()
        assertEquals(3, lists)
    }

    @Test
    fun `a request that left on a dead network is made anew at once when the network is back`() {
        val dead = CompletableDeferred<Reply>()
        list = { dead.await() }
        open()
        online.value = false
        scope.runCurrent()
        online.value = true
        scope.runCurrent()
        list = { ok(radarJson()) }
        dead.complete(Reply(0))
        scope.runCurrent()
        assertEquals(RadarState.OK, state)
    }

    @Test
    fun `too many requests are left alone for as long as the server says`() {
        list = { Reply(429, retryAfterS = 180) }
        open()
        after(3 * MINUTE - 1)
        assertEquals(1, lists)
        after(1)
        assertEquals(2, lists)
    }

    @Test
    fun `the last list stays when a newer cannot be had, and its age is told by the clock`() {
        open()
        list = { Reply(0) }
        // The newest was 7 minutes old: 12 at the first failure, past 20 and then past 40.
        after(5 * MINUTE)
        assertEquals(RadarState.OK to true, state to shown.failed)
        after(9 * MINUTE)
        assertEquals(RadarState.OLD, state)
        after(20 * MINUTE)
        assertEquals(RadarState.UNAVAILABLE, state)
    }

    @Test
    fun `a clock that is set back makes no picture new`() {
        open()
        list = { Reply(0) }
        after(34 * MINUTE)
        set = -30 * MINUTE
        assertEquals(RadarState.UNAVAILABLE, state)
        // And one that is set on makes it old at once.
        set = 60 * MINUTE
        assertEquals(RadarState.UNAVAILABLE, state)
    }

    @Test
    fun `a newer list without its newest picture is a failure, and both are tried again in a minute`() {
        open()
        list = { ok(radarJson(ago = listOf(7, 2), next = NOW + 9 * MINUTE)) }
        picture = { url -> PNG.takeIf { url != urlAt(2) } }
        after(4 * MINUTE)
        assertEquals(urlAt(7), shown.list?.newest?.url)
        assertTrue(shown.failed)
        assertEquals(RadarState.OK, state)

        picture = { PNG }
        after(RadarClient.AGAIN_MS)
        assertEquals(urlAt(2), shown.list?.newest?.url)
        assertFalse(shown.failed)
    }

    @Test
    fun `a list too old to say anything is let go when somebody looks again`() {
        open()
        for ((away, back) in listOf<Pair<() -> Unit, () -> Unit>>(
            { client.want(false) } to { client.want(true) },
            { client.use(false) } to { client.use(true) },
        )) {
            assertNotNull(shown.list)
            away()
            after(60 * MINUTE)
            val coming = CompletableDeferred<Reply>()
            list = { coming.await() }
            back()
            scope.runCurrent()
            assertEquals("on its way, and not a failure", RadarShown(), shown)
            coming.complete(ok(radarJson()))
            scope.runCurrent()
        }
    }

    @Test
    fun `a picture is fetched once, and let go with the list that named it`() {
        open()

        fun got(url: String) = scope.async { client.picture(url) }.also { scope.runCurrent() }.getCompleted()

        fun count(ago: Int) = asked.count { "/api/radar/$it" == urlAt(ago) }
        val (one, two) = listOf(scope.async { client.picture(urlAt(12)) }, scope.async { client.picture(urlAt(12)) })
        scope.runCurrent()
        assertNotNull(one.getCompleted())
        assertTrue(one.getCompleted() === two.getCompleted())
        assertNotNull(got(urlAt(7)))
        assertEquals(1 to 1, count(7) to count(12))

        list = { ok(radarJson(ago = listOf(2), next = NOW + 60 * MINUTE)) }
        picture = { url -> PNG.takeIf { url != urlAt(12) } }
        after(4 * MINUTE)
        // It is fetched again, and one that cannot be had is not asked for again at once.
        assertNull(got(urlAt(12)))
        assertNull(got(urlAt(12)))
        assertEquals(2, count(12))
        after(RadarClient.AGAIN_MS)
        assertNull(got(urlAt(12)))
        assertEquals(3, count(12))
    }

    @Test
    fun `an address that is not the server's own is never asked for, and a file that is no picture is none`() {
        list = { ok(radarJson().apply { getJSONArray("pictures").getJSONObject(12).put("url", "https://example.com/a.png") }) }
        open()
        assertEquals(listOf("list"), asked)
        assertTrue(shown.failed)
        assertNull(shown.list)

        list = { ok(radarJson()) }
        picture = { "<html>".toByteArray() }
        after(RadarClient.AGAIN_MS)
        assertTrue(shown.failed)
        assertNull(shown.list)
    }

    @Test
    fun `the list's ETag is sent, and a 304 keeps what is held`() {
        list = { ok(radarJson(), etag = "\"a\"") }
        open()
        val before = shown.list
        list = { Reply(304) }
        after(4 * MINUTE)
        assertEquals(listOf("list", "20261226T020500Z.png", "list^"), asked)
        assertTrue(shown.list === before)
        assertFalse(shown.failed)
    }

    @Test
    fun `a site without the radar is asked again only by a new look some minutes later, or after a retry`() {
        list = { Reply(404) }
        open()
        assertEquals(RadarShown(off = true), shown)
        after(60 * MINUTE)
        assertEquals("the clock alone asks nothing", 1, lists)
        client.want(false)
        client.want(true)
        scope.runCurrent()
        assertEquals(2, lists)
        client.want(false)
        client.want(true)
        scope.runCurrent()
        assertEquals("not at every look", 2, lists)

        list = { ok(radarJson()) }
        client.retry()
        scope.runCurrent()
        assertEquals(3, lists)
        assertNotNull(shown.list)
        assertFalse(shown.off)
    }

    @Test
    fun `whoever waits for a picture lives on when the client is let go`() {
        open()
        picture = { CompletableDeferred<ByteArray?>().await() }
        val other = TestScope(StandardTestDispatcher(scope.testScheduler))
        val waiting = other.async { client.picture(urlAt(12)) to "went on" }
        other.runCurrent()
        scope.cancel()
        other.runCurrent()
        assertEquals(null to "went on", waiting.getCompleted())
    }

    @Test
    fun `a picture that could not be had is asked for again after a minute, or as soon as the network is back`() {
        open()
        picture = { null }
        val url = urlAt(12)

        fun had() = scope.async { client.picture(url) }.also { scope.runCurrent() }.getCompleted()
        assertNull(had())
        assertNull(had())
        assertEquals(1, asked.count { it in url })

        online.value = false
        scope.runCurrent()
        picture = { PNG }
        online.value = true
        scope.runCurrent()
        assertNotNull(had())
        assertEquals(2, asked.count { it in url })
    }

    private companion object {
        val PNG = radarPng(4, 4) { _, _ -> Sky.DRY }
    }

    @Test
    fun `as soon as nobody looks what has not come is let go, and no failure`() {
        open()
        val old =
            shown.list!!
                .pictures
                .first()
                .url
        var left = 0
        picture = {
            try {
                awaitCancellation()
            } finally {
                left++
            }
        }
        val waits = scope.async { client.picture(old) }
        scope.runCurrent()
        client.want(false)
        scope.runCurrent()
        assertEquals("the request is let go", 1, left)
        assertNull(waits.getCompleted())
        val before = asked.size
        val nobody = scope.async { client.picture(old) }
        scope.runCurrent()
        assertNull(nobody.getCompleted())
        assertEquals("nothing is asked while nobody looks", before, asked.size)

        picture = { PNG }
        client.want(true)
        val again = scope.async { client.picture(old) }
        scope.runCurrent()
        assertNotNull(again.getCompleted())
    }

    @Test
    fun `a list that comes when nobody looks any more asks for no picture, and is read again by who looks next`() {
        val answer = CompletableDeferred<Reply>()
        list = { answer.await() }
        open()
        client.use(false)
        answer.complete(ok(radarJson()))
        scope.runCurrent()
        assertEquals(listOf("list"), asked)
        assertFalse(shown.failed)
        list = { ok(radarJson()) }
        client.use(true)
        scope.runCurrent()
        assertEquals(2, lists)
        assertFalse(shown.failed)
        assertNotNull(shown.list)
    }

    @Test
    fun `out of front and back while the newest picture is on its way is no failure either`() {
        picture = { awaitCancellation() }
        open()
        picture = { PNG }
        client.use(false)
        client.use(true)
        after(1)
        assertFalse(shown.failed)
        assertNotNull(shown.list)
    }

    @Test
    fun `a phone whose clock is ahead asks no more often than another`() {
        set = 15 * MINUTE
        list = { Reply(200, radarJson(next = NOW + elapsed() + 4 * MINUTE), maxAgeS = 240) }
        open()
        after(4 * MINUTE - 1)
        assertEquals(1, lists)
        after(1)
        assertEquals(2, lists)
        assertEquals(4 * MINUTE, shown.wait)
    }

    @Test
    fun `an old failure is not told of as somebody looks again`() {
        list = { Reply(0) }
        open()
        assertTrue(shown.failed)
        client.want(false)
        after(2 * MINUTE)
        val answer = CompletableDeferred<Reply>()
        list = { answer.await() }
        client.want(true)
        scope.runCurrent()
        assertFalse(shown.failed)
    }

    @Test
    fun `pictures that lie nowhere on a map are no list`() {
        for (bounds in listOf(listOf(31.5, 57.5, 4.1, 71.6), listOf(4.1, 71.6, 31.5, 57.5), listOf(4.1, 57.5, 31.5, 90.0))) {
            assertNull(RadarList.of(radarJson().put("bounds", JSONArray(bounds))))
        }
    }
}
