package no.turlink.app.account

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * The settings of Sharing, which save themselves where they stand (map-screen R26, "As built on Android (the account pages)"), as the
 * site's `account/settings.ts` does it, and the offer of a passkey after registering (`account-passkey-offer`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsSaveTest {
    private val dispatcher = StandardTestDispatcher()
    private val api = FakeAccountApi()
    private val store = InMemorySessionStore()
    private val local = FakeLocalData()
    private val saved = AccountSettings(200, false, LinkLifetime.Days(30), true)

    @Before
    fun setMain() = Dispatchers.setMain(dispatcher)

    @After
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.started(): AccountViewModel =
        AccountViewModel(api, store, local, deviceName = { "Pixel 9" }, io = dispatcher).also { advanceUntilIdle() }

    private fun TestScope.signedIn(): AccountViewModel {
        store.stored = Session(api.issueToken(), MARI)
        return started()
    }

    private val AccountViewModel.signedIn get() = state.value as AccountUiState.SignedIn

    private fun patches() = api.patches.map { it.settings }

    @Test
    fun `a choice shows at once, locks nothing, and says saved when the server has it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val network = CompletableDeferred<Unit>()
            api.holdNext = network

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            runCurrent()

            assertEquals(500, viewModel.signedIn.shownSettings?.hideEndsMeters)
            assertEquals(Remote.Loaded(saved), viewModel.signedIn.settings)
            assertFalse(viewModel.signedIn.busy)

            network.complete(Unit)
            advanceUntilIdle()
            assertEquals(Remote.Loaded(saved.copy(hideEndsMeters = 500)), viewModel.signedIn.settings)
            assertEquals(500, viewModel.signedIn.shownSettings?.hideEndsMeters)
            assertEquals(AccountMessage.SettingSaved, viewModel.signedIn.notice)
            assertEquals(1, viewModel.signedIn.saves)
        }

    @Test
    fun `each press is one request with that setting alone, after the one on its way, and the last press wins`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val network = CompletableDeferred<Unit>()
            api.holdNext = network

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            runCurrent()
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 1000))
            runCurrent()
            assertEquals("only one request is out", 1, api.calls.count { it == "PATCH /api/me" })

            network.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                listOf(SettingsPatch(hideEndsMeters = 500), SettingsPatch(shareGpx = true), SettingsPatch(hideEndsMeters = 1000)),
                patches(),
            )
            assertEquals(saved.copy(hideEndsMeters = 1000, shareGpx = true), api.settings)
            assertEquals(api.settings, viewModel.signedIn.shownSettings)
        }

    @Test
    fun `PATCH me queues each measurement and a clear separately while another setting is in flight`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val network = CompletableDeferred<Unit>()
            api.holdNext = network
            val weight = SettingsPatch(weightKg = Measurement(72.5))
            val height = SettingsPatch(heightCm = Measurement(175))
            val clearWeight = SettingsPatch(weightKg = Measurement(null))
            viewModel.updateSettings(weight)
            runCurrent()
            viewModel.updateSettings(height)
            viewModel.updateSettings(clearWeight)
            assertEquals(saved.copy(heightCm = 175), viewModel.signedIn.shownSettings)
            network.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(weight, height, clearWeight), patches())
            assertEquals(listOf(MARI.id, MARI.id), local.statisticsCleared)
            assertEquals(saved.copy(heightCm = 175), api.settings)
            assertEquals(api.settings, viewModel.signedIn.shownSettings)
        }

    @Test
    fun `a choice taken back before it was sent is not sent at all`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val network = CompletableDeferred<Unit>()
            api.holdNext = network

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 200))
            network.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(SettingsPatch(shareGpx = true)), patches())
            assertEquals(200, viewModel.signedIn.shownSettings?.hideEndsMeters)
        }

    @Test
    fun `a refused setting goes back to the saved value with the reason under its row, and the others still go`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 5000))
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()

            assertEquals(200, viewModel.signedIn.shownSettings?.hideEndsMeters)
            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
            assertEquals(mapOf(SettingName.HideEnds to AccountMessage.OutOfRange), viewModel.signedIn.refused)

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            assertTrue("a new press of the row takes its reason away", viewModel.signedIn.refused.isEmpty())
            advanceUntilIdle()
        }

    @Test
    fun `without a network the control goes back, with the general reason, and too many tries say so`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()

            assertEquals(saved, viewModel.signedIn.shownSettings)
            assertEquals(mapOf(SettingName.ShareGpx to AccountMessage.Generic), viewModel.signedIn.refused)

            api.failure = ApiResult.Throttled
            viewModel.updateSettings(SettingsPatch(acceptFriendRequests = false))
            advanceUntilIdle()
            assertEquals(AccountMessage.Throttled, viewModel.signedIn.refused[SettingName.FriendRequests])

            // Both rows have been on the screen.
            viewModel.settingSeen(SettingName.ShareGpx)
            viewModel.settingSeen(SettingName.FriendRequests)
            viewModel.clearMessage()
            assertTrue("leaving the screen takes the reasons away", viewModel.signedIn.refused.isEmpty())
        }

    @Test
    fun `a save with no answer within 15 seconds goes back with the general reason`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.holdNext = CompletableDeferred()

            viewModel.updateSettings(SettingsPatch(linkLifetime = LinkLifetime.Never))
            advanceTimeBy(14_999)
            assertEquals(LinkLifetime.Never, viewModel.signedIn.shownSettings?.linkLifetime)

            advanceTimeBy(2)
            runCurrent()
            assertEquals(LinkLifetime.Days(30), viewModel.signedIn.shownSettings?.linkLifetime)
            assertEquals(AccountMessage.Generic, viewModel.signedIn.refused[SettingName.LinkDays])
        }

    @Test
    fun `an account read before a save does not bring the old value back`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val slowRead = CompletableDeferred<Unit>()
            api.holdNext = slowRead
            viewModel.loadAccount()
            runCurrent()

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            api.settingsOfNextRead = saved
            slowRead.complete(Unit)
            advanceUntilIdle()

            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
        }

    @Test
    fun `what waits is dropped with the login, and the next login saves its own`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val network = CompletableDeferred<Unit>()
            api.holdNext = network
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))

            viewModel.signOut()
            runCurrent()
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            runCurrent()
            viewModel.updateSettings(SettingsPatch(acceptFriendRequests = false))
            runCurrent()
            network.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "the old login's waiting press is never sent with the new token",
                listOf(SettingsPatch(acceptFriendRequests = false)),
                patches().filter { it?.shareGpx == null },
            )
            assertEquals(false, viewModel.signedIn.shownSettings?.acceptFriendRequests)
            assertEquals(200, viewModel.signedIn.shownSettings?.hideEndsMeters)
        }

    // The offer of a passkey

    @Test
    fun `a new account is offered a passkey until it is answered`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.register("Ola Nordmann", "ola", "ola@example.com", "a long password", OPEN_REGISTRATION)
            advanceUntilIdle()
            assertTrue(viewModel.signedIn.passkeyOffer)

            viewModel.dismissPasskeyOffer()
            assertFalse(viewModel.signedIn.passkeyOffer)
        }

    @Test
    fun `a login and a stored login are offered nothing`() =
        runTest(dispatcher) {
            val viewModel = started()
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertFalse(viewModel.signedIn.passkeyOffer)

            assertFalse(signedIn().signedIn.passkeyOffer)
        }

    // A save that got no answer

    @Test
    fun `after a save with no answer the old value is sent when pressed, for the server may hold the new one`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.accountUnavailable = true
            api.loseNextAnswer = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            assertEquals(false, viewModel.signedIn.shownSettings?.shareGpx)
            assertEquals(true, api.settings.shareGpx)

            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()

            assertEquals(false, api.settings.shareGpx)
        }

    @Test
    fun `the old value pressed while the first save is still out is sent when that one gets no answer`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.holdNext = CompletableDeferred()
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            runCurrent()
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 200))
            advanceUntilIdle()

            assertEquals(listOf(SettingsPatch(hideEndsMeters = 200)), patches())
        }

    @Test
    fun `an answer that is no answer of the contract is not trusted either, and too many tries change nothing`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Throttled
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            api.failure = null
            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()
            assertTrue("a 429 changed nothing on the server, so there is nothing to send", patches().isEmpty())

            api.failure = ApiResult.Unexpected(500)
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            // A 429 afterwards says nothing of what the server holds.
            api.failure = ApiResult.Throttled
            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()
            api.failure = null
            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()

            assertEquals(listOf(SettingsPatch(shareGpx = false)), patches())
        }

    @Test
    fun `reading the account again settles what the server holds`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.loseNextAnswer = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            viewModel.loadAccount()
            advanceUntilIdle()
            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()

            assertEquals("it is what the account holds now", 1, patches().size)
        }

    @Test
    fun `a read that set out before a save with no answer does not settle it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val slowRead = CompletableDeferred<Unit>()
            api.holdNextAnswer = slowRead
            viewModel.loadAccount()
            runCurrent()
            // The read that follows a lost save cannot be had here, so only the slow one could settle it.
            api.accountUnavailable = true
            api.loseNextAnswer = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            slowRead.complete(Unit)
            advanceUntilIdle()

            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            advanceUntilIdle()

            assertEquals(false, api.settings.shareGpx)
        }

    // A setting and the profile at once

    @Test
    fun `a setting's late answer does not put the old name back`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()

            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            // Not to idle: that would run out the save's 15 seconds.
            runCurrent()
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals("Mari Ny", viewModel.signedIn.user.name)
            assertEquals("Mari Ny", store.stored?.user?.name)
            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
        }

    @Test
    fun `a profile edit's late answer does not put the old setting back`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            runCurrent()

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals("Mari Ny", viewModel.signedIn.user.name)
            assertEquals(true, viewModel.signedIn.shownSettings?.shareGpx)
        }

    @Test
    fun `an account read that set out before a profile edit does not put the old name back`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.loadAccount()
            runCurrent()

            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            advanceUntilIdle()
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals("Mari Ny", viewModel.signedIn.user.name)
            assertEquals("Mari Ny", store.stored?.user?.name)
        }

    @Test
    fun `a press while the answer before it is being taken in is not lost`() =
        runTest(dispatcher) {
            val disk = GatedDispatcher(dispatcher)
            store.stored = Session(api.issueToken(), MARI)
            val viewModel = AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = disk)
            advanceUntilIdle()
            // Edited on the site meanwhile: the next answer carries a user the app has to write down.
            api.user = MARI.copy(name = "Mari B")
            disk.shut = true
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()

            viewModel.updateSettings(SettingsPatch(shareGpx = false))
            disk.open()
            advanceUntilIdle()

            assertEquals(false, api.settings.shareGpx)
            assertEquals(false, viewModel.signedIn.shownSettings?.shareGpx)
        }

    @Test
    fun `a passkey added while the list cannot be read ends the offer all the same`() =
        runTest(dispatcher) {
            val viewModel = started()
            viewModel.register("Ola Nordmann", "ola", "ola@example.com", "a long password", OPEN_REGISTRATION)
            advanceUntilIdle()
            api.passkeyListUnavailable = true
            viewModel.loadPasskeys()
            advanceUntilIdle()

            viewModel.addPasskey(FakePasskeyClient())
            advanceUntilIdle()

            assertEquals(PasskeyOffer.Taken, viewModel.signedIn.offer)
        }

    // A killed process

    @Test
    fun `an unanswered offer survives a killed process, and an answered one stays answered`() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()

            fun restarted() =
                AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher, kept = handle)
                    .also { advanceUntilIdle() }
            restarted().register("Ola Nordmann", "ola", "ola@example.com", "a long password", OPEN_REGISTRATION)
            advanceUntilIdle()

            val second = restarted()
            assertTrue(second.signedIn.passkeyOffer)
            second.dismissPasskeyOffer()

            assertFalse(restarted().signedIn.passkeyOffer)
        }

    @Test
    fun `an offer kept for one account is not made to another`() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()
            AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher, kept = handle)
                .also { advanceUntilIdle() }
                .register("Ola Nordmann", "ola", "ola@example.com", "a long password", OPEN_REGISTRATION)
            advanceUntilIdle()

            store.stored = Session(api.issueToken(), MARI)
            val other = AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher, kept = handle)
            advanceUntilIdle()

            assertFalse(other.signedIn.passkeyOffer)
        }

    // What a setting says, and when

    @Test
    fun `a reason whose row has not been on the screen is still there when it is`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNext = late
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            api.failure = ApiResult.Throttled
            late.complete(Unit)
            advanceUntilIdle()
            api.failure = null

            // The way to the settings, and on again without having scrolled to the row.
            viewModel.clearMessage()
            viewModel.clearMessage()
            assertEquals(AccountMessage.Throttled, viewModel.signedIn.refused[SettingName.ShareGpx])

            // And away again, now that it has been there to read.
            viewModel.settingSeen(SettingName.ShareGpx)
            viewModel.clearMessage()
            assertTrue(viewModel.signedIn.refused.isEmpty())
        }

    @Test
    fun `a setting saved while something else is under way says Saved when that ends`() =
        runTest(dispatcher) {
            val passkey = api.givenPasskey("one", "Pixel 9")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.removePasskey(passkey.id)
            runCurrent()

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            assertEquals(null, viewModel.signedIn.notice)
            late.complete(Unit)
            advanceUntilIdle()

            assertEquals(AccountMessage.SettingSaved, viewModel.signedIn.notice)
        }

    @Test
    fun `a setting's answer does not take Profile saved away before it is seen`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val late = CompletableDeferred<Unit>()
            api.holdNextAnswer = late
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            viewModel.updateProfile("Mari Ny", MARI.username, MARI.email)
            runCurrent()

            late.complete(Unit)
            advanceUntilIdle()

            assertEquals(AccountMessage.ProfileSaved, viewModel.signedIn.message)
        }

    @Test
    fun `Not now while the offer's passkey is being asked for leaves the device alone`() =
        runTest(dispatcher) {
            for (oldLogin in listOf(false, true)) {
                val viewModel = started()
                viewModel.register("Ola Nordmann", "ola$oldLogin", "ola.$oldLogin@example.com", "a long password", OPEN_REGISTRATION)
                advanceUntilIdle()
                api.oldLogin = oldLogin
                val device = FakePasskeyClient()
                val late = CompletableDeferred<Unit>()
                api.holdNext = late
                viewModel.addPasskey(device, inOffer = true)
                runCurrent()

                viewModel.dismissPasskeyOffer()
                late.complete(Unit)
                advanceUntilIdle()

                assertTrue("the device was asked", device.requests.isEmpty())
                assertTrue(api.passkeys.isEmpty())
                assertEquals(null, viewModel.signedIn.passwordAsk)
                assertEquals(null, viewModel.signedIn.message)
                assertFalse(viewModel.signedIn.busy)
                viewModel.signOut()
                advanceUntilIdle()
            }
        }

    @Test
    fun `a taken offer survives a killed process, also once the passkey is removed`() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()

            fun restarted() =
                AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher, kept = handle)
                    .also { advanceUntilIdle() }
            val first = restarted()
            first.register("Ola Nordmann", "ola", "ola@example.com", "a long password", OPEN_REGISTRATION)
            advanceUntilIdle()
            first.addPasskey(FakePasskeyClient(), inOffer = true)
            advanceUntilIdle()

            val second = restarted()
            assertEquals(PasskeyOffer.Taken, second.signedIn.offer)
            second.removePasskey(
                api.passkeys.values
                    .single()
                    .id,
            )
            advanceUntilIdle()

            assertEquals(PasskeyOffer.Taken, restarted().signedIn.offer)
        }

    @Test
    fun `logging out, deleting the account and Remove everything take the saved offer with them`() =
        runTest(dispatcher) {
            val leaving =
                listOf<AccountViewModel.() -> Unit>({ signOut() }, { deleteAccount("a long password") }, { removeEverything() })
            leaving.forEachIndexed { index, leave ->
                val handle = SavedStateHandle()
                val viewModel =
                    AccountViewModel(api, store, FakeLocalData(), deviceName = { "Pixel 9" }, io = dispatcher, kept = handle)
                        .also { advanceUntilIdle() }
                viewModel.register("Ola Nordmann", "ola$index", "ola.$index@example.com", "a long password", OPEN_REGISTRATION)
                advanceUntilIdle()
                val user = viewModel.signedIn.user
                assertEquals("${user.id}:Open", handle.get<String>("passkeyOffer"))

                viewModel.leave()
                advanceUntilIdle()

                assertTrue(viewModel.state.value is AccountUiState.SignedOut)
                assertEquals(null, handle.get<String>("passkeyOffer"))
                store.stored = null
            }
        }

    /** A disk that can be made to wait: while [shut], what is handed to it is held until [open]. */
    private class GatedDispatcher(
        private val through: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var shut = false
        private val held = mutableListOf<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (shut) held += context to block else through.dispatch(context, block)
        }

        fun open() {
            shut = false
            held.forEach { (context, block) -> through.dispatch(context, block) }
            held.clear()
        }
    }
}
