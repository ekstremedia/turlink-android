package no.turlink.app.sync

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.trips.Box
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format of [HttpTripApi]'s reads of other trips against `docs/app-api.md`: the real verbs, the bearer token, the query the
 * server's contract names (a box to five decimals, `friends`, `limit`, `z`, `max_points`) and the GPX file as text.
 */
class HttpBrowseApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpTripApi("${server.url}/api/", appVersion = "0.1.0")
    private val uuid = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"

    @After
    fun stopServer() = server.close()

    private fun answer(
        status: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ) {
        server.answer = ScriptedAnswer(status, body, headers)
    }

    private fun sent() = server.requests.single()

    @Test
    fun `lines asks for the box to five decimals, the limit and no friends unless they are wanted`() =
        runBlocking {
            answer(200, """{ "type": "FeatureCollection", "features": [] }""")
            api.lines("tok", Box(10.123456, 59.9, 10.5, 60.1), friends = false, limit = 100)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips/lines", sent().path)
            assertEquals("Bearer tok", sent().headers["authorization"])
            assertTrue(sent().query, sent().query.contains("bbox=10.12346%2C59.90000%2C10.50000%2C60.10000"))
            assertTrue(sent().query.contains("limit=100"))
            assertTrue("friends are asked for only when wanted", !sent().query.contains("friends"))
        }

    @Test
    fun `lines with friends says so`() =
        runBlocking {
            answer(200, """{ "features": [] }""")
            api.lines("tok", Box(10.0, 59.0, 11.0, 60.0), friends = true, limit = 50)
            assertTrue(sent().query.contains("friends=1"))
        }

    @Test
    fun `heat asks for grouped lines in the region at the requested zoom`() =
        runBlocking {
            answer(200, """{ "trails": [] }""")
            api.heat("tok", Box(10.0, 59.0, 11.0, 60.0), z = 12, friends = true)
            assertEquals("/api/trips/heat", sent().path)
            assertTrue(sent().query.contains("lines=1"))
            assertTrue(sent().query.contains("z=12"))
            assertTrue(sent().query.contains("friends=1"))
        }

    @Test
    fun `a box beyond the world is held to its edge`() =
        runBlocking {
            answer(200, """{ "features": [] }""")
            api.lines("tok", Box(-190.0, -95.0, 200.0, 95.0), friends = false, limit = 10)
            assertTrue(sent().query, sent().query.contains("bbox=-180.00000%2C-90.00000%2C180.00000%2C90.00000"))
        }

    @Test
    fun `one trip asks for at most the points it is given`() =
        runBlocking {
            answer(200, """{ "trip": { "uuid": "$uuid" } }""")
            api.trip("tok", uuid, maxPoints = 2000)
            assertEquals("/api/trips/$uuid", sent().path)
            assertTrue(sent().query.contains("max_points=2000"))
        }

    @Test
    fun `the first page of the list is asked for without a cursor`() =
        runBlocking {
            answer(200, """{ "trips": [] }""")
            api.page("tok", null)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips", sent().path)
            assertEquals("limit=100", sent().query)
        }

    @Test
    fun `the next page of the list is asked for by the cursor the last one gave`() =
        runBlocking {
            answer(200, """{ "trips": [] }""")
            api.page("tok", "a b")
            assertTrue(sent().query, sent().query.contains("cursor=a+b") || sent().query.contains("cursor=a%20b"))
        }

    @Test
    fun `a rename is a PATCH with the name and nothing else`() =
        runBlocking {
            answer(200, """{ "trip": { "uuid": "$uuid", "name": "Ny" } }""")
            api.rename("tok", uuid, "Ny")
            assertEquals("PATCH", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            assertEquals(listOf("name"), JSONObject(sent().body).keys().asSequence().toList())
            assertEquals("Ny", JSONObject(sent().body).getString("name"))
        }

    @Test
    fun `the GPX file comes back as text`() =
        runBlocking {
            val gpx = """<?xml version="1.0"?><gpx version="1.1"><trk/></gpx>"""
            answer(200, gpx, mapOf("Content-Type" to "application/gpx+xml"))
            val reply = api.gpx("tok", uuid)
            assertEquals("/api/trips/$uuid/gpx", sent().path)
            assertEquals(200, reply.status)
            assertEquals(gpx, reply.text)
        }

    @Test
    fun `a refusal has a status and its text key, and no text`() =
        runBlocking {
            answer(404, """{ "message": "api.error.not_found" }""")
            val reply = api.gpx("tok", uuid)
            assertEquals(404, reply.status)
            assertEquals("api.error.not_found", reply.message)
            assertNull(reply.text)
        }

    // ---- What friends shared, and a share read by its code

    private val code = "ExampleCode0000000000x"

    @Test
    fun `the trips friends shared are listed, newest first, with a limit`() =
        runBlocking {
            answer(200, """{ "trips": [] }""")
            api.sharedTrips("tok")
            assertEquals("GET", sent().method)
            assertEquals("/api/trips/shared", sent().path)
            assertEquals("Bearer tok", sent().headers["authorization"])
            assertTrue(sent().query.contains("limit=100"))
        }

    @Test
    fun `seen is a POST to its own path with the token`() =
        runBlocking {
            answer(204)
            val reply = api.markSharedSeen("tok")
            assertEquals("POST", sent().method)
            assertEquals("/api/trips/shared/seen", sent().path)
            assertEquals("Bearer tok", sent().headers["authorization"])
            assertEquals(204, reply.status)
        }

    @Test
    fun `a share is read by its code with no credential of any kind`() =
        runBlocking {
            answer(200, """{ "trip": {} }""")
            api.shared(code, maxPoints = 2000)
            assertEquals("GET", sent().method)
            assertEquals("/api/shared/$code", sent().path)
            assertTrue(sent().query.contains("max_points=2000"))
            assertNull("no account's token goes with a code", sent().headers["authorization"])
            assertNull("no cookie", sent().headers["cookie"])
            assertTrue("nothing that names the app's account", sent().headers.keys.none { it.contains("token") || it.contains("session") })
        }

    @Test
    fun `the GPX of a code is the file as text, with no credential either`() =
        runBlocking {
            val gpx = """<?xml version="1.0"?><gpx version="1.1"><trk/></gpx>"""
            answer(200, gpx, mapOf("Content-Type" to "application/gpx+xml"))
            val reply = api.sharedGpx(code)
            assertEquals("/api/shared/$code/gpx", sent().path)
            assertNull(sent().headers["authorization"])
            assertEquals(gpx, reply.text)
        }

    @Test
    fun `a code that is not a code is never put in a path`() =
        runBlocking {
            listOf("../trips", "a/b", "", code + "x", "$code?x=1", "%2e%2e").forEach {
                assertEquals(it, 404, api.shared(it, 100).status)
                assertEquals(it, 404, api.sharedGpx(it).status)
            }
            assertEquals(emptyList<Any>(), server.requests.toList())
        }

    @Test
    fun `a lost network is status 0`() =
        runBlocking {
            server.close()
            assertEquals(0, api.trip("tok", uuid, 2000).status)
        }
}
