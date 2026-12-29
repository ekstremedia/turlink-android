package no.turlink.app.favourites

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The wire format against `docs/app-api.md`, "Favourite routes": the verbs, the addresses, the login and how much is read. */
class HttpFavouritesApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpFavouritesApi("${server.url}/api/", appVersion = "0.1.0")
    private val id = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"
    private val other = "7c1d2e3f-4a5b-4c6d-8e7f-901a2b3c4d5e"

    @After
    fun stopServer() = server.close()

    private fun answer(
        body: String = "{}",
        status: Int = 200,
    ) {
        server.answer = ScriptedAnswer(status, body, emptyMap())
    }

    @Test
    fun `the four requests have the contract's verbs and addresses, each with the account's token`() =
        runBlocking {
            answer()
            api.list("tok")
            api.save("tok", id)
            api.remove("tok", id)
            api.move("tok", listOf(id, other))
            assertEquals(
                listOf("GET /api/favourites", "PUT /api/favourites/$id", "DELETE /api/favourites/$id", "POST /api/favourites"),
                server.requests.map { "${it.method} ${it.path}" },
            )
            server.requests.forEach {
                assertEquals("Bearer tok", it.headers["authorization"])
                assertEquals("", it.query)
                assertNull(it.headers["cookie"])
            }
            // A save says nothing but its address; a move says the ids, in their order, and nothing else.
            assertEquals("", server.requests[1].body)
            val said = JSONObject(server.requests[3].body)
            assertEquals(setOf("ids"), said.keys().asSequence().toSet())
            assertEquals("""["$id","$other"]""", said.getJSONArray("ids").toString())
        }

    @Test
    fun `what is no id is never put in an address`() =
        runBlocking {
            listOf("../me", "a", "$id/..", "$id?x=1", "").forEach {
                assertEquals(it, 404, api.save("tok", it).status)
                assertEquals(it, 404, api.remove("tok", it).status)
            }
            assertEquals(0, server.requests.size)
        }

    @Test
    fun `a list is read up to four megabytes, a single answer up to 64 kilobytes, and no further`() =
        runBlocking {
            fun body(bytes: Int) = """{"x":"${"x".repeat(bytes - 8)}"}"""

            answer(body(4 shl 20))
            assertNotNull(api.list("tok").body)
            assertNotNull(api.move("tok", listOf(id)).body)
            answer(body((4 shl 20) + 1))
            assertNull(api.list("tok").body)
            assertNull(api.move("tok", listOf(id)).body)

            answer(body(64 shl 10))
            assertNotNull(api.save("tok", id).body)
            answer(body((64 shl 10) + 1))
            val over = api.save("tok", id)
            assertNull(over.body)
            // The status still says what happened.
            assertEquals(200, over.status)
        }
}
