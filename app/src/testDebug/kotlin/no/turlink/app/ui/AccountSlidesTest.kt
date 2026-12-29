package no.turlink.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.Dispatchers
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.FakeAccountApi
import no.turlink.app.account.FakeLocalData
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.MARI_PASSWORD
import no.turlink.app.ui.account.AccountScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The account screen as one that comes and goes (R43): its pages over one another, and what it shows on its way out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h960dp")
class AccountSlidesTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeAccountApi()
    private val model = AccountViewModel(api, InMemorySessionStore(), FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
    private var leaving by mutableStateOf(false)

    private fun screen() = compose.setContent { Behind(leaving) { AccountScreen(model, onBack = {}, onExport = {}) } }

    private fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    @Test
    fun `a sign-in leaves with the form it was made on, not with the profile`() {
        screen()
        compose.onNodeWithTag("account-login").assertExists()

        compose.runOnUiThread {
            leaving = true
            model.signInWithPassword(api.user.email, MARI_PASSWORD)
        }
        compose.waitForIdle()

        drawn("account-login").assertExists()
        drawn("account-profile").assertDoesNotExist()
        compose.onNodeWithTag("account-login").assertDoesNotExist()
    }

    @Test
    fun `a page slides over the one under it, and Back goes to it again`() {
        screen()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithTag("account-register-open").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(100)

        drawn("account-login").assertExists()
        compose.onNodeWithTag("account-login").assertDoesNotExist()
        compose.onNodeWithTag("account-register").assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        drawn("account-login").assertDoesNotExist()

        compose.onNodeWithTag("account-back").performClick()

        compose.onNodeWithTag("account-login").assertExists()
        drawn("account-register").assertDoesNotExist()
    }
}
