package no.turlink.app.routes

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The wire format against `docs/app-api.md`, "Report a route and read observations". */
class HttpReportsApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpReportsApi("${server.url}/api/", appVersion = "0.1.0")

    @After
    fun stopServer() = server.close()

    @Test
    fun `a report is one POST with the account's token, and what it says is as it was given`() =
        runBlocking {
            server.answer = ScriptedAnswer(201, """{"id":"5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"}""", emptyMap())
            assertEquals(201, api.send("tok", JSONObject().put("category", "danger").put("message", "Et tre ligger over stien")).status)
            val asked = server.requests.single()
            assertEquals("POST /api/route-reports", "${asked.method} ${asked.path}")
            assertEquals("Bearer tok", asked.headers["authorization"])
            assertNull(asked.headers["cookie"])
            assertEquals("", asked.query)
            assertEquals("Et tre ligger over stien", JSONObject(asked.body).getString("message"))
        }

    @Test
    fun `a report that got no answer is not sent again by itself`() =
        runBlocking {
            server.answer = ScriptedAnswer(201, reset = true)
            assertEquals(0, api.send("tok", JSONObject()).status)
            assertEquals(1, server.requests.size)
        }

    @Test
    fun `an upload contains only the encoded jpeg and authentication`() =
        runBlocking {
            server.answer = ScriptedAnswer(201, "{}", emptyMap())
            assertEquals(201, api.upload("tok", byteArrayOf(1, 2, 3)).status)
            val asked = server.requests.single()
            assertEquals("POST /api/route-reports/photos", "${asked.method} ${asked.path}")
            assertEquals("Bearer tok", asked.headers["authorization"])
            assertNull(asked.headers["cookie"])
            assertEquals("", asked.query)
            val body = JSONObject(asked.body)
            assertEquals(1, body.length())
            assertEquals("AQID", body.getString("image"))
        }
}
