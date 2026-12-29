package no.turlink.app.ui.account

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which page of the account area stays open when the session changes under it. */
class AccountPageTest {
    @Test
    fun `a login, a logout or a deleted account starts again at the first screen`() {
        assertEquals(AccountPage.Root, pageAfterSessionChange(AccountPage.Register, wasSignedIn = false, signedIn = true))
        assertEquals(AccountPage.Root, pageAfterSessionChange(AccountPage.Delete, wasSignedIn = true, signedIn = false))
    }

    @Test
    fun `the page stays when the session did not change side`() {
        assertEquals(AccountPage.Delete, pageAfterSessionChange(AccountPage.Delete, wasSignedIn = true, signedIn = true))
        assertEquals(AccountPage.Register, pageAfterSessionChange(AccountPage.Register, wasSignedIn = false, signedIn = false))
    }

    @Test
    fun `while the stored login is being read the saved page is kept`() {
        // After the process was killed: the state is Starting (unknown), and then it is the same side as before.
        assertEquals(AccountPage.Edit, pageAfterSessionChange(AccountPage.Edit, wasSignedIn = true, signedIn = null))
        assertEquals(AccountPage.Edit, pageAfterSessionChange(AccountPage.Edit, wasSignedIn = true, signedIn = true))
    }

    @Test
    fun `the first answer of a fresh screen does not move the page`() {
        assertEquals(AccountPage.Register, pageAfterSessionChange(AccountPage.Register, wasSignedIn = null, signedIn = false))
    }
}
