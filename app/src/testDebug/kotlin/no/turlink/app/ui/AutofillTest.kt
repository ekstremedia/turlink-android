package no.turlink.app.ui

import android.app.Dialog
import android.app.assist.AssistStructure
import android.content.ClipData
import android.content.ClipboardManager
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewStructure
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import no.turlink.app.account.AccountApi
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountUser
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.ApiResult
import no.turlink.app.account.FakeAccountApi
import no.turlink.app.account.FakeLocalData
import no.turlink.app.account.FakePasskeyClient
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.Passkey
import no.turlink.app.account.PasskeyClient
import no.turlink.app.account.PasskeyOutcome
import no.turlink.app.account.RegistrationTerms
import no.turlink.app.account.Remote
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.FriendsModel
import no.turlink.app.trips.FinderStatus
import no.turlink.app.ui.account.AccountScreen
import no.turlink.app.ui.account.DeleteAccountContent
import no.turlink.app.ui.account.EditProfileContent
import no.turlink.app.ui.account.Measurements
import no.turlink.app.ui.account.PasskeysContent
import no.turlink.app.ui.account.RegisterContent
import no.turlink.app.ui.account.SignInContent
import no.turlink.app.ui.map.FinishDialog
import no.turlink.app.ui.map.MineAndShared
import no.turlink.app.ui.map.MyTracks
import no.turlink.app.ui.map.RenameTripDialog
import no.turlink.app.ui.map.TripAsk
import no.turlink.app.ui.social.FriendsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAutofillManager
import org.robolectric.shadows.ShadowDialog
import no.turlink.app.account.Session as LoginSession

