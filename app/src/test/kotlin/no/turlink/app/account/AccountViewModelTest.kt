package no.turlink.app.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * The account flows end to end against a fake of the contract and a fake device: registering and
 * logging in both ways, restoring a login at start, the profile, the settings, passkeys, logging
 * out, deleting the account, removing everything from the device, and every refusal along the way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val api = FakeAccountApi()
    private val store = InMemorySessionStore()
    private val local = FakeLocalData()
    private val device = FakePasskeyClient()

    @Before
    fun setMain() = Dispatchers.setMain(dispatcher)

    @After
    fun resetMain() = Dispatchers.resetMain()

    /** A view model that has finished starting. */
    private fun TestScope.started(): AccountViewModel =
        AccountViewModel(api, store, local, deviceName = { "Pixel 9" }, io = dispatcher).also { advanceUntilIdle() }

    /** A view model signed in as Mari from a stored login. */
    private fun TestScope.signedIn(): AccountViewModel {
        store.stored = Session(api.issueToken(), MARI)
        return started()
    }

    private fun AccountViewModel.signedInState() = state.value as AccountUiState.SignedIn

    /** What a signed-in Mari with [passkeys] shows, her settings loaded as the fake holds them. */
    private fun signedInAs(
        passkeys: Remote<List<Passkey>>,
        message: AccountMessage? = null,
        user: AccountUser = MARI,
    ) = AccountUiState.SignedIn(
        user,
        passkeys,
        Remote.Loaded(api.settings),
        message = message,
        // A line about a passkey is said at the list of them.
        messageAt = if (message == null) AccountPlace.Profile else AccountPlace.Passkeys,
    )

    /** The state without the count of actions that have ended, which says nothing of what is shown. */
    private fun AccountViewModel.shown() = (state.value as AccountUiState.SignedIn).copy(answers = 0)

    // Starting

    @Test
    fun `starts signed out when nothing is stored, without calling the server`() =
        runTest(dispatcher) {
            val viewModel = AccountViewModel(api, store, local, { "Pixel 9" }, dispatcher)
            assertEquals(AccountUiState.Starting, viewModel.state.value)

            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertTrue(api.calls.isEmpty())
        }

    @Test
    fun `a stored login is shown at once and then refreshed from the server`() =
        runTest(dispatcher) {
            val token = api.issueToken()
            store.stored = Session(token, MARI)
            api.user = MARI.copy(name = "Mari Berg Lien")

            val viewModel = started()

            assertEquals("Mari Berg Lien", viewModel.signedInState().user.name)
            assertEquals(Remote.Loaded(api.settings), viewModel.signedInState().settings)
            assertEquals(Session(token, api.user), store.stored)
            assertEquals(listOf("GET /api/me"), api.calls)
        }

    @Test
    fun `without coverage a stored login stays signed in with the stored name`() =
        runTest(dispatcher) {
            store.stored = Session(api.issueToken(), MARI)
            api.failure = ApiResult.Unreachable

            val viewModel = started()

            assertEquals(MARI, viewModel.signedInState().user)
            assertEquals(Remote.Unavailable, viewModel.signedInState().settings)
            assertNull(viewModel.signedInState().message)
            assertEquals(MARI, store.stored?.user)
        }

    @Test
    fun `a stored login whose token is revoked signs out and is forgotten, keeping the device's data`() =
        runTest(dispatcher) {
            store.stored = Session("tok-revoked", MARI)

            val viewModel = started()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
            assertNull(store.stored)
            // A plain 401 is not a deleted account: what the device holds stays, locked (R23).
            assertEquals(0, local.accountDataErased)
            assertEquals(0, local.everythingErased)
        }

    // Email and password

    @Test
    fun `logs in with email and password and keeps the token`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.signInWithPassword(" mari@example.com ", MARI_PASSWORD)
            assertEquals(AccountUiState.SignedOut(busy = true), viewModel.state.value)
            advanceUntilIdle()

            assertEquals(MARI, viewModel.signedInState().user)
            assertEquals("Pixel 9", api.lastDeviceName)
            assertTrue(store.stored!!.token in api.tokens)
            assertEquals(MARI, store.stored!!.user)
            // The settings come with the account, right after the login.
            assertEquals(listOf("POST /api/auth/login", "GET /api/me"), api.calls)
            assertEquals(Remote.Loaded(api.settings), viewModel.signedInState().settings)
        }

    @Test
    fun `a wrong password says so and stores nothing`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.signInWithPassword("mari@example.com", "wrong")
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.WrongCredentials, completedAttempts = 1), viewModel.state.value)
            assertNull(store.stored)
        }

    @Test
    fun `too many attempts, no coverage and a server fault each get their own line`() =
        runTest(dispatcher) {
            val viewModel = started()
            val lines =
                mapOf(
                    ApiResult.Throttled to AccountMessage.Throttled,
                    ApiResult.Unreachable to AccountMessage.Unreachable,
                    ApiResult.Unexpected(500) to AccountMessage.Unknown,
                    ApiResult.Refused("account.error.something_new") to AccountMessage.Unknown,
                )

            lines.entries.forEachIndexed { index, (failure, line) ->
                api.failure = failure
                viewModel.signInWithPassword("mari@example.com", MARI_PASSWORD)
                advanceUntilIdle()

                assertEquals(AccountUiState.SignedOut(message = line, completedAttempts = index + 1), viewModel.state.value)
            }
        }

    @Test
    fun `a second tap while a login is under way does nothing`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.signInWithPassword("mari@example.com", MARI_PASSWORD)
            viewModel.signInWithPassword("mari@example.com", MARI_PASSWORD)
            viewModel.signInWithPasskey(device)
            viewModel.register("Mari Berg", "mariberg", "mari@example.com", "correct horse", OPEN_REGISTRATION)
            advanceUntilIdle()

            assertEquals(listOf("POST /api/auth/login", "GET /api/me"), api.calls)
        }

    // Registering

    @Test
    fun `registers an account and is signed in as it, with no line of its own (the map says the welcome, D41)`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.register(" Kari Nord ", " karinord ", " Kari@Example.com ", "a long password", OPEN_REGISTRATION)
            assertEquals(AccountUiState.SignedOut(busy = true), viewModel.state.value)
            advanceUntilIdle()

            val kari = AccountUser(api.user.id, "Kari Nord", "karinord", "kari@example.com")
            assertEquals(kari, api.user)
            assertEquals(kari, viewModel.signedInState().user)
            assertNull(viewModel.signedInState().message)
            assertEquals("Pixel 9", api.lastDeviceName)
            assertEquals(Session(store.stored!!.token, kari), store.stored)
            assertTrue(store.stored!!.token in api.tokens)
            assertEquals(listOf("POST /api/auth/register", "GET /api/me"), api.calls)
        }

    @Test
    fun `a refused registration says which rule it broke and stores nothing`() =
        runTest(dispatcher) {
            val viewModel = started()
            val refusals =
                mapOf(
                    Triple("", "karinord", "kari@example.com") to AccountMessage.NameRequired,
                    Triple("Kari", TAKEN, "kari@example.com") to AccountMessage.UsernameTaken,
                    Triple("Kari", "karinord", TAKEN) to AccountMessage.EmailTaken,
                )

            refusals.entries.forEachIndexed { index, (fields, line) ->
                viewModel.register(fields.first, fields.second, fields.third, "a long password", OPEN_REGISTRATION)
                advanceUntilIdle()

                assertEquals(AccountUiState.SignedOut(message = line, completedAttempts = index + 1), viewModel.state.value)
            }
            viewModel.register("Kari", "karinord", "kari@example.com", "short", OPEN_REGISTRATION)
            advanceUntilIdle()
            assertEquals(
                AccountUiState.SignedOut(message = AccountMessage.PasswordShort, completedAttempts = refusals.size + 1),
                viewModel.state.value,
            )
            assertNull(store.stored)
        }

    // Passkey login

    @Test
    fun `logs in with a passkey - options, the device's answer, then the token`() =
        runTest(dispatcher) {
            api.givenPasskey(FakePasskeyClient.DEVICE_CREDENTIAL, "Pixel 9")
            val viewModel = started()

            viewModel.signInWithPasskey(device)
            advanceUntilIdle()

            assertEquals(
                listOf("POST /api/auth/passkey/options", "POST /api/auth/passkey", "GET /api/me"),
                api.calls,
            )
            // The device is shown the server's publicKey member, unchanged.
            assertEquals(listOf("""{"rpId":"localhost","challenge":"bG9naW4"}"""), device.requests)
            assertEquals(MARI, viewModel.signedInState().user)
            assertEquals("Pixel 9", api.lastDeviceName)
            assertTrue(store.stored!!.token in api.tokens)
        }

    @Test
    fun `closing the passkey sheet is not an error`() =
        runTest(dispatcher) {
            val viewModel = started()
            device.outcome = PasskeyOutcome.Cancelled

            viewModel.signInWithPasskey(device)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(completedAttempts = 1), viewModel.state.value)
            assertEquals(listOf("POST /api/auth/passkey/options"), api.calls)
        }

    @Test
    fun `a device that cannot finish the ceremony says why, and the password form remains`() =
        runTest(dispatcher) {
            val viewModel = started()
            val lines =
                mapOf(
                    PasskeyOutcome.NoPasskey to AccountMessage.NoPasskeyOnDevice,
                    PasskeyOutcome.Unsupported to AccountMessage.PasskeysUnsupported,
                    PasskeyOutcome.Failed to AccountMessage.PasskeyDeviceFailed,
                )

            lines.entries.forEachIndexed { index, (outcome, line) ->
                device.outcome = outcome
                viewModel.signInWithPasskey(device)
                advanceUntilIdle()

                assertEquals(AccountUiState.SignedOut(message = line, completedAttempts = index + 1), viewModel.state.value)
            }
            assertNull(store.stored)
        }

    @Test
    fun `a passkey the server does not know is refused with the passkey line`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.signInWithPasskey(device)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.PasskeyRefused, completedAttempts = 1), viewModel.state.value)
            assertNull(store.stored)
        }

    // A closed account (docs/passkeys.md, "A banned account")

    @Test
    fun `a closed account says so with the address to write to, after the right password and after a passkey`() =
        runTest(dispatcher) {
            api.givenPasskey(FakePasskeyClient.DEVICE_CREDENTIAL, "Pixel 9")
            api.closeAccount()
            val viewModel = started()

            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            val closed =
                AccountUiState.SignedOut(
                    message = AccountMessage.AccountClosed,
                    contactEmail = "help@example.test",
                    completedAttempts = 1,
                )
            assertEquals(closed, viewModel.state.value)

            viewModel.signInWithPasskey(device)
            // The address goes with its line, as soon as the next attempt starts.
            assertEquals(AccountUiState.SignedOut(busy = true, completedAttempts = 1), viewModel.state.value)
            advanceUntilIdle()
            assertEquals(closed.copy(completedAttempts = 2), viewModel.state.value)

            viewModel.clearMessage()
            assertEquals(AccountUiState.SignedOut(completedAttempts = 2), viewModel.state.value)
            assertNull(store.stored)
        }

    @Test
    fun `a closed account without an address says only that it is closed, and a wrong password never says it`() =
        runTest(dispatcher) {
            api.contactEmail = null
            api.closeAccount()
            val viewModel = started()

            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.AccountClosed, completedAttempts = 1), viewModel.state.value)

            viewModel.signInWithPassword(MARI.email, "wrong")
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.WrongCredentials, completedAttempts = 2), viewModel.state.value)
        }

    @Test
    fun `an account closed while signed in signs out and erases nothing, and signs in again once it is open`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.closeAccount()
            viewModel.loadAccount()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
            assertEquals(0, local.accountDataErased)
            assertEquals(0, local.everythingErased)

            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(0, local.accountDataErased)

            api.openAccount()
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(MARI, viewModel.signedInState().user)
        }

    @Test
    fun `without coverage the device is never asked for a passkey`() =
        runTest(dispatcher) {
            val viewModel = started()
            api.failure = ApiResult.Unreachable

            viewModel.signInWithPasskey(device)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.Unreachable, completedAttempts = 1), viewModel.state.value)
            assertTrue(device.requests.isEmpty())
        }

    // The profile

    @Test
    fun `saves only the fields that changed and keeps the new name for the next start`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.updateProfile(name = " Mari B. Berg ", username = "mariberg", email = "mari@example.com")
            assertTrue(viewModel.signedInState().busy)
            advanceUntilIdle()

            assertEquals(ProfilePatch(name = "Mari B. Berg"), api.lastPatch)
            assertEquals("Mari B. Berg", viewModel.signedInState().user.name)
            assertEquals(AccountMessage.ProfileSaved, viewModel.signedInState().message)
            assertEquals("Mari B. Berg", store.stored!!.user.name)
        }

    @Test
    fun `a profile that did not change sends nothing`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val before = api.calls.size

            viewModel.updateProfile(name = MARI.name, username = MARI.username, email = MARI.email)
            advanceUntilIdle()

            assertEquals(before, api.calls.size)
            assertEquals(AccountMessage.ProfileSaved, viewModel.signedInState().message)
        }

    @Test
    fun `a username or an email that is taken is refused and the profile stays as it was`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.updateProfile(name = MARI.name, username = TAKEN, email = MARI.email)
            advanceUntilIdle()
            assertEquals(AccountMessage.UsernameTaken, viewModel.signedInState().message)

            viewModel.updateProfile(name = MARI.name, username = MARI.username, email = TAKEN, password = MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(AccountMessage.EmailTaken, viewModel.signedInState().message)

            viewModel.updateProfile(name = " ", username = MARI.username, email = MARI.email)
            advanceUntilIdle()
            assertEquals(AccountMessage.NameRequired, viewModel.signedInState().message)

            assertEquals(MARI, viewModel.signedInState().user)
            assertEquals(MARI, store.stored!!.user)
        }

    @Test
    fun `a profile edit that is too frequent says to wait`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Throttled

            viewModel.updateProfile(name = MARI.name, username = "another", email = MARI.email)
            advanceUntilIdle()

            assertEquals(AccountMessage.Throttled, viewModel.signedInState().message)
        }

    @Test
    fun `a new email address needs the password, and only a new one sends it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val before = api.calls.size

            viewModel.updateProfile(MARI.name, MARI.username, "new@example.com")
            advanceUntilIdle()
            assertEquals(AccountMessage.PasswordRequired, viewModel.signedInState().message)
            assertEquals(before, api.calls.size)

            viewModel.updateProfile(MARI.name, MARI.username, "new@example.com", "not the password")
            advanceUntilIdle()
            assertEquals(AccountMessage.PasswordWrong, viewModel.signedInState().message)
            assertEquals(MARI, viewModel.signedInState().user)

            viewModel.updateProfile(MARI.name, MARI.username, " New@Example.com ", MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(AccountMessage.ProfileSaved, viewModel.signedInState().message)
            assertEquals("new@example.com", viewModel.signedInState().user.email)

            // Typed for an address that was put back: it has no use, and does not leave the phone.
            viewModel.updateProfile("Mari B.", MARI.username, "NEW@example.com", MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(ProfilePatch(name = "Mari B."), api.lastPatch)
            assertNull(api.lastPassword)
        }

    // The account's settings

    @Test
    fun `changes a setting and shows what the server answers`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 500))
            advanceUntilIdle()
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            viewModel.updateSettings(SettingsPatch(linkLifetime = LinkLifetime.Never))
            advanceUntilIdle()
            viewModel.updateSettings(SettingsPatch(acceptFriendRequests = false))
            advanceUntilIdle()

            val expected = AccountSettings(500, true, LinkLifetime.Never, false)
            assertEquals(expected, api.settings)
            assertEquals(Remote.Loaded(expected), viewModel.signedInState().settings)
            // A setting is changed on its own, without the profile fields.
            assertEquals(SettingsPatch(acceptFriendRequests = false), api.lastPatch!!.settings)
            assertNull(api.lastPatch!!.name)
        }

    @Test
    fun `a setting that could not be saved keeps its old value and says why`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable

            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 0))
            advanceUntilIdle()

            assertEquals(Remote.Loaded(AccountSettings(200, false, LinkLifetime.Days(30), true)), viewModel.signedInState().settings)
            assertEquals(AccountMessage.Generic, viewModel.signedInState().refused[SettingName.HideEnds])

            api.failure = null
            viewModel.updateSettings(SettingsPatch(hideEndsMeters = 5000))
            advanceUntilIdle()
            assertEquals(AccountMessage.OutOfRange, viewModel.signedInState().refused[SettingName.HideEnds])
        }

    @Test
    fun `settings that could not be fetched can be fetched again, and are not changed meanwhile`() =
        runTest(dispatcher) {
            store.stored = Session(api.issueToken(), MARI)
            api.failure = ApiResult.Unreachable
            val viewModel = started()
            assertEquals(Remote.Unavailable, viewModel.signedInState().settings)
            val before = api.calls.size

            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            advanceUntilIdle()
            assertEquals(before, api.calls.size)

            api.failure = null
            viewModel.loadAccount()
            advanceUntilIdle()
            assertEquals(Remote.Loaded(api.settings), viewModel.signedInState().settings)
        }

    // The signed-in account's passkeys

    @Test
    fun `lists the account's passkeys`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            assertEquals(Remote.Loading, viewModel.signedInState().passkeys)

            viewModel.loadPasskeys()
            advanceUntilIdle()

            assertEquals(Remote.Loaded(listOf(laptop)), viewModel.signedInState().passkeys)
        }

    @Test
    fun `a list that cannot be fetched is unavailable and can be tried again`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable
            viewModel.loadPasskeys()
            advanceUntilIdle()
            assertEquals(Remote.Unavailable, viewModel.signedInState().passkeys)

            api.failure = null
            viewModel.loadPasskeys()
            advanceUntilIdle()

            assertEquals(Remote.Loaded(emptyList<Passkey>()), viewModel.signedInState().passkeys)
        }

    @Test
    fun `adds a passkey named after the device and shows it in the list`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()

            viewModel.addPasskey(device)
            assertTrue(viewModel.signedInState().busy)
            advanceUntilIdle()

            val added = api.passkeys.getValue(FakePasskeyClient.DEVICE_CREDENTIAL)
            assertEquals("Pixel 9", added.name)
            assertEquals(listOf("""{"rp":{"id":"localhost"},"challenge":"cmVnaXN0ZXI"}"""), device.requests)
            assertEquals(signedInAs(Remote.Loaded(listOf(added)), AccountMessage.PasskeyAdded), viewModel.shown())
        }

    @Test
    fun `a passkey added before the list has loaded fetches the whole list`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()

            viewModel.addPasskey(device)
            advanceUntilIdle()

            val added = api.passkeys.getValue(FakePasskeyClient.DEVICE_CREDENTIAL)
            assertEquals(Remote.Loaded(listOf(laptop, added)), viewModel.signedInState().passkeys)
        }

    @Test
    fun `adding a passkey that the device cancels, already has or cannot make changes nothing`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            val lines =
                mapOf(
                    PasskeyOutcome.Cancelled to null,
                    PasskeyOutcome.AlreadyRegistered to AccountMessage.PasskeyAlreadyOnDevice,
                    PasskeyOutcome.Unsupported to AccountMessage.PasskeysUnsupported,
                    PasskeyOutcome.Failed to AccountMessage.PasskeyDeviceFailed,
                )

            lines.forEach { (outcome, line) ->
                device.outcome = outcome
                viewModel.addPasskey(device)
                advanceUntilIdle()

                assertEquals(signedInAs(Remote.Loaded(emptyList()), line), viewModel.shown())
            }
            assertTrue(api.passkeys.isEmpty())
        }

    @Test
    fun `renames a passkey and shows the new name`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()

            viewModel.renamePasskey(laptop.id, "  Work laptop ")
            advanceUntilIdle()

            val renamed = laptop.copy(name = "Work laptop")
            assertEquals(signedInAs(Remote.Loaded(listOf(renamed)), AccountMessage.PasskeyRenamed), viewModel.shown())
            assertEquals(renamed, api.passkeys.values.single())
        }

    @Test
    fun `a passkey name the server refuses leaves the list as it was`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()

            viewModel.renamePasskey(laptop.id, "x".repeat(61))
            advanceUntilIdle()

            assertEquals(signedInAs(Remote.Loaded(listOf(laptop)), AccountMessage.PasskeyNameInvalid), viewModel.shown())
        }

    @Test
    fun `removes a passkey, and one that is already gone counts as removed`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val phone = api.givenPasskey("phone-credential", "Pixel 9")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()

            viewModel.removePasskey(laptop.id)
            advanceUntilIdle()
            assertEquals(Remote.Loaded(listOf(phone)), viewModel.signedInState().passkeys)
            assertEquals(listOf(phone), api.passkeys.values.toList())

            // Removed on the site in the meantime: the server answers 404.
            api.passkeys.clear()
            viewModel.removePasskey(phone.id)
            advanceUntilIdle()

            assertEquals(signedInAs(Remote.Loaded(emptyList())), viewModel.shown())
        }

    @Test
    fun `a passkey that could not be removed stays in the list with the reason`() =
        runTest(dispatcher) {
            val laptop = api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            api.failure = ApiResult.Unreachable

            viewModel.removePasskey(laptop.id)
            advanceUntilIdle()

            assertEquals(signedInAs(Remote.Loaded(listOf(laptop)), AccountMessage.Unreachable), viewModel.shown())
        }

    // Logging out

    @Test
    fun `logging out revokes the token and forgets it, and keeps the device's data`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.signOut()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertNull(store.stored)
            assertTrue(api.tokens.isEmpty())
            assertEquals("DELETE /api/auth/token", api.calls.last())
            // R23: nothing is deleted by logging out.
            assertEquals(0, local.accountDataErased)
            assertEquals(0, local.everythingErased)
        }

    /** A view model that sends [send] before it logs out, signed in as Mari. */
    private fun TestScope.signedInSending(
        boundMs: Long = 10_000,
        send: suspend () -> Unit,
    ): AccountViewModel {
        store.stored = Session(api.issueToken(), MARI)
        return AccountViewModel(
            api,
            store,
            local,
            deviceName = { "Pixel 9" },
            io = dispatcher,
            beforeSignOut = send,
            sendBoundMs = boundMs,
        ).also { advanceUntilIdle() }
    }

    @Test
    fun `logging out sends what is queued first, with the token still held, then forgets it, then revokes it`() =
        runTest(dispatcher) {
            val seen = mutableListOf<String>()
            val viewModel =
                signedInSending {
                    seen += "send, token held: ${store.stored != null}"
                    seen += "send, revoked yet: ${api.calls.any { it == "DELETE /api/auth/token" }}"
                }

            viewModel.signOut()
            advanceUntilIdle()

            assertEquals(listOf("send, token held: true", "send, revoked yet: false"), seen)
            assertNull(store.stored)
            assertEquals("DELETE /api/auth/token", api.calls.last())
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
        }

    @Test
    fun `a sign-out says it is leaving while it sends, and only a sign-out does`() =
        runTest(dispatcher) {
            store.stored = Session(api.issueToken(), MARI)
            val sending = CompletableDeferred<Unit>()
            val viewModel = AccountViewModel(api, store, local, { "Pixel 9" }, dispatcher, beforeSignOut = { sending.await() })
            advanceUntilIdle()
            viewModel.updateSettings(SettingsPatch(shareGpx = true))
            runCurrent()
            assertFalse(viewModel.signedInState().leaving)
            advanceUntilIdle()

            viewModel.signOut()
            runCurrent()
            assertTrue(viewModel.signedInState().leaving)

            sending.complete(Unit)
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
        }

    @Test
    fun `a send that takes longer than ten seconds is given up, and the login is forgotten and revoked at ten`() =
        runTest(dispatcher) {
            var finished = false
            val viewModel =
                signedInSending {
                    delay(60_000)
                    finished = true
                }
            val start = testScheduler.currentTime

            viewModel.signOut()
            testScheduler.advanceTimeBy(9_999)
            runCurrent()
            assertTrue("still sending at 9.999 s: the login is held", store.stored != null)
            assertTrue(viewModel.signedInState().busy)

            advanceUntilIdle()

            assertEquals(10_000L, testScheduler.currentTime - start)
            assertEquals(false, finished)
            assertNull(store.stored)
            assertEquals("DELETE /api/auth/token", api.calls.last())
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
        }

    @Test
    fun `a send that fails does not keep the person logged in`() =
        runTest(dispatcher) {
            val viewModel = signedInSending { error("the upload broke") }

            viewModel.signOut()
            advanceUntilIdle()

            assertNull(store.stored)
            assertEquals("DELETE /api/auth/token", api.calls.last())
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
        }

    @Test
    fun `logging out without coverage still forgets the token on the device`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable

            viewModel.signOut()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertNull(store.stored)
        }

    @Test
    fun `logging out with a token that is already revoked says nothing about it`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.tokens.clear()

            viewModel.signOut()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertNull(store.stored)
        }

    // Deleting the account

    @Test
    fun `deletes the account with the password, forgets the login and erases its data on the device`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val token = store.stored!!.token

            viewModel.deleteAccount(MARI_PASSWORD)
            assertTrue(viewModel.signedInState().busy)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.AccountDeleted), viewModel.state.value)
            assertNull(store.stored)
            assertEquals("DELETE /api/me", api.calls.last())
            assertEquals(token, api.callTokens.last())
            assertEquals(1, local.accountDataErased)
            assertEquals(0, local.everythingErased)
        }

    @Test
    fun `an account whose data could not be erased here is not said to have left the device`() =
        runTest(dispatcher) {
            local.accountErase = { false }
            val deleted = signedIn()
            deleted.deleteAccount(MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceEraseFailed), deleted.state.value)
            assertNull(store.stored)

            // One that this device had left already, deleted elsewhere since.
            val left = signedIn()
            api.deleteAccountElsewhere()
            left.signOut()
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceEraseFailed), left.state.value)
        }

    @Test
    fun `a storage that fails under the account's own work ends that work and never the app`() =
        runTest(dispatcher) {
            local.accountErase = { throw IOException("disk full") }
            val viewModel = signedIn()

            viewModel.deleteAccount(MARI_PASSWORD)
            // A failure that nobody took would fail this test as it would end the app.
            advanceUntilIdle()

            assertTrue(viewModel.state.value is AccountUiState.SignedOut)
        }

    @Test
    fun `a wrong password deletes nothing and the login stays`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.deleteAccount("wrong")
            advanceUntilIdle()

            assertEquals(AccountMessage.PasswordWrong, viewModel.signedInState().message)
            assertTrue(store.stored != null)
            assertEquals(0, local.accountDataErased)
        }

    @Test
    fun `without coverage the account is not deleted and nothing is erased`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable

            viewModel.deleteAccount(MARI_PASSWORD)
            advanceUntilIdle()

            assertEquals(AccountMessage.Unreachable, viewModel.signedInState().message)
            assertTrue(store.stored != null)
            assertEquals(0, local.accountDataErased)
        }

    @Test
    fun `an empty password is never sent`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val before = api.calls.size

            viewModel.deleteAccount("")
            advanceUntilIdle()

            assertEquals(before, api.calls.size)
            assertEquals(AccountMessage.PasswordRequired, viewModel.signedInState().message)
        }

    @Test
    fun `a token of an account deleted on another device erases what this device holds and says so`() =
        runTest(dispatcher) {
            val calls: List<AccountViewModel.() -> Unit> =
                listOf({ loadPasskeys() }, { updateSettings(SettingsPatch(shareGpx = true)) }, { signOut() })

            calls.forEach { call ->
                val viewModel = signedIn()
                api.deleteAccountElsewhere()
                local.reset()

                viewModel.call()
                advanceUntilIdle()

                assertEquals(AccountUiState.SignedOut(message = AccountMessage.AccountDeletedElsewhere), viewModel.state.value)
                assertNull(store.stored)
                assertEquals(1, local.accountDataErased)
            }
        }

    @Test
    fun `a device that starts with a token of a deleted account erases and says so`() =
        runTest(dispatcher) {
            store.stored = Session(api.issueToken(), MARI)
            api.deleteAccountElsewhere()

            val viewModel = started()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.AccountDeletedElsewhere), viewModel.state.value)
            assertNull(store.stored)
            assertEquals(1, local.accountDataErased)
        }

    // A 401

    @Test
    fun `a 401 on any signed-in call signs the app out and keeps the device's data`() =
        runTest(dispatcher) {
            val calls: List<AccountViewModel.() -> Unit> =
                listOf(
                    { loadPasskeys() },
                    { addPasskey(device) },
                    { removePasskey(1) },
                    { renamePasskey(1, "x") },
                    { updateSettings(SettingsPatch(shareGpx = true)) },
                    { updateProfile("Another", MARI.username, MARI.email) },
                    { deleteAccount(MARI_PASSWORD) },
                )

            calls.forEach { call ->
                val viewModel = signedIn()
                // Revoked elsewhere, for example by logging out on the site.
                api.tokens.clear()

                viewModel.call()
                advanceUntilIdle()

                assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
                assertNull(store.stored)
            }
            assertTrue(device.requests.isEmpty())
            assertEquals(0, local.accountDataErased)
        }

    @Test
    fun `a new login is not signed out by the old login's late 401`() =
        runTest(dispatcher) {
            api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            val oldToken = store.stored!!.token
            val slowNetwork = CompletableDeferred<Unit>()

            // The list is asked for with the old token. Before the answer comes: log out, log in again.
            api.holdNext = slowNetwork
            viewModel.loadPasskeys()
            runCurrent()
            viewModel.signOut()
            advanceUntilIdle()
            viewModel.signInWithPassword("mari@example.com", MARI_PASSWORD)
            advanceUntilIdle()
            viewModel.loadPasskeys()
            advanceUntilIdle()
            val newLogin = viewModel.state.value

            // Now the old request is answered: 401, its token was revoked by the logout.
            assertTrue(oldToken !in api.tokens)
            slowNetwork.complete(Unit)
            advanceUntilIdle()

            assertEquals(newLogin, viewModel.state.value)
            assertTrue(viewModel.signedInState().passkeys is Remote.Loaded)
            assertTrue(store.stored!!.token in api.tokens)
        }

    // Remove everything from this device

    @Test
    fun `removes everything from the device, and revokes the token it held`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val token = store.stored!!.token

            viewModel.removeEverything()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
            assertNull(store.stored)
            assertEquals(1, local.everythingErased)
            assertEquals("DELETE /api/auth/token", api.calls.last())
            assertEquals(token, api.callTokens.last())
            assertTrue(token !in api.tokens)
        }

    @Test
    fun `removing everything is not held up by a network that does not answer`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable

            viewModel.removeEverything()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
            assertNull(store.stored)
            assertEquals(1, local.everythingErased)
        }

    @Test
    fun `the device is erased before the server is asked to end the token`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val slowNetwork = CompletableDeferred<Unit>()
            api.holdNext = slowNetwork

            viewModel.removeEverything()
            runCurrent()

            // The server has not answered, and the device already holds nothing.
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
            assertNull(store.stored)
            assertEquals(1, local.everythingErased)
            slowNetwork.complete(Unit)
            advanceUntilIdle()
        }

    @Test
    fun `a guest can remove everything too, without calling the server`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.removeEverything()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
            assertEquals(1, local.everythingErased)
            assertTrue(api.calls.isEmpty())
        }

    // Races: a write that was started earlier must never land after the wipe or the sign-out

    private val held = HeldDispatcher()

    /** A view model whose storage runs on [held], signed in from a stored login whose name the server has changed. */
    private fun TestScope.startedOnHeldDisk(): AccountViewModel {
        store.stored = Session(api.issueToken(), MARI)
        api.user = MARI.copy(name = "Mari Berg Lien")
        val viewModel = AccountViewModel(api, store, local, deviceName = { "Pixel 9" }, io = held)
        advanceUntilIdle()
        // The stored login is read; the refresh asks the server, and ends by writing the new name.
        held.runLast()
        advanceUntilIdle()
        assertEquals("the refresh's write waits on the disk", 1, held.size)
        return viewModel
    }

    /** Lets everything finish, the disk's tasks last-in first. */
    private fun TestScope.finishLastInFirst() {
        advanceUntilIdle()
        while (held.size > 0) {
            held.runLast()
            advanceUntilIdle()
        }
    }

    @Test
    fun `removing everything while a refresh is writing the login leaves no login behind`() =
        runTest(dispatcher) {
            val viewModel = startedOnHeldDisk()

            viewModel.removeEverything()
            finishLastInFirst()

            assertNull(store.stored)
            assertEquals(1, local.everythingErased)
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
        }

    @Test
    fun `a 401 while a refresh is writing the login leaves no login behind`() =
        runTest(dispatcher) {
            val viewModel = startedOnHeldDisk()
            api.tokens.clear()

            viewModel.renamePasskey(1, "Laptop")
            finishLastInFirst()

            assertNull(store.stored)
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
        }

    @Test
    fun `removing everything while a login is finishing still ends the token that login got`() =
        runTest(dispatcher) {
            val viewModel = started()
            val answerOnTheWire = CompletableDeferred<Unit>()
            api.holdNextUncancellably = answerOnTheWire
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()

            viewModel.removeEverything()
            advanceUntilIdle()
            answerOnTheWire.complete(Unit)
            advanceUntilIdle()

            assertNull(store.stored)
            assertTrue("the token the login got is revoked", api.tokens.isEmpty())
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased, completedAttempts = 1), viewModel.state.value)
        }

    @Test
    fun `removing everything twice erases once, and nobody can log in while it runs`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.removeEverything()
            viewModel.removeEverything()
            // Under way: the login form is refused, not queued behind the wipe.
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()

            assertEquals(1, local.everythingErased)
            assertTrue(api.calls.isEmpty())
            assertNull(store.stored)
        }

    @Test
    fun `logging out forgets the login on the device before the server has answered`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val token = store.stored!!.token
            val slowNetwork = CompletableDeferred<Unit>()
            api.holdNext = slowNetwork

            viewModel.signOut()
            runCurrent()

            // An app swiped away now is signed out: nothing waits for the network.
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertNull(store.stored)
            slowNetwork.complete(Unit)
            advanceUntilIdle()
            assertTrue(token !in api.tokens)
        }

    /** R24 erases only the old account while the next POST /api/auth/login is still pending. */
    @Test
    fun `a delayed account-deleted logout cannot replace a pending login`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.deleteAccountElsewhere()
            val logout = CompletableDeferred<Unit>()
            api.holdNext = logout
            viewModel.signOut()
            runCurrent()

            api.user = MARI.copy(id = 101, email = "walker@example.test")
            val login = CompletableDeferred<Unit>()
            api.holdNext = login
            assertTrue(viewModel.signInWithPassword(api.user.email, MARI_PASSWORD))
            runCurrent()
            logout.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(MARI.id), local.accountsErased)
            assertEquals(AccountUiState.SignedOut(busy = true, message = AccountMessage.AccountDeletedElsewhere), viewModel.state.value)
            assertFalse(viewModel.signInWithPasskey(device))
            login.complete(Unit)
            advanceUntilIdle()
            assertEquals(api.user, viewModel.signedInState().user)
            assertEquals(api.user, store.stored?.user)
        }

    /** R24 shows the deletion notice while POST /api/auth/passkey/options is pending, then the login result. */
    @Test
    fun `a passkey refusal completes after the old logout reports a deleted account`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.deleteAccountElsewhere()
            val logout = CompletableDeferred<Unit>()
            api.holdNext = logout
            viewModel.signOut()
            runCurrent()

            val options = CompletableDeferred<Unit>()
            api.holdNext = options
            assertTrue(viewModel.signInWithPasskey(device))
            runCurrent()
            logout.complete(Unit)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(busy = true, message = AccountMessage.AccountDeletedElsewhere), viewModel.state.value)
            assertFalse(viewModel.signInWithPassword(MARI.email, MARI_PASSWORD))
            options.complete(Unit)
            advanceUntilIdle()
            assertEquals(AccountUiState.SignedOut(message = AccountMessage.PasskeyRefused, completedAttempts = 1), viewModel.state.value)
            assertNull(store.stored)
        }

    @Test
    fun `a delayed account-deleted answer to a log out does not sign out the next login`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.deleteAccountElsewhere()
            val slowNetwork = CompletableDeferred<Unit>()
            api.holdNext = slowNetwork
            viewModel.signOut()
            runCurrent()
            viewModel.signInWithPassword(MARI.email, MARI_PASSWORD)
            advanceUntilIdle()
            assertTrue(viewModel.state.value is AccountUiState.SignedIn)

            slowNetwork.complete(Unit)
            advanceUntilIdle()

            assertTrue(viewModel.state.value is AccountUiState.SignedIn)
            // What the device holds is now the new login's: the old answer does not wipe it.
            assertEquals(0, local.accountDataErased)
        }

    // An old login's answer that comes after another account has signed in

    /** Signs Mari out with the server's answer held back, then signs [OLA] in. The gate lets Mari's answer through. */
    private fun TestScope.olaAfterAHeldSignOut(viewModel: AccountViewModel): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        api.holdNext = gate
        viewModel.signOut()
        runCurrent()
        signInAsOla(viewModel)
        return gate
    }

    private fun TestScope.signInAsOla(viewModel: AccountViewModel) {
        api.user = OLA
        assertTrue(viewModel.signInWithPassword(OLA.email, MARI_PASSWORD))
        advanceUntilIdle()
        assertEquals(OLA, viewModel.signedInState().user)
    }

    @Test
    fun `an old sign-out that finishes leaves the next account's action busy and its line alone`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val signOut = olaAfterAHeldSignOut(viewModel)
            val adding = CompletableDeferred<Unit>()
            api.holdNext = adding
            viewModel.addPasskey(device)
            runCurrent()
            assertTrue(viewModel.signedInState().busy)

            signOut.complete(Unit)
            advanceUntilIdle()
            assertTrue("the action under way still shows", viewModel.signedInState().busy)

            adding.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.signedInState().busy)
            assertEquals(AccountMessage.PasskeyAdded, viewModel.signedInState().message)
        }

    @Test
    fun `an old sign-out that finishes does not take the next account's line away`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val signOut = olaAfterAHeldSignOut(viewModel)
            viewModel.addPasskey(device)
            advanceUntilIdle()

            signOut.complete(Unit)
            advanceUntilIdle()

            assertEquals(AccountMessage.PasskeyAdded, viewModel.signedInState().message)
        }

    @Test
    fun `an old sign-out that hears of a deleted account erases that account's data and leaves the next account be`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.deleteAccountElsewhere()
            val signOut = olaAfterAHeldSignOut(viewModel)
            val before = viewModel.state.value

            signOut.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(MARI.id), local.accountsErased)
            assertEquals(before, viewModel.state.value)
            assertEquals(OLA, store.stored?.user)
        }

    @Test
    fun `any late answer that an earlier account was deleted erases that account's data only`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val list = CompletableDeferred<Unit>()
            api.holdNext = list
            viewModel.loadPasskeys()
            runCurrent()
            api.deleteAccountElsewhere()
            viewModel.uploadRefused("a${MARI.id}")
            advanceUntilIdle()
            signInAsOla(viewModel)
            val before = viewModel.state.value

            list.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(MARI.id), local.accountsErased)
            assertEquals(before, viewModel.state.value)
            assertEquals(OLA, store.stored?.user)
        }

    @Test
    fun `a profile saved for an earlier login is not written into the next one`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val token = store.stored!!.token
            val save = CompletableDeferred<Unit>()
            api.holdNext = save
            viewModel.updateProfile("Mari Lien", MARI.username, MARI.email)
            runCurrent()
            viewModel.uploadRefused("a${MARI.id}")
            advanceUntilIdle()
            signInAsOla(viewModel)
            val before = viewModel.state.value

            // The server took it before the login ended: the answer is a success, and it is Mari's.
            api.user = MARI
            assertTrue(token in api.tokens)
            save.complete(Unit)
            advanceUntilIdle()

            assertEquals(before, viewModel.state.value)
            assertEquals(OLA, store.stored?.user)
        }

    @Test
    fun `a delete that is answered after the next account signed in erases the deleted account only`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val delete = CompletableDeferred<Unit>()
            api.holdNext = delete
            viewModel.deleteAccount(MARI_PASSWORD)
            runCurrent()
            viewModel.uploadRefused("a${MARI.id}")
            advanceUntilIdle()
            signInAsOla(viewModel)
            val before = viewModel.state.value

            delete.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(MARI.id), local.accountsErased)
            assertEquals(before, viewModel.state.value)
            assertEquals(OLA, store.stored?.user)
        }

    @Test
    fun `a removal that did not finish says so, still ends the token, and can be asked for again`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            val token = store.stored!!.token
            local.everythingFails = true

            viewModel.removeEverything()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceEraseFailed), viewModel.state.value)
            assertEquals(0, local.everythingErased)
            assertEquals("DELETE /api/auth/token", api.calls.last())
            assertEquals(token, api.callTokens.last())

            local.everythingFails = false
            viewModel.removeEverything()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), viewModel.state.value)
            assertEquals(1, local.everythingErased)
        }

    // What the upload found out (D14, D15)

    private val mari = "a${MARI.id}"

    @Test
    fun `the upload's refused token signs out like any plain 401 and keeps what the device holds`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.uploadRefused(mari)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
            assertNull(store.stored)
            // Locked to the account, not erased (R23).
            assertEquals(0, local.accountDataErased)
            assertEquals("what it was in the middle of goes on", MARI.id, store.ended)
        }

    @Test
    fun `whose login ended is known after any plain 401, until the next account logs in`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.tokens.clear()

            viewModel.loadPasskeys()
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), viewModel.state.value)
            assertEquals(MARI.id, store.ended)

            signInAsOla(viewModel)
            assertNull(store.ended)
        }

    @Test
    fun `nobody is left behind by a log out, not even when the login ends while it sends, nor by a deleted account`() =
        runTest(dispatcher) {
            lateinit var leaving: AccountViewModel
            leaving =
                signedInSending {
                    leaving.uploadRefused(mari)
                    delay(1)
                    assertEquals(MARI.id, store.ended)
                }
            leaving.signOut()
            advanceUntilIdle()
            assertTrue(leaving.state.value is AccountUiState.SignedOut)
            assertNull(store.stored)
            assertNull(store.ended)

            val deleted = signedIn()
            deleted.uploadSawAccountDeleted(mari)
            advanceUntilIdle()
            assertNull(store.stored)
            assertNull(store.ended)
        }

    @Test
    fun `a refused token of another account says nothing about the one that is signed in`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.uploadRefused("a999")
            viewModel.uploadSawAccountDeleted("a999")
            advanceUntilIdle()

            assertTrue(viewModel.state.value is AccountUiState.SignedIn)
            assertEquals(Session(store.stored!!.token, MARI), store.stored)
            assertEquals(0, local.accountDataErased)
        }

    @Test
    fun `the upload's deleted account erases what the device holds and signs out`() =
        runTest(dispatcher) {
            val viewModel = signedIn()

            viewModel.uploadSawAccountDeleted(mari)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(message = AccountMessage.AccountDeletedElsewhere), viewModel.state.value)
            assertNull(store.stored)
            assertEquals(listOf(MARI.id), local.accountsErased)
        }

    @Test
    fun `an upload verdict with nobody signed in is nothing`() =
        runTest(dispatcher) {
            val viewModel = started()

            viewModel.uploadRefused(mari)
            viewModel.uploadSawAccountDeleted(mari)
            advanceUntilIdle()

            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
            assertEquals(0, local.accountDataErased)
        }

    // The line on screen

    @Test
    fun `a line is cleared when the person moves on`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.failure = ApiResult.Unreachable
            viewModel.removePasskey(1)
            advanceUntilIdle()
            assertEquals(AccountMessage.Unreachable, viewModel.signedInState().message)

            viewModel.clearMessage()

            assertNull(viewModel.signedInState().message)

            viewModel.removeEverything()
            advanceUntilIdle()
            viewModel.clearMessage()
            assertEquals(AccountUiState.SignedOut(), viewModel.state.value)
        }

    private companion object {
        /** The synthetic account that signs in after Mari on the same phone. */
        val OLA = AccountUser(101, "Ola Dal", "oladal", "ola@example.test")
    }

    @Test
    fun `an old login is asked for the password before a passkey is made, and a wrong one asks again`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.oldLogin = true

            viewModel.addPasskey(device)
            advanceUntilIdle()
            assertEquals(PasswordAsk(), viewModel.signedInState().passwordAsk)
            assertNull(viewModel.signedInState().message)
            assertTrue(device.requests.isEmpty())

            viewModel.addPasskey(device, "not the password")
            advanceUntilIdle()
            assertEquals(PasswordAsk(AccountMessage.PasswordWrong), viewModel.signedInState().passwordAsk)

            // No coverage is said where the password stands too, so that it can be sent again.
            api.failure = ApiResult.Unreachable
            viewModel.addPasskey(device, MARI_PASSWORD)
            advanceUntilIdle()
            assertEquals(PasswordAsk(AccountMessage.Unreachable), viewModel.signedInState().passwordAsk)
            api.failure = null

            viewModel.addPasskey(device, MARI_PASSWORD)
            advanceUntilIdle()
            assertNull(viewModel.signedInState().passwordAsk)
            assertEquals(AccountMessage.PasskeyAdded, viewModel.signedInState().message)
            assertEquals(1, device.requests.size)
        }

    @Test
    fun `a question for the password that is put away makes no passkey, also while its answer is on the way`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            api.oldLogin = true
            viewModel.addPasskey(device)
            advanceUntilIdle()

            val slow = CompletableDeferred<Unit>()
            api.holdNext = slow
            viewModel.addPasskey(device, MARI_PASSWORD)
            runCurrent()
            viewModel.cancelPasswordAsk()
            slow.complete(Unit)
            advanceUntilIdle()

            assertNull(viewModel.signedInState().passwordAsk)
            assertFalse(viewModel.signedInState().busy)
            assertTrue(device.requests.isEmpty())
            assertTrue(api.passkeys.isEmpty())
        }

    @Test
    fun `a fresh login adds a passkey without any question, and moving on puts an open one away`() =
        runTest(dispatcher) {
            val viewModel = signedIn()
            viewModel.addPasskey(device)
            advanceUntilIdle()
            assertNull(api.lastPassword)
            assertEquals(AccountMessage.PasskeyAdded, viewModel.signedInState().message)

            api.oldLogin = true
            viewModel.addPasskey(device)
            advanceUntilIdle()
            viewModel.clearMessage()
            assertNull(viewModel.signedInState().passwordAsk)
        }

    // Where the account is signed in

    @Test
    fun `lists where the account is signed in, and says so when it cannot`() =
        runTest(dispatcher) {
            api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"))
            val viewModel = signedIn()

            api.failure = ApiResult.Unreachable
            viewModel.loadSignIns()
            assertEquals(Remote.Loading, viewModel.signedInState().signIns)
            advanceUntilIdle()
            assertEquals(Remote.Unavailable, viewModel.signedInState().signIns)

            api.failure = null
            viewModel.loadSignIns()
            advanceUntilIdle()
            assertEquals(Remote.Loaded(api.signIns), viewModel.signedInState().signIns)
        }

    @Test
    fun `logs one device out, and one that has ended already counts as logged out`() =
        runTest(dispatcher) {
            val here = appSignIn("app-1", current = true)
            val third = appSignIn("app-3")
            api.signIns = listOf(here, appSignIn("app-2"), third)
            val viewModel = signedIn()
            viewModel.loadSignIns()
            advanceUntilIdle()

            viewModel.endSignIn("app-2")
            advanceUntilIdle()
            assertEquals(Remote.Loaded(listOf(here, third)), viewModel.signedInState().signIns)
            assertEquals(AccountMessage.DeviceSignedOut, viewModel.signedInState().message)

            api.signIns = listOf(here)
            viewModel.endSignIn("app-3")
            advanceUntilIdle()
            assertEquals(Remote.Loaded(listOf(here)), viewModel.signedInState().signIns)
            assertEquals(AccountMessage.DeviceSignedOut, viewModel.signedInState().message)
        }

    @Test
    fun `logs every other device out and keeps this one, and minds the passkey a lost one may hold`() =
        runTest(dispatcher) {
            val here = appSignIn("app-1", current = true)
            api.signIns = listOf(here, appSignIn("app-2"), appSignIn("app-3"))
            api.givenPasskey("laptop-credential", "Laptop")
            val viewModel = signedIn()
            viewModel.loadPasskeys()
            viewModel.loadSignIns()
            advanceUntilIdle()

            viewModel.endSignIn("app-2")
            advanceUntilIdle()
            assertEquals(AccountMessage.DeviceSignedOutPasskey, viewModel.signedInState().message)

            viewModel.endOtherSignIns()
            advanceUntilIdle()
            assertEquals(Remote.Loaded(listOf(here)), viewModel.signedInState().signIns)
            assertEquals(AccountMessage.OthersSignedOutPasskey, viewModel.signedInState().message)
        }

    @Test
    fun `a device that could not be logged out stays in the list with the reason`() =
        runTest(dispatcher) {
            api.signIns = listOf(appSignIn("app-1", current = true), appSignIn("app-2"))
            val viewModel = signedIn()
            viewModel.loadSignIns()
            advanceUntilIdle()
            api.failure = ApiResult.Throttled

            viewModel.endSignIn("app-2")
            advanceUntilIdle()
            assertEquals(AccountMessage.Throttled, viewModel.signedInState().message)
            viewModel.endOtherSignIns()
            advanceUntilIdle()
            assertEquals(Remote.Loaded(api.signIns), viewModel.signedInState().signIns)
        }

    // The login's two answers that are not about what was typed

    @Test
    fun `closed registration says so and makes no account`() =
        runTest(dispatcher) {
            api.registrationClosed = true
            val viewModel = started()

            viewModel.register("Mari Berg", "mari2", "mari2@example.com", MARI_PASSWORD, OPEN_REGISTRATION)
            advanceUntilIdle()

            assertEquals(AccountMessage.RegistrationClosed, (viewModel.state.value as AccountUiState.SignedOut).message)
            assertNull(store.stored)
        }

    @Test
    fun `the way to a forgotten password is offered only when the site has it`() =
        runTest(dispatcher) {
            val viewModel = started()
            viewModel.askAboutPasswordReset()
            advanceUntilIdle()
            assertFalse(viewModel.offersPasswordReset.value)

            api.passwordReset = true
            viewModel.askAboutPasswordReset()
            advanceUntilIdle()
            assertTrue(viewModel.offersPasswordReset.value)
        }
}
