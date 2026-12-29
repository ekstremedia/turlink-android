package no.turlink.app.social

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The answers of `GET live`, `GET live/{uuid}` and `…/changes` (`docs/app-api.md`, "Live consent for one walk"): they speak of
 * other people, so what is not the contract's shape, or is bigger than the app's bounds, is no answer at all (D70). And the three
 * calls on the wire.
 */
class LiveJsonTest {
    private fun read(vararg walks: JSONObject) = LiveJson.walks(liveList(*walks).body, askedMs = 0)

    private fun listed(walk: JSONObject = liveWalk()) = read(walk)!!.single()

    private fun trail(
        body: JSONObject?,
        listed: LiveWalk = listed(),
        prior: LiveTrail? = null,
    ) = LiveJson.trail(body, askedMs = 0, now = 0, listed = listed, prior = prior)

    @Test
    fun `a walk is read with its position, or without one`() {
        val walk = listed()
        assertEquals(30_000, walk.remainingMs(0))
        assertEquals(0L, walk.ageS(999))
        assertNull(listed(liveWalk(age = null)).position)
    }

    @Test
    fun `an answer that is not the contract's is not read`() {
        assertNull(LiveJson.walks(JSONObject(), 0))
        assertNull(LiveJson.walks(null, 0))
        assertNull("a lease longer than 30 s", read(liveWalk(lease = 30_001)))
        assertNull("a position from the future", read(liveWalk(age = -1)))
        assertNull("no such longitude", read(liveWalk(lon = 181.0)))
        assertNull("no such latitude", read(liveWalk(lat = -91.0)))
        assertNull("an epoch of nothing", read(liveWalk(epoch = 0)))
        assertNull("a path of its own", read(liveWalk().put("uuid", "../../me")))
        assertNull("no position key", read(liveWalk().apply { remove("position") }))
        assertNull("one walk twice", read(liveWalk(1), liveWalk(1)))
        assertNotNull(read(liveWalk(1), liveWalk(2)))
    }

    @Test
    fun `a list of more than a hundred walks is not read`() {
        assertNotNull(read(*Array(100) { liveWalk(it + 1) }))
        assertNull(read(*Array(101) { liveWalk(it + 1) }))
    }

    @Test
    fun `a name is cleared of control characters and cut short`() {
        val turned = "Kari\u202E\u0000\n Eksempel\u2028"
        assertEquals("Kari Eksempel", listed(liveWalk(name = turned)).name)
        assertEquals("x".repeat(80), listed(liveWalk(name = "x".repeat(5_000))).name)
        assertEquals("kari1", listed(liveWalk(name = "\u200B")).name)
    }

    @Test
    fun `a trail keeps its gaps and joins its chunks`() {
        val body =
            liveDetail(
                chunks =
                    listOf(
                        liveChunk(listOf(8.1 to 61.1, 8.2 to 61.2)),
                        liveChunk(listOf(8.2 to 61.2, 8.3 to 61.3), listOf(8.4 to 61.4), join = true),
                    ),
            ).body
        assertEquals(listOf(4, 1), trail(body)!!.lines.map { it.size })
        // What the map is given: a feature for each line, longitude first; the single point is no line.
        val features = JSONObject(trail(body)!!.geoJson).getJSONArray("features")
        assertEquals(1, features.length())
        val places = features.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(4, places.length())
        assertEquals(
            trail(body)!!
                .lines
                .first()
                .first()
                .lon,
            places.getJSONArray(0).getDouble(0),
            0.0,
        )
        assertNull("nothing to join", trail(liveDetail(chunks = listOf(liveChunk(LINE, join = true))).body))
        assertNull("an empty segment", trail(liveDetail(chunks = listOf(liveChunk(emptyList()))).body))
    }

    @Test
    fun `a trail that crosses the date line is not drawn around the world`() {
        val body = liveDetail(liveWalk(lon = -179.9), listOf(liveChunk(listOf(179.8 to 61.0, -179.9 to 61.0)))).body
        val line = trail(body, listed(liveWalk(lon = -179.9)))!!.lines.single()
        assertEquals(-180.2, line.first().lon, 1e-9)
    }

    @Test
    fun `changes replace the last chunk and add the new ones, one version at a time`() {
        val first = trail(liveDetail(chunks = listOf(liveChunk(LINE), liveChunk(listOf(8.4 to 61.4)))).body)!!
        val moved = liveWalk(version = 2)
        val news =
            liveDetail(moved, listOf(liveChunk(listOf(8.4 to 61.4, 8.5 to 61.5))), reset = false, replaceLast = true).body
        val next = trail(news, listed(moved), first)!!
        assertEquals(listOf(3, 2), next.lines.map { it.size })

        val skipped = liveWalk(version = 3)
        assertNull("a version was missed", trail(liveDetail(skipped, listOf(liveChunk(LINE)), reset = false).body, listed(skipped), first))
        assertNull("changes to nothing held", trail(news, listed(moved), null))
        assertNull("a reset replaces nothing", trail(liveDetail(replaceLast = true).body))
        assertNull("another consent", trail(liveDetail(liveWalk(epoch = 2)).body))
    }

    @Test
    fun `a trail longer than the bound is not read`() {
        val long = List(LiveJson.MAX_POINTS) { 8.0 to 61.0 }
        assertNotNull(trail(liveDetail(chunks = listOf(liveChunk(long))).body))
        assertNull(trail(liveDetail(chunks = listOf(liveChunk(long), liveChunk(listOf(8.0 to 61.0)))).body))
        assertNull(trail(liveDetail(chunks = List(LiveJson.MAX_CHUNKS + 1) { liveChunk(listOf(8.0 to 61.0)) }).body))
    }

    @Test
    fun `the three reads on the wire`() =
        runBlocking {
            LoopbackHttpServer().use { server ->
                val api = HttpLiveApi("${server.url}/api/", appVersion = "0.1.0")
                server.answer = ScriptedAnswer(200, """{ "walks": ${JSONArray().put(liveWalk())} }""")
                val walk = LiveJson.walks(api.walks("tok").body, 0)!!.single()
                api.walk("tok", walk.grant.uuid)
                api.changes("tok", walk)
                assertEquals(listOf("GET", "GET", "GET"), server.requests.map { it.method })
                assertEquals(
                    listOf("/api/live", "/api/live/${liveUuid(1)}", "/api/live/${liveUuid(1)}/changes"),
                    server.requests.map { it.path },
                )
                assertEquals("source=${liveSource(1)}&epoch=1&since=1", server.requests.last().query)
                assertEquals(List(3) { "Bearer tok" }, server.requests.map { it.headers["authorization"] })
            }
        }
}
