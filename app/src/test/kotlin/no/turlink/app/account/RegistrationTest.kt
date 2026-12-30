package no.turlink.app.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import no.turlink.app.sharedText
import org.altcha.altcha.v2.Altcha
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Native registration over loopback, with local test challenges from the official library. */
class RegistrationTest {
    private val server = LoopbackHttpServer()
    private val api = HttpAccountApi("${server.url}/api/", appVersion = "test")
    private val now = System.currentTimeMillis() / 1000L
    private val required = RegistrationTerms("2026-12-29", true)

    @After
    fun close() = server.close()

    @Test
    fun `the suggested username joins the whole name and fits the site's alphabet`() {
        for ((name, expected) in listOf(
            "Åse Nord" to "aasenord",
            "  A\u030Ase\u00A0Nord" to "aasenord",
            "Anne---Lise Nord" to "annelisenord",
            "___ÉvÀ_Ø_Æ_ẞ!!! Nord" to "evaoaessnord",
            "Máría79\tNord" to "maria79nord",
            "Bo Nord" to "bonord",
            "Bo" to "",
            "山田" to "",
            "   " to "",
            "q".repeat(30) to "q".repeat(24),
            "q".repeat(23) + "-last" to "q".repeat(23) + "l",
        )) {
            assertEquals(name, expected, suggestedUsername(name))
        }
    }

    @Test
    fun `only an explicit choice for the displayed version and supported language allows submission`() {
        assertNull(required.approve("en", accepted = false))
        assertNull(required.approve("no", accepted = true))
        for (language in listOf("nb", "nn", "en", "es")) {
            val approval = requireNotNull(required.approve(language, accepted = true))
            assertEquals(language, approval.locale)
            assertEquals(required, approval.terms)
        }
        assertNull(OPEN_REGISTRATION.locale)
    }

    @Test
    fun `fetches requirements anonymously and accepts an older server only with an explicit version field`() =
        runBlocking {
            server.answer = ScriptedAnswer(200, """{"version":null}""")
            assertEquals(ApiResult.Ok(RegistrationTerms(null, false)), api.registrationTerms())
            val fetch = server.requests.single()
            assertEquals("GET", fetch.method)
            assertEquals("/api/auth/terms", fetch.path)
            assertNull(fetch.headers["authorization"])
            server.answer = ScriptedAnswer(200, """{"version":"2026-12-29","altcha_required":true}""")
            assertEquals(ApiResult.Ok(required), api.registrationTerms())
            server.answer = ScriptedAnswer(200, """{"version":null,"altcha_required":true,"username_suggestions":true}""")
            assertEquals(ApiResult.Ok(RegistrationTerms(null, true, usernameSuggestions = true)), api.registrationTerms())
            for (broken in listOf(
                "{}",
                """{"version":1}""",
                """{"version":""}""",
                """{"version":null,"altcha_required":"false"}""",
                """{"version":null,"altcha_required":null}""",
            )) {
                server.answer = ScriptedAnswer(200, broken)
                assertEquals(ApiResult.Unexpected(200), api.registrationTerms())
            }
        }

    @Test
    fun `acceptance without a challenge sends the selected language and version alone`() =
        runBlocking {
            server.answer = ScriptedAnswer(422, sharedText("register-terms.json"))
            assertEquals(ApiResult.Refused("account.error.terms"), submit(required.copy(altchaRequired = false)))
            val body = JSONObject(server.requests.single().body)
            assertEquals("nn", body.getString("terms_locale"))
            assertEquals(required.version, body.getString("terms_version"))
            assertFalse(body.has("altcha"))
        }

    @Test
    fun `the registration fields carry translation keys even when the message is generic`() =
        runBlocking {
            for ((field, key) in listOf("altcha" to "account.error.altcha", "terms_version" to "account.error.terms")) {
                server.answer = ScriptedAnswer(422, """{"message":"invalid","errors":{"$field":["$key"]}}""")
                assertEquals(ApiResult.Refused(key), submit(required.copy(altchaRequired = false)))
            }
        }

