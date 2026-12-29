package no.turlink.app.account

import org.junit.Assert.assertEquals
import org.junit.Test

/** The welcome note carries the first name only (`map-note-welcome`, docs/decisions.md D41): never the e-mail, never a token. */
class AccountFirstNameTest {
    private fun user(
        name: String,
        username: String = "karinord",
    ) = AccountUser(id = 7, name = name, username = username, email = "kari@example.com")

    @Test
    fun `one word is the first name`() {
        assertEquals("Kari", user("Kari").firstName())
    }

    @Test
    fun `the first of several words is the first name`() {
        assertEquals("Kari", user("Kari Nord").firstName())
        assertEquals("Anne", user("Anne Marie Nord-Hansen").firstName())
    }

    @Test
    fun `surrounding and repeated spaces are not part of it`() {
        assertEquals("Kari", user("  Kari   Nord  ").firstName())
        assertEquals("Kari", user("\tKari\u00A0Nord").firstName())
    }

    @Test
    fun `an empty name falls back to the username, never the e-mail`() {
        assertEquals("karinord", user("", username = "karinord").firstName())
        assertEquals("karinord", user("   ", username = "karinord").firstName())
    }
}
