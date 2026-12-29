package no.turlink.app.warnings

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The warnings' three routes as they go over the wire (`docs/app-api.md`, "Warnings"). */
class HttpWarningsApiTest {
    @Test
    fun `R52 no request names a place or says who asks`() =
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(200, "{}", mapOf("Set-Cookie" to "a=b"))
            val api = HttpWarningsApi(server.url, "1.0")
            runBlocking {
                api.list(null)
                api.shapes("d103ec545dd0fc50")
                api.texts(Source.WEATHER, WarningLanguage.EN, null)
                api.list(null)
            }

            assertEquals(
                listOf("/warnings", "/warnings/shapes/d103ec545dd0fc50", "/warnings/texts/weather/en", "/warnings"),
                server.requests.map { it.path },
            )
            for (request in server.requests) {
                assertEquals("GET", request.method)
                assertEquals("", request.query)
                assertEquals("", request.body)
                for (header in listOf("authorization", "cookie", "referer", "if-none-match")) {
                    assertNull(header, request.headers[header])
                }
            }
        }

    @Test
    fun `an answer longer than the server can send is dropped unread`() =
        LoopbackHttpServer().use { server ->
            val api = HttpWarningsApi(server.url, "1.0")

            // The server gives up a source's body over 4 MB.
            suspend fun read(
                megabytes: Int,
                ask: suspend () -> no.turlink.app.sync.Reply,
            ): Boolean {
                server.answer = ScriptedAnswer(200, """{"pad":"${"x".repeat(megabytes shl 20)}"}""")
                return ask().body != null
            }
            runBlocking {
                assertEquals(true, read(5) { api.shapes("d103ec545dd0fc50") })
                assertEquals(true, read(5) { api.texts(Source.WEATHER, WarningLanguage.EN, null) })
                assertEquals(false, read(7) { api.shapes("d103ec545dd0fc50") })
                assertEquals(false, read(7) { api.texts(Source.WEATHER, WarningLanguage.EN, null) })
            }
        }

    @Test
    fun `the answer's ETag and max-age are read, and an ETag held is sent`() =
        LoopbackHttpServer().use { server ->
            val api = HttpWarningsApi(server.url, "1.0")
            val headers = mapOf("ETag" to "\"abc\"", "Cache-Control" to "public, max-age=300")
            server.answer = ScriptedAnswer(200, """{"sources":{}}""", headers)
            val first = runBlocking { api.list(null) }
            server.answer = ScriptedAnswer(304, "", headers)
            val second = runBlocking { api.list(first.etag) }

            assertEquals("\"abc\"", first.etag)
            assertEquals(300L, first.maxAgeS)
            assertEquals("\"abc\"", server.requests.last().headers["if-none-match"])
            assertEquals(304, second.status)
            assertNull(second.body)
        }
}
