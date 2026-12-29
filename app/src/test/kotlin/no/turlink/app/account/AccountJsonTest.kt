package no.turlink.app.account

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The reader is strict by itself: a field of the wrong type is "not what the contract says", on the
 * device as on the JVM. Android's own `getString` turns `null` into the text "null" and a number into
 * text, and `getInt` turns `"7"` into 7; a user called "null" must never come from that.
 */
class AccountJsonTest {
    private fun user(
        id: String = "42",
        name: String = "\"Mari\"",
    ) = JSONObject("""{"id":$id,"name":$name,"username":"mariberg","email":"mari@example.com"}""")

    private fun settings(
        hideEnds: String = "200",
        gpx: String = "false",
        days: String = "30",
        friends: String = "true",
    ) = JSONObject(
        """{"share_hide_ends_m":$hideEnds,"share_gpx":$gpx,"share_link_days":$days,"accept_friend_requests":$friends}""",
    )

    @Test
    fun `reads a user as the contract writes it`() {
        assertEquals(AccountUser(42, "Mari", "mariberg", "mari@example.com"), AccountJson.user(user()))
    }

    @Test
    fun `refuses a user whose fields are not of the right type`() {
        listOf(
            user(id = "\"42\""),
            user(id = "4.2"),
            user(id = "null"),
            user(name = "null"),
            user(name = "7"),
            user(name = "true"),
            user(name = "[\"Mari\"]"),
        ).forEach { json -> assertThrows(json.toString(), JSONException::class.java) { AccountJson.user(json) } }
    }

    @Test
    fun `refuses a login whose token is not text`() {
        val withToken = { token: String -> JSONObject("""{"token":$token,"user":${user()}}""") }

        assertEquals("tl_abc", AccountJson.session(withToken("\"tl_abc\"")).token)
        listOf("42", "null", "true", "\"\"", "\"  \"").forEach { token ->
            assertThrows(token, JSONException::class.java) { AccountJson.session(withToken(token)) }
        }
    }

    @Test
    fun `reads the settings as the contract writes them`() {
        assertEquals(AccountSettings(200, false, LinkLifetime.Days(30), true), AccountJson.settings(settings()))
        assertEquals(LinkLifetime.Never, AccountJson.settings(settings(days = "null")).linkLifetime)
        assertEquals(
            LinkLifetime.Never,
            AccountJson.settings(JSONObject("""{"share_hide_ends_m":0,"share_gpx":true,"accept_friend_requests":false}""")).linkLifetime,
        )
    }

    @Test
    fun `refuses settings that are text, fractions or the wrong kind`() {
        listOf(
            settings(hideEnds = "\"200\""),
            settings(hideEnds = "200.5"),
            settings(hideEnds = "null"),
            settings(hideEnds = "99999999999"),
            settings(gpx = "\"true\""),
            settings(gpx = "1"),
            settings(gpx = "null"),
            settings(days = "\"30\""),
            settings(days = "30.5"),
            settings(days = "true"),
            settings(friends = "\"false\""),
            settings().put("height_cm", "173"),
            settings().put("height_cm", 172.5),
            settings().put("height_cm", 300),
            settings().put("weight_kg", "72.5"),
            settings().put("weight_kg", 72.55),
            settings().put("weight_kg", 501),
        ).forEach { json -> assertThrows(json.toString(), JSONException::class.java) { AccountJson.settings(json) } }
    }

    @Test
    fun `a passkey's name must be text, and a date that cannot be read is no date`() {
        val passkey = { name: String, created: String ->
            JSONObject("""{"id":7,"name":$name,"created_at":$created,"last_used_at":null}""")
        }

        assertEquals("Laptop", AccountJson.passkey(passkey("\"Laptop\"", "\"2026-12-17T13:05:00+00:00\"")).name)
        assertThrows(JSONException::class.java) { AccountJson.passkey(passkey("null", "\"2026-12-17T13:05:00Z\"")) }
        assertThrows(JSONException::class.java) { AccountJson.passkey(passkey("5", "\"2026-12-17T13:05:00Z\"")) }
        // A date that is a number or text that is not a date costs the line its date, not the list.
        assertNull(AccountJson.passkey(passkey("\"Laptop\"", "12345")).createdAt)
        assertNull(AccountJson.passkey(passkey("\"Laptop\"", "\"yesterday\"")).createdAt)
    }

    @Test
    fun `a ceremony needs its id as text and its options as an object`() {
        assertThrows(JSONException::class.java) { AccountJson.ceremony(JSONObject("""{"ceremony":5,"publicKey":{}}""")) }
        assertThrows(JSONException::class.java) { AccountJson.ceremony(JSONObject("""{"ceremony":"c","publicKey":"x"}""")) }
        assertEquals("c", AccountJson.ceremony(JSONObject("""{"ceremony":"c","publicKey":{"a":1}}""")).id)
    }
}
