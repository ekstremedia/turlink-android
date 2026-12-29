package no.turlink.app.ui.account

import no.turlink.app.account.SignIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/** The days a row of the signed-in devices says, as the site's own list says them. */
class SignInDatesTest {
    private fun row(
        id: String,
        name: String?,
        created: String,
        used: String?,
        browser: Boolean = false,
    ) = SignIn(id, browser, name, Instant.parse(created), used?.let(Instant::parse), current = false)

    private fun dates(
        row: SignIn,
        vararg others: SignIn,
    ) = SignInDates.of(row, listOf(row, *others), Locale.ENGLISH, ZoneOffset.UTC)

    private val phone = row("app-1", "Pixel 9", "2026-12-20T10:15:00Z", "2026-12-23T08:00:00Z")

    @Test
    fun `an app with a name of its own says its last use, or its login until it has one`() {
        assertEquals(SignInDates(null, "Dec 23, 2026"), dates(phone))
        assertEquals(SignInDates("Dec 20, 2026", null), dates(phone.copy(lastUsedAt = null)))
    }

    @Test
    fun `a browser says both, and one day only once`() {
        val browser = row("browser-1", "Firefox, Windows", "2026-12-19T12:00:00Z", "2026-12-22T19:30:00Z", browser = true)
        assertEquals(SignInDates("Dec 19, 2026", "Dec 22, 2026"), dates(browser))
        assertEquals(SignInDates("Dec 19, 2026", null), dates(browser.copy(lastUsedAt = browser.createdAt)))
    }

    @Test
    fun `two of one name are told apart by as much of the login's time as it takes`() {
        val otherDay = phone.copy(id = "app-2", createdAt = Instant.parse("2026-12-18T10:15:00Z"))
        assertEquals("Dec 20, 2026", dates(phone, otherDay).signedIn)

        val sameDay = phone.copy(id = "app-2", createdAt = Instant.parse("2026-12-20T11:20:00Z"))
        assertNotEquals("Dec 20, 2026", dates(phone, sameDay).signedIn)
        assertNotEquals(dates(phone, sameDay).signedIn, dates(sameDay, phone).signedIn)

        val sameMinute = phone.copy(id = "app-2", createdAt = Instant.parse("2026-12-20T10:15:42Z"))
        assertNotEquals(dates(phone, sameMinute).signedIn, dates(sameMinute, phone).signedIn)
    }

    @Test
    fun `days the server did not say are left out`() {
        assertNull(dates(phone.copy(createdAt = null, lastUsedAt = null)).signedIn)
    }
}