/** Pins the autofill policy on the actual editable nodes, including fields in their own dialog window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h960dp", shadows = [AutofillTest.DialogWindow::class, AutofillTest.Session::class])
class AutofillTest {
    /** Give the dialog a stable window size. Robolectric keeps remeasuring Compose's wrap-content window. */
    @Implements(Dialog::class)
    class DialogWindow : ShadowDialog() {
        /** Keep the actual dialog, content and actions intact. */
        @Implementation
        override fun show() {
            super.show()
            getLatestDialog().window!!.setLayout(MATCH_PARENT, MATCH_PARENT)
        }
    }

    /** Observe the framework call made by the real Compose autofill manager. */
    @Implements(AutofillManager::class)
    class Session : ShadowAutofillManager() {
        /** Number of sessions the user abandoned. */
        var cancellations = 0
            private set

        /** Number of times Compose reported a submitted form to the framework. */
        var commits = 0
            private set

        /** Record cancellation before the navigation callback is invoked. */
        @Implementation
        fun cancel() {
            cancellations++
        }

        /** Observe the normal end of a successful password login. */
        @Implementation
        fun commit() {
            commits++
        }
    }

    /** Hosts each form in the debug test activity. */
    @get:Rule
    val compose = createComposeRule()

    private val signedIn = AccountUiState.SignedIn(AccountUser(1, "Walker", "walker", "walker@example.test"))

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun field(tag: String) =
        node(tag).fetchSemanticsNode().config.also { config ->
            assertTrue(tag, SemanticsActions.SetText in config)
        }

    private fun assertExcluded(tag: String) {
        val config = field(tag)
        assertFalse(tag, SemanticsProperties.ContentType in config)
        assertEquals(tag, ContentDataType.None, config[SemanticsProperties.ContentDataType])
        assertEquals(tag, "", config[SemanticsProperties.FillableData].textValue.toString())
        val original = config[SemanticsProperties.EditableText]
        node(tag).performSemanticsAction(SemanticsActions.OnFillData) { fill ->
            assertFalse(tag, fill(checkNotNull(FillableData.createFromText("unwanted"))))
        }
        assertEquals(tag, original, field(tag)[SemanticsProperties.EditableText])
    }

    private fun host(tag: String) = (node(tag).fetchSemanticsNode().root as ViewRootForTest).view

    /** Dispatch an entire dataset through Android using the virtual IDs exposed by Compose. */
    private fun dispatchAutofill(vararg fields: Pair<String, String>) {
        val view = host(fields.first().first)
        val values = SparseArray<AutofillValue>()
        for ((tag, text) in fields) values.put(virtualField(tag).id, AutofillValue.forText(text))
        compose.runOnIdle { view.autofill(values) }
    }

    private fun loginSession(): Session =
        Shadow.extract(host("account-field-password").context.getSystemService(AutofillManager::class.java))

    private fun showAccount(api: FakeAccountApi): AccountViewModel {
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent { AccountScreen(model, onBack = {}, onExport = {}) }
        return model
    }

    /** Ask Android for the actual virtual field, including what Compose finally writes over EditableText. */
    private fun virtualField(tag: String): AssistStructure.ViewNode {
        val editor = node(tag).fetchSemanticsNode()
        val view = (editor.root as ViewRootForTest).view
        return compose.runOnIdle {
            // Android only exposes the builder to the framework. Robolectric runs the API 34 implementation.
            val root = Shadow.newInstanceOf(AssistStructure.ViewNode::class.java)
            val builder =
                Class
                    .forName("android.app.assist.AssistStructure\$ViewNodeBuilder")
                    .getDeclaredConstructor(
                        AssistStructure::class.java,
                        AssistStructure.ViewNode::class.java,
                        Boolean::class.javaPrimitiveType,
                    ).apply { isAccessible = true }
                    .newInstance(AssistStructure(), root, false) as ViewStructure
            view.onProvideAutofillVirtualStructure(builder, 0)
            (0 until root.childCount).map(root::getChildAt).single { it.id == editor.id }
        }
    }

    private fun assertLoginField(
        tag: String,
        vararg hints: String,
    ) {
        val config = field(tag)
        assertEquals(tag, ContentDataType.Text, config[SemanticsProperties.ContentDataType])
        assertTrue(tag, SemanticsProperties.ContentType in config)
        val virtual = virtualField(tag)
        assertEquals(tag, View.AUTOFILL_TYPE_TEXT, virtual.autofillType)
        assertEquals(tag, hints.toSet(), virtual.autofillHints?.toSet())
    }

    private fun paste(
        tag: String,
        text: String,
    ) {
        node(tag).requestFocus()
        val clipboard = host(tag).context.getSystemService(ClipboardManager::class.java)
        compose.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("sample", text)) }
        node(tag).performSemanticsAction(SemanticsActions.PasteText) { assertTrue(it()) }
    }

    private fun ime(
        tag: String,
        action: ImeAction,
    ) {
        assertEquals(action, field(tag)[SemanticsProperties.ImeAction])
        node(tag).performImeAction()
    }

    private fun assertLoginHints() {
        assertLoginField("account-field-email", View.AUTOFILL_HINT_USERNAME, View.AUTOFILL_HINT_EMAIL_ADDRESS)
        assertLoginField("account-field-password", View.AUTOFILL_HINT_PASSWORD)
    }

    private fun fill(
        tag: String,
        text: String,
    ) {
        node(tag).performSemanticsAction(SemanticsActions.OnFillData) { action ->
            assertTrue(tag, action(checkNotNull(FillableData.createFromText(text))))
        }
    }

    private fun checkMasking(
        tag: String,
        text: String,
    ) {
        fun displayed() = field(tag)[SemanticsProperties.EditableText].text
        assertTrue(tag, SemanticsProperties.Password in field(tag))
        assertNotEquals(text, displayed())
        node("$tag-toggle").performClick()
        assertEquals(text, displayed())
        node("$tag-toggle").performClick()
        assertTrue(tag, SemanticsProperties.Password in field(tag))
        assertNotEquals(text, displayed())
    }

    /** POST /api/auth/login accepts the filled pair. POST /api/auth/passkey/options stays explicit. */
    @Test
    fun loginAcceptsBothValuesAndKeepsThePasskeyButton() {
        val model = AccountViewModel(FakeAccountApi(), InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        val device = FakePasskeyClient(PasskeyOutcome.Cancelled)
        var submitted: Pair<String, String>? = null
        compose.setContent {
            val state by model.state.collectAsState()
            (state as? AccountUiState.SignedOut)?.let {
                SignInContent(it, { model.signInWithPasskey(device) }, { email, password ->
                    submitted = email to password
                    true
                }, {})
            }
        }
        assertLoginHints()
        val session = loginSession()
        val initial = session.cancellations
        node("account-login-passkey").performClick()
        assertEquals(1, device.requests.size)
        assertEquals(initial + 1, session.cancellations)
        dispatchAutofill("account-field-email" to "walker@example.test", "account-field-password" to "login sample")
        checkMasking("account-field-password", "login sample")
        node("account-submit").assertIsEnabled().performClick()
        assertEquals("walker@example.test" to "login sample", submitted)
        assertEquals(initial + 1, session.cancellations)
    }

    /** No activity for POST /api/auth/passkey/options must leave password login available. */
    @Test
    fun missingPasskeyClientDoesNotBlockPasswordLogin() {
        var submitted = false
        compose.setContent {
            SignInContent(AccountUiState.SignedOut(), null, { _, _ ->
                submitted = true
                true
            }, {})
        }
        node("account-login-passkey").performClick()
        assertLoginHints()
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "login sample")
        node("account-submit").performClick()
        assertTrue(submitted)
    }

    /** R23 can still be ending the old token while the signed-out form is already visible. */
    @Test
    fun rejectedPasskeyDuringDeviceEraseDoesNotBlockPasswordLogin() {
        val api = FakeAccountApi()
        val store = InMemorySessionStore(LoginSession(api.issueToken(), signedIn.user))
        val model = AccountViewModel(api, store, FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent { AccountScreen(model, onBack = {}, onExport = {}) }
        node("account-profile").assertExists()
        val logout = CompletableDeferred<Unit>()
        compose.runOnIdle {
            api.holdNext = logout
            model.removeEverything()
        }
        node("account-login-passkey").performClick()
        assertEquals("DELETE /api/auth/token", api.calls.last())
        compose.runOnIdle { logout.complete(Unit) }
        assertLoginHints()
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "login sample")
        node("account-submit").performScrollTo().performClick()
        assertEquals("POST /api/auth/login", api.calls.last())
    }

    /** GET /api/me can expire a new login before Compose draws the signed-in state. */
    @Test
    fun immediateSessionExpiryLeavesTheFormReadyForAnotherAttempt() {
        val api = FakeAccountApi()
        val expired =
            object : AccountApi by api {
                override suspend fun me(token: String) = ApiResult.Unauthorized
            }
        val model = AccountViewModel(expired, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent { AccountScreen(model, onBack = {}, onExport = {}) }
        fill("account-field-email", api.user.email)
        fill("account-field-password", api.password)
        repeat(2) { index ->
            node("account-submit").performScrollTo().performClick()
            node("account-login").assertExists()
            assertEquals(index + 1, api.calls.size)
            assertEquals(
                AccountUiState.SignedOut(message = AccountMessage.SessionExpired, completedAttempts = index + 1),
                model.state.value,
            )
        }
    }

    /** POST /api/auth/login still receives pasted credentials through Next and Done. */
    @Test
    fun loginAcceptsPasteAndImeSubmission() {
        val finish = CompletableDeferred<Unit>()
        val api =
            FakeAccountApi().apply {
                user = signedIn.user
                password = "login sample"
                holdNext = finish
            }
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent {
            val state by model.state.collectAsState()
            (state as? AccountUiState.SignedOut)?.let {
                SignInContent(it, null, model::signInWithPassword, {})
            }
        }
        val session = loginSession()
        val commits = session.commits
        val cancellations = session.cancellations
        paste("account-field-email", "walker@example.test")
        ime("account-field-email", ImeAction.Next)
        node("account-field-password").assertIsFocused()
        paste("account-field-password", "login sample")
        ime("account-field-password", ImeAction.Done)
        node("account-busy").assertExists()
        assertLoginHints()
        compose.runOnIdle { finish.complete(Unit) }
        node("account-login").assertDoesNotExist()
        assertTrue(model.state.value is AccountUiState.SignedIn)
        assertEquals(commits + 1, session.commits)
        assertEquals(cancellations, session.cancellations)
    }

    /** POST /api/auth/passkey can still be in flight after the device sheet has closed. */
    @Test
    fun pendingPasskeyPreventsANewAutofillSessionWhileThePasswordStaysEditable() {
        val api = FakeAccountApi()
        val device = FakePasskeyClient()
        var finish = CompletableDeferred<Unit>()
        val client =
            object : PasskeyClient by device {
                override suspend fun authenticate(publicKeyJson: String): PasskeyOutcome {
                    api.holdNext = finish
                    return device.authenticate(publicKeyJson)
                }
            }
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent {
            val state by model.state.collectAsState()
            (state as? AccountUiState.SignedOut)?.let {
                SignInContent(it, { model.signInWithPasskey(client) }, model::signInWithPassword, {})
            }
        }
        assertLoginHints()
        node("account-login-passkey").performClick()
        node("account-busy").assertExists()
        assertEquals("POST /api/auth/passkey", api.calls.last())
        paste("account-field-password", "pending sample")
        assertExcluded("account-field-email")
        assertExcluded("account-field-password")
        checkMasking("account-field-password", "pending sample")
        // The same screen can return to password login after a refusal.
        compose.runOnIdle { finish.complete(Unit) }
        assertLoginHints()
        assertTrue(model.state.value is AccountUiState.SignedOut)
        node("account-field-email").requestFocus()
        node("account-field-password").requestFocus()
        fill("account-field-password", "after refusal")
        checkMasking("account-field-password", "after refusal")

        api.givenPasskey(FakePasskeyClient.DEVICE_CREDENTIAL, "Phone")
        finish = CompletableDeferred()
        node("account-login-passkey").performClick()
        assertExcluded("account-field-password")
        compose.runOnIdle { finish.complete(Unit) }
        node("account-login").assertDoesNotExist()
        assertTrue(model.state.value is AccountUiState.SignedIn)
    }

    /** A queued Done can arrive after POST /api/auth/passkey/options starts, before the buttons recompose. */
    @Test
    fun queuedPasswordDoneCannotTakeOverAnAcceptedPasskeyAttempt() {
        val finish = CompletableDeferred<Unit>()
        val api = FakeAccountApi().apply { holdNext = finish }
        val device = FakePasskeyClient(PasskeyOutcome.Cancelled)
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent {
            val state by model.state.collectAsState()
            (state as? AccountUiState.SignedOut)?.let {
                SignInContent(it, { model.signInWithPasskey(device) }, model::signInWithPassword, {})
            }
        }
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "unsent sample")
        node("account-field-password").requestFocus()
        val passkey = node("account-login-passkey").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
        // Invoke both on the UI thread with no idle/recomposition barrier in between.
        compose.runOnIdle {
            assertTrue(passkey())
            assertTrue(done())
        }
        node("account-busy").assertExists()
        assertEquals(listOf("POST /api/auth/passkey/options"), api.calls)
        assertExcluded("account-field-email")
        assertExcluded("account-field-password")
        compose.runOnIdle { finish.complete(Unit) }
        assertLoginHints()
    }

    /** After POST /api/auth/login starts, queued actions must not abandon the accepted credentials. */
    @Test
    fun queuedActionsCannotCancelAnAcceptedPasswordSubmission() {
        val finish = CompletableDeferred<Unit>()
        val api =
            FakeAccountApi().apply {
                user = signedIn.user
                password = "login sample"
                holdNext = finish
            }
        val model = showAccount(api)
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "login sample")
        node("account-field-password").requestFocus()
        val session = loginSession()
        val commits = session.commits
        val cancellations = session.cancellations
        val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
        val passkey = node("account-login-passkey").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val register = node("account-register-open").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            assertTrue(done())
            assertTrue(done())
            assertTrue(passkey())
            assertTrue(register())
        }
        assertEquals(cancellations, session.cancellations)
        assertEquals(listOf("POST /api/auth/login"), api.calls)
        node("account-login").assertExists()
        assertLoginHints()
        compose.runOnIdle { finish.complete(Unit) }
        node("account-profile").assertExists()
        assertTrue(model.state.value is AccountUiState.SignedIn)
        assertEquals(commits + 1, session.commits)
    }

    /** An immediate identical POST /api/auth/login refusal can be conflated without ever drawing busy. */
    @Test
    fun identicalImmediateRefusalsKeepLoginAndRegistrationAvailable() {
        val api = FakeAccountApi()
        val model = showAccount(api)
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "wrong sample")
        repeat(3) { index ->
            node("account-submit").performScrollTo().performClick()
            node("account-error").assertExists()
            assertEquals(index + 1, api.calls.size)
            assertFalse((model.state.value as AccountUiState.SignedOut).busy)
        }
        node("account-register-open").performScrollTo().performClick()
        node("account-register").assertExists()
    }

    /** Once registration opens, a queued login Done must never send POST /api/auth/login. */
    @Test
    fun queuedDoneDoesNotSubmitTheAbandonedLoginAfterRegistrationOpens() {
        val api = FakeAccountApi()
        showAccount(api)
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "unsent sample")
        node("account-field-password").requestFocus()
        val register = node("account-register-open").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
        compose.runOnIdle {
            assertTrue(register())
            assertTrue(done())
        }
        node("account-register").assertExists()
        assertEquals(listOf("GET /api/auth/terms"), api.calls)
    }

    /** Opening registration and immediately going Back must retire the old POST /api/auth/login callbacks. */
    @Test
    fun returningFromRegistrationBeforeRecompositionReopensLogin() {
        val api = FakeAccountApi()
        showAccount(api)
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "unsent sample")
        node("account-field-password-toggle").performClick()
        assertEquals("unsent sample", field("account-field-password")[SemanticsProperties.EditableText].text)
        node("account-field-password").requestFocus()
        val register = node("account-register-open").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val back = node("account-back").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
        compose.runOnIdle {
            assertTrue(register())
            assertTrue(back())
            assertTrue(done())
        }
        assertTrue(api.calls.isEmpty())
        assertLoginHints()
        assertEquals("", field("account-field-password")[SemanticsProperties.EditableText].text)
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "new sample")
        checkMasking("account-field-password", "new sample")
        node("account-submit").performScrollTo().performClick()
        assertEquals(listOf("POST /api/auth/login"), api.calls)
    }

    /** A queued Done must validate the latest input before sending POST /api/auth/login. */
    @Test
    fun queuedDoneDoesNotSubmitAClearedField() {
        val api = FakeAccountApi()
        showAccount(api)
        for (tag in listOf("account-field-password", "account-field-email")) {
            fill("account-field-email", "walker@example.test")
            fill("account-field-password", "unsent sample")
            node("account-field-password").requestFocus()
            val replace = field(tag)[SemanticsActions.SetText].action!!
            val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
            compose.runOnIdle {
                assertTrue(replace(AnnotatedString("")))
                assertTrue(done())
            }
            assertTrue(tag, api.calls.isEmpty())
        }
    }

    /** A recreated form during POST /api/auth/login has neither the old password nor a submission of its own. */
    @Test
    fun restoredLoginDoesNotInheritASubmission() {
        val finish = CompletableDeferred<Unit>()
        val api = FakeAccountApi().apply { holdNext = finish }
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        val restore = StateRestorationTester(compose)
        restore.setContent { AccountScreen(model, onBack = {}, onExport = {}) }
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "wrong sample")
        node("account-submit").performScrollTo().performClick()
        node("account-busy").assertExists()
        assertLoginHints()
        restore.emulateSavedInstanceStateRestore()
        assertEquals("walker@example.test", field("account-field-email")[SemanticsProperties.EditableText].text)
        assertEquals("", field("account-field-password")[SemanticsProperties.EditableText].text)
        assertExcluded("account-field-email")
        assertExcluded("account-field-password")
        compose.runOnIdle { finish.complete(Unit) }
        node("account-error").assertExists()
        assertLoginHints()
    }

    /** Back can reveal a fresh login before POST /api/auth/register returns. */
    @Test
    fun leavingPendingRegistrationDoesNotOfferToSaveAnUnsubmittedLogin() {
        val finish = CompletableDeferred<Unit>()
        val api = FakeAccountApi()
        val model = showAccount(api)
        node("account-register-open").performScrollTo().performClick()
        compose.runOnIdle { api.holdNext = finish }
        node("account-field-name").performTextReplacement("Walker")
        node("account-field-username").performTextReplacement("walker")
        node("account-field-email").performTextReplacement("walker@example.test")
        node("account-field-password").performTextReplacement("registration sample")
        node("account-submit").performScrollTo().performClick()
        node("account-busy").assertExists()
        assertEquals("POST /api/auth/register", api.calls.last())
        node("account-back").performScrollTo().performClick()
        node("account-login").assertExists()
        paste("account-field-password", "different sample")
        assertExcluded("account-field-password")
        assertExcluded("account-field-email")
        val session = loginSession()
        val commits = session.commits
        compose.runOnIdle { finish.complete(Unit) }
        node("account-profile").assertExists()
        assertTrue(model.state.value is AccountUiState.SignedIn)
        assertEquals(commits, session.commits)
    }

    /** Edits during POST /api/auth/login must not be attributed to the submitted pair, even on a retry. */
    @Test
    fun editsAfterSubmissionCancelAutofillButLeaveTheLoginEditable() {
        val api =
            FakeAccountApi().apply {
                user = signedIn.user
                password = "original sample"
            }
        val model = showAccount(api)
        val session = loginSession()
        fill("account-field-email", "walker@example.test")
        fill("account-field-password", "wrong sample")
        // An unchanged refusal releases the previous submission before a retry starts.
        val refused = CompletableDeferred<Unit>()
        api.holdNext = refused
        node("account-submit").performScrollTo().performClick()
        node("account-busy").assertExists()
        compose.runOnIdle { refused.complete(Unit) }
        node("account-error").assertExists()
        val afterRefusal = session.cancellations
        node("account-field-password").performTextReplacement("another wrong sample")
        assertLoginHints()
        assertEquals(afterRefusal, session.cancellations)
        for (tag in listOf("account-field-email", "account-field-password")) {
            val initial = session.cancellations
            val finish = CompletableDeferred<Unit>()
            api.holdNext = finish
            node("account-submit").performScrollTo().performClick()
            node("account-busy").assertExists()
            assertLoginHints()
            node(tag).performTextReplacement("changed sample")
            assertExcluded("account-field-email")
            assertExcluded("account-field-password")
            assertEquals(initial + 1, session.cancellations)
            compose.runOnIdle { finish.complete(Unit) }
            if (tag == "account-field-email") {
                node("account-error").assertExists()
                assertLoginHints()
                fill("account-field-email", "walker@example.test")
                fill("account-field-password", "original sample")
            }
        }
        node("account-profile").assertExists()
        assertTrue(model.state.value is AccountUiState.SignedIn)
    }

    /** R28 and Back must stop a queued Done before the old account screen leaves composition. */
    @Test
    fun leavingAccountRejectsQueuedDone() {
        val api = FakeAccountApi()
        val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        var screen by mutableStateOf(Screen.Account)
        lateinit var open: (Screen) -> Unit
        compose.setContent {
            val manager = LocalAutofillManager.current
            open = { target ->
                screen.cancelAbandonedLogin(target, model.state.value, manager)
                screen = target
            }
            if (screen == Screen.Account) {
                AccountScreen(model, onBack = { open(Screen.Map) }, onExport = {}, isCurrent = { screen == Screen.Account })
            }
        }
        for (target in listOf(Screen.Map, Screen.SharedLink)) {
            compose.runOnIdle { open(Screen.Account) }
            fill("account-field-email", "walker@example.test")
            fill("account-field-password", "unsent sample")
            node("account-field-password").requestFocus()
            val back = node("account-back").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            val done = field("account-field-password")[SemanticsActions.OnImeAction].action!!
            val passkey = node("account-login-passkey").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            compose.runOnIdle {
                if (target == Screen.Map) assertTrue(back()) else open(target)
                assertTrue(done())
                assertTrue(passkey())
            }
            node("account-login").assertDoesNotExist()
            assertTrue(target.name, api.calls.isEmpty())
        }
    }

    /** R28 can replace login with a shared trip. Back returns to the map. */
    @Test
    fun rootNavigationCancelsOnlyWhenLeavingTheSignedOutAccount() {
        lateinit var move: (Screen, Screen, AccountUiState) -> Unit
        compose.setContent {
            val manager = LocalAutofillManager.current
            move = { from, target, account -> from.cancelAbandonedLogin(target, account, manager) }
            SignInContent(AccountUiState.SignedOut(), null, { _, _ -> false }, {})
        }
        val session = loginSession()
        val guest = AccountUiState.SignedOut()
        compose.runOnIdle {
            for (target in listOf(Screen.Map, Screen.SharedLink)) {
                val initial = session.cancellations
                move(Screen.Account, target, guest)
                assertEquals(initial + 1, session.cancellations)
                move(Screen.Account, target, signedIn)
                move(Screen.Map, target, guest)
                move(Screen.Account, Screen.Account, guest)
                assertEquals(initial + 1, session.cancellations)
            }
        }
    }

    /** POST /api/auth/register keeps a revealed password out of Android's virtual autofill structure. */
    @Test
    fun registrationAcceptsPasteAndImeWithoutExposingPassword() {
        var submitted: List<String>? = null
        compose.setContent {
            RegisterContent(AccountUiState.SignedOut(), { name, username, email, password, _ ->
                submitted = listOf(name, username, email, password)
            }, {}, { ApiResult.Ok(RegistrationTerms(null, false)) }, "nb", {}, {})
        }
        node("account-field-name").performTextReplacement("Walker")
        node("account-field-username").performTextReplacement("walker")
        paste("account-field-email", "walker@example.test")
        ime("account-field-email", ImeAction.Next)
        val tag = "account-field-password"
        node(tag).assertIsFocused()
        paste(tag, "register sample")
        node("$tag-toggle").performClick()
        dispatchAutofill(tag to "unwanted")
        assertEquals("register sample", field(tag)[SemanticsProperties.EditableText].text)
        val virtual = virtualField(tag)
        assertEquals(View.AUTOFILL_TYPE_NONE, virtual.autofillType)
        assertTrue(virtual.autofillHints.isNullOrEmpty())
        assertEquals("", virtual.autofillValue?.textValue?.toString())
        assertFalse(virtual.text.toString().contains("register sample"))
        ime(tag, ImeAction.Done)
        assertEquals(listOf("Walker", "walker", "walker@example.test", "register sample"), submitted)
    }

    /** POST /api/auth/register reuses login tags but must never inherit its credentials or hints. */
    @Test
    fun switchingBetweenLoginAndRegistrationChangesThePolicy() {
        lateinit var session: Session
        var cancellationsAtNavigation = -1
        compose.setContent {
            var register by remember { mutableStateOf(false) }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (register) {
                    RegisterContent(AccountUiState.SignedOut(), { _, _, _, _, _ -> }, {
                        register = false
                    }, { ApiResult.Ok(RegistrationTerms(null, false)) }, "nb", {}, {})
                } else {
                    SignInContent(AccountUiState.SignedOut(), null, { _, _ -> false }, {
                        cancellationsAtNavigation = session.cancellations
                        register = true
                    })
                }
            }
        }
        assertLoginHints()
        fill("account-field-password", "login sample")
        session = loginSession()
        val initial = session.cancellations
        node("account-register-open").performScrollTo().performClick()
        assertEquals(initial + 1, cancellationsAtNavigation)
        listOf("name", "username", "email", "password").forEach { assertExcluded("account-field-$it") }
        assertEquals("", field("account-field-password")[SemanticsProperties.EditableText].text)
        node("account-field-password").performTextReplacement("register sample")
        assertExcluded("account-field-password")
        checkMasking("account-field-password", "register sample")
        node("account-login-open").performScrollTo().performClick()
        assertLoginHints()
        assertEquals("", field("account-field-password")[SemanticsProperties.EditableText].text)
    }

    /** PATCH /api/me edits the profile without offering a login. */
    @Test
    fun editingProfileExcludesEveryField() {
        compose.setContent { EditProfileContent(signedIn, { _, _, _, _ -> }, {}, {}) }
        listOf("name", "username", "email").forEach { assertExcluded("account-field-$it") }
        // The password a new address asks for confirms a change; it is no login to fill in or to save.
        node("account-field-email").performTextReplacement("new@example.com")
        node("account-field-current-password").performTextReplacement("edit sample")
        assertExcluded("account-field-current-password")
        checkMasking("account-field-current-password", "edit sample")
    }

    /** Optional PATCH me measurements must stay out of a sign-in provider's autofill session. */
    @Test
    fun measurementsExcludeAutofill() {
        val settings = FakeAccountApi().settings.copy(weightKg = 72.5, heightCm = 175)
        val state = signedIn.copy(settings = Remote.Loaded(settings))
        compose.setContent { Measurements(state, showMeasurements = false, onSetting = {}, onSeen = {}) }
        assertExcluded("profile-weight")
        assertExcluded("profile-height")
    }

    /** DELETE /api/me still takes a manually entered password. */
    @Test
    fun deletionPasswordStaysEditableAndMasked() {
        compose.setContent { DeleteAccountContent(signedIn, {}, {}, {}) }
        assertExcluded("account-delete-password")
        node("account-delete-password").performTextReplacement("delete sample")
        assertExcluded("account-delete-password")
        checkMasking("account-delete-password", "delete sample")
        node("account-delete-confirm").assertIsEnabled()
    }

    /** POST /api/passkeys/options remains explicit and PATCH /api/passkeys/{id} edits a plain name. */
    @Test
    fun passkeyAddRemainsAvailableAndRenameExcludesAutofill() {
        val state = signedIn.copy(passkeys = Remote.Loaded(listOf(Passkey(7, "Phone", null, null))))
        var adds = 0
        compose.setContent { PasskeysContent(state, { adds++ }, {}, {}, { _, _ -> }, {}, {}) }
        node("account-passkey-add").performClick()
        assertEquals(1, adds)
        node("account-passkey-rename-7").performClick()
        assertExcluded("account-passkey-name")
    }

    /** R29 asks for another person's username. */
    @Test
    fun friendRequestExcludesAutofill() {
        val model = FriendsModel(FakeSocialApi(), token = { "synthetic" })
        compose.setContent { FriendsScreen(model, rememberCoroutineScope(), {}, {}) }
        assertExcluded("friends-add-field")
    }

    /** D48: the search in "Mine spor" is ordinary text as well. */
    @Test
    fun finderExcludesAutofill() {
        var query by mutableStateOf("")
        compose.setContent { MineAndShared(null, query, FinderStatus.READY, true, true, "en", { query = it }, {}, {}, {}, {}) }
        assertExcluded("map-finder-search")
        node("map-finder-search").performTextReplacement("Lake")
        assertEquals("Lake", query)
    }

    /** R37 shows the name field after two fixes. */
    @Test
    fun ownTripsSearchExcludesAutofill() {
        var query by mutableStateOf("")
        compose.setContent {
            MyTracks(null, TrackVisibility(true), query, FinderStatus.READY, true, true, "en", { query = it }, {}, {}, { _, _ -> }, {}, {})
        }
        assertExcluded("map-mine-search")
        node("map-mine-search").performTextReplacement("Lake")
        assertEquals("Lake", query)
    }

    /** R37 shows the name field after two fixes. */
    @Test
    fun finishNameExcludesAutofill() {
        compose.setContent {
            FinishDialog(NumbersFormat.Text("0:03", "1", "0", "4"), "Walk", 2, false, {}, {}, {}, {})
        }
        assertExcluded("map-finish-name")
    }

    /** R31 renames the person's own trip. */
    @Test
    fun tripRenameExcludesAutofill() {
        compose.setContent { RenameTripDialog(TripAsk("walk", "Lake"), {}, {}) }
        assertExcluded("map-trip-rename-field")
    }
}
