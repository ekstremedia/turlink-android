package no.turlink.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.ApiResult
import no.turlink.app.account.HttpAccountApi
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.RegistrationApproval
import no.turlink.app.account.RegistrationTerms
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.sharedText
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
    private val lookups = mutableListOf<String>()
    private val reply = CompletableDeferred<String?>()
    private var current by mutableStateOf(true)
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
                        suggest = {
                            lookups += it
                            reply.await()
                        },
                        isCurrent = { current },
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

    private val nameField get() = node("account-field-name")
    private val usernameField get() = node("account-field-username")
    private val username get() = usernameField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `an older server still gets a local editable suggestion without a lookup`() {
        var reads = 0
        screen {
            reads++
            ApiResult.Ok(RegistrationTerms(null, false))
        }
        nameField.requestFocus().performTextReplacement("Åse Nord")
        assertEquals("", username)
        nameField.performImeAction()
        assertEquals("aasenord", username)
        nameField.requestFocus().performTextReplacement("Synnøve Nord")
        usernameField.requestFocus()
        assertEquals("aasenord", username)
        usernameField.performTextReplacement("chosen_name")
        nameField.requestFocus().performTextReplacement("Mari Nord")
        node("account-field-email").requestFocus()
        assertEquals("chosen_name", username)
        assertEquals(1, reads)
        assertTrue(lookups.isEmpty())
        assertNull(submitted)
    }

    @Test
    fun `a cleared username stays empty through a name change and restoration and cannot be submitted`() {
        val restore = screen { ApiResult.Ok(RegistrationTerms(null, false)) }
        usernameField.performTextReplacement("my_own")
        nameField.requestFocus().performTextReplacement("Mari Nord")
        usernameField.requestFocus()
        assertEquals("my_own", username)
        usernameField.performTextReplacement("")
        nameField.requestFocus().performTextReplacement("Anne-Lise Nord")
        usernameField.requestFocus()
        assertEquals("", username)
        restore.emulateSavedInstanceStateRestore()
        nameField.requestFocus().performTextReplacement("Ola Nord")
        node("account-field-email").requestFocus().performTextReplacement("walker@example.test")
        node("account-field-password").performTextReplacement("sample phrase")
        node("account-field-password").performImeAction()
        assertEquals("", username)
        submit.assertIsNotEnabled()
        assertNull(submitted)
    }

    @Test
    fun `a short name stays empty until a usable name is entered`() {
        screen()
        nameField.requestFocus().performTextReplacement("Bo")
        usernameField.requestFocus()
        assertEquals("", username)
        nameField.requestFocus().performTextReplacement("Anne-Lise Nord")
        usernameField.requestFocus()
        assertEquals("annelisenord", username)
    }

    @Test
    fun `the notice precedes the fields and an early suggestion waits for the site's permission`() {
        val load = CompletableDeferred<ApiResult<RegistrationTerms>>()
        screen { load.await() }
        val notice =
            compose
                .onNodeWithText("TurLink checks the suggested username. People can find you by username.")
                .fetchSemanticsNode()
        assertTrue(notice.boundsInRoot.bottom <= nameField.fetchSemanticsNode().boundsInRoot.top)
        nameField.requestFocus().performTextReplacement("Åse Nord")
        usernameField.requestFocus()
        assertEquals("aasenord", username)
        assertTrue(lookups.isEmpty())
        compose.runOnIdle { load.complete(ApiResult.Ok(RegistrationTerms(null, true, usernameSuggestions = true))) }
        compose.runOnIdle { reply.complete("aasenord7492") }
        assertEquals("aasenord7492", username)
        assertEquals(listOf("aasenord"), lookups)
    }

    private fun pendingLookup() {
        screen { ApiResult.Ok(RegistrationTerms(null, true, usernameSuggestions = true)) }
        nameField.requestFocus().performTextReplacement("Åse Nord")
        usernameField.requestFocus()
        assertEquals("aasenord", username)
        assertEquals(listOf("aasenord"), lookups)
    }

    @Test
    fun `one lookup replaces an untouched suggestion with the server's alternative`() {
        pendingLookup()
        nameField.requestFocus()
        usernameField.requestFocus()
        compose.runOnIdle { reply.complete("aasenord1234") }
        assertEquals("aasenord1234", username)
        assertEquals(listOf("aasenord"), lookups)
    }

    @Test
    fun `a late alternative cannot change a manual edit or a deliberate clear`() {
        pendingLookup()
        usernameField.performTextReplacement("chosen")
        usernameField.performTextReplacement("")
        compose.runOnIdle { reply.complete("aasenord1234") }
        nameField.requestFocus()
        usernameField.requestFocus()
        assertEquals("", username)
        assertEquals(listOf("aasenord"), lookups)
    }

    @Test
    fun `a stale lookup cannot replace the username after the person's name changes`() {
        pendingLookup()
        nameField.requestFocus().performTextReplacement("Anna Nord")
        usernameField.requestFocus()
        compose.runOnIdle { reply.complete("aasenord1234") }
        assertEquals("aasenord", username)
        assertEquals(listOf("aasenord"), lookups)
    }

    @Test
    fun `a lookup cannot replace the username after leaving registration`() {
        pendingLookup()
        compose.runOnIdle { current = false }
        compose.runOnIdle { reply.complete("aasenord1234") }
        assertEquals("aasenord", username)
    }

    @Test
    fun `submitting does not wait for or accept a late alternative`() {
        pendingLookup()
        node("account-field-email").performTextReplacement("walker@example.test")
        node("account-field-password").performTextReplacement("sample phrase")
        submit.performScrollTo().performClick()
        assertEquals(true, submitted?.terms?.altchaRequired)
        compose.runOnIdle { reply.complete("aasenord1234") }
        assertEquals("aasenord", username)
    }

    @Test
    fun `the local suggestion survives an unavailable lookup`() {
        pendingLookup()
        compose.runOnIdle { reply.complete(null) }
        assertEquals("aasenord", username)
        node("account-error").assertDoesNotExist()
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
    fun `a signup the server refuses for its terms says so between the fields and the box, which is to be ticked again`() {
        screen { ApiResult.Ok(RegistrationTerms(version, false)) }
        fill()
        accept.performScrollTo().performClick()
        submit.performScrollTo().performClick()
        val refused =
            LoopbackHttpServer().use { server ->
                server.answer = ScriptedAnswer(422, sharedText("register-terms.json"))
                val api = HttpAccountApi("${server.url}/api/", appVersion = "test")
                runBlocking { api.register("Walker", "walker", "walker@example.test", "sample phrase", "device", submitted!!) }
            }
        compose.runOnIdle { state = AccountUiState.SignedOut(message = AccountMessage.of(refused), completedAttempts = 1) }
        val said = node("account-error").assertTextEquals("Read and accept the current terms to create an account.")
        val line = said.fetchSemanticsNode().boundsInRoot
        assertTrue(node("account-field-password").fetchSemanticsNode().boundsInRoot.bottom <= line.top)
        assertTrue(line.bottom <= accept.fetchSemanticsNode().boundsInRoot.top)
        accept.assertIsOff()
        submit.assertIsNotEnabled()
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