    @Test
    fun `each protected submission fetches a new challenge and sends a standard proof`() =
        runBlocking {
            val proofs = mutableSetOf<String>()
            for (counter in listOf(300, 900)) {
                val issued = issue(counter)
                server.respond = { request ->
                    if (request.method == "GET") {
                        ScriptedAnswer(200, issued.toJson())
                    } else {
                        ScriptedAnswer(422, """{"message":"account.error.altcha"}""")
                    }
                }
                assertEquals(ApiResult.Refused("account.error.altcha"), submit(required))
                val body = JSONObject(server.requests.last().body)
                assertEquals("nn", body.getString("terms_locale"))
                val proof = body.getString("altcha")
                assertTrue(proof.length <= 4096 && proofs.add(proof))
                val decoded = JSONObject(Base64.getDecoder().decode(proof).toString(Charsets.UTF_8))
                assertEquals(issued.signature(), decoded.getJSONObject("challenge").getString("signature"))
                assertEquals(counter, decoded.getJSONObject("solution").getInt("counter"))
                val payload = Altcha.parsePayload(proof)
                assertTrue(Altcha.verifySolution(payload.challenge(), payload.solution(), SIGNING, KEY, Altcha.pbkdf2()).verified())
            }
            assertEquals(
                List(2) { listOf("GET /api/auth/altcha", "POST /api/auth/register") }.flatten(),
                server.requests.map { "${it.method} ${it.path}" },
            )
            assertTrue(server.requests.all { it.headers["authorization"] == null })
            assertTrue(server.requests.filter { it.method == "GET" }.all { it.body.isEmpty() })
        }

    @Test
    fun `cancelling an attempt during the check does not send a registration`() =
        runBlocking {
            val requested = CompletableDeferred<Unit>()
            val challenge = issue(900).toJson()
            server.respond = {
                requested.complete(Unit)
                ScriptedAnswer(200, challenge)
            }
            val pending = async { submit(required) }
            withTimeout(5000) { requested.await() }
            pending.cancelAndJoin()
            assertEquals("/api/auth/altcha", server.requests.single().path)
        }

    @Test
    fun `the Maestro fixture accepts only local synthetic accounts and uses the native contract`() =
        runBlocking {
            for ((url, name) in listOf("https://example.test" to "mtrim_1234567890", server.url to "walker")) {
                val refusal = runCatching { RegisterLocalFixture.register(url, name, "sample phrase", "Walker") }.exceptionOrNull()
                assertTrue(refusal is IllegalArgumentException)
            }
            assertTrue(server.requests.isEmpty())
            server.respond = { request ->
                when (request.path) {
                    "/api/auth/terms" -> ScriptedAnswer(200, """{"version":"2026-12-29","altcha_required":true}""")
                    "/api/auth/altcha" -> ScriptedAnswer(200, issue(300, lifetime = 350).toJson())
                    else ->
                        ScriptedAnswer(
                            201,
                            """{"token":"fixture","user":{"id":1,"name":"Walker","username":"walker","email":"walker@example.test"}}""",
                        )
                }
            }
            RegisterLocalFixture.register(server.url, "mtrim_1234567890", "sample phrase", "Walker")
            assertEquals(listOf("/api/auth/terms", "/api/auth/altcha", "/api/auth/register"), server.requests.map { it.path })
            val body = JSONObject(server.requests.last().body)
            assertEquals("nb", body.getString("terms_locale"))
            assertEquals("mtrim_1234567890@example.test", body.getString("email"))
            assertTrue(body.has("altcha"))
        }

