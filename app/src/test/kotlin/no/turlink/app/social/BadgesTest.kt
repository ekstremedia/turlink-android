package no.turlink.app.social

import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The menu's two counts, read from `GET me`. */
class BadgesTest {
    @Test
    fun `the counts are read and the badge is their sum`() {
        val badges = Badges.of(Reply(200, Wire.me(requests = 2, shared = 3)))
        assertEquals(Badges(2, 3), badges)
        assertEquals(5, badges?.total)
    }

    @Test
    fun `an answer that is not a success or has no badges leaves the screen's counts alone`() {
        assertNull(Badges.of(Reply(0)))
        assertNull(Badges.of(Reply(401, JSONObject().put("message", "api.error.unauthenticated"))))
        assertNull("an older server answers none", Badges.of(Reply(200, JSONObject().put("user", JSONObject()))))
    }

    @Test
    fun `a count that is not a whole number counts for nothing, and one below zero too`() {
        val body = JSONObject().put("badges", JSONObject().put("friend_requests", "many").put("shared_trips", -4))
        assertEquals(Badges(0, 0), Badges.of(Reply(200, body)))
    }
}
