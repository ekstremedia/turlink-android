package no.turlink.app.routes

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The wire format against `docs/app-api.md`, "The route catalogue", and that no request says whose phone it comes from. */
class HttpRoutesApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpRoutesApi("${server.url}/api/", appVersion = "0.1.0")
    private val id = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"

    @After
    fun stopServer() = server.close()

    private fun answer(body: String = "{}") {
        server.answer = ScriptedAnswer(200, body, emptyMap())
    }

    @Test
    fun `a search says the box, the activities, whose routes, the limit, and a name and a cursor only where there is one`() =
        runBlocking {
            answer()
            api.search(RouteQuery(HERE, null, listOf(RouteActivity.WALKING, RouteActivity.SKIING), 50, null))
            api.search(RouteQuery(HERE, "sti", listOf(RouteActivity.WALKING), 1000, "next"))
            val (first, second) = server.requests
            assertEquals("POST", first.method)
            assertEquals("/api/routes/search", first.path)
            val said = JSONObject(first.body)
            assertEquals("[10,60,10.3,60.2]", said.getJSONArray("box").toString())
            assertEquals("""["walking","skiing"]""", said.getJSONArray("activities").toString())
            assertEquals(setOf("box", "activities", "source", "limit", "paths"), said.keys().asSequence().toSet())
            assertEquals("walkers' own too, which the server leaves out unless it is asked", "all", said.getString("source"))
            assertEquals(true, said.getBoolean("paths"))
            assertEquals(true, JSONObject(second.body).getBoolean("paths"))
            assertEquals("sti", JSONObject(second.body).getString("text"))
            assertEquals("next", JSONObject(second.body).getString("cursor"))
            assertEquals("the rest of the same search", "all", JSONObject(second.body).getString("source"))
        }

    @Test
    fun `no request carries a login or a cookie`() =
        runBlocking {
            answer()
            api.search(RouteQuery(HERE, null, listOf(RouteActivity.WALKING), 50, null))
            api.preview(id, "7", 2)
            api.whole(id, "7")
            api.map()
            api.reports(id, "7")
            assertEquals(5, server.requests.size)
            server.requests.forEach {
                assertNull(it.path, it.headers["authorization"])
                assertNull(it.path, it.headers["cookie"])
            }
        }

    @Test
    fun `a part goes with its revision or not at all`() =
        runBlocking {
            answer()
            api.preview(id, "7", 2)
            api.preview(id, null, 2)
            assertEquals("/api/routes/$id", server.requests[0].path)
            assertEquals("revision=7&part=2", server.requests[0].query)
            assertEquals("", server.requests[1].query)
        }

    @Test
    fun `the messages of a route are asked for in its revision`() =
        runBlocking {
            answer()
            api.reports(id, "7")
            assertEquals("GET", server.requests.single().method)
            assertEquals("/api/routes/$id/reports", server.requests.single().path)
            assertEquals("revision=7", server.requests.single().query)
        }

    @Test
    fun `what is no id is never put in an address`() =
        runBlocking {
            assertEquals(404, api.preview("../me", null, null).status)
            assertEquals(404, api.reports("../me", "7").status)
            assertEquals(0, server.requests.size)
        }

    @Test
    fun `an answer over its size is not read`() =
        runBlocking {
            answer("""{"tiles":"${"x".repeat(5_000)}"}""")
            assertNull(api.map().body)
            answer("""{"tiles":"/x"}""")
            assertNotNull(api.map().body)
        }

    @Test
    fun `the line to follow is asked for in its revision, and of a part by its number`() =
        runBlocking {
            answer()
            api.geometry(id, "7", null)
            api.geometry(id, "7", 3)
            assertEquals("/api/routes/$id/geometry", server.requests[0].path)
            assertEquals("revision=7", server.requests[0].query)
            assertEquals("revision=7&section=3", server.requests[1].query)
            assertNull(server.requests[1].headers["authorization"])
        }
}
