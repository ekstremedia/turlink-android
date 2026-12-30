package no.turlink.app.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import kotlin.coroutines.CoroutineContext

/** Approval from an older site with no versioned terms or signup challenge. */
val OPEN_REGISTRATION = requireNotNull(RegistrationTerms(null, false).approve("nb", accepted = false))

/** The synthetic account every account test signs in as. */
val MARI = AccountUser(42, "Mari Berg", "mariberg", "mari@example.com")

/** Mari's password in the fake. */
const val MARI_PASSWORD = "correct horse battery"

/** A synthetic app sign-in of the account; `day` is the day of December 2026 it was made and last used. */
fun appSignIn(
    id: String,
    name: String? = id,
    current: Boolean = false,
    day: Int = 20,
) = SignIn(id, isBrowser = false, name, instantOn(day), instantOn(day), current)

private fun instantOn(day: Int): Instant = Instant.parse("2026-12-%02dT12:00:00Z".format(day))

/** The username and email that the fake says are already taken by somebody else. */
const val TAKEN = "taken"

/**
 * A fake of the server repository's account API with the behaviour of `docs/passkeys.md` and
 * `docs/app-api.md` that the app depends on: tokens that can be revoked, tokens of a deleted
 * account that say so, ceremonies that work once, passkeys that belong to the account, and the same
 * text keys for refusals.
 *
 * It does no cryptography: a "credential" is JSON with an `id`, and the fake accepts the IDs it
 * has registered.
 */
class FakeAccountApi : AccountApi {
    /** The user the server has now; change it to play an edit made on the site. */
    var user = MARI

    /** The password of [user]. */
    var password = MARI_PASSWORD

    /** The account's settings. */
    var settings = AccountSettings(200, false, LinkLifetime.Days(30), true)

    /** Tokens the server accepts. */
    val tokens = mutableSetOf<String>()

    /** Tokens of an account that was deleted: the server answers them `api.error.account_deleted`. */
    val deletedTokens = mutableSetOf<String>()

    /** The list of passkeys cannot be fetched, while every other route answers. */
    var passkeyListUnavailable = false

    /** The account's passkeys, with the credential ID each was registered with. */
    val passkeys = mutableMapOf<String, Passkey>()

    /**
     * An administrator has closed the account (docs/passkeys.md, "A banned account"): both logins refuse it, but only after the right
     * password or passkey. Closing it ends its tokens with a **plain** `401`: see [closeAccount].
     */
    var closed = false
        private set

    /** The address the refusal of a closed account carries; null when the site has none. */
    var contactEmail: String? = "help@example.test"

    /** Plays an administrator closing the account: its tokens end, and they never say the account was deleted. */
    fun closeAccount() {
        closed = true
        tokens.clear()
    }

    /** Plays the administrator opening it again. */
    fun openAccount() {
        closed = false
    }

    /** When set, every call answers this instead (no coverage, too many attempts). */
    var failure: ApiResult<Nothing>? = null

    /** When set, the next call waits for it before the server "answers": a slow network. Used once. */
    var holdNext: CompletableDeferred<Unit>? = null

    /** When set, the server handles the next call and its answer then waits for this: an answer that was slow on its way back. Used once. */
    var holdNextAnswer: CompletableDeferred<Unit>? = null

    /** The server handles the next call, and the answer never arrives: [ApiResult.Unreachable] after the change was made. Used once. */
    var loseNextAnswer = false

    /** The next call never reaches the server: [ApiResult.Unreachable], and nothing changes there. Used once. */
    var dropNextRequest = false

    /** The account (`GET /api/me`) cannot be read, while every other route answers. */
    var accountUnavailable = false

    /**
     * Like [holdNext], but the wait cannot be cancelled: a socket that has already read the answer when
     * the screen gives up on it. Used once.
     */
    var holdNextUncancellably: CompletableDeferred<Unit>? = null

    /** The routes called, in order, as `METHOD /path`. */
    val calls = mutableListOf<String>()

    /** The tokens each call carried, in the order of [calls] (null for a call without one). */
    val callTokens = mutableListOf<String?>()

    /** The `device` or `name` of the last call that sent one. */
    var lastDeviceName: String? = null

    /** The last body of `PATCH /api/me`. */
    var lastPatch: ProfilePatch? = null

    /** The bodies of every `PATCH /api/me` the server answered, in order. */
    val patches = mutableListOf<ProfilePatch>()

    /** What the next `GET /api/me` answers for the settings instead of [settings]: an answer that was on its way while they changed. */
    var settingsOfNextRead: AccountSettings? = null

