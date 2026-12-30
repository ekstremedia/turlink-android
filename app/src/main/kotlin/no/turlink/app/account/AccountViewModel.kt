package no.turlink.app.account

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.BuildConfig
import no.turlink.app.data.db.nettedScope
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import java.util.Locale

/** Something the server holds, as far as the app knows it: on its way, out of reach, or here. */
sealed interface Remote<out T> {
    data object Loading : Remote<Nothing>

    /** It could not be fetched; the screen offers to try again. */
    data object Unavailable : Remote<Nothing>

    data class Loaded<T>(
        val value: T,
    ) : Remote<T>
}

/** Where on the profile an action was pressed: a refusal of it is said there, as on the site. */
enum class AccountPlace { Profile, Passkeys, SignIns }

/** Where a new account's offer of a passkey stands (`account-passkey-offer`). */
enum class PasskeyOffer {
    /** None was made, or it was answered: the account has arrived (D41). */
    None,

    /** The offer is made. */
    Open,

    /** The account has had a passkey: the offer is not shown again, also if that one is removed, and the profile is not yet left. */
    Taken,
}

/** What the account screens show. */
sealed interface AccountUiState {
    /** Before the stored login has been read. Lasts a few milliseconds at start. */
    data object Starting : AccountUiState

    /** Nobody is signed in. [busy] while a login or a registration is under way. */
    data class SignedOut(
        val busy: Boolean = false,
        val message: AccountMessage? = null,
        /** The address to write to, beside [AccountMessage.AccountClosed] when the site has one; never beside another line. */
        val contactEmail: String? = null,
        /** Resets the login form even if busy or a short-lived session was never drawn. */
        val completedAttempts: Int = 0,
    ) : AccountUiState

    /** [user] is signed in. [busy] while any action of the signed-in screens is under way. */
    data class SignedIn(
        val user: AccountUser,
        val passkeys: Remote<List<Passkey>> = Remote.Loading,
        val settings: Remote<AccountSettings> = Remote.Loading,
        val busy: Boolean = false,
        val message: AccountMessage? = null,
        /** Where the action that [message] is about was pressed. */
        val messageAt: AccountPlace = AccountPlace.Profile,
        /** Where the account is signed in, when its screen has asked. */
        val signIns: Remote<List<SignIn>> = Remote.Loading,
        /** Adding a passkey waits for the password: the login is more than ten minutes old. Null when nothing is asked. */
        val passwordAsk: PasswordAsk? = null,
        /** A sign-out is under way: what is queued is being sent, and no new walk starts for this account. */
        val leaving: Boolean = false,
        /** The settings pressed and not answered yet: the controls show them over [settings], which is what the server holds. */
        val chosen: SettingsPatch = SettingsPatch(),
        /** Why a setting's last press was not saved; said under its row. */
        val refused: Map<SettingName, AccountMessage> = emptyMap(),
        /** How many settings were saved, so that the same words said again are said anew. */
        val saves: Int = 0,
        /** How many actions have ended, for the same: the same refusal again is brought into view again. */
        val answers: Int = 0,
        /** "Saved" is to be said, where settings are shown. Not a [message]: a form opened meanwhile says nothing of it. */
        val settingSaved: Boolean = false,
        /** A new account's offer of a passkey. */
        val offer: PasskeyOffer = PasskeyOffer.None,
        /**
         * Refusals that were taken off the screen before they had been on it, by the place each is about: said when that place is next
         * shown.
         */
        val missed: Map<AccountPlace, AccountMessage> = emptyMap(),
    ) : AccountUiState {
        /** What the controls of the settings show, or null until the settings have been fetched. */
        val shownSettings: AccountSettings? get() = (settings as? Remote.Loaded)?.value?.with(chosen)

        /** A new account has not left the profile it was offered a passkey on. */
        val passkeyOffer: Boolean get() = offer != PasskeyOffer.None

        /**
         * The line that is said over the profile and goes by itself: a success or a fact, never a refusal. A setting saved while
         * something else is under way is said when that ends, unless it ends with a success of its own.
         */
        val notice: AccountMessage?
            get() = if (settingSaved && !busy) AccountMessage.SettingSaved else message?.takeUnless { it.isError }

        /** The refusal to say at [place]: of the last action if it was pressed there, else one that has not been seen there. */
        fun refusalAt(place: AccountPlace): AccountMessage? = message?.takeIf { it.isError && messageAt == place } ?: missed[place]
    }
}

/** The question for the password before a passkey is added, with [message] when the last answer was refused. */
data class PasswordAsk(
    val message: AccountMessage? = null,
)

/**
 * The account of this device: who is signed in, and the actions of the account screens.
 *
 * One state, changed only here. A `401` on any signed-in call forgets the login but keeps what the
 * device holds (R23); a `401 api.error.account_deleted` forgets the login and removes what the
 * device holds for the account (R24). The [PasskeyClient] is handed to each action rather than
 * kept: it is bound to an activity, and this outlives activities.
 */