    @Test
    fun `checking the candidate and then registering use separate proofs and no credentials on the lookup`() =
        runBlocking {
            server.respond = { request ->
                when (request.path) {
                    "/api/auth/altcha" -> ScriptedAnswer(200, issue(300).toJson())
                    "/api/auth/username" -> ScriptedAnswer(200, """{"username":"aasenord1234"}""")
                    else -> ScriptedAnswer(422, """{"message":"account.error.username_taken"}""")
                }
            }
            assertEquals("aasenord1234", api.availableUsername("aasenord"))
            assertEquals(ApiResult.Refused("account.error.username_taken"), submit(required))
            assertEquals(
                listOf("GET /api/auth/altcha", "POST /api/auth/username", "GET /api/auth/altcha", "POST /api/auth/register"),
                server.requests.map { "${it.method} ${it.path}" },
            )
            val lookup = server.requests[1]
            assertNull(lookup.headers["authorization"])
            assertNull(lookup.headers["cookie"])
            assertEquals("", lookup.query)
            val body = JSONObject(lookup.body)
            assertEquals(setOf("username", "altcha"), body.keys().asSequence().toSet())
            assertEquals("aasenord", body.getString("username"))
            assertTrue(body.getString("altcha") != JSONObject(server.requests.last().body).getString("altcha"))
        }

    @Test
    fun `a username check can only return the candidate or its short numeric alternative`() =
        runBlocking {
            val long = "abcdefghijklmnopqrstuvwx"
            assertEquals(long, checkedUsername(long, long))
            assertEquals("abcdefghijklmnopqrst0123", checkedUsername(long, "abcdefghijklmnopqrst0123"))
            for (wrong in listOf("other", long + "1234", "abcdefghijxxxx", "abcdefghijklmnopqrst1x23", "abcdefghijklmnopqrst123")) {
                assertNull(checkedUsername(long, wrong))
            }
            assertNull(api.availableUsername("Not a Candidate"))
            assertTrue(server.requests.isEmpty())
            server.answer = ScriptedAnswer(429)
            assertNull(api.availableUsername("aasenord"))
            assertEquals("/api/auth/altcha", server.requests.single().path)
        }

    @Test
    fun `a missing or invalid proof never sends the form`() =
        runBlocking {
            val issued = issue(300).toJson()

            fun changed(
                field: String,
                value: Any,
            ): String = JSONObject(issued).apply { getJSONObject("parameters").put(field, value) }.toString()
            for (broken in listOf(
                "{}",
                " ".repeat(4097) + issued,
                changed("algorithm", "SHA-256"),
                changed("cost", 2001),
                changed("cost", "2000"),
                changed("keyLength", 64),
                changed("keySignature", "z".repeat(64)),
                changed("keyPrefix", "00"),
                changed("nonce", "invalid"),
                changed("salt", true),
                changed("expiresAt", now),
                changed("expiresAt", now + 3600),
                changed("memoryCost", 1),
                JSONObject(issued).put("signature", "").toString(),
                issue(299).toJson(),
                issue(901).toJson(),
            )) {
                server.answer = ScriptedAnswer(200, broken)
                assertEquals(ApiResult.Refused("account.error.altcha"), submit(required))
            }
            server.answer = ScriptedAnswer(404)
            assertEquals(ApiResult.Refused("account.error.registration_closed"), submit(required))
            server.answer = ScriptedAnswer(429)
            assertEquals(ApiResult.Throttled, submit(required))
            assertTrue(server.requests.all { it.path == "/api/auth/altcha" })
        }

    private suspend fun submit(terms: RegistrationTerms): ApiResult<Session> =
        api.register("Walker", "walker", "walker@example.test", "sample phrase", "device", requireNotNull(terms.approve("nn", true)))

    private fun issue(
        counter: Int,
        lifetime: Long = 290,
    ) = Altcha.createChallenge(
        Altcha
            .CreateChallengeOptions()
            .algorithm("PBKDF2/SHA-256")
            .cost(2000)
            .keyLength(32)
            .counter(counter)
            .expiresAt(now + lifetime)
            .hmacSignatureSecret(SIGNING)
            .hmacKeySignatureSecret(KEY),
    )

    private companion object {
        const val SIGNING = "local-test-signing"
        const val KEY = "local-test-key"
    }
}
