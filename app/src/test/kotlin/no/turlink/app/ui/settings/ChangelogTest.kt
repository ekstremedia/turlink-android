package no.turlink.app.ui.settings

import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GET /api/changelog/{locale} preserves the server order and distinguishes a failure from no news. */
class ChangelogTest {
    @Test
    fun `the public version and all bullets survive`() {
        val entry = """{"platform":"Web","date":"2026-12-01","version":"v2026.12.01","notes":["First","Second"]}"""
        val reply = Reply(200, JSONObject("""{"releases":[$entry]}"""))
        assertEquals(listOf(Release("2026-12-01", "Web", "v2026.12.01", listOf("First", "Second"))), releases(reply))
    }

    @Test
    fun `retry a refused or malformed list but honour an empty one`() {
        val empty = JSONObject("""{"releases":[]}""")
        assertEquals(emptyList<Release>(), releases(Reply(200, empty)))
        assertNull(releases(Reply(503, empty)))
        assertNull(releases(Reply(0)))
        assertNull(releases(Reply(200, JSONObject("""{"releases":[{}]}"""))))
    }
}
