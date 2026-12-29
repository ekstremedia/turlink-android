package no.turlink.app.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * A refusal that nobody has seen is not taken away: an action that fails after the person left its page is said when its place
 * is next on the screen. Leaving a page is [AccountViewModel.clearMessage].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnreadRefusalTest {
    private val dispatcher = StandardTestDispatcher()
    private val api = FakeAccountApi()
    private val store = InMemorySessionStore()

    @Before
    fun setMain() = Dispatchers.setMain(dispatcher)

    @After
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.signedIn(): AccountViewModel {
        store.stored = Session(api.issueToken(), MARI)
        return AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher)
            .also { advanceUntilIdle() }
    }

    private val AccountViewModel.signedIn get() = state.value as AccountUiState.SignedIn

    private fun AccountViewModel.refusalAt(place: AccountPlace) = signedIn.refusalAt(place)

    /** Presses [action], leaves the page before its answer, and lets the answer be a refusal. */
    private fun TestScope.failsAfterLeaving(
        viewModel: AccountViewModel,
        action: AccountViewModel.() -> Unit,
    ) {
        val late = CompletableDeferred<Unit>()
        api.holdNext = late
        viewModel.action()
        runCurrent()
        viewModel.clearMessage()
        api.failure = ApiResult.Throttled
        late.complete(Unit)
        advanceUntilIdle()
        api.failure = null
        // The way to wherever the person goes next, and back again.
        viewModel.clearMessage()
        viewModel.clearMessage()
    }

    private fun failures(): List<Pair<AccountPlace, AccountViewModel.() -> Unit>> {
        val passkey = api.givenPasskey("one", "Pixel 9")
        api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"))
        return listOf(
            AccountPlace.Passkeys to { removePasskey(passkey.id) },
            AccountPlace.SignIns to { endSignIn("app-2") },
            AccountPlace.Profile to { updateProfile("Mari Ny", MARI.username, MARI.email) },
        )
    }

    @Test
    fun `a failure that came after the page was left is still at its place`() =
        runTest(dispatcher) {
            for ((place, action) in failures()) {
                val viewModel = signedIn()
                failsAfterLeaving(viewModel, action)
                assertEquals(place.name, AccountMessage.Throttled, viewModel.refusalAt(place))
            }
        }

    @Test
    fun `an action somewhere else does not take an unseen failure away, and a new try there does`() =
        runTest(dispatcher) {
            val (passkeys, signIns) = failures()
            val viewModel = signedIn()
            failsAfterLeaving(viewModel, passkeys.second)

            failsAfterLeaving(viewModel, signIns.second)
            assertEquals(AccountMessage.Throttled, viewModel.refusalAt(AccountPlace.Passkeys))
            assertEquals(AccountMessage.Throttled, viewModel.refusalAt(AccountPlace.SignIns))

            passkeys.second(viewModel)
            advanceUntilIdle()
            assertNull(viewModel.refusalAt(AccountPlace.Passkeys))
            assertEquals(AccountMessage.Throttled, viewModel.refusalAt(AccountPlace.SignIns))
        }

    @Test
    fun `a failure goes with the login it was of`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            failsAfterLeaving(viewModel, failures().first().second)

            viewModel.signOut()
            advanceUntilIdle()
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()

            assertNull(viewModel.refusalAt(AccountPlace.Passkeys))
        }
}
