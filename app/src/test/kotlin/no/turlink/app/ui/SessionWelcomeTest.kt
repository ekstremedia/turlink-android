package no.turlink.app.ui

import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.account.PasskeyOffer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the shell asks of a change of the session (docs/decisions.md D41; `map-note-welcome` in `docs/map-screen.md` of the server repository):
 * a sign-in from the account screen opens the map and says the welcome, and nothing else says it.
 */
class SessionWelcomeTest {
    @Test
    fun `a sign-in with the account screen in front opens the map and says the welcome`() {
        assertEquals(SessionAsk.OpenMapAndWelcome, askAfterSessionChange(wasSignedIn = false, signedIn = true, screen = Screen.Account))
    }

    @Test
    fun `a sign-in after the person went back to the map during the request says the welcome only`() {
        assertEquals(SessionAsk.Welcome, askAfterSessionChange(wasSignedIn = false, signedIn = true, screen = Screen.Map))
    }

    @Test
    fun `a sign-in while any other screen is in front neither moves nor says anything`() {
        // A trip link arrived while the request was out: the person is looking at the trip, and no welcome comes later either.
        Screen.entries.filter { it != Screen.Account && it != Screen.Map }.forEach { screen ->
            assertEquals("$screen", SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = false, signedIn = true, screen = screen))
        }
    }

    @Test
    fun `a stored login at start is not a sign-in`() {
        // Starting (unknown) and then signed in, with nothing seen before: the first answer only says which side it was on.
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = null, signedIn = true, screen = Screen.Map))
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = null, signedIn = true, screen = Screen.Account))
    }

    @Test
    fun `a process restored while signed in, a rotation and a profile edit say nothing`() {
        // The saved side is "signed in" and so is the new one; while the stored login is read again the new side is unknown.
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = true, signedIn = true, screen = Screen.Account))
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = true, signedIn = null, screen = Screen.Map))
    }

    @Test
    fun `signing out and staying signed out say nothing`() {
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = true, signedIn = false, screen = Screen.Account))
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = false, signedIn = false, screen = Screen.Account))
        assertEquals(SessionAsk.Nothing, askAfterSessionChange(wasSignedIn = false, signedIn = null, screen = Screen.Account))
    }

    @Test
    fun `a new account has arrived when its offer of a passkey is answered`() {
        assertEquals(null, arrivedSide(AccountUiState.Starting))
        assertEquals(false, arrivedSide(AccountUiState.SignedOut()))
        assertEquals(false, arrivedSide(AccountUiState.SignedIn(MARI, offer = PasskeyOffer.Open)))
        assertEquals(true, arrivedSide(AccountUiState.SignedIn(MARI)))
    }

    @Test
    fun `an offer of a passkey is answered by being anywhere but on the account screen`() {
        val offered = AccountUiState.SignedIn(MARI, offer = PasskeyOffer.Open)
        assertEquals(false, offerLeftBehind(offered, Screen.Account))
        // Left with "To the map" or for the friends, or the new account's answer came after the person had gone back.
        Screen.entries.filter { it != Screen.Account }.forEach { assertEquals("$it", true, offerLeftBehind(offered, it)) }
        assertEquals(false, offerLeftBehind(AccountUiState.SignedIn(MARI), Screen.Map))
        assertEquals(false, offerLeftBehind(AccountUiState.SignedOut(), Screen.Map))
    }
}
