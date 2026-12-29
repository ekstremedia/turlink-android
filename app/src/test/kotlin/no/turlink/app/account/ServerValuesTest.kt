package no.turlink.app.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The one rule for everything the account screens show of the server (the settings, the user's fields, the passkeys and the
 * devices): a change that got no answer leaves the server's value unknown, and a read that set out before a change says nothing
 * about it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerValuesTest {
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

    private val AccountViewModel.passkeyNames get() = (signedIn.passkeys as? Remote.Loaded)?.value?.map { it.name }

    private val AccountViewModel.signInIds get() = (signedIn.signIns as? Remote.Loaded)?.value?.map { it.id }

    // The user's fields

    @Test
    fun `typing the old name again after a save with no answer sends it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.loseNextAnswer = true
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            advanceUntilIdle()

            viewModel.updateProfile(MARI.name, MARI.username, MARI.email)
            advanceUntilIdle()

            assertEquals(MARI.name, api.user.name)
            assertEquals(2, api.patches.size)
            assertEquals("only what was lost is sent again", ProfilePatch(name = MARI.name), api.patches.last())
        }

    @Test
    fun `an account read that set out before a save with no answer does not settle it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.loadAccount()
            runCurrent()

            api.accountUnavailable = true
            api.loseNextAnswer = true
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            runCurrent()
            late.complete(Unit)
            advanceUntilIdle()
            viewModel.updateProfile(MARI.name, MARI.username, MARI.email)
            advanceUntilIdle()

            assertEquals(MARI.name, api.user.name)
        }

    @Test
    fun `a new address with no answer asks for the password when the old one is typed again`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.loseNextAnswer = true
            viewModel.updateProfile(MARI.name, MARI.username, "ny@example.com", MARI_PASSWORD)
            advanceUntilIdle()

            viewModel.updateProfile(MARI.name, MARI.username, MARI.email)
            advanceUntilIdle()

            // The account holds the new address after all: it is read, so that the form sees a new address and opens the password.
            assertEquals(AccountMessage.PasswordRequired, viewModel.signedIn.message)
            assertEquals("ny@example.com", viewModel.signedIn.user.email)

            viewModel.updateProfile(MARI.name, MARI.username, MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(MARI.email, api.user.email)
        }

    // The settings

    @Test
    fun `another setting's answer does not settle a save that got none`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.holdNext = CompletableDeferred()
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceTimeBy(AccountViewModel.SETTING_PATIENCE_MS + 1)
            viewModel.updateSettings(SettingsPatch(acceptFriendRequests = false))
            advanceUntilIdle()

            // The first request may still reach the server: the value it shows is sent, not compared.
            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()

            assertEquals(SettingsPatch(shareGpx = false), api.patches.last().settings)
            assertEquals(2, api.patches.size)
        }

    @Test
    fun `a save with no answer that turns out saved loses its error line`() =
        runTest(dispatcher) {
            for (settle in listOf<AccountViewModel.() -> Unit>(
                { loadAccount() },
                { updateSettings(SettingsPatch(acceptFriendRequests = false)) },
            )) {
                val viewModel = signedIn()
                api.settings = api.settings.copy(shareGpx = false, acceptFriendRequests = true)
                viewModel.loadAccount()
                advanceUntilIdle()
                // The read that follows the lost save fails too, so the reason stands until one of the two shows the value.
                api.accountUnavailable = true
                api.loseNextAnswer = true
                viewModel.updateSettings(SettingsPatch(shareGpx = true))
                advanceUntilIdle()
                assertEquals(AccountMessage.Generic, viewModel.signedIn.refused[SettingName.ShareGpx])
                api.accountUnavailable = false

                viewModel.settle()
                advanceUntilIdle()

                assertEquals(null, viewModel.signedIn.refused[SettingName.ShareGpx])
                assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
            }
        }

    // After a save with no answer the account is read again

    @Test
    fun `a setting's save with no answer has the account read again, and the reason stays`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            // Changed on another device meanwhile, and the app's own save never reaches the server.
            api.settings = api.settings.copy(hideEndsMeters = 1000)
            api.dropNextRequest = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()

            assertEquals("what the server holds now", 1000, viewModel.signedIn.shownSettings?.hideEndsMeters)
            assertEquals(false, viewModel.signedIn.shownSettings?.shareGpx)
            assertEquals(AccountMessage.Generic, viewModel.signedIn.refused[SettingName.ShareGpx])
        }

    @Test
    fun `a profile save with no answer has the account read again, and the reason stays`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.loseNextAnswer = true
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            advanceUntilIdle()

            assertEquals("Mari Ny", viewModel.signedIn.user.name)
            assertEquals("Mari Ny", store.stored?.user?.name)
            assertEquals(AccountMessage.Unreachable, viewModel.signedIn.refusalAt(AccountPlace.Profile))
        }

    @Test
    fun `the read after a profile save with no answer does not settle it, for the request may still arrive`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.dropNextRequest = true
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            advanceUntilIdle()

            viewModel.updateProfile(MARI.name, MARI.username, MARI.email)
            advanceUntilIdle()

            assertEquals("the name the person went back to is sent", ProfilePatch(name = MARI.name), api.patches.lastOrNull())
        }

    // A lost save that landed

    @Test
    fun `a save that turns out to have landed takes away its own reason alone, not a later press's`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.accountUnavailable = true
            api.loseNextAnswer = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()

            api.failure = ApiResult.Throttled
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            api.failure = null
            api.accountUnavailable = false
            viewModel.loadAccount()
            advanceUntilIdle()

            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
            assertEquals(AccountMessage.Throttled, viewModel.signedIn.refused[SettingName.ShareGpx])
        }

    // Reads that overtake each other

    @Test
    fun `an older read of the passkeys does not take the place of a later one`() =
        runTest(dispatcher) {
            api.givenPasskey("one", "Old")
            val viewModel = signedIn()
            val slow = CompletableDeferred<Unit>()
            api.holdNextAnswer = slow
            viewModel.loadPasskeys()
            runCurrent()
            api.givenPasskey("two", "New")
            viewModel.loadPasskeys()
            runCurrent()

            slow.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("Old", "New"), viewModel.passkeyNames)
        }

    @Test
    fun `an older read of the devices does not take the place of a later one`() =
        runTest(dispatcher) {
            api.signIns = listOf(appSignIn("app-1", current = true))
            val viewModel = signedIn()
            val slow = CompletableDeferred<Unit>()
            api.holdNextAnswer = slow
            viewModel.loadSignIns()
            runCurrent()
            api.signIns = api.signIns + appSignIn("app-2")
            viewModel.loadSignIns()
            runCurrent()

            slow.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("app-1", "app-2"), viewModel.signInIds)
        }

    @Test
    fun `an older read of the account does not take the place of a later one`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val slow = CompletableDeferred<Unit>()
            api.holdNextAnswer = slow
            viewModel.loadAccount()
            runCurrent()
            api.user = MARI.copy(name = "Mari B")
            api.settings = api.settings.copy(hideEndsMeters = 1000)
            viewModel.loadAccount()
            runCurrent()

            slow.complete(Unit)
            advanceUntilIdle()

            assertEquals("Mari B", viewModel.signedIn.user.name)
            assertEquals(1000, viewModel.signedIn.shownSettings?.hideEndsMeters)
        }

    @Test
    fun `an older read that answers stands when the later one could not be had`() =
        runTest(dispatcher) {
            api.givenPasskey("one", "Old")
            val viewModel = signedIn()
            val slow = CompletableDeferred<Unit>()
            api.holdNextAnswer = slow
            viewModel.loadPasskeys()
            runCurrent()
            api.dropNextRequest = true
            viewModel.loadPasskeys()
            runCurrent()

            slow.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("Old"), viewModel.passkeyNames)
        }

    // The lists

    @Test
    fun `a passkey that a read listed while it was being added is not listed twice`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            val device = FakePasskeyClient()
            val late = CompletableDeferred<Unit>()
            viewModel.addPasskey(
                object : PasskeyClient by device {
                    override suspend fun register(publicKeyJson: String) = device.register(publicKeyJson).also { api.holdNextAnswer = late }
                },
            )
            runCurrent()
            viewModel.loadPasskeys()
            runCurrent()

            late.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("Pixel 9"), viewModel.passkeyNames)
        }

    @Test
    fun `a read of the passkeys that set out before a removal does not bring the passkey back`() =
        runTest(dispatcher) {
            val gone = api.givenPasskey("one", "Pixel 9")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.loadPasskeys()
            runCurrent()

            viewModel.removePasskey(gone.id)
            runCurrent()
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals(emptyList<String>(), viewModel.passkeyNames)
        }

    @Test
    fun `a first read of the passkeys that a change overtook is read again`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.loadPasskeys()
            runCurrent()

            viewModel.addPasskey(FakePasskeyClient())
            runCurrent()
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("Pixel 9"), viewModel.passkeyNames)
        }

    @Test
    fun `a read of the devices that set out before a log out does not bring the device back`() =
        runTest(dispatcher) {
            api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"), appSignIn("app-3"))
            val viewModel = signedIn()
            viewModel.loadSignIns()
            advanceUntilIdle()
            for (end in listOf<AccountViewModel.() -> Unit>({ endSignIn("app-2") }, { endOtherSignIns() })) {
                val late = CompletableDeferred<Unit>()
                api.holdNextAnswer = late
                viewModel.loadSignIns()
                runCurrent()
                val before = viewModel.signInIds.orEmpty()

                viewModel.end()
                runCurrent()
                late.complete(Unit)
                advanceUntilIdle()

                assertEquals(api.signIns.map { it.id }, viewModel.signInIds)
                assertEquals(true, viewModel.signInIds.orEmpty().size < before.size)
            }
        }

    @Test
    fun `a change to a list that got no answer has the list read again`() =
        runTest(dispatcher) {
            val gone = api.givenPasskey("one", "Pixel 9")
            val renamed = api.givenPasskey("two", "Old name")
            api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"), appSignIn("app-3"))
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            viewModel.loadSignIns()
            advanceUntilIdle()

            fun lost(change: AccountViewModel.() -> Unit) {
                api.loseNextAnswer = true
                viewModel.change()
                advanceUntilIdle()
            }

            lost { removePasskey(gone.id) }
            assertEquals(listOf("Old name"), viewModel.passkeyNames)
            lost { renamePasskey(renamed.id, "New name") }
            assertEquals(listOf("New name"), viewModel.passkeyNames)
            val device = FakePasskeyClient()
            // The answer that is lost is the addition's, not the one of the options before it.
            viewModel.addPasskey(
                object : PasskeyClient by device {
                    override suspend fun register(publicKeyJson: String) = device.register(publicKeyJson).also { api.loseNextAnswer = true }
                },
            )
            advanceUntilIdle()
            assertEquals(listOf("New name", "Pixel 9"), viewModel.passkeyNames)
            lost { endSignIn("app-2") }
            assertEquals(listOf("app-1", "app-3"), viewModel.signInIds)
            lost { endOtherSignIns() }
            assertEquals(listOf("app-1"), viewModel.signInIds)
        }

    @Test
    fun `a list that is shown stays when it cannot be read again`() =
        runTest(dispatcher) {
            api.givenPasskey("one", "Pixel 9")
            api.signIns = listOf(appSignIn("app-1", current = true))
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            viewModel.loadSignIns()
            advanceUntilIdle()

            api.failure = ApiResult.Unreachable
            viewModel.loadPasskeys()
            viewModel.loadSignIns()
            advanceUntilIdle()

            assertEquals(listOf("Pixel 9"), viewModel.passkeyNames)
            assertEquals(listOf("app-1"), viewModel.signInIds)
        }
}
