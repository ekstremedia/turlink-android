package no.turlink.app.recording.service

import android.content.Context
import java.security.SecureRandom
import java.util.Base64

/** Where [LaunchGate] keeps what must outlive the process: the secret and the launch ids already used. */
interface LaunchStore {
    fun secret(): String?

    fun saveSecret(value: String)

    fun used(): List<String>

    fun saveUsed(ids: List<String>)
}

/**
 * Who may ask the app to open the finish dialog or to take a walk up again. `MainActivity` is exported (it is the launcher), so any
 * app can send it extras: only an intent made by **our own notifications**, which carry the app's private secret, is believed. Each
 * notification build also carries a fresh launch id that is used once, so that the recents overview, which hands the task's first
 * intent to a new activity, cannot replay a request that was already answered.
 */
class LaunchGate(
    private val store: LaunchStore,
    private val random: () -> String = ::randomToken,
) {
    /** The extras of one notification's intent: the secret and a launch id nobody has used. */
    fun mint(): Pair<String, String> {
        val secret =
            store.secret() ?: random().also {
                store.saveSecret(it)
            }
        return secret to random()
    }

    /**
     * What an intent asks, if it is believed: `finish` to open the finish dialog, `resume` to take the walk up again. Null when it asks
     * for nothing, or for something and cannot show the secret and a launch id not used before (an intent from another app).
     */
    fun parse(
        finish: Boolean,
        resume: Boolean,
        secret: String?,
        id: String?,
    ): Pair<Boolean, Boolean>? = if ((finish || resume) && accept(secret, id)) finish to resume else null

    /** True once for each launch id that comes with the right secret; false for no secret, a wrong one, or an id used before. */
    fun accept(
        secret: String?,
        id: String?,
    ): Boolean {
        val mine = store.secret()
        if (mine == null || secret == null || id == null || !constantTime(mine, secret)) return false
        val used = store.used()
        if (id in used) return false
        store.saveUsed((used + id).takeLast(KEEP))
        return true
    }

    private fun constantTime(
        a: String,
        b: String,
    ): Boolean = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val EXTRA_SECRET = "no.turlink.app.extra.LAUNCH_SECRET"
        const val EXTRA_ID = "no.turlink.app.extra.LAUNCH_ID"
        private const val KEEP = 64
        private const val TOKEN_BYTES = 24
        private const val PREFS = "launch_gate"

        private fun randomToken(): String {
            val bytes = ByteArray(TOKEN_BYTES)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /** The gate of the app's own storage (cleared with everything else by "Remove everything"). */
        fun of(context: Context): LaunchGate {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return LaunchGate(
                object : LaunchStore {
                    override fun secret() = prefs.getString("secret", null)

                    override fun saveSecret(value: String) {
                        prefs.edit().putString("secret", value).apply()
                    }

                    override fun used() =
                        prefs
                            .getString("used", "")
                            .orEmpty()
                            .split(' ')
                            .filter { it.isNotEmpty() }

                    override fun saveUsed(ids: List<String>) {
                        prefs.edit().putString("used", ids.joinToString(" ")).apply()
                    }
                },
            )
        }
    }
}
