package no.turlink.app.social

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format of [HttpSocialApi] against `docs/app-api.md`: the real verb and path of each call, the bearer token on every one, and
 * the bodies (a username is JSON, never a query, and a share carries only the keys its kind has).
 */
class HttpSocialApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpSocialApi("${server.url}/api/", appVersion = "0.1.0")
    private val uuid = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"

    @After
    fun stopServer() = server.close()

    private fun answer(
        status: Int,
        body: String = "",
    ) {
        server.answer = ScriptedAnswer(status, body)
    }

    private fun sent() = server.requests.single()

    private fun assertCall(
        method: String,
        path: String,
    ) {
        assertEquals(method, sent().method)
        assertEquals(path, sent().path)
        assertEquals("Bearer tok", sent().headers["authorization"])
    }

    @Test
    fun `friends and blocks are plain reads`() =
        runBlocking {
            answer(200, """{ "friendships": [] }""")
            api.friends("tok")
            assertCall("GET", "/api/friends")
            assertEquals("", sent().body)
        }

    @Test
    fun `a blocks list is a read of blocks`() =
        runBlocking {
            answer(200, """{ "blocks": [] }""")
            api.blocks("tok")
            assertCall("GET", "/api/blocks")
        }

    @Test
    fun `asking and blocking send the username in a JSON body and never in the address`() =
        runBlocking {
            answer(201, """{ "friendship": {} }""")
            api.ask("tok", "kari_n")
            assertCall("POST", "/api/friends")
            assertEquals("kari_n", JSONObject(sent().body).getString("username"))
            assertEquals("", sent().query)
            assertTrue(sent().headers["content-type"].orEmpty().startsWith("application/json"))
            server.requests.clear()
            api.block("tok", "troll")
            assertCall("POST", "/api/blocks")
            assertEquals("troll", JSONObject(sent().body).getString("username"))
            assertEquals("", sent().query)
        }

    @Test
    fun `accepting, ending a friendship and unblocking are the contract's verbs`() =
        runBlocking {
            answer(200, """{}""")
            api.accept("tok", 12)
            assertCall("POST", "/api/friends/12/accept")
            server.requests.clear()
            answer(204)
            api.endFriendship("tok", 12)
            assertCall("DELETE", "/api/friends/12")
            server.requests.clear()
            api.unblock("tok", 3)
            assertCall("DELETE", "/api/blocks/3")
        }

    @Test
    fun `me is read for the defaults and the badges`() =
        runBlocking {
            answer(200, """{ "user": {} }""")
            api.me("tok")
            assertCall("GET", "/api/me")
        }

    @Test
    fun `a trip's shares are listed, changed and withdrawn on the trip's own path`() =
        runBlocking {
            answer(200, """{ "shares": [] }""")
            api.shares("tok", uuid)
            assertCall("GET", "/api/trips/$uuid/shares")
            server.requests.clear()
            answer(200, """{ "share": {} }""")
            api.changeShare("tok", uuid, "ShareId1", hideEndsM = 500, gpx = true)
            assertCall("PATCH", "/api/trips/$uuid/shares/ShareId1")
            val patch = JSONObject(sent().body)
            assertEquals(500, patch.getInt("hide_ends_m"))
            assertEquals(true, patch.getBoolean("gpx"))
            assertFalse("the expiry is left alone", patch.has("expires_in_days"))
            server.requests.clear()
            answer(204)
            api.withdrawShare("tok", uuid, "ShareId1")
            assertCall("DELETE", "/api/trips/$uuid/shares/ShareId1")
        }

    @Test
    fun `an id that is not one is never put in a path, so it cannot walk out of the trip's`() =
        runBlocking {
            listOf("../../friends/1", "..", ".", "a/b", "", "a b", "x".repeat(65), "%2e%2e").forEach {
                assertEquals(it, 404, api.withdrawShare("tok", uuid, it).status)
                assertEquals(it, 404, api.changeShare("tok", uuid, it, 0, false).status)
            }
            assertEquals(404, api.shares("tok", "../x").status)
            assertEquals(404, api.makeShare("tok", "..", ShareRequest.AllFriends(0, false)).status)
            assertEquals(404, api.viewCode("tok", "a/b").status)
            assertEquals("nothing was sent", emptyList<Any>(), server.requests.toList())
        }

    @Test
    fun `a link carries its expiry, null for never, and nothing a friend share has`() =
        runBlocking {
            answer(201, """{ "shares": [] }""")
            api.makeShare("tok", uuid, ShareRequest.Link(hideEndsM = 200, gpx = false, expiresInDays = 30))
            assertCall("POST", "/api/trips/$uuid/shares")
            val link = JSONObject(sent().body)
            assertEquals("link", link.getString("kind"))
            assertEquals(200, link.getInt("hide_ends_m"))
            assertEquals(30, link.getInt("expires_in_days"))
            assertFalse(link.has("friends"))
            server.requests.clear()
            api.makeShare("tok", uuid, ShareRequest.Link(0, true, null))
            val never = JSONObject(sent().body)
            assertTrue("never is an explicit null, not a missing key that would mean the account's default", never.has("expires_in_days"))
            assertTrue(never.isNull("expires_in_days"))
        }

    @Test
    fun `a share for friends names the friendships, and for every friend names none and has no expiry`() =
        runBlocking {
            answer(201, """{ "shares": [] }""")
            api.makeShare("tok", uuid, ShareRequest.Friends(listOf(12, 15), 200, false))
            val some = JSONObject(sent().body)
            assertEquals("friend", some.getString("kind"))
            assertEquals(listOf(12, 15), (0 until some.getJSONArray("friends").length()).map { some.getJSONArray("friends").getInt(it) })
            assertFalse(some.has("expires_in_days"))
            server.requests.clear()
            api.makeShare("tok", uuid, ShareRequest.AllFriends(500, true))
            val every = JSONObject(sent().body)
            assertEquals("all_friends", every.getString("kind"))
            assertFalse(every.has("friends"))
            assertFalse(every.has("expires_in_days"))
            assertEquals(true, every.getBoolean("gpx"))
        }

    @Test
    fun `the view code is a post with no body to the trip's own path`() =
        runBlocking {
            answer(201, """{ "code": "x" }""")
            api.viewCode("tok", uuid)
            assertCall("POST", "/api/trips/$uuid/view")
            assertEquals("", sent().body)
        }

    @Test
    fun `recent activity is read newest first, older with before, and marked by its number`() =
        runBlocking {
            answer(200, """{ "items": [], "next": null }""")
            api.activity("tok", null)
            assertCall("GET", "/api/activity")
            assertEquals("", sent().query)
            server.requests.clear()
            assertEquals(200, api.activity("tok", 41).status)
            assertCall("GET", "/api/activity")
            assertEquals("before=41", sent().query)
            server.requests.clear()
            answer(204)
            assertEquals(204, api.readActivity("tok", 9_000_000_000).status)
            assertCall("POST", "/api/activity/9000000000/read")
            assertEquals("", sent().body)
        }

    @Test
    fun `an answer of activity past the bound is dropped unread`() =
        runBlocking {
            answer(200, """{ "items": [], "next": null, "filler": "${"x".repeat(70_000)}" }""")
            val reply = api.activity("tok", null)
            assertEquals(200, reply.status)
            assertEquals(null, reply.body)
            assertEquals(null, ActivityJson.page(reply))
        }

    @Test
    fun `a refusal and a lost network are answers, not exceptions`() =
        runBlocking {
            answer(422, """{ "message": "api.error.friend_unavailable", "errors": { "username": ["api.error.friend_unavailable"] } }""")
            val refused = api.ask("tok", "x")
            assertEquals(422, refused.status)
            assertEquals("api.error.friend_unavailable", refused.body?.getString("message"))
            server.close()
            assertEquals(0, api.friends("tok").status)
        }
}
