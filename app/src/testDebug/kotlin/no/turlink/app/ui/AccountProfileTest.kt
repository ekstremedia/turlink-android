package no.turlink.app.ui

import android.app.Application
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import no.turlink.app.BuildConfig
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.ApiResult
import no.turlink.app.account.FakeAccountApi
import no.turlink.app.account.FakeLocalData
import no.turlink.app.account.FakePasskeyClient
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.MARI_PASSWORD
import no.turlink.app.account.OPEN_REGISTRATION
import no.turlink.app.account.PasskeyOutcome
import no.turlink.app.account.Session
import no.turlink.app.account.appSignIn
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.ui.account.AccountField
import no.turlink.app.ui.account.AccountScreen
import no.turlink.app.ui.account.FieldKind
import no.turlink.app.ui.account.initialsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The profile as the site lays it out (D64): its rows and what folds out of them, the offer of a passkey to a new account
 * (`account-passkey-offer`), and "Change password", which opens the site.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w420dp-h960dp", shadows = [AutofillTest.DialogWindow::class])
class AccountProfileTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeAccountApi()
    private val store = InMemorySessionStore()
    private var friends = 0
    private var stats = 0
    private var left = 0

    private fun model() = AccountViewModel(api, store, FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)

    private fun signedInScreen(): AccountViewModel {
        store.stored = Session(api.issueToken(), api.user)
        return model().also { show(it) }
    }

    private val device = FakePasskeyClient()

    private fun show(model: AccountViewModel) =
        compose.setContent {
            AccountScreen(
                model,
                onBack = { left++ },
                onExport = {},
                onOpenFriends = { friends++ },
                onStats = { stats++ },
                passkeyClient = { device },
            )
        }

    /** The one line of refusal on the screen, which has to stand inside [tag]. */
    private fun assertRefusalIn(tag: String) {
        compose.onAllNodesWithTag("account-error").assertCountEquals(1)
        node("account-error").assert(hasAnyAncestor(hasTestTag(tag)))
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    private fun inside(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun register(model: AccountViewModel) =
        compose.runOnUiThread { model.register("Ola Nordmann", "ola", "ola@example.com", MARI_PASSWORD, OPEN_REGISTRATION) }

    @Test
    fun `editing the name, username and email together requires the current password and saves all three`() {
        signedInScreen()
        node("account-edit-open").performScrollTo().performClick()
        node("account-field-name").performTextReplacement("Maja Hansen")
        node("account-field-username").performTextReplacement("my_choice")
        node("account-field-email").performTextReplacement("maja@example.test")
        node("account-submit").assertIsNotEnabled()
        node("account-field-current-password").performTextReplacement(MARI_PASSWORD)
        node("account-submit").performScrollTo().performClick()
        node("account-profile").assertExists()
        assertEquals("Maja Hansen", api.user.name)
        assertEquals("my_choice", api.user.username)
        assertEquals("maja@example.test", api.user.email)
        assertEquals(api.user, store.stored?.user)
        assertEquals(1, api.calls.count { it == "PATCH /api/me" })
        assertEquals(0, api.calls.count { it == "POST /api/auth/username" })
    }

    @Test
    fun `the profile has the person, the site's rows, the four settings and the way out`() {
        signedInScreen()

        node("account-name").assertTextEquals("Mari Berg")
        inside("account-email-address").assertTextEquals(api.user.email)
        node("map-setting-share-hide-ends").assertExists()
        node("map-setting-friend-requests").assertExists()
        node("account-logout").assertExists()
        node("account-delete").assertExists()
        node("account-passkey-offer").assertDoesNotExist()

        node("profile-friends").performScrollTo().performClick()
        assertEquals(1, friends)
        node("profile-stats").performScrollTo().performClick()
        assertEquals(1, stats)
        node("account-back").performScrollTo().performClick()
        assertEquals(1, left)
    }

    @Test
    fun `PATCH me saves each measurement on focus loss or Done, and a blank clears it`() {
        signedInScreen()
        node("profile-weight").performScrollTo().performClick().performTextReplacement("72,5")
        assertEquals(0, api.patches.size)
        node("profile-height").performScrollTo().performClick().performTextReplacement("175")
        node("profile-height").performImeAction()
        compose.waitForIdle()
        assertEquals(72.5, api.settings.weightKg)
        assertEquals(175, api.settings.heightCm)
        assertEquals(2, api.patches.size)
        node("profile-weight").performScrollTo().performClick().performTextReplacement("")
        node("profile-weight").performImeAction()
        compose.waitForIdle()
        assertNull(api.settings.weightKg)
        assertEquals(175, api.settings.heightCm)
    }

    @Test
    fun `invalid input restores saved weight and a refused PATCH me explains why beside the field`() {
        api.settings = api.settings.copy(weightKg = 72.5)
        signedInScreen()
        val weight = node("profile-weight")
        weight.performScrollTo().performClick().performTextReplacement("72,57")
        weight.performImeAction()
        node("profile-weight-error").assertExists()
        assertEquals("72,5", weight.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        assertEquals(0, api.patches.size)

        api.failure = ApiResult.Throttled
        node("profile-height").performScrollTo().performClick().performTextReplacement("175")
        node("profile-height").performImeAction()
        node("profile-height-error").assertExists()
        assertNull(api.settings.heightCm)
    }

    @Test
    @Config(qualifiers = "nb-w360dp-h480dp")
    fun `the Statistics link for adding weight scrolls directly to the field`() {
        store.stored = Session(api.issueToken(), api.user)
        val model = model()
        compose.setContent { AccountScreen(model, onBack = {}, onExport = {}, showMeasurements = true) }
        node("profile-weight").assertIsDisplayed()
    }

    @Test
    fun `the passkeys and the signed-in devices fold out of their rows`() {
        signedInScreen()
        node("account-passkeys").assertDoesNotExist()
        node("account-sign-ins").assertDoesNotExist()

        node("account-passkeys-open").performScrollTo().performClick()
        node("account-passkeys").assertExists()
        node("account-passkey-add").assertExists()
        node("account-sign-ins-open").performScrollTo().performClick()
        node("account-sign-ins").assertExists()

        node("account-passkeys-open").performScrollTo().performClick()
        node("account-passkeys").assertDoesNotExist()
    }

    @Test
    fun `unfolding the devices reads them again`() {
        api.signIns = listOf(appSignIn("app-1", current = true))
        signedInScreen()

        // A login from somewhere else, after the profile was opened.
        api.signIns = api.signIns + appSignIn("app-2")
        node("account-sign-ins-open").performScrollTo().performClick()

        node("account-sign-in-app-2").assertExists()
    }

    @Test
    fun `a new account is offered a passkey on its profile, and Not now puts the offer away`() {
        val model = model()
        show(model)
        register(model)
        node("account-passkey-offer").assertIsDisplayed()

        node("account-passkey-offer-later").performScrollTo().performClick()

        node("account-passkey-offer").assertDoesNotExist()
        node("account-profile").assertExists()
    }

    @Test
    fun `a refusal is said at its section, not over the way out`() {
        api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"))
        signedInScreen()
        node("account-sign-ins-open").performScrollTo().performClick()

        api.failure = ApiResult.Unreachable
        node("account-sign-in-end-app-2").performScrollTo().performClick()

        assertRefusalIn("account-sign-ins")
    }

    @Test
    @Config(qualifiers = "nb-w360dp-h480dp")
    fun `a refused log out of a device scrolls into view, with the list open and folded since`() {
        api.signIns = listOf(appSignIn("app-1", current = true)) + (2..5).map { appSignIn("app-$it") }
        signedInScreen()
        node("account-sign-ins-open").performScrollTo().performClick()
        api.failure = ApiResult.Unreachable
        node("account-sign-in-end-app-2").performScrollTo().performClick()
        compose.waitForIdle()
        node("account-error").assertIsDisplayed()

        // Pressed again from higher up, and refused the same way at once: it is brought into view again.
        node("account-name").performScrollTo()
        node("account-sign-in-end-app-2").performScrollTo()
        node("account-error").assertIsNotDisplayed()
        node("account-sign-in-end-app-2").performClick()
        node("account-error").assertIsDisplayed()

        // The same, with the list folded while the answer is on its way.
        api.failure = null
        val answer = CompletableDeferred<Unit>()
        api.holdNext = answer
        node("account-sign-in-end-app-2").performScrollTo().performClick()
        node("account-sign-ins-open").performScrollTo().performClick()
        node("account-sign-ins").assertDoesNotExist()
        node("account-name").performScrollTo()
        api.failure = ApiResult.Unreachable
        compose.runOnUiThread { answer.complete(Unit) }
        compose.waitForIdle()

        node("account-error").assertIsDisplayed()
    }

    @Test
    fun `a passkey that could not be removed is said in the list of passkeys`() {
        val passkey = api.givenPasskey("elsewhere", "Pixel 9")
        signedInScreen()
        node("account-passkeys-open").performScrollTo().performClick()

        api.failure = ApiResult.Throttled
        node("account-passkey-remove-${passkey.id}").performScrollTo().performClick()
        node("account-passkey-remove-confirm").performClick()

        assertRefusalIn("account-passkeys")
    }

    @Test
    fun `a setting's Saved does not turn up in the edit form`() {
        signedInScreen()
        val answer = CompletableDeferred<Unit>()
        api.holdNext = answer
        node("map-setting-share-gpx").performScrollTo().performClick()
        node("account-edit-open").performScrollTo().performClick()

        compose.runOnUiThread { answer.complete(Unit) }
        compose.waitForIdle()

        node("account-edit").assertExists()
        node("account-notice").assertDoesNotExist()
    }

    @Test
    fun `a reason a setting was not saved is gone once the profile that showed it is left`() {
        val model = signedInScreen()
        api.failure = ApiResult.Throttled
        node("map-setting-share-gpx").performScrollTo().performClick()
        inside("map-setting-share-gpx-error").assertExists()

        compose.runOnUiThread { model.clearMessage() }

        inside("map-setting-share-gpx-error").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "nb-w360dp-h480dp")
    fun `a setting's reason that arrived below the window is still there when its row is scrolled to`() {
        val model = signedInScreen()
        val answer = CompletableDeferred<Unit>()
        api.holdNext = answer
        node("map-setting-share-gpx").performScrollTo().performClick()
        node("account-name").performScrollTo()
        api.failure = ApiResult.Throttled
        compose.runOnUiThread { answer.complete(Unit) }
        compose.waitForIdle()
        inside("map-setting-share-gpx-error").assertIsNotDisplayed()

        // Away and back without having scrolled down to it.
        compose.runOnUiThread { model.clearMessage() }
        inside("map-setting-share-gpx-error").assertExists()

        inside("map-setting-share-gpx-error").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        compose.runOnUiThread { model.clearMessage() }
        inside("map-setting-share-gpx-error").assertDoesNotExist()
    }

    @Test
    fun `a removal that failed while the edit page was open is said in the list on the way back, once`() {
        val passkey = api.givenPasskey("elsewhere", "Pixel 9")
        val model = signedInScreen()
        node("account-passkeys-open").performScrollTo().performClick()
        val answer = CompletableDeferred<Unit>()
        api.holdNext = answer
        node("account-passkey-remove-${passkey.id}").performScrollTo().performClick()
        node("account-passkey-remove-confirm").performClick()
        // The pencil waits while something is under way; the e-mail row opens the same page.
        inside("account-email-address").performScrollTo().performClick()

        api.failure = ApiResult.Throttled
        compose.runOnUiThread { answer.complete(Unit) }
        compose.waitForIdle()
        api.failure = null
        node("account-edit-cancel").performScrollTo().performClick()

        assertRefusalIn("account-passkeys")
        compose.waitForIdle()
        compose.runOnUiThread { model.clearMessage() }
        node("account-error").assertDoesNotExist()
    }

    // The offer's own "Add passkey"

    private fun offered(): AccountViewModel = model().also { show(it) }.also { register(it) }

    @Test
    fun `the offer's button makes a passkey and the person stays on the profile`() {
        val model = offered()

        node("account-passkey-offer-add").performScrollTo().performClick()

        node("account-passkey-offer").assertDoesNotExist()
        node("account-profile").assertExists()
        node("account-passkeys").assertDoesNotExist()
        assertEquals(1, api.passkeys.size)
        assertEquals(0, left)
        // Not arrived: the map and the welcome wait until the page is left.
        assertEquals(false, arrivedSide(model.state.value))
    }

    @Test
    fun `a passkey added from the offer and then removed does not bring the offer back`() {
        val model = offered()
        node("account-passkey-offer-add").performScrollTo().performClick()
        val added = api.passkeys.values.single()

        compose.runOnUiThread { model.removePasskey(added.id) }

        assertEquals(0, api.passkeys.size)
        node("account-passkey-offer").assertDoesNotExist()
    }

    @Test
    fun `what the device refuses is said inside the offer`() {
        device.outcome = PasskeyOutcome.Failed
        offered()

        node("account-passkey-offer-add").performScrollTo().performClick()

        assertRefusalIn("account-passkey-offer")
    }

    @Test
    fun `a refusal of something else is not said inside the offer`() {
        api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"))
        offered()
        node("account-sign-ins-open").performScrollTo().performClick()

        api.failure = ApiResult.Unreachable
        node("account-sign-in-end-app-2").performScrollTo().performClick()

        assertRefusalIn("account-sign-ins")
    }

    @Test
    fun `the offer asks for the password while the list is folded`() {
        offered()
        api.oldLogin = true

        node("account-passkey-offer-add").performScrollTo().performClick()
        node("account-passkeys").assertDoesNotExist()
        node("account-passkey-password").performTextInput(MARI_PASSWORD)
        node("account-passkey-password-confirm").performClick()

        node("account-passkey-offer").assertDoesNotExist()
        node("account-profile").assertExists()
        assertEquals(1, api.passkeys.size)
    }

    @Test
    fun `the offer goes once the account has a passkey`() {
        val model = model()
        show(model)
        register(model)
        node("account-passkey-offer").assertExists()

        api.givenPasskey("elsewhere", "Pixel 9")
        compose.runOnUiThread { model.loadPasskeys() }

        node("account-passkey-offer").assertDoesNotExist()
    }

    @Test
    fun `change password opens the site's page and sends nothing of the account along`() {
        signedInScreen()
        node("account-edit-open").performScrollTo().performClick()

        node("account-password-change").performScrollTo().performClick()

        val opened = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(ApiEndpoint.profileEditUrl(BuildConfig.API_BASE_URL, "nb"), opened.dataString)
        assertNull(opened.data?.query)
        assertNull(opened.data?.fragment)
        assertNull(opened.data?.userInfo)
        assertNull(opened.extras)
    }

    @Test
    fun `the avatar holds the first letters of the first and the last word`() {
        assertEquals("MB", initialsOf("Mari Berg"))
        assertEquals("OK", initialsOf("  ola   nordmann  kvam "))
        assertEquals("M", initialsOf("Mari"))
        assertEquals("", initialsOf("   "))
    }

    /** A tap beside a short address must put the cursor after it, not leave it where it was: the text is as wide as its box. */
    @Test
    fun `a tap on the empty part of a field puts the cursor at the end of its text`() {
        compose.setContent { AccountField("ab", {}, "E-post", "account-field-email", FieldKind.Email) }
        node("account-field-email").performClick()
        node("account-field-email").performTextInputSelection(TextRange(0))

        node("account-field-email").performTouchInput { click(Offset(right * 0.8f, height * 0.7f)) }

        val selection = node("account-field-email").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(TextRange(2), selection)
    }
}
