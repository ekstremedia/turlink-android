package no.turlink.app.radar

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The radar's two routes as they go over the wire (`docs/app-api.md`, "The radar"). */
class HttpRadarApiTest {
    private val png = radarPng(4, 4) { _, _ -> Sky.LIGHT }

    @Test
    fun `R54 no request names a place or says who asks`() =
        LoopbackHttpServer().use { server ->
            val api = HttpRadarApi(server.url, "1.0")
            runBlocking {
                server.answer = ScriptedAnswer(200, radarJson().toString(), mapOf("Set-Cookie" to "a=b", "ETag" to "\"abc\""))
                val first = api.list(null)
                assertEquals("\"abc\"", first.etag)
                assertEquals(13, RadarList.of(first.body)!!.pictures.size)
                server.answer = ScriptedAnswer(200, file = png)
                assertArrayEquals(png, api.picture("20261226T020500Z.png"))
                server.answer = ScriptedAnswer(304)
                assertEquals(304, api.list("\"abc\"").status)
            }

            assertEquals(listOf("/radar", "/radar/20261226T020500Z.png", "/radar"), server.requests.map { it.path })
            assertEquals(listOf(null, null, "\"abc\""), server.requests.map { it.headers["if-none-match"] })
            for (request in server.requests) {
                assertEquals("GET", request.method)
                assertEquals("", request.query)
                assertEquals("", request.body)
                for (header in listOf("authorization", "cookie", "referer")) assertNull(header, request.headers[header])
            }
        }

    @Test
    fun `a picture that is not held, is too long or breaks off is none`() =
        LoopbackHttpServer().use { server ->
            val api = HttpRadarApi(server.url, "1.0")

            fun got(answer: ScriptedAnswer): ByteArray? {
                server.answer = answer
                return runBlocking { api.picture("20261226T020500Z.png") }
            }
            assertNull(got(ScriptedAnswer(404, file = png)))
            assertNull(got(ScriptedAnswer(302, headers = mapOf("Location" to "https://example.com/a.png"))))
            assertNull(got(ScriptedAnswer(200, reset = true)))
            assertEquals(1 shl 20, got(ScriptedAnswer(200, file = ByteArray(1 shl 20)))?.size)
            assertNull(got(ScriptedAnswer(200, file = ByteArray((1 shl 20) + 1))))
        }

    @Test
    fun `an address is taken only in the server's own form`() {
        assertEquals("20261226T020500Z.png", radarFile("/api/radar/20261226T020500Z.png"))
        for (odd in listOf(
            "https://example.com/api/radar/20261226T020500Z.png",
            "//example.com/api/radar/20261226T020500Z.png",
            "/api/radar/../trips/20261226T020500Z.png",
            "/api/radar/20261226T020500Z.png?at=60,10",
            "/api/radar/20261226T020500Z.png\n",
            "/api/radar/newest.png",
            "/api/trips",
            "",
        )) {
            assertNull(odd, radarFile(odd))
        }
    }
}
