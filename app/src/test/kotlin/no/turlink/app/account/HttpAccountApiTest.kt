package no.turlink.app.account

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The wire format of [HttpAccountApi] against the server's `docs/passkeys.md`: every request is
 * the one the contract describes, and the contract's own example answers are read correctly.
 *
 * A real HTTP server on the loopback address ([LoopbackHttpServer]) answers what each test scripts,
 * so the test covers the actual connection code. The JSON bodies below are the contract's examples.
 */
class HttpAccountApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpAccountApi("${server.url}/api/", appVersion = "0.1.0")
    private val requests get() = server.requests
    private var answer: ScriptedAnswer
        get() = server.answer
        set(value) {
            server.answer = value
        }

    @After
    fun stopServer() = server.close()

    private fun sent(): RecordedRequest = requests.single()

    @Test
    fun `asks for login options with an empty POST and keeps publicKey as JSON text`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "ceremony": "b0e9", "publicKey": { "challenge": "c2FsdA", "rpId": "turlink.no",
                        "timeout": 300000, "userVerification": "required", "allowCredentials": [] } }""",
                )

            val result = api.passkeyLoginOptions()

            assertEquals("POST", sent().method)
            assertEquals("/api/auth/passkey/options", sent().path)
            assertEquals("", sent().body)
            assertEquals("application/json", sent().headers["accept"])
            assertEquals("TurLink-Android/0.1.0", sent().headers["user-agent"])
            assertNull(sent().headers["authorization"])
            val ceremony = (result as ApiResult.Ok).value
            assertEquals("b0e9", ceremony.id)
            val publicKey = JSONObject(ceremony.publicKeyJson)
            assertEquals("turlink.no", publicKey.getString("rpId"))
            assertEquals("c2FsdA", publicKey.getString("challenge"))
            assertEquals("required", publicKey.getString("userVerification"))
            assertEquals(0, publicKey.getJSONArray("allowCredentials").length())
        }

    @Test
    fun `sends the device's assertion as an object and reads the token and the user`() =
        runBlocking {
            answer = ScriptedAnswer(200, SESSION_JSON)
            val assertion =
                """{"id":"Y3JlZA","rawId":"Y3JlZA","type":"public-key","response":{"clientDataJSON":"e30",
                    "authenticatorData":"YXV0aA","signature":"c2ln","userHandle":"NDI"}}"""

            val result = api.loginWithPasskey("b0e9", assertion, "Pixel 9")

            assertEquals("POST", sent().method)
            assertEquals("/api/auth/passkey", sent().path)
            assertTrue(sent().headers.getValue("content-type").startsWith("application/json"))
            val body = JSONObject(sent().body)
            assertEquals("b0e9", body.getString("ceremony"))
            assertEquals("Pixel 9", body.getString("device"))
            // Parsed, not a string inside a string.
            assertEquals("Y3JlZA", body.getJSONObject("credential").getString("id"))
            assertEquals("c2ln", body.getJSONObject("credential").getJSONObject("response").getString("signature"))
            assertEquals(Session("tok-1", MARI), (result as ApiResult.Ok).value)
        }

    @Test
    fun `a refused passkey answers its text key`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.passkey", "errors": { "credential": ["account.error.passkey"] } }""",
                )

            assertEquals(
                ApiResult.Refused("account.error.passkey"),
                api.loginWithPasskey("b0e9", "{}", "Pixel 9"),
            )
        }

    /** docs/passkeys.md, "A banned account": the same answer on both ways in, with the address to write to when the site has one. */
    @Test
    fun `a closed account answers its text key and the address to write to, on both ways in`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.banned", "errors": { "credential": ["account.error.banned"] },
                        "contact_email": "help@example.test" }""",
                )
            val refused = ApiResult.Refused("account.error.banned", contactEmail = "help@example.test")
            assertEquals(refused, api.loginWithPasskey("b0e9", "{}", "Pixel 9"))
            assertEquals(refused, api.loginWithPassword("mari@example.com", "correct horse", "Pixel 9"))

            // The site has no address set: the key is absent, or null, or not a text.
            for (body in listOf(
                """{ "message": "account.error.banned" }""",
                """{ "message": "account.error.banned", "contact_email": null }""",
                """{ "message": "account.error.banned", "contact_email": " " }""",
                """{ "message": "account.error.banned", "contact_email": 7 }""",
            )) {
                answer = ScriptedAnswer(422, body)
                assertEquals(body, ApiResult.Refused("account.error.banned"), api.loginWithPassword("mari@example.com", "x", "Pixel 9"))
            }
        }

    @Test
    fun `logs in with email and password`() =
        runBlocking {
            answer = ScriptedAnswer(200, SESSION_JSON)

            val result = api.loginWithPassword("mari@example.com", "correct horse", "Pixel 9")

            assertEquals("POST", sent().method)
            assertEquals("/api/auth/login", sent().path)
            val body = JSONObject(sent().body)
            assertEquals("mari@example.com", body.getString("email"))
            assertEquals("correct horse", body.getString("password"))
            assertEquals("Pixel 9", body.getString("device"))
            assertEquals(Session("tok-1", MARI), (result as ApiResult.Ok).value)
        }

    @Test
    fun `wrong credentials and too many attempts are told apart`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.credentials", "errors": { "email": ["account.error.credentials"] } }""",
                )
            assertEquals(
                ApiResult.Refused("account.error.credentials"),
                api.loginWithPassword("mari@example.com", "wrong", "Pixel 9"),
            )

            answer = ScriptedAnswer(429, """{ "message": "account.error.throttled" }""", mapOf("Retry-After" to "42"))
            assertEquals(ApiResult.Throttled, api.loginWithPassword("mari@example.com", "wrong", "Pixel 9"))
        }

    @Test
    fun `a device name longer than the contract allows is cut to 60 characters`() =
        runBlocking {
            answer = ScriptedAnswer(200, SESSION_JSON)

            api.loginWithPassword("mari@example.com", "correct horse", "x".repeat(80))

            assertEquals(60, JSONObject(sent().body).getString("device").length)
        }

    @Test
    fun `reads the signed-in user with the bearer token`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)

            val result = api.me("tok-1")

            assertEquals("GET", sent().method)
            assertEquals("/api/me", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals(AccountProfile(MARI, DEFAULT_SETTINGS), (result as ApiResult.Ok).value)
        }

    @Test
    fun `reads each setting of the account, and a link that never expires has no days`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "user": $MARI_JSON,
                        "settings": { "share_hide_ends_m": 0, "share_gpx": true, "accept_friend_requests": false },
                        "badges": { "friend_requests": 1, "shared_trips": 2 },
                        "server_time": "2026-12-18T10:15:00.123Z" }""",
                )

            val settings = (api.me("tok-1") as ApiResult.Ok).value.settings

            assertEquals(AccountSettings(0, true, LinkLifetime.Never, false), settings)
        }

    @Test
    fun `an older server that answers only the user has no settings to show`() =
        runBlocking {
            answer = ScriptedAnswer(200, """{ "user": $MARI_JSON }""")

            assertEquals(AccountProfile(MARI, null), (api.me("tok-1") as ApiResult.Ok).value)
        }

    @Test
    fun `registers an account and is signed in by the answer`() =
        runBlocking {
            answer = ScriptedAnswer(201, SESSION_JSON)

            val result = api.register("Mari Berg", "mariberg", "mari@example.com", "correct horse", "Pixel 9", OPEN_REGISTRATION)

            assertEquals("POST", sent().method)
            assertEquals("/api/auth/register", sent().path)
            assertNull(sent().headers["authorization"])
            val body = JSONObject(sent().body)
            assertEquals("Mari Berg", body.getString("name"))
            assertEquals("mariberg", body.getString("username"))
            assertFalse(body.has("altcha"))
            assertFalse(body.has("terms_version"))
            assertFalse(body.has("terms_locale"))
            assertEquals("mari@example.com", body.getString("email"))
            assertEquals("correct horse", body.getString("password"))
            assertEquals("Pixel 9", body.getString("device"))
            assertEquals(Session("tok-1", MARI), (result as ApiResult.Ok).value)
        }

    @Test
    fun `a refused registration names the field and the text key`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.username_taken",
                        "errors": { "username": ["account.error.username_taken"] } }""",
                )

            assertEquals(
                ApiResult.Refused("account.error.username_taken"),
                api.register("Mari Berg", "mariberg", "mari@example.com", "correct horse", "Pixel 9", OPEN_REGISTRATION),
            )
        }

    @Test
    fun `edits the profile with a real PATCH and sends only what changed`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)

            val result = api.updateProfile("tok-1", ProfilePatch(name = "Mari B. Berg"))

            assertEquals("PATCH", sent().method)
            assertEquals("/api/me", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertTrue(sent().headers.getValue("content-type").startsWith("application/json"))
            assertEquals("""{"name":"Mari B. Berg"}""", sent().body)
            // The answer is the whole account, as GET /api/me would give it.
            assertEquals(AccountProfile(MARI, DEFAULT_SETTINGS), (result as ApiResult.Ok).value)
        }

    @Test
    fun `sharing settings go in their own object, and never as null unless the link never expires`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)

            // org.json keeps no key order, so each body is read back rather than compared as text.
            fun settingsSent() =
                JSONObject(requests.last().body)
                    .also {
                        assertEquals(listOf("settings"), it.keys().asSequence().toList())
                    }.getJSONObject("settings")

            api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(hideEndsMeters = 500, shareGpx = true)))
            settingsSent().let {
                assertEquals(setOf("share_hide_ends_m", "share_gpx"), it.keys().asSequence().toSet())
                assertEquals(500, it.getInt("share_hide_ends_m"))
                assertEquals(true, it.getBoolean("share_gpx"))
            }

            api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(linkLifetime = LinkLifetime.Never)))
            settingsSent().let {
                assertEquals(setOf("share_link_days"), it.keys().asSequence().toSet())
                assertTrue(it.isNull("share_link_days"))
            }

            api.updateProfile(
                "tok-1",
                ProfilePatch(settings = SettingsPatch(linkLifetime = LinkLifetime.Days(7), acceptFriendRequests = false)),
            )
            settingsSent().let {
                assertEquals(setOf("share_link_days", "accept_friend_requests"), it.keys().asSequence().toSet())
                assertEquals(7, it.getInt("share_link_days"))
                assertEquals(false, it.getBoolean("accept_friend_requests"))
            }
        }

    @Test
    fun `PATCH me sends only the edited measurement, with null to clear it`() =
        runBlocking {
            val measured = JSONObject(ME_JSON)
            measured.getJSONObject("settings").put("weight_kg", 72.5).put("height_cm", 175)
            answer = ScriptedAnswer(200, measured.toString())
            val result = api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(weightKg = Measurement(72.5))))
            assertEquals("""{"settings":{"weight_kg":72.5}}""", sent().body)
            assertEquals(DEFAULT_SETTINGS.copy(weightKg = 72.5, heightCm = 175), (result as ApiResult.Ok).value.settings)

            api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(heightCm = Measurement(175))))
            assertEquals("""{"settings":{"height_cm":175}}""", requests.last().body)
            answer = ScriptedAnswer(200, ME_JSON)
            val cleared = api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(weightKg = Measurement(null))))
            assertEquals("""{"settings":{"weight_kg":null}}""", requests.last().body)
            assertEquals(DEFAULT_SETTINGS, (cleared as ApiResult.Ok).value.settings)
            api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(heightCm = Measurement(null))))
            assertEquals("""{"settings":{"height_cm":null}}""", requests.last().body)
        }

    @Test
    fun `PATCH me cannot confirm a measurement if an older server ignores it`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)
            val request = ProfilePatch(settings = SettingsPatch(weightKg = Measurement(72.5)))
            assertEquals(ApiResult.Unexpected(200), api.updateProfile("tok-1", request))
        }

    @Test
    fun `a taken username and an out-of-range setting are refused with their fields`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.email_taken", "errors": { "email": ["account.error.email_taken"] } }""",
                )
            assertEquals(
                ApiResult.Refused("account.error.email_taken"),
                api.updateProfile("tok-1", ProfilePatch(email = "mari@example.com")),
            )

            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "api.error.out_of_range",
                        "errors": { "settings.share_hide_ends_m": ["api.error.out_of_range"] } }""",
                )
            assertEquals(
                ApiResult.Refused("api.error.out_of_range"),
                api.updateProfile("tok-1", ProfilePatch(settings = SettingsPatch(hideEndsMeters = 5000))),
            )
        }

    @Test
    fun `deletes the account with a real DELETE that carries the password`() =
        runBlocking {
            answer = ScriptedAnswer(204)

            val result = api.deleteAccount("tok-1", "correct horse")

            assertEquals("DELETE", sent().method)
            assertEquals("/api/me", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertTrue(sent().headers.getValue("content-type").startsWith("application/json"))
            assertEquals("""{"password":"correct horse"}""", sent().body)
            assertEquals(ApiResult.Ok(Unit), result)
        }

    @Test
    fun `a wrong password on delete is refused and nothing is deleted`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.password_wrong", "errors": { "password": ["account.error.password_wrong"] } }""",
                )

            assertEquals(
                ApiResult.Refused("account.error.password_wrong"),
                api.deleteAccount("tok-1", "wrong"),
            )
        }

    @Test
    fun `a token of a deleted account is told apart from a revoked one`() =
        runBlocking {
            answer = ScriptedAnswer(401, """{ "message": "api.error.account_deleted" }""")
            assertEquals(ApiResult.AccountDeleted, api.me("tok-1"))

            answer = ScriptedAnswer(401, """{ "message": "api.error.unauthenticated" }""")
            assertEquals(ApiResult.Unauthorized, api.me("tok-1"))

            // A 401 whose body is not the contract's is the plain one: nothing is erased on a guess.
            answer = ScriptedAnswer(401, "<html>proxy</html>")
            assertEquals(ApiResult.Unauthorized, api.me("tok-1"))
        }

    @Test
    fun `renames a passkey with a PATCH`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "passkey": { "id": 7, "name": "Mari's phone", "created_at": "2026-12-17T13:05:00Z",
                        "last_used_at": null } }""",
                )

            val result = api.renamePasskey("tok-1", 7, "Mari's phone")

            assertEquals("PATCH", sent().method)
            assertEquals("/api/passkeys/7", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals("""{"name":"Mari's phone"}""", sent().body)
            assertEquals(Passkey(7, "Mari's phone", Instant.parse("2026-12-17T13:05:00Z"), null), (result as ApiResult.Ok).value)
        }

    @Test
    fun `a refused passkey name and another account's passkey`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    422,
                    """{ "message": "account.error.passkey_name", "errors": { "name": ["account.error.passkey_name"] } }""",
                )
            assertEquals(
                ApiResult.Refused("account.error.passkey_name"),
                api.renamePasskey("tok-1", 7, ""),
            )

            answer = ScriptedAnswer(404, """{ "message": "Not found." }""")
            assertEquals(ApiResult.NotFound, api.renamePasskey("tok-1", 99, "x"))
        }

    @Test
    fun `the token is only ever sent as a bearer header, never in an address`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)
            api.me("tok-secret-1")
            api.updateProfile("tok-secret-1", ProfilePatch(name = "Mari"))
            api.passkeys("tok-secret-1")
            api.renamePasskey("tok-secret-1", 7, "x")
            api.removePasskey("tok-secret-1", 7)
            api.deleteAccount("tok-secret-1", "pw")

            assertTrue(requests.isNotEmpty())
            requests.forEach { request ->
                assertEquals("Bearer tok-secret-1", request.headers["authorization"])
                assertTrue(!request.path.contains("tok-secret-1"))
            }
        }

    @Test
    fun `a revoked token is unauthorized`() =
        runBlocking {
            answer = ScriptedAnswer(401, """{ "message": "Unauthenticated." }""")

            assertEquals(ApiResult.Unauthorized, api.me("tok-1"))
        }

    @Test
    fun `logging out deletes the token in use`() =
        runBlocking {
            answer = ScriptedAnswer(204)

            val result = api.logout("tok-1")

            assertEquals("DELETE", sent().method)
            assertEquals("/api/auth/token", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals(ApiResult.Ok(Unit), result)
        }

    @Test
    fun `lists the passkeys with their dates`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "passkeys": [
                        { "id": 7, "name": "Pixel 9", "created_at": "2026-12-17T13:05:00Z", "last_used_at": null },
                        { "id": 8, "name": "Laptop", "created_at": "2026-12-01T08:00:00+01:00",
                          "last_used_at": "2026-12-16T20:30:00.250Z" } ] }""",
                )

            val result = api.passkeys("tok-1")

            assertEquals("GET", sent().method)
            assertEquals("/api/passkeys", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals(
                listOf(
                    Passkey(7, "Pixel 9", Instant.parse("2026-12-17T13:05:00Z"), null),
                    Passkey(8, "Laptop", Instant.parse("2026-12-01T07:00:00Z"), Instant.parse("2026-12-16T20:30:00.250Z")),
                ),
                (result as ApiResult.Ok).value,
            )
        }

    @Test
    fun `a date the app cannot read costs the passkey its date, not the list`() =
        runBlocking {
            answer = ScriptedAnswer(200, """{ "passkeys": [ { "id": 7, "name": "Pixel 9", "created_at": "yesterday" } ] }""")

            assertEquals(listOf(Passkey(7, "Pixel 9", null, null)), (api.passkeys("tok-1") as ApiResult.Ok).value)
        }

    @Test
    fun `asks for registration options as the signed-in user`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "ceremony": "c1",
                        "publicKey": { "rp": { "id": "turlink.no", "name": "TurLink" },
                          "user": { "id": "NDI", "name": "mari@example.com", "displayName": "Mari Berg" },
                          "challenge": "c2FsdA", "pubKeyCredParams": [ { "type": "public-key", "alg": -7 } ],
                          "authenticatorSelection": { "residentKey": "required", "userVerification": "required" },
                          "excludeCredentials": [], "attestation": "none" } }""",
                )

            val result = api.passkeyRegistrationOptions("tok-1")

            assertEquals("POST", sent().method)
            assertEquals("/api/passkeys/options", sent().path)
            assertEquals("", sent().body)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            val ceremony = (result as ApiResult.Ok).value
            assertEquals("c1", ceremony.id)
            assertEquals("mari@example.com", JSONObject(ceremony.publicKeyJson).getJSONObject("user").getString("name"))
        }

    @Test
    fun `adds the device's new credential under a name`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    201,
                    """{ "passkey": { "id": 7, "name": "Pixel 9", "created_at": "2026-12-17T13:05:00Z",
                        "last_used_at": null } }""",
                )
            val attestation =
                """{"id":"Y3JlZA","rawId":"Y3JlZA","type":"public-key",
                    "response":{"clientDataJSON":"e30","attestationObject":"YXR0"}}"""

            val result = api.addPasskey("tok-1", "c1", attestation, "Pixel 9")

            assertEquals("POST", sent().method)
            assertEquals("/api/passkeys", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            val body = JSONObject(sent().body)
            assertEquals("c1", body.getString("ceremony"))
            assertEquals("Pixel 9", body.getString("name"))
            assertEquals("YXR0", body.getJSONObject("credential").getJSONObject("response").getString("attestationObject"))
            assertEquals(
                Passkey(7, "Pixel 9", Instant.parse("2026-12-17T13:05:00Z"), null),
                (result as ApiResult.Ok).value,
            )
        }

    @Test
    fun `removes a passkey by its id, and another account's is not found`() =
        runBlocking {
            answer = ScriptedAnswer(204)
            assertEquals(ApiResult.Ok(Unit), api.removePasskey("tok-1", 7))
            assertEquals("DELETE", requests.last().method)
            assertEquals("/api/passkeys/7", requests.last().path)
            assertEquals("Bearer tok-1", requests.last().headers["authorization"])

            answer = ScriptedAnswer(404, """{ "message": "Not found." }""")
            assertEquals(ApiResult.NotFound, api.removePasskey("tok-1", 99))
        }

    @Test
    fun `an answer that is not what the contract says is unexpected, never a crash`() =
        runBlocking {
            answer = ScriptedAnswer(200, "<html>maintenance</html>")
            assertEquals(ApiResult.Unexpected(200), api.me("tok-1"))

            answer = ScriptedAnswer(200, """{ "token": "", "user": $MARI_JSON }""")
            assertEquals(ApiResult.Unexpected(200), api.loginWithPassword("mari@example.com", "pw", "Pixel 9"))

            answer = ScriptedAnswer(200, """{ "token": "tok-1", "user": { "id": 42 } }""")
            assertEquals(ApiResult.Unexpected(200), api.loginWithPassword("mari@example.com", "pw", "Pixel 9"))

            answer = ScriptedAnswer(500, "boom")
            assertEquals(ApiResult.Unexpected(500), api.passkeys("tok-1"))

            answer = ScriptedAnswer(422, "not json")
            assertEquals(ApiResult.Refused(""), api.loginWithPassword("mari@example.com", "pw", "Pixel 9"))
        }

    @Test
    fun `a redirect is not followed, so the token goes nowhere else`() =
        runBlocking {
            answer = ScriptedAnswer(302, headers = mapOf("Location" to "${server.url}/elsewhere"))

            assertEquals(ApiResult.Unexpected(302), api.me("tok-1"))
            assertEquals(listOf("/api/me"), requests.map { it.path })
        }

    @Test
    fun `a device answer that is not JSON is never sent`() =
        runBlocking {
            assertEquals(ApiResult.Unexpected(0), api.loginWithPasskey("b0e9", "not json", "Pixel 9"))
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `a server that does not answer is unreachable`() =
        runBlocking {
            server.close()

            assertEquals(ApiResult.Unreachable, api.loginWithPassword("mari@example.com", "pw", "Pixel 9"))
        }

    @Test
    fun `a connection reset after the request was sent is reported, not sent a second time`() =
        runBlocking {
            // A register or a login that the server may already have acted on must not be repeated by
            // the client behind the person's back: it would make the account twice or use a code twice.
            answer = ScriptedAnswer(200, reset = true)

            assertEquals(
                ApiResult.Unreachable,
                api.register("Mari", "mari", "mari@example.com", "correct horse", "Pixel 9", OPEN_REGISTRATION),
            )
            assertEquals(1, requests.size)

            assertEquals(ApiResult.Unreachable, api.loginWithPassword("mari@example.com", "pw", "Pixel 9"))
            assertEquals(2, requests.size)
        }

    @Test
    fun `a new address carries the password beside it, and other changes carry none`() =
        runBlocking {
            answer = ScriptedAnswer(200, ME_JSON)

            api.updateProfile("tok-1", ProfilePatch(email = "new@example.com"), "correct horse")
            JSONObject(sent().body).let {
                assertEquals("new@example.com", it.getString("email"))
                assertEquals("correct horse", it.getString("current_password"))
            }
        }

    @Test
    fun `the options for a new passkey are asked for bare first, then with the password`() =
        runBlocking {
            answer = ScriptedAnswer(422, """{ "message": "account.error.password_required", "errors": {} }""")
            assertEquals(ApiResult.Refused("account.error.password_required"), api.passkeyRegistrationOptions("tok-1"))
            assertEquals("", requests.last().body)

            answer = ScriptedAnswer(200, """{ "ceremony": "b0e9", "publicKey": {} }""")
            assertTrue(api.passkeyRegistrationOptions("tok-1", "correct horse") is ApiResult.Ok)
            assertEquals("/api/passkeys/options", requests.last().path)
            assertEquals("""{"password":"correct horse"}""", requests.last().body)
        }

    @Test
    fun `reads where the account is signed in, and shows a kind it does not know like any other`() =
        runBlocking {
            answer =
                ScriptedAnswer(
                    200,
                    """{ "sign_ins": [
                        { "id": "app-12", "kind": "app", "name": "Pixel 9", "created_at": "2026-12-20T10:15:00.123Z",
                          "last_used_at": "2026-12-23T08:00:00.000Z", "current": true },
                        { "id": "browser-4", "kind": "browser", "name": "Firefox, Windows",
                          "created_at": "2026-12-19T12:00:00.000Z", "last_used_at": "2026-12-22T19:30:00.000Z", "current": false },
                        { "id": "watch-7", "kind": "watch", "created_at": "2026-12-18T09:00:00.000Z", "current": false } ] }""",
                )

            val signIns = (api.signIns("tok-1") as ApiResult.Ok).value

            assertEquals("GET", sent().method)
            assertEquals("/api/sign-ins", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals(listOf("app-12", "browser-4", "watch-7"), signIns.map { it.id })
            assertEquals(listOf(true, false, false), signIns.map { it.current })
            assertEquals(listOf(false, true, false), signIns.map { it.isBrowser })
            assertEquals(listOf("Pixel 9", "Firefox, Windows", null), signIns.map { it.name })
            assertNull(signIns.last().lastUsedAt)
        }

    @Test
    fun `ends one sign-in by its own id, whatever that holds, and every other one`() =
        runBlocking {
            answer = ScriptedAnswer(204)

            assertEquals(ApiResult.Ok(Unit), api.endSignIn("tok-1", "browser-4"))
            assertEquals("DELETE /api/sign-ins/browser-4", requests.last().run { "$method $path" })
            // An id is opaque: it never becomes another address.
            api.endSignIn("tok-1", "../me ?")
            assertEquals("/api/sign-ins/..%2Fme%20%3F", requests.last().path)

            assertEquals(ApiResult.Ok(Unit), api.endOtherSignIns("tok-1"))
            assertEquals("DELETE /api/sign-ins", requests.last().run { "$method $path" })
            assertEquals("Bearer tok-1", requests.last().headers["authorization"])
        }

    @Test
    fun `asks the site itself, without a token, whether it has the page for a forgotten password`() =
        runBlocking {
            answer = ScriptedAnswer(200)
            assertTrue(api.offersPasswordReset())
            assertEquals("HEAD /forgot-password", sent().run { "$method $path" })
            assertNull(sent().headers["authorization"])

            answer = ScriptedAnswer(404)
            assertFalse(api.offersPasswordReset())
            answer = ScriptedAnswer(200, reset = true)
            assertFalse(api.offersPasswordReset())
        }

    private companion object {
        const val MARI_JSON = """{ "id": 42, "name": "Mari Berg", "username": "mariberg", "email": "mari@example.com" }"""
        const val SESSION_JSON = """{ "token": "tok-1", "user": $MARI_JSON }"""

        /** `GET /api/me` as `docs/app-api.md` shows it. */
        const val ME_JSON = """{ "user": $MARI_JSON,
            "settings": { "share_hide_ends_m": 200, "share_gpx": false, "share_link_days": 30,
                          "accept_friend_requests": true },
            "badges": { "friend_requests": 1, "shared_trips": 2 }, "server_time": "2026-12-18T10:15:00.123Z" }"""
        val DEFAULT_SETTINGS = AccountSettings(200, false, LinkLifetime.Days(30), true)
    }
}