    /** The `current_password` or `password` of the last profile edit or passkey ceremony, null when none was sent. */
    var lastPassword: String? = null

    /** The login is more than ten minutes old: adding a passkey needs the password. */
    var oldLogin = false

    /** An administrator has closed registration. */
    var registrationClosed = false

    /** Where the account is signed in, in the server's order. */
    var signIns = listOf<SignIn>()

    /** Whether the site has its page for a forgotten password. */
    var passwordReset = false

    private val openCeremonies = mutableSetOf<String>()
    private var nextId = 1

    /** A token the server accepts, as if from an earlier login. */
    fun issueToken(): String = "tok-${nextId++}".also(tokens::add)

    /** A passkey already on the account, as if added on the site. */
    fun givenPasskey(
        credentialId: String,
        name: String,
    ): Passkey = Passkey(nextId++.toLong(), name, Instant.parse("2026-12-17T13:05:00Z"), null).also { passkeys[credentialId] = it }

    /** Plays the account being deleted on another device: its tokens now say so. */
    fun deleteAccountElsewhere() {
        deletedTokens += tokens
        tokens.clear()
    }

    override suspend fun passkeyLoginOptions(): ApiResult<PasskeyCeremony> =
        route("POST /api/auth/passkey/options") { ApiResult.Ok(openCeremony("""{"rpId":"localhost","challenge":"bG9naW4"}""")) }

    override suspend fun loginWithPasskey(
        ceremony: String,
        credentialJson: String,
        device: String,
    ): ApiResult<Session> =
        route("POST /api/auth/passkey") {
            lastDeviceName = device
            val known = JSONObject(credentialJson).getString("id") in passkeys
            if (openCeremonies.remove(ceremony) && known) signedIn() else PASSKEY_REFUSED
        }

    override suspend fun loginWithPassword(
        email: String,
        password: String,
        device: String,
    ): ApiResult<Session> =
        route("POST /api/auth/login") {
            lastDeviceName = device
            if (email == user.email && password == this.password) {
                signedIn()
            } else {
                ApiResult.Refused("account.error.credentials")
            }
        }

    override suspend fun registrationTerms(): ApiResult<RegistrationTerms> =
        route("GET /api/auth/terms") { ApiResult.Ok(RegistrationTerms(null, false)) }

    override suspend fun availableUsername(candidate: String): String? =
        (route("POST /api/auth/username") { ApiResult.Ok(candidate) } as? ApiResult.Ok)?.value

    override suspend fun register(
        name: String,
        username: String,
        email: String,
        password: String,
        device: String,
        approval: RegistrationApproval,
    ): ApiResult<Session> =
        route("POST /api/auth/register") {
            lastDeviceName = device
            when {
                registrationClosed -> ApiResult.Refused("account.error.registration_closed")
                name.isBlank() -> ApiResult.Refused("account.error.name_required")
                username == TAKEN -> ApiResult.Refused("account.error.username_taken")
                email == TAKEN || email == user.email -> ApiResult.Refused("account.error.email_taken")
                password.length < 8 -> ApiResult.Refused("account.error.password_short")
                else -> {
                    user = AccountUser(nextId++.toLong(), name, username, email)
                    this.password = password
                    settings = AccountSettings(200, false, LinkLifetime.Days(30), true)
                    passkeys.clear()
                    ApiResult.Ok(Session(issueToken(), user))
                }
            }
        }

    override suspend fun me(token: String): ApiResult<AccountProfile> =
        route("GET /api/me", token) {
            if (accountUnavailable) {
                ApiResult.Unreachable
            } else {
                ApiResult.Ok(AccountProfile(user, settingsOfNextRead?.also { settingsOfNextRead = null } ?: settings))
            }
        }

    override suspend fun updateProfile(
        token: String,
        patch: ProfilePatch,
        currentPassword: String?,
    ): ApiResult<AccountProfile> =
        route("PATCH /api/me", token) {
            lastPatch = patch
            patches += patch
            lastPassword = currentPassword
            val newAddress = patch.email != null && patch.email != user.email
            when {
                newAddress && currentPassword.isNullOrEmpty() -> ApiResult.Refused("account.error.password_required")
                newAddress && currentPassword != password -> ApiResult.Refused("account.error.password_wrong")
                patch.name != null && patch.name.isBlank() -> ApiResult.Refused("account.error.name_required")
                patch.username == TAKEN -> ApiResult.Refused("account.error.username_taken")
                patch.email == TAKEN -> ApiResult.Refused("account.error.email_taken")
                patch.settings?.hideEndsMeters?.let { it !in 0..2000 } == true -> ApiResult.Refused("api.error.out_of_range")
                else -> {
                    user =
                        user.copy(
                            name = patch.name ?: user.name,
                            username = patch.username ?: user.username,
                            email =
                                patch.email ?: user.email,
                        )
                    patch.settings?.let { settings = settings.apply(it) }
                    ApiResult.Ok(AccountProfile(user, settings))
                }
            }
        }

