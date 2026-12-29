package no.turlink.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.Dispatchers
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.FakeAccountApi
import no.turlink.app.account.FakeLocalData
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.MARI
import no.turlink.app.account.MARI_PASSWORD
import no.turlink.app.account.PasswordAsk
import no.turlink.app.account.Remote
import no.turlink.app.account.appSignIn
import no.turlink.app.ui.account.AccountScreen
import no.turlink.app.ui.account.EditProfileContent
import no.turlink.app.ui.account.PasskeysContent
import no.turlink.app.ui.account.SignInsContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Verify password prompts, password recovery and signed-in devices. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h960dp", shadows = [AutofillTest.DialogWindow::class])
class AccountSecurityTest {
    @get:Rule
    val compose = createComposeRule()

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    @Test
    fun `the password field comes with a new address and goes when the old one is put back`() {
        var saved: List<String>? = null
        compose.setContent {
            EditProfileContent(AccountUiState.SignedIn(MARI), { name, username, email, password ->
                saved =
                    listOf(name, username, email, password)
            }, {}, {})
        }
        node("account-field-current-password").assertDoesNotExist()

        node("account-field-email").performTextReplacement("new@example.com")
        node("account-submit").assertIsNotEnabled()
        node("account-field-current-password").performTextReplacement(MARI_PASSWORD)
        node("account-submit").assertIsEnabled().performClick()
        assertEquals(listOf(MARI.name, MARI.username, "new@example.com", MARI_PASSWORD), saved)

        // The same address in other letters is not a new one.
        node("account-field-email").performTextReplacement("MARI@example.com")
        node("account-field-current-password").assertDoesNotExist()
        node("account-submit").assertIsEnabled()
    }

    @Test
    fun `the question for the password stands with the line of what was refused`() {
        var state by mutableStateOf(AccountUiState.SignedIn(MARI, passkeys = Remote.Loaded(emptyList())))
        val sent = mutableListOf<String>()
        compose.setContent { PasskeysContent(state, {}, { sent += it }, {}, { _, _ -> }, {}, {}) }
        node("account-passkey-password").assertDoesNotExist()

        state = state.copy(passwordAsk = PasswordAsk())
        node("account-passkey-password-confirm").assertIsNotEnabled()
        node("account-passkey-password").performTextReplacement("typed")
        node("account-passkey-password-confirm").performClick()
        assertEquals(listOf("typed"), sent)

        state = state.copy(passwordAsk = PasswordAsk(AccountMessage.PasswordWrong))
        node("account-error").assertExists()
        node("account-passkey-password-confirm").assertIsEnabled()
    }

    @Test
    fun `the forgotten password is offered on the login only when the site has the page`() {
        val api = FakeAccountApi()
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent { AccountScreen(model, onBack = {}, onExport = {}) }
        node("account-login").assertExists()
        node("account-forgot").assertDoesNotExist()

        api.passwordReset = true
        compose.runOnUiThread { model.askAboutPasswordReset() }
        node("account-forgot").assertExists()
    }

    @Test
    fun `this device has no log out in the list, and a row that is logged out goes`() {
        val rows = listOf(appSignIn("app-1", current = true), appSignIn("app-2"), appSignIn("app-3"))
        var state by mutableStateOf(AccountUiState.SignedIn(MARI, signIns = Remote.Loaded(rows)))
        val ended = mutableListOf<String>()
        compose.setContent { SignInsContent(state, { ended += it }, {}, {}) }
        node("account-sign-in-app-1").assertExists()
        node("account-sign-in-end-app-1").assertDoesNotExist()
        node("account-sign-ins-all").assertDoesNotExist()

        node("account-sign-in-end-app-2").performClick()
        assertEquals(listOf("app-2"), ended)
        state = state.copy(signIns = Remote.Loaded(rows - rows[1]))
        compose.waitForIdle()
        node("account-sign-in-app-2").assertDoesNotExist()
        node("account-sign-in-app-3").assertExists()
    }

    @Test
    fun `a long list shows five and then all, and logging out everywhere else asks first`() {
        val rows = List(7) { appSignIn("app-$it", current = it == 0) }
        var others = 0
        compose.setContent { SignInsContent(AccountUiState.SignedIn(MARI, signIns = Remote.Loaded(rows)), {}, { others++ }, {}) }
        node("account-sign-in-app-4").assertExists()
        node("account-sign-in-app-5").assertDoesNotExist()
        node("account-sign-ins-all").performClick()
        node("account-sign-in-app-6").assertExists()
        node("account-sign-ins-all").assertDoesNotExist()

        node("account-sign-ins-end-others").performClick()
        node("account-sign-ins-end-others-cancel").performClick()
        assertEquals(0, others)
        node("account-sign-ins-end-others").performClick()
        node("account-sign-ins-end-others-confirm").performClick()
        assertEquals(1, others)
        node("account-sign-ins-end-others-confirm").assertDoesNotExist()
    }

    @Test
    fun `an account with nothing but this device has nothing to log out`() {
        compose.setContent {
            SignInsContent(AccountUiState.SignedIn(MARI, signIns = Remote.Loaded(listOf(appSignIn("a", current = true)))), {}, {}, {})
        }
        node("account-sign-ins-end-others").assertDoesNotExist()
    }
}
