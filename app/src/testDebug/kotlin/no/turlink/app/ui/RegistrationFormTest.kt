package no.turlink.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.ApiResult
import no.turlink.app.account.RegistrationApproval
import no.turlink.app.account.RegistrationTerms
import no.turlink.app.ui.account.RegisterContent
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The native form, including the keyboard's separate submit path and state restoration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h640dp")
class RegistrationFormTest {
    @get:Rule
    val compose = createComposeRule()
    private var version: String? = "2026-12-29"
    private var language by mutableStateOf("en")
    private var state by mutableStateOf(AccountUiState.SignedOut())
    private var submitted: RegistrationApproval? = null
    private var termsOpened = 0
    private var privacyOpened = 0

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    private val accept get() = node("account-terms-accept")
    private val submit get() = node("account-submit")

    private fun screen(
        load: suspend () -> ApiResult<RegistrationTerms> = {
            ApiResult.Ok(RegistrationTerms(version, true))
        },
    ): StateRestorationTester {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            TurLinkForestTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RegisterContent(
                        state,
                        onRegister = { _, _, _, _, approval -> submitted = approval },
                        onLogin = {},
                        loadTerms = load,
                        language = language,
                        onTerms = { termsOpened++ },
                        onPrivacy = { privacyOpened++ },
                    )
                }
            }
        }
        return restore
    }

    private fun fill() {
        node("account-field-name").performTextReplacement("Walker")
        node("account-field-username").performTextReplacement("walker")
        node("account-field-email").performTextReplacement("walker@example.test")
        node("account-field-password").performTextReplacement("sample phrase")
    }

    @Test
    fun `opening legal pages does not accept terms and Done cannot skip them`() {
        screen()
        fill()
        node("account-field-password").performImeAction()
        assertNull(submitted)
        submit.assertIsNotEnabled()
        node("account-terms").performScrollTo().performClick()
        node("account-privacy").performClick()
        assertEquals(1, termsOpened)
        assertEquals(1, privacyOpened)
        accept.assertIsOff().assertTextContains("2026-12-29", substring = true).performClick()
        submit.assertIsEnabled().performScrollTo().performClick()
        assertEquals("en", submitted?.locale)
        assertEquals(RegistrationTerms(version, true), submitted?.terms)
    }

    @Test
    fun `a queued Done respects a just withdrawn agreement`() {
        screen()
        fill()
        accept.performScrollTo().performClick().assertIsOn()
        val uncheck = accept.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val done = node("account-field-password").fetchSemanticsNode().config[SemanticsActions.OnImeAction].action!!
        compose.runOnIdle {
            assertTrue(uncheck())
            assertTrue(done())
        }
        submit.assertIsNotEnabled()
        assertNull(submitted)
    }

    @Test
    fun `a changed version or language needs a fresh choice`() {
        screen()
        fill()
        accept.performScrollTo().performClick()
        submit.assertIsEnabled()
        compose.runOnIdle {
            version = "2027-01-01"
            state = AccountUiState.SignedOut(message = AccountMessage.Terms, completedAttempts = 1)
        }
        node("account-error").assertExists()
        accept
            .assertTextContains("2027-01-01", substring = true)
            .assertIsOff()
            .performScrollTo()
            .performClick()
            .assertIsOn()
        submit.assertIsEnabled()
        compose.runOnIdle { language = "nn" }
        accept.assertIsOff()
        submit.assertIsNotEnabled()
    }

    @Test
    fun `neither password nor acceptance returns from a saved instance`() {
        val restore = screen()
        fill()
        accept.performScrollTo().performClick().assertIsOn()
        restore.emulateSavedInstanceStateRestore()
        accept.assertIsOff().performClick()
        submit.assertIsNotEnabled()
        node("account-field-password").performTextReplacement("new sample")
        submit.assertIsEnabled()
    }

    @Test
    fun `loading and read failures block signup until a successful retry`() {
        val load = CompletableDeferred<ApiResult<RegistrationTerms>>()
        var calls = 0
        screen { if (++calls == 1) load.await() else ApiResult.Ok(RegistrationTerms(null, false)) }
        fill()
        submit.assertIsNotEnabled()
        compose.runOnIdle { load.complete(ApiResult.Unreachable) }
        submit.assertIsNotEnabled()
        node("account-terms-retry").performScrollTo().performClick()
        accept.assertDoesNotExist()
        node("account-terms").assertDoesNotExist()
        submit.assertIsEnabled().performClick()
        assertEquals(RegistrationTerms(null, false), submitted?.terms)
        assertNull(submitted?.locale)
    }
}