    override suspend fun deleteAccount(
        token: String,
        password: String,
    ): ApiResult<Unit> =
        route("DELETE /api/me", token) {
            if (password == this.password) {
                deletedTokens += tokens
                tokens.clear()
                ApiResult.Ok(Unit)
            } else {
                ApiResult.Refused("account.error.password_wrong")
            }
        }

    override suspend fun logout(token: String): ApiResult<Unit> =
        route("DELETE /api/auth/token", token) {
            tokens -= token
            ApiResult.Ok(Unit)
        }

    override suspend fun passkeys(token: String): ApiResult<List<Passkey>> =
        route("GET /api/passkeys", token) {
            if (passkeyListUnavailable) ApiResult.Unreachable else ApiResult.Ok(passkeys.values.toList())
        }

    override suspend fun passkeyRegistrationOptions(
        token: String,
        password: String?,
    ): ApiResult<PasskeyCeremony> =
        route("POST /api/passkeys/options", token) {
            lastPassword = password
            when {
                oldLogin && password.isNullOrEmpty() -> ApiResult.Refused("account.error.password_required")
                oldLogin && password != this.password -> ApiResult.Refused("account.error.password_wrong")
                else -> ApiResult.Ok(openCeremony("""{"rp":{"id":"localhost"},"challenge":"cmVnaXN0ZXI"}"""))
            }
        }

    override suspend fun addPasskey(
        token: String,
        ceremony: String,
        credentialJson: String,
        name: String,
    ): ApiResult<Passkey> =
        route("POST /api/passkeys", token) {
            lastDeviceName = name
            if (openCeremonies.remove(ceremony)) {
                ApiResult.Ok(givenPasskey(JSONObject(credentialJson).getString("id"), name))
            } else {
                PASSKEY_REFUSED
            }
        }

    override suspend fun renamePasskey(
        token: String,
        id: Long,
        name: String,
    ): ApiResult<Passkey> =
        route("PATCH /api/passkeys/$id", token) {
            val entry = passkeys.entries.firstOrNull { it.value.id == id }
            when {
                entry == null -> ApiResult.NotFound
                name.isBlank() || name.length > 60 -> ApiResult.Refused("account.error.passkey_name")
                else -> ApiResult.Ok(entry.value.copy(name = name).also { passkeys[entry.key] = it })
            }
        }

    override suspend fun removePasskey(
        token: String,
        id: Long,
    ): ApiResult<Unit> =
        route("DELETE /api/passkeys/$id", token) {
            if (passkeys.values.removeIf { it.id == id }) ApiResult.Ok(Unit) else ApiResult.NotFound
        }

    override suspend fun signIns(token: String): ApiResult<List<SignIn>> = route("GET /api/sign-ins", token) { ApiResult.Ok(signIns) }

    override suspend fun endSignIn(
        token: String,
        id: String,
    ): ApiResult<Unit> =
        route("DELETE /api/sign-ins/$id", token) {
            val before = signIns.size
            signIns = signIns.filterNot { it.id == id }
            if (signIns.size < before) ApiResult.Ok(Unit) else ApiResult.NotFound
        }

    override suspend fun endOtherSignIns(token: String): ApiResult<Unit> =
        route("DELETE /api/sign-ins", token) {
            signIns = signIns.filter { it.current }
            ApiResult.Ok(Unit)
        }

    // Not among the calls: it is a page of the site, and it is asked beside everything else.
    override suspend fun offersPasswordReset(): Boolean = passwordReset && failure == null

    /** The answer after the right password or passkey: a token, or the refusal of a closed account. */
    private fun signedIn(): ApiResult<Session> =
        if (closed) ApiResult.Refused("account.error.banned", contactEmail) else ApiResult.Ok(Session(issueToken(), user))

