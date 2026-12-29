package no.turlink.app.weather

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.junit.Assert.assertEquals
import org.junit.Test

/** `GET /api/weather` as it goes over the wire (`docs/app-api.md`, "Weather"). */
class HttpWeatherApiTest {
    @Test
    fun `R46 the request carries the cell and nothing that says who asks`() =
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(200, answer().toString(), mapOf("Content-Type" to "application/json"))
            val reply = runBlocking { HttpWeatherApi(server.url, "1.0").forecast(CELL) }

            val request = server.requests.single()
            assertEquals("GET", request.method)
            assertEquals("/weather", request.path)
            assertEquals("lat=61.62&lon=8.28", request.query)
            assertEquals(null, request.headers["authorization"])
            assertEquals(null, request.headers["cookie"])
            assertEquals(200, reply.status)
            assertEquals(NOON, parseForecast(reply.body!!)!!.now.time)
        }

    @Test
    fun `R46 the rain's request carries the cell alone, to its own route`() =
        LoopbackHttpServer().use { server ->
            val body = """{"radar":"down","expires":"2026-03-10T12:03:00Z"}"""
            server.answer = ScriptedAnswer(200, body, mapOf("Content-Type" to "application/json"))
            val reply = runBlocking { HttpWeatherApi(server.url, "1.0").rain(CELL) }

            val request = server.requests.single()
            assertEquals("GET", request.method)
            assertEquals("/weather/rain", request.path)
            assertEquals("lat=61.62&lon=8.28", request.query)
            assertEquals(null, request.headers["authorization"])
            assertEquals(null, request.headers["cookie"])
            assertEquals(Radar.DOWN, parseRain(reply.body!!)!!.radar)
        }

    @Test
    fun `a 429 says how long to wait`() =
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(429, "{}", mapOf("Retry-After" to "90"))
            val reply = runBlocking { HttpWeatherApi(server.url, "1.0").forecast(CELL) }

            assertEquals(429, reply.status)
            assertEquals(90L, reply.retryAfterS)
        }
}