class AccountViewModel(
    private val api: AccountApi,
    private val store: SessionStore,
    private val local: LocalData,
    /** What this device calls itself in the account's lists. Asked for at a login or a new passkey only: it reads the phone's settings. */
    private val deviceName: () -> String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * What logging out sends first (R23): the upload's one round, run before the login is forgotten, since the token is what
     * sends it. It runs for at most [sendBoundMs] and a failure of it never keeps the person logged in.
     */
    private val beforeSignOut: suspend () -> Unit = {},
    private val sendBoundMs: Long = SEND_BOUND_MS,
    /** What survives a killed process: that a new account's offer of a passkey is not answered yet. Nothing secret. */
    private val kept: SavedStateHandle = SavedStateHandle(),
) : ViewModel(),
    UploadVerdicts {
    /** The scope of every job here: a full storage ends the job and never the app. */
    private val viewModelScope = nettedScope()

    private val mutableState = MutableStateFlow<AccountUiState>(AccountUiState.Starting)

    /** The state the screens draw. */
    val state: StateFlow<AccountUiState> = mutableState.asStateFlow()

    private val mutablePasswordReset = MutableStateFlow(false)

    /** Whether the login shows the way to the site's page for a forgotten password: only once the site has said that it has one. */
    val offersPasswordReset: StateFlow<Boolean> = mutablePasswordReset.asStateFlow()

    private var session: Session? = null

    // Keep the count across signed-in states. GET /api/me can expire a login before the UI sees it.
    private var attempts = 0

    /** The settings pressed and not yet sent, in the order of their presses; [sender] takes them one at a time. */
    private val waiting = LinkedHashSet<SettingName>()
    private var sender: Job? = null

    // One rule for everything the server holds that is shown here (the settings, the user's fields, the passkeys, the devices): a
    // change that got no answer leaves the server's value unknown, and a read that set out before a change says nothing about it.
    private val settingsChanges = Changes()
    private val userChanges = Changes()
    private val passkeyChanges = Changes()
    private val signInChanges = Changes()

    /**
     * Settings of which a save got no answer: what the server holds of them is not known, so their next press is always sent, until
     * a save of that setting is answered. The value is the lost save, where seeing it on the server proves that it landed after
     * all, and null where it would prove nothing.
     */
    private val lostSettings = mutableMapOf<SettingName, SettingsPatch?>()

    /** The fields of a profile edit that got no answer: they are sent again, whether or not they differ from what is shown. */
    private var lostEdit = ProfilePatch()

    /** The settings whose reason is a lost save's own: only that one goes when the save turns out to have landed. */
    private val lostReasons = mutableSetOf<SettingName>()

    /** The settings whose reason has not been on the screen, and the places whose refusal has not: those are not cleared unread. */
    private val unread = mutableSetOf<SettingName>()
    private val unreadAt = mutableSetOf<AccountPlace>()

    /**
     * Everything under way: the start, a login, an action, a refresh, a fetch of the passkeys. "Remove
     * everything" cancels and settles all of them before it erases, so that none can store a login
     * after the wipe. Touched on the main thread only.
     */
    private val running = mutableSetOf<Job>()

    /**
     * Held while the login is written to or removed from the disk. The disk has several threads: two
     * tasks handed over in one order could finish in the other, and a login written late would come
     * back after the sign-out or the wipe that was meant to remove it.
     */
    private val storage = Mutex()

    /** True from the start of "Remove everything" until the device is empty: it runs once at a time. */
    private var erasing = false

    init {
        track { restore() }
    }

    // Logging in and registering

    /** Returns whether the passkey login started. It requests options, the device's ceremony, then the token. */
    fun signInWithPasskey(passkeys: PasskeyClient): Boolean =
        signIn {
            val ceremony =
                when (val options = api.passkeyLoginOptions()) {
                    is ApiResult.Ok -> options.value
                    else -> return@signIn SignInLine.of(options)
                }
            val answer =
                when (val outcome = passkeys.authenticate(ceremony.publicKeyJson)) {
                    is PasskeyOutcome.Answered -> outcome.responseJson
                    else -> return@signIn SignInLine(AccountMessage.of(outcome))
                }
            opened(api.loginWithPasskey(ceremony.id, answer, deviceName()))
        }

    /** Returns true only when this call started the password attempt, before its eventual outcome. */
    fun signInWithPassword(
        email: String,
        password: String,
    ): Boolean = signIn { opened(api.loginWithPassword(email.trim(), password, deviceName())) }

    /** Asks the site whether it has its page for a forgotten password. The login screen calls it when it opens; it holds nothing up. */
    fun askAboutPasswordReset() {
        track { mutablePasswordReset.value = api.offersPasswordReset() }
    }

    /** The registration form calls this on entry and on a change to the server's requirements. */
    suspend fun registrationTerms(): ApiResult<RegistrationTerms> = api.registrationTerms()

    /** A best-effort suggestion scoped to the registration form. It never delays submission. */
    suspend fun availableUsername(candidate: String): String? = api.availableUsername(candidate)

    /**
     * Makes an account and signs in as it. The username and the address are lower-cased here as the
     * server does, so that what is stored on the device is what the server holds.
     */
    fun register(
        name: String,
        username: String,
        email: String,
        password: String,
        approval: RegistrationApproval,
    ) {
        signIn {
            opened(
                api.register(
                    name.trim(),
                    username.trim().lowercase(Locale.ROOT),
                    email.trim().lowercase(Locale.ROOT),
                    password,
                    deviceName(),
                    approval,
                ),
                offerPasskey = true,
            )
        }
    }

    // The profile and the settings

    /** Fetches the account again: the user, and the settings. The screens call it to try again. */
    fun loadAccount() {
        if (session == null) return
        updateSignedIn { if (settings is Remote.Loaded) this else copy(settings = Remote.Loading) }
        track { refreshAccount() }
    }

    /**
     * Saves the fields of the profile that differ from what the account has; nothing is sent when none does. A new email address needs
     * the account's [password] (`docs/app-api.md`); with the address unchanged it is not sent. The fields of an edit that got no
     * answer are sent again as they are typed now.
     */
    fun updateProfile(
        name: String,
        username: String,
        email: String,
        password: String = "",
    ) = act {
        val current = (mutableState.value as AccountUiState.SignedIn).user
        val lost = lostEdit
        val patch =
            ProfilePatch(
                name = name.trim().takeIf { it != current.name || lost.name != null },
                username = username.trim().lowercase(Locale.ROOT).takeIf { it != current.username || lost.username != null },
                email = email.trim().lowercase(Locale.ROOT).takeIf { it != current.email || lost.email != null },
            )
        if (patch == ProfilePatch()) return@act AccountMessage.ProfileSaved
        // The address shown, sent again, needs no password: the server asks for one if it holds another.
        val newAddress = patch.email != null && patch.email != current.email
        if (newAddress && password.isEmpty()) return@act AccountMessage.PasswordRequired
        val saved =
            withToken { token -> api.updateProfile(token, patch, password.takeIf { patch.email != null && it.isNotEmpty() }) }
        if (saved is ApiResult.Ok) {
            // The user alone: a setting saved meanwhile is newer than what this answer says of the settings.
            userChanges.changed()
            lostEdit = ProfilePatch()
            applyUser(saved.value.user)
            return@act AccountMessage.ProfileSaved
        }
        val refusal = AccountMessage.of(saved)
        if (saved.isLost) {
            userChanges.changed()
            lostEdit = patch
            readAfterLostSave()
        } else if (!newAddress && refusal == AccountMessage.PasswordRequired) {
            // The account holds the address whose save got no answer: read it, so that the form asks for the password.
            refreshAccount()
        }
        refusal
    }

    // The settings of Sharing, which save themselves (the site's `account/settings.ts`)

    /**
     * A press on a setting: it shows at once and is saved after what is already on its way, one request for each setting with that
     * setting alone, so that nothing another device saved meanwhile is written over and the last press wins. Nothing is locked
     * meanwhile. One that is not saved goes back to the saved value, with the reason in [AccountUiState.SignedIn.refused].
     */
    fun updateSettings(patch: SettingsPatch) {
        val current = mutableState.value as? AccountUiState.SignedIn ?: return
        // A setting that was never fetched is not one to change: the screen offers to fetch it.
        if (current.settings !is Remote.Loaded || erasing) return
        val token = session?.token ?: return
        val names = patch.names()
        mutableState.value = current.copy(chosen = current.chosen.plus(patch), refused = current.refused - names)
        unread -= names
        lostReasons -= names
        waiting += names
        if (sender?.isActive != true) sender = track { sendSettings(token) }
    }

    /** The reason under [name]'s row has been on the screen: leaving the page may take it away. */
    fun settingSeen(name: SettingName) {
        unread -= name
    }

    /** The refusal said at [place] has been on the screen: leaving the page may take it away. */
    fun refusalSeen(place: AccountPlace) {
        unreadAt -= place
    }

    /**
     * The presses that wait go with the login they were made on, and so does what was not known of the server; the sender of
     * another login is a new one.
     */
    private fun dropPending() {
        lostSettings.clear()
        lostEdit = ProfilePatch()
        lostReasons.clear()
        unread.clear()
        unreadAt.clear()
        waiting.clear()
        sender = null
    }

    /** Takes in the settings as the server has them: a lost save that they show has landed, and its error line goes. */
    private fun holdSettings(held: AccountSettings) {
        val landed = lostSettings.filterValues { it != null && held.with(it) == held }.keys.toSet()
        landed.forEach(lostSettings::remove)
        // A later press's refusal of the same row is not the lost save's, and stays.
        val settled = landed.filter(lostReasons::remove).toSet()
        unread -= settled
        updateSignedIn { copy(settings = Remote.Loaded(held), refused = refused - settled) }
    }

    /** Sends what waits, until nothing does or the login is another one. */
    private suspend fun sendSettings(token: String) {
        while (session?.token == token) {
            val name = waiting.firstOrNull() ?: return
            waiting -= name
            val state = mutableState.value as? AccountUiState.SignedIn ?: return
            val saved = (state.settings as? Remote.Loaded)?.value ?: return
            val one = state.chosen.only(name)
            // Pressed back to what the account holds before it was sent: there is nothing to tell the server. Not when a save
            // of it got no answer, since the server may hold that one.
            if (name !in lostSettings && saved.with(one) == saved) {
                updateSignedIn { copy(chosen = chosen.without(name)) }
                continue
            }
            val result =
                withToken {
                    val updated = withTimeoutOrNull(SETTING_PATIENCE_MS) { api.updateProfile(it, ProfilePatch(settings = one)) }
                    if (name == SettingName.Weight && updated is ApiResult.Ok) {
                        withContext(io) { local.forgetStatistics(state.user.id) }
                    }
                    updated ?: ApiResult.Unreachable
                }
            if (session?.token != token) return
            // From here to the end of the turn nothing waits, so that no press falls between what is read and what is written.
            // Pressed again while this one was on its way: the newer press is what shows, whatever became of this one.
            val again = name in waiting
            if (result is ApiResult.Ok) {
                settingsChanges.changed()
                lostSettings -= name
                // The settings alone: a profile edit saved meanwhile is newer than what this answer says of the user.
                result.value.settings?.let(::holdSettings)
                updateSignedIn {
                    copy(
                        chosen = if (again) chosen else chosen.without(name),
                        saves = saves + 1,
                        settingSaved = true,
                        // "Profile saved" also closes the form it was pressed in: it stays until the screen has seen it.
                        message = message?.takeIf { it.isError || it == AccountMessage.ProfileSaved },
                    )
                }
            } else {
                if (result.isLost) {
                    // Seeing this value later proves nothing when it is what was shown anyway, or when an earlier lost save was
                    // of another value.
                    val proof = saved.with(one) != saved && (name !in lostSettings || lostSettings[name] == one)
                    lostSettings[name] = one.takeIf { proof }
                    settingsChanges.changed()
                }
                if (!again) {
                    unread += name
                    if (result.isLost) lostReasons += name else lostReasons -= name
                    updateSignedIn { copy(chosen = chosen.without(name), refused = refused + (name to AccountMessage.ofSetting(result))) }
                }
                if (result.isLost) readAfterLostSave()
            }
        }
    }

    /** The offer of a passkey was answered, or its page was left. */
    fun dismissPasskeyOffer() {
        updateSignedIn { copy(offer = PasskeyOffer.None) }
        keepOffer()
    }

    /** The passkeys as they now stand. An account that has had one is not offered one again. */
    private fun showPasskeys(passkeys: Remote<List<Passkey>>) {
        updateSignedIn {
            val has = passkeys is Remote.Loaded && passkeys.value.isNotEmpty()
            copy(passkeys = passkeys, offer = if (has && offer == PasskeyOffer.Open) PasskeyOffer.Taken else offer)
        }
        keepOffer()
    }

    /** Writes down where the offer stands, and whose it is, for a start after the process was killed. */
    private fun keepOffer() {
        val now = mutableState.value as? AccountUiState.SignedIn
        kept[KEPT_OFFER] = now?.takeIf { it.passkeyOffer }?.let { "${it.user.id}:${it.offer.name}" }
    }

    /** The offer that was standing for user [id] when the process was killed. */
    private fun keptOffer(id: Long): PasskeyOffer {
        val (owner, offer) = kept.get<String>(KEPT_OFFER)?.split(':') ?: return PasskeyOffer.None
        return if (owner == id.toString()) PasskeyOffer.valueOf(offer) else PasskeyOffer.None
    }

    // Passkeys

    /** Fetches the account's passkeys. The passkeys screen calls it when it opens, and to try again. */
    fun loadPasskeys() {
        val token = session?.token ?: return
        // A list that is on the screen stays there while it is read again, and when it cannot be.
        updateSignedIn { if (passkeys is Remote.Loaded) this else copy(passkeys = Remote.Loading) }
        val stands = passkeyChanges.readFromNow()
        track {
            val result = withToken(api::passkeys)
            // An answer that arrives after logging out and in again belongs to the old login; one that set out before a change
            // of the list says nothing of it (the change has the list right, or has it read again), and one that a later read
            // has overtaken is old news.
            if (session?.token != token || !stands(result is ApiResult.Ok)) return@track
            val shown = (mutableState.value as? AccountUiState.SignedIn)?.passkeys ?: return@track
            showPasskeys(shown.afterRead(result))
        }
    }

    /**
     * Makes a passkey on this device and adds it to the account, named after the device. The server wants the [password] when the login
     * is more than ten minutes old: the first try goes without one, and only a refusal opens the question ([PasswordAsk]).
     * [inOffer] says that the press was in a new account's offer: dismissed before the device is asked, nothing more happens.
     */
    fun addPasskey(
        passkeys: PasskeyClient,
        password: String? = null,
        inOffer: Boolean = false,
    ) = act(AccountPlace.Passkeys) {
        val options = withToken { api.passkeyRegistrationOptions(it, password) }
        // "Not now" while this was on its way: the offer it was pressed in is gone, and the device is not asked.
        if (inOffer && (mutableState.value as? AccountUiState.SignedIn)?.passkeyOffer != true) return@act null
        // The question was put away while its answer was on the way: nothing more is asked of the person.
        if (password != null && !isAskingPassword()) return@act null
        val refusal = AccountMessage.of(options)
        if (options !is ApiResult.Ok) {
            // What an answer was refused with is said where it was typed, and the question stays.
            if (password == null && refusal != AccountMessage.PasswordRequired) return@act refusal
            updateSignedIn { copy(passwordAsk = PasswordAsk(refusal.takeIf { password != null })) }
            return@act null
        }
        updateSignedIn { copy(passwordAsk = null) }
        val ceremony = options.value
        val answer =
            when (val outcome = passkeys.register(ceremony.publicKeyJson)) {
                is PasskeyOutcome.Answered -> outcome.responseJson
                else -> return@act AccountMessage.of(outcome)
            }
        when (val added = withToken { api.addPasskey(it, ceremony.id, answer, deviceName()) }) {
            is ApiResult.Ok -> {
                // Also where the list cannot be read, and so would not say it.
                updateSignedIn { if (offer == PasskeyOffer.Open) copy(offer = PasskeyOffer.Taken) else this }
                keepOffer()
                // By id: a read may have listed it while its answer was on the way.
                passkeysChanged { items ->
                    if (items.any { it.id == added.value.id }) {
                        items.map { if (it.id == added.value.id) added.value else it }
                    } else {
                        items + added.value
                    }
                }
                AccountMessage.PasskeyAdded
            }
            else -> AccountMessage.of(added).also { if (added.isLost) passkeysChanged(null) }
        }
    }

    /** Puts the question for the password away; no passkey is made. */
    fun cancelPasswordAsk() = updateSignedIn { copy(passwordAsk = null) }

    private fun isAskingPassword() = (mutableState.value as? AccountUiState.SignedIn)?.passwordAsk != null

    /** Gives passkey [id] a new name. */
    fun renamePasskey(
        id: Long,
        name: String,
    ) = act(AccountPlace.Passkeys) {
        when (val renamed = withToken { api.renamePasskey(it, id, name.trim()) }) {
            is ApiResult.Ok -> {
                passkeysChanged { items -> items.map { if (it.id == id) renamed.value else it } }
                AccountMessage.PasskeyRenamed
            }
            else -> AccountMessage.of(renamed).also { if (renamed.isLost) passkeysChanged(null) }
        }
    }

    /** Removes passkey [id] from the account. One that is already gone counts as removed. */
    fun removePasskey(id: Long) =
        act(AccountPlace.Passkeys) {
            when (val removed = withToken { api.removePasskey(it, id) }) {
                is ApiResult.Ok, ApiResult.NotFound -> {
                    passkeysChanged { items -> items.filterNot { it.id == id } }
                    null
                }
                else -> AccountMessage.of(removed).also { if (removed.isLost) passkeysChanged(null) }
            }
        }

    // Where the account is signed in

    /** Fetches where the account is signed in. Its screen calls it when it opens, and to try again. */
    fun loadSignIns() {
        val token = session?.token ?: return
        updateSignedIn { if (signIns is Remote.Loaded) this else copy(signIns = Remote.Loading) }
        val stands = signInChanges.readFromNow()
        track {
            val result = withToken(api::signIns)
            // As for the passkeys.
            if (session?.token != token || !stands(result is ApiResult.Ok)) return@track
            updateSignedIn { copy(signIns = signIns.afterRead(result)) }
        }
    }

    /** Logs the device or browser [id] out. One that has ended already counts as logged out. */
    fun endSignIn(id: String) =
        act(AccountPlace.SignIns) {
            when (val ended = withToken { api.endSignIn(it, id) }) {
                is ApiResult.Ok, ApiResult.NotFound -> {
                    signInsChanged { it.id != id }
                    if (hasPasskey()) AccountMessage.DeviceSignedOutPasskey else AccountMessage.DeviceSignedOut
                }
                else -> AccountMessage.of(ended).also { if (ended.isLost) signInsChanged(null) }
            }
        }

    /** Logs every other device and browser out; this one stays. */
    fun endOtherSignIns() =
        act(AccountPlace.SignIns) {
            when (val ended = withToken(api::endOtherSignIns)) {
                is ApiResult.Ok -> {
                    signInsChanged { it.current }
                    if (hasPasskey()) AccountMessage.OthersSignedOutPasskey else AccountMessage.OthersSignedOut
                }
                else -> AccountMessage.of(ended).also { if (ended.isLost) signInsChanged(null) }
            }
        }

    /** Whether the account is known to have a passkey: a lost device may hold it, and logging the device out does not take it. */
    private fun hasPasskey(): Boolean =
        ((mutableState.value as? AccountUiState.SignedIn)?.passkeys as? Remote.Loaded)?.value?.isNotEmpty() == true

    /** A change of the devices: [keep] is what stays, as the server answered, or null when no answer came. */
    private fun signInsChanged(keep: ((SignIn) -> Boolean)?) {
        signInChanges.changed()
        val shown = (mutableState.value as? AccountUiState.SignedIn)?.signIns
        if (keep != null && shown is Remote.Loaded) {
            updateSignedIn { copy(signIns = Remote.Loaded(shown.value.filter(keep))) }
        } else {
            loadSignIns()
        }
    }

    // What the upload found out (D14, D15: this view model is the one writer of the login on disk)

    /**
     * The upload's token for [owner] was refused with a plain `401` (the login was ended elsewhere): signs out as any other `401`
     * does, and what the device holds for the account stays, locked to it (R23). Not when the signed-in login is another account's:
     * a late event about an account that was left says nothing about this one.
     */
    override fun uploadRefused(owner: Owner) {
        track { if (signedInOwner() == owner) expire() }
    }

    /**
     * The upload was told `api.error.account_deleted` for [owner]: erases what the device holds for the account and signs out, as
     * an `account_deleted` answer of any other route does (R24). The upload has removed the walks already; this is idempotent.
     */
    override fun uploadSawAccountDeleted(owner: Owner) {
        track { if (signedInOwner() == owner) eraseAccount(AccountMessage.AccountDeletedElsewhere) }
    }

    private fun signedInOwner(): Owner? = session?.user?.id?.let(Owners::account)

    // Leaving

    /**
     * Logs out: sends what is queued, **for at most [SEND_BOUND_MS]** (R23: the token is what sends it, so it is held until
     * this is over; what is not sent in time stays queued, locked to the account, and goes at its next sign-in), then forgets
     * the token on the device, then asks the server to revoke it. The order of the last two is kept: an app that is swiped
     * away while the request is on its way is already signed out, and without coverage the token stays valid on the server
     * but no copy of it exists any more. What the device holds for the account stays, locked to it (R23); a token that is
     * already revoked is not news.
     */
    fun signOut() =
        act {
            updateSignedIn { copy(leaving = true) }
            sendWhatIsQueued()
            val left = session
            forget(message = null)
            if (left != null && api.logout(left.token) is ApiResult.AccountDeleted) eraseLeftAccount(left.user.id)
            null
        }

    /** The upload's round before the login goes: bounded, and whatever it does (fails, runs out of time) logging out goes on. */
    private suspend fun sendWhatIsQueued() {
        try {
            withTimeoutOrNull(sendBoundMs) { beforeSignOut() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The walk stays queued for the account either way.
        }
    }

    /**
     * Deletes the account on the server, after the password, then forgets the login and removes what
     * the device holds for it (R24). Nothing is removed from the device unless the server did delete.
     */
    fun deleteAccount(password: String) =
        act {
            if (password.isEmpty()) return@act AccountMessage.PasswordRequired
            val leaving = session
            val deleted =
                withToken { token ->
                    api.deleteAccount(token, password).also {
                        // The login ended while the server deleted: what is erased is that account's, never the next one's.
                        if (it is ApiResult.Ok && leaving != null && session?.token != token) eraseLeftAccount(leaving.user.id)
                    }
                }
            when (deleted) {
                is ApiResult.Ok -> {
                    eraseAccount(AccountMessage.AccountDeleted)
                    null
                }
                else -> AccountMessage.of(deleted)
            }
        }

    /**
     * "Remove everything from this device" (R23): settles what is under way, forgets the login, erases
     * the device, and only then asks the server to end the token it held. The erasing never waits for
     * the network, and the server's answer is of no interest: the token is gone from here either way.
     * It works for a guest too.
     */
    fun removeEverything() {
        if (erasing) return
        erasing = true
        // Busy at once: no login can start while what is under way is being settled.
        mutableState.value = signedOut(AccountMessage.DeviceErased, busy = true)
        viewModelScope.launch {
            try {
                val settled = running.toList()
                settled.forEach { it.cancel() }
                settled.joinAll()
                // Read after the join: a login whose answer was already in when it was cancelled has
                // signed in by now, and its token must be ended too.
                val token = session?.token
                session = null
                dropPending()
                mutableState.value = signedOut(AccountMessage.DeviceErased, busy = true)
                keepOffer()
                // An erase that did not finish (the device's database could not be read, and so the discards it holds could not be
                // kept) says so and can be asked for again: the login is gone either way, and the token is still ended below.
                val finished =
                    try {
                        storage.withLock {
                            withContext(io) {
                                store.clear()
                                local.eraseEverything()
                            }
                        }
                        true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        false
                    }
                mutableState.value = signedOut(if (finished) AccountMessage.DeviceErased else AccountMessage.DeviceEraseFailed)
                token?.let { api.logout(it) }
            } finally {
                erasing = false
            }
        }
    }

    /** A [notice] that has been on the screen long enough goes; refusals, and whatever else is said meanwhile, stay. */
    fun clearNotice(notice: AccountMessage) =
        updateSignedIn {
            when {
                notice == AccountMessage.SettingSaved -> copy(settingSaved = false)
                message == notice && !notice.isError -> copy(message = null)
                else -> this
            }
        }

    /**
     * Takes the line, and an open question for the password, off the screen when the person moves on to another one. A refusal,
     * and a setting's reason, that has not been on the screen yet stays until it has been.
     */
    fun clearMessage() {
        mutableState.update {
            when (it) {
                is AccountUiState.SignedIn ->
                    it.copy(
                        message = null,
                        settingSaved = false,
                        passwordAsk = null,
                        refused = it.refused.filterKeys(unread::contains),
                        missed = unseenOf(it),
                    )
                is AccountUiState.SignedOut -> if (it.message != null) it.copy(message = null, contactEmail = null) else it
                AccountUiState.Starting -> it
            }
        }
    }

    /** The refusals of [state] that nobody has seen, the line's own included, each at its place. */
    private fun unseenOf(state: AccountUiState.SignedIn): Map<AccountPlace, AccountMessage> {
        val line =
            state.message
                ?.takeIf { it.isError }
                ?.let { mapOf(state.messageAt to it) }
                .orEmpty()
        return (state.missed + line).filterKeys(unreadAt::contains)
    }

    // Under the hood

    /** Reads the stored login; when there is one, shows it at once and then checks it with the server. */
    private suspend fun restore() {
        val stored = withContext(io) { store.read() }
        if (stored == null) {
            mutableState.value = AccountUiState.SignedOut()
            return
        }
        session = stored
        mutableState.value = AccountUiState.SignedIn(stored.user, offer = keptOffer(stored.user.id))
        refreshAccount()
    }

    /**
     * Asks `GET /api/me` and shows what it answers. No coverage keeps the stored name; a `401` has
     * already signed out in [withToken].
     */
    private suspend fun refreshAccount(settlesEdit: Boolean = true) {
        val token = session?.token ?: return
        val settingsStand = settingsChanges.readFromNow()
        val userStands = userChanges.readFromNow()
        val result = withToken(api::me)
        if (session?.token != token) return
        if (result !is ApiResult.Ok) {
            updateSignedIn { copy(settings = if (settings is Remote.Loaded) settings else Remote.Unavailable) }
            return
        }
        // A setting saved, or a profile edited, while this was on its way is newer than what it says, and so is a later read.
        val held = result.value.settings
        if (settingsStand(held != null)) {
            if (held != null) {
                holdSettings(held)
            } else {
                updateSignedIn { copy(settings = if (settings is Remote.Loaded) settings else Remote.Unavailable) }
            }
        }
        if (userStands(true)) {
            if (settlesEdit) lostEdit = ProfilePatch()
            applyUser(result.value.user)
        }
    }

    /**
     * A save got no answer: the account is read at once, so that the screen shows what the server holds. A lost profile edit is
     * not settled by this read, since its request may still be on its way.
     */
    private fun readAfterLostSave() {
        track { refreshAccount(settlesEdit = false) }
    }

    /** Shows [user] and keeps it for the next start, when it changed. */
    private suspend fun applyUser(user: AccountUser) {
        val current = session ?: return
        // Shown first, then written: nothing is shown after the wait for the disk, when the login may be another one.
        updateSignedIn { copy(user = user) }
        if (user != current.user) remember(current.copy(user = user))
    }

    /** Carries the last attempt into every return to the login screen. */
    private fun signedOut(
        message: AccountMessage?,
        busy: Boolean = false,
        contactEmail: String? = null,
    ) = AccountUiState.SignedOut(busy = busy, message = message, contactEmail = contactEmail, completedAttempts = attempts)

    /** What the login screen says of an attempt that did not sign in: the line, and the address to write to of a closed account. */
    private class SignInLine(
        val message: AccountMessage?,
        val contactEmail: String? = null,
    ) {
        companion object {
            fun of(result: ApiResult<*>): SignInLine {
                val message = AccountMessage.of(result)
                val contact = (result as? ApiResult.Refused)?.contactEmail?.takeIf { message == AccountMessage.AccountClosed }
                return SignInLine(message, contact)
            }
        }
    }

    /** Returns whether the attempt started, since a queued IME action can arrive before Compose sees busy. */
    private fun signIn(attempt: suspend () -> SignInLine): Boolean {
        val current = mutableState.value
        if (current !is AccountUiState.SignedOut || current.busy || erasing) return false
        attempts++
        mutableState.value = current.copy(busy = true, message = null, contactEmail = null)
        track {
            val line = attempt()
            // An old logout can change the notice during this attempt. A new session or erase ends it.
            mutableState.update {
                if (it is AccountUiState.SignedOut && it.busy && it.completedAttempts == current.completedAttempts && !erasing) {
                    signedOut(line.message, contactEmail = line.contactEmail)
                } else {
                    it
                }
            }
        }
        return true
    }

    /**
     * Run one account action at a time. Display the result of [action] only in the session that started it,
     * so a late sign-out response cannot overwrite another user's status.
     */
    private fun act(
        place: AccountPlace = AccountPlace.Profile,
        action: suspend () -> AccountMessage?,
    ) {
        val current = mutableState.value
        if (current !is AccountUiState.SignedIn || current.busy) return
        val token = session?.token
        // A new try takes the place of what was refused here; what was refused elsewhere and not seen yet is kept.
        unreadAt -= place
        mutableState.value = current.copy(busy = true, message = null, settingSaved = false, missed = unseenOf(current))
        track {
            val message = action()
            if (session?.token == token) {
                // A success of its own takes the place of "Saved"; a refusal stands in the page beside it.
                val said = message != null && !message.isError
                val at = if (message == null) AccountPlace.Profile else place
                if (message?.isError == true) unreadAt += at
                updateSignedIn {
                    copy(busy = false, message = message, messageAt = at, answers = answers + 1, settingSaved = settingSaved && !said)
                }
            }
        }
    }

    /**
     * Starts [block] in the view model's scope and keeps it in [running] until it ends. It is added
     * before it starts, so that a block that finishes at once is not left in the set.
     */
    private fun track(block: suspend CoroutineScope.() -> Unit): Job {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY, block = block)
        running += job
        job.invokeOnCompletion { running -= job }
        job.start()
        return job
    }

    /**
     * Takes the answer of a login route: signs in, or answers the line that says why not. The
     * account's settings are fetched at once. A registration is a login (D41): the welcome is the map's note, not a line here.
     */
    private suspend fun opened(
        result: ApiResult<Session>,
        offerPasskey: Boolean = false,
    ): SignInLine {
        if (result !is ApiResult.Ok) return SignInLine.of(result)
        remember(result.value)
        val offer = if (offerPasskey) PasskeyOffer.Open else PasskeyOffer.None
        mutableState.value = AccountUiState.SignedIn(result.value.user, offer = offer)
        keepOffer()
        track { refreshAccount() }
        return SignInLine(message = null)
    }

    /**
     * Calls a signed-in route with the token. A `401` forgets the login and an `account_deleted` one
     * erases the account's data too. When the login ended or was replaced since the call was sent, the
     * answer is the old login's: it neither signs out the new one nor is written into it, whatever it
     * says, and only a deleted account's own data goes.
     */
    private suspend fun <T> withToken(request: suspend (token: String) -> ApiResult<T>): ApiResult<T> {
        val asked = session ?: return ApiResult.Unauthorized
        val result = request(asked.token)
        if (session?.token != asked.token) {
            if (result is ApiResult.AccountDeleted) eraseLeftAccount(asked.user.id)
            return ApiResult.Unauthorized
        }
        when (result) {
            ApiResult.Unauthorized -> expire()
            ApiResult.AccountDeleted -> eraseAccount(AccountMessage.AccountDeletedElsewhere)
            else -> Unit
        }
        return result
    }

    /**
     * Makes [newSession] the login and writes it. The write is skipped when the login was forgotten
     * while it waited for the disk: what is forgotten stays forgotten.
     */
    private suspend fun remember(newSession: Session) {
        session = newSession
        storage.withLock {
            if (session === newSession) withContext(io) { store.write(newSession) }
        }
    }

    /** The login ended without the person asking: whose it was is kept, so that their walk and their route go on (R23). */
    private suspend fun expire() = forget(AccountMessage.SessionExpired, ended = session?.user?.id)

    private suspend fun forget(
        message: AccountMessage?,
        ended: Long? = null,
    ) {
        session = null
        dropPending()
        mutableState.value = signedOut(message)
        keepOffer()
        storage.withLock { withContext(io) { if (ended != null) store.end(ended) else store.clear() } }
    }

    /** Forgets the login and removes what the device holds for the account that no longer exists. */
    private suspend fun eraseAccount(message: AccountMessage) {
        val deleted = session?.user?.id
        session = null
        dropPending()
        mutableState.value = signedOut(message)
        keepOffer()
        val erased =
            storage.withLock {
                withContext(io) {
                    store.clear()
                    deleted?.let(local::eraseAccountData)
                }
            }
        if (erased == false) sayNotErased()
    }

    /** The storage is full: what is left goes when there is room, and until then the person is told that it is there. */
    private fun sayNotErased() =
        mutableState.update {
            if (it is AccountUiState.SignedOut && !erasing) it.copy(message = AccountMessage.DeviceEraseFailed, contactEmail = null) else it
        }

    /**
     * The account [userId], which this device has already signed out of, no longer exists: what the device holds for it goes, and the
     * login that is active now, or being made, is left alone. Not when that same account signed in again meanwhile: its data is then
     * the new login's, whose own next answer decides.
     */
    private suspend fun eraseLeftAccount(userId: Long) {
        if (session?.user?.id == userId) return
        mutableState.update {
            if (it is AccountUiState.SignedOut && !erasing) {
                it.copy(message = AccountMessage.AccountDeletedElsewhere, contactEmail = null)
            } else {
                it
            }
        }
        if (!storage.withLock { withContext(io) { local.eraseAccountData(userId) } }) sayNotErased()
    }

    private fun updateSignedIn(change: AccountUiState.SignedIn.() -> AccountUiState.SignedIn) {
        mutableState.update { if (it is AccountUiState.SignedIn) it.change() else it }
    }

    /**
     * A change of the passkeys: [change] is what the server answered it did, or null when no answer came. A list that is not
     * loaded, or whose server value is not known, is read, so that nothing is shown half.
     */
    private fun passkeysChanged(change: ((List<Passkey>) -> List<Passkey>)?) {
        passkeyChanges.changed()
        val shown = (mutableState.value as? AccountUiState.SignedIn)?.passkeys
        if (change != null && shown is Remote.Loaded) {
            showPasskeys(Remote.Loaded(change(shown.value)))
        } else {
            loadPasskeys()
        }
    }

    /** What stands after a read of a list that answered [result]: a list that is shown stays when it cannot be read again. */
    private fun <T> Remote<T>.afterRead(result: ApiResult<T>): Remote<T> =
        when {
            result is ApiResult.Ok -> Remote.Loaded(result.value)
            this is Remote.Loaded -> this
            else -> Remote.Unavailable
        }

    /** No answer came, or one that says nothing: the server may hold the change, or may still take it. */
    private val ApiResult<*>.isLost: Boolean get() = this is ApiResult.Unreachable || this is ApiResult.Unexpected

    /**
     * Counts the changes and the reads of one thing the server holds, so that a read that set out before a change is dropped, and
     * so is one that a later read has overtaken.
     */
    private class Changes {
        private var count = 0
        private var reads = 0
        private var taken = 0

        /** A change was answered, or got none and may have reached the server. */
        fun changed() {
            count++
        }

        /**
         * Marks a read that sets out now. To be asked when it arrives, with whether it [carries] the thing: whether it is to be
         * taken in. One that carries nothing does not stand in the way of an older one that does.
         */
        fun readFromNow(): (carries: Boolean) -> Boolean {
            val at = count
            val number = ++reads
            return { carries ->
                val stands = count == at && number > taken
                if (stands && carries) taken = number
                stands
            }
        }
    }

    companion object {
        /** How long logging out waits for what is queued to be sent (R23, the contract's choice). */
        const val SEND_BOUND_MS = 10_000L

        /** Where [kept] holds the standing offer of a passkey, as `userId:offer`. */
        private const val KEPT_OFFER = "passkeyOffer"

        /** How long a setting's save waits before its control goes back and says that something went wrong (the site's number). */
        const val SETTING_PATIENCE_MS = 15_000L

        /**
         * What goes while the token still holds: the account's walk ends (R23), so does a live sharing with the sign-in (D72), and
         * then what is queued is sent, the end of the walk with it.
         */
        suspend fun sendBeforeSignOut(graph: RecordingGraph) {
            graph.endAccountWalk()
            graph.sharing.stop()
            graph.uploader.flush()
        }

        /**
         * All that a log out does while the token still holds: the route that is followed ends too. It is looked for again after the
         * sending, also when that was given up: a Follow pressed just before Log out may have started meanwhile.
         */
        internal suspend fun leave(context: Context) {
            val graph = RecordingGraph.get(context)
            endFollowing(context, graph)
            try {
                withContext(Dispatchers.IO) { sendBeforeSignOut(graph) }
            } finally {
                withContext(NonCancellable) { endFollowing(context, graph) }
            }
        }

        /** Ends the route of the account that logs out, one whose service has not begun yet too: it is flagged on the device first (D35). */
        private suspend fun endFollowing(
            context: Context,
            graph: RecordingGraph,
        ) {
            val flagged =
                runCatching {
                    graph.login
                        .current()
                        ?.owner
                        ?.takeIf { graph.tripsCache.followed(it) != null }
                }.getOrNull()
            if (FollowHost.state.value == null && flagged == null) return
            FollowService.stop(context)
            if (flagged != null) runCatching { graph.tripsCache.stopFollowing(flagged) }
        }

        /** Builds the view model for the running app: the real API, the Keystore-backed store, this device's name. */
        val Factory: ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val application = checkNotNull(this[APPLICATION_KEY])
                    AccountViewModel(
                        api = HttpAccountApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                        store = KeystoreSessionStore(application),
                        local = AndroidLocalData(application),
                        deviceName = { DeviceName.of(application) },
                        // The same one forced round the recording service makes when a walk ends (`flushUpload`).
                        beforeSignOut = { leave(application) },
                        kept = createSavedStateHandle(),
                    )
                }
            }
    }
}