    private fun AccountSettings.apply(patch: SettingsPatch) =
        copy(
            hideEndsMeters = patch.hideEndsMeters ?: hideEndsMeters,
            shareGpx = patch.shareGpx ?: shareGpx,
            linkLifetime = patch.linkLifetime ?: linkLifetime,
            acceptFriendRequests = patch.acceptFriendRequests ?: acceptFriendRequests,
            weightKg = if (patch.weightKg == null) weightKg else patch.weightKg.value,
            heightCm = if (patch.heightCm == null) heightCm else patch.heightCm.value,
        )

    private fun openCeremony(publicKeyJson: String): PasskeyCeremony =
        PasskeyCeremony("ceremony-${nextId++}", publicKeyJson).also {
            openCeremonies +=
                it.id
        }

    /**
     * Records the call, then answers the scripted [failure], a 401 for a token the server does not
     * accept (the `account_deleted` variant for one of a deleted account), or [answer].
     */
    private suspend fun <T> route(
        call: String,
        token: String? = null,
        answer: () -> ApiResult<T>,
    ): ApiResult<T> {
        calls += call
        callTokens += token
        holdNext?.also { holdNext = null }?.await()
        holdNextUncancellably?.also { holdNextUncancellably = null }?.let { withContext(NonCancellable) { it.await() } }
        failure?.let { return it }
        if (dropNextRequest) return ApiResult.Unreachable.also { dropNextRequest = false }
        if (token != null && token in deletedTokens) return ApiResult.AccountDeleted
        if (token != null && token !in tokens) return ApiResult.Unauthorized
        val handled = answer()
        holdNextAnswer?.also { holdNextAnswer = null }?.await()
        return if (loseNextAnswer) ApiResult.Unreachable.also { loseNextAnswer = false } else handled
    }

    private companion object {
        val PASSKEY_REFUSED = ApiResult.Refused("account.error.passkey")
    }
}

/**
 * A fake device: it answers each ceremony with [outcome], and records the options it was shown.
 *
 * By default it "holds" the credential `device-credential` and answers with it.
 */
class FakePasskeyClient(
    var outcome: PasskeyOutcome = PasskeyOutcome.Answered("""{"id":"$DEVICE_CREDENTIAL","type":"public-key"}"""),
) : PasskeyClient {
    /** The `publicKey` JSON of every ceremony the device was asked to run. */
    val requests = mutableListOf<String>()

    override suspend fun authenticate(publicKeyJson: String): PasskeyOutcome = outcome.also { requests += publicKeyJson }

    override suspend fun register(publicKeyJson: String): PasskeyOutcome = outcome.also { requests += publicKeyJson }

    companion object {
        const val DEVICE_CREDENTIAL = "device-credential"
    }
}

/**
 * A dispatcher that runs nothing until the test says which task goes next: the disk of a real device
 * has several threads, and a write that was started first can finish last. [runLast] is that order.
 */
class HeldDispatcher : CoroutineDispatcher() {
    private val held = ArrayDeque<Runnable>()

    /** How many tasks wait. */
    val size: Int get() = held.size

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        held.addLast(block)
    }

    /** Runs the task that was handed over last. */
    fun runLast() = held.removeLast().run()
}

/** A [SessionStore] in memory. */
class InMemorySessionStore(
    var stored: Session? = null,
) : SessionStore {
    var ended: Long? = null

    override fun read(): Session? = stored

    override fun write(session: Session) {
        stored = session
        ended = null
    }

    override fun clear() {
        stored = null
        ended = null
    }

    override fun end(userId: Long) {
        stored = null
        ended = userId
    }

    override fun ended(): Long? = ended
}

/** A [LocalData] that only counts what it was asked to erase. */
class FakeLocalData : LocalData {
    /** How many times each kind of erasing was asked for. */
    var accountDataErased = 0
        private set
    var everythingErased = 0
        private set

    /** The accounts whose data was erased, in order. */
    val accountsErased = mutableListOf<Long>()
    val statisticsCleared = mutableListOf<Long>()

    override suspend fun forgetStatistics(userId: Long) {
        statisticsCleared += userId
    }

    /** What the erase of an account's data does: true when it is gone, false on a full storage. */
    var accountErase: () -> Boolean = { true }

    override fun eraseAccountData(userId: Long): Boolean {
        accountDataErased++
        accountsErased += userId
        return accountErase()
    }

    /** When set, "Remove everything" does not finish (the database could not be read): it throws, nothing is counted as erased. */
    var everythingFails = false

    override fun eraseEverything() {
        if (everythingFails) error("the database could not be read")
        everythingErased++
    }

    /** Forgets what was asked so far. */
    fun reset() {
        accountDataErased = 0
        everythingErased = 0
    }
}
