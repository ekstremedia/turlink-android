package no.turlink.app.map

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.Reply
import org.json.JSONObject

/** What each account of this device chose that the server has not confirmed yet. */
interface UnsentChoices {
    fun get(owner: Owner): Map<String, Any>

    /** An empty [choices] forgets the owner. */
    fun set(
        owner: Owner,
        choices: Map<String, Any>,
    )
}

/** [UnsentChoices] in preferences of their own, one JSON object for each account. "Remove everything" takes the file with the rest. */
class PreferencesUnsentChoices(
    private val preferences: SharedPreferences,
) : UnsentChoices {
    override fun get(owner: Owner): Map<String, Any> =
        MapChoices.read(preferences.getString(owner, null)?.let { runCatching { JSONObject(it) }.getOrNull() })

    override fun set(
        owner: Owner,
        choices: Map<String, Any>,
    ) = preferences.edit {
        if (choices.isEmpty()) remove(owner) else putString(owner, JSONObject(choices).toString())
    }

    companion object {
        const val PREFS_NAME = "turlink_map_choices"
    }
}

/** [UnsentChoices] in memory: a test's. */
class MemoryUnsentChoices : UnsentChoices {
    private val kept = mutableMapOf<Owner, Map<String, Any>>()

    override fun get(owner: Owner): Map<String, Any> = kept[owner].orEmpty()

    override fun set(
        owner: Owner,
        choices: Map<String, Any>,
    ) {
        if (choices.isEmpty()) kept.remove(owner) else kept[owner] = choices
    }
}

/** `PATCH me` with the choices and nothing else; the status is 0 without a network. */
fun httpMapChoices(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
): suspend (token: String, choices: Map<String, Any>) -> Reply {
    val caller = ApiCaller(apiBaseUrl, appVersion, io)
    return { token, choices ->
        val body = JSONObject().put("settings", JSONObject().put("map", JSONObject(choices)))
        caller.call("PATCH", "/me", token, body)
    }
}

/**
 * What a person chose in the layers panel follows the account (R25a), as the web's `map-choices.ts` does it. A signed-in person's press
 * is written down as unsent first and crossed out when the server has it, so one made without a network is sent later and until then
 * wins over the older one the account still has. A guest's choices are nobody's account's: they are never sent, not even after a login.
 */
class MapChoiceSync(
    private val unsent: UnsentChoices,
    private val login: LoginSource,
    private val save: suspend (token: String, choices: Map<String, Any>) -> Int,
) {
    private val sending = Mutex()

    /** What was pressed since the account's choices were last taken: an answer asked for before a press must not undo it. */
    private val pressed = mutableMapOf<Owner, Set<String>>()

    /** [owner] pressed [choices]. [flush] sends them. */
    @Synchronized
    fun chose(
        owner: Owner,
        choices: Map<String, Any>,
    ) {
        if (owner == Owners.GUEST || choices.isEmpty()) return
        unsent.set(owner, unsent.get(owner) + choices)
        pressed[owner] = pressed[owner].orEmpty() + choices.keys
    }

    /** What the screen is to show of [stored], `owner`'s choices as the account answered them. */
    @Synchronized
    fun adopt(
        owner: Owner,
        stored: Map<String, Any>,
    ): Map<String, Any> = stored - pressed.remove(owner).orEmpty() + unsent.get(owner)

    /** Removes what is kept of a deleted account. */
    @Synchronized
    fun forget(owner: Owner) {
        unsent.set(owner, emptyMap())
        pressed.remove(owner)
    }

    /**
     * Sends what the signed-in account has not been told, one request at a time; what fails waits for the next press or account read.
     * A refused choice (422) would be refused for ever: the device keeps it, the account does not.
     */
    suspend fun flush() =
        sending.withLock {
            while (true) {
                val account = login.current() ?: break
                val sent = synchronized(this) { unsent.get(account.owner) }
                if (sent.isEmpty()) break
                val status = save(account.token, sent)
                if (status != OK && status != REFUSED) break
                synchronized(this) {
                    // One that was changed again meanwhile is still to be sent.
                    unsent.set(account.owner, unsent.get(account.owner).filter { (key, value) -> sent[key] != value })
                }
            }
        }

    private companion object {
        const val OK = 200
        const val REFUSED = 422
    }
}
