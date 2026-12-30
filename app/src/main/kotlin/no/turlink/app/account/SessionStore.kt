package no.turlink.app.account

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.ShortBufferException
import javax.crypto.spec.GCMParameterSpec

/** Where the login of this device is kept between runs. Reads and writes block: call off the main thread. */
interface SessionStore {
    /** The stored login, or null when there is none or it can no longer be read. */
    fun read(): Session?

    /** Replaces the stored login. */
    fun write(session: Session)

    /** Forgets the login, and whose the last one was. */
    fun clear()

    /**
     * Forgets the login of the account [userId], which ended without the person asking for it. Whose it was stays ([ended]) until a
     * login is written or cleared: what the person is in the middle of is found again by that alone (R23).
     */
    fun end(userId: Long)

    /** The account whose login ended by itself, when nobody has logged in or out since. */
    fun ended(): Long?
}

/**
 * AES-256-GCM over a text, with a key the caller supplies.
 *
 * Separate from the Android Keystore so that the envelope (a fresh nonce per write, tampering
 * answered as "nothing stored") is covered by unit tests on the JVM, where no Keystore exists.
 */
class SessionCipher(
    private val key: () -> SecretKey,
) {
    /** [plain] as `base64(nonce).base64(ciphertext and tag)`. */
    fun encrypt(plain: String): String {
        // The cipher draws its own nonce: the Android Keystore refuses a caller-supplied one.
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(cipher.iv) + SEPARATOR + encoder.encodeToString(sealed)
    }

    /** The text [envelope] holds, or null when it cannot be read now (see [open] for why). */
    fun decrypt(envelope: String): String? = (open(envelope) as? Opened.Text)?.text

    /**
     * Reads [envelope], and says *why* when it cannot: a login that can never be read again is not
     * the same as a keystore that did not answer this time, and only the first may be wiped.
     */
    fun open(envelope: String): Opened =
        try {
            val (nonce, sealed) = envelope.split(SEPARATOR, limit = 2).map(Base64.getDecoder()::decode)
            // Checked here, so that a cut or foreign envelope is not mistaken for a keystore failure
            // (some providers wrap the cipher's own complaint in a ProviderException).
            if (nonce.size != NONCE_BYTES || sealed.size < TAG_BITS / Byte.SIZE_BITS) {
                Opened.Unreadable
            } else {
                val cipher =
                    Cipher.getInstance(TRANSFORMATION).apply {
                        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, nonce))
                    }
                Opened.Text(cipher.doFinal(sealed).toString(Charsets.UTF_8))
            }
        } catch (_: AEADBadTagException) {
            // Changed, or sealed by another key: the answer will be the same tomorrow.
            Opened.Unreadable
        } catch (_: BadPaddingException) {
            Opened.Unreadable
        } catch (_: IllegalBlockSizeException) {
            Opened.Unreadable
        } catch (_: KeyPermanentlyInvalidatedException) {
            Opened.Unreadable
        } catch (_: UnrecoverableKeyException) {
            Opened.Unreadable
        } catch (_: InvalidAlgorithmParameterException) {
            // A nonce of the wrong length: not an envelope this code wrote.
            Opened.Unreadable
        } catch (_: ShortBufferException) {
            // Cut short.
            Opened.Unreadable
        } catch (_: GeneralSecurityException) {
            // The keystore could not be opened or did not answer: try again at the next start.
            Opened.Unavailable
        } catch (_: ProviderException) {
            // The Keystore's own failures are unchecked, and are as often a busy system as a lost key.
            Opened.Unavailable
        } catch (_: IllegalArgumentException) {
            // Not base64.
            Opened.Unreadable
        } catch (_: IndexOutOfBoundsException) {
            // Not two parts.
            Opened.Unreadable
        }

    /** What [open] found. */
    sealed interface Opened {
        /** The text that was sealed. */
        data class Text(
            val text: String,
        ) : Opened

        /** It never can be read: it was changed, cut, foreign, or its key is gone. */
        data object Unreadable : Opened

        /** It could not be read now; it may be readable later. */
        data object Unavailable : Opened
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val NONCE_BYTES = 12
        const val SEPARATOR = "."
    }
}

/** One string in persistent storage: the preferences file, or a fake of it in the tests. */
internal interface EnvelopeSlot {
    fun get(): String?

    fun put(value: String)

    fun remove()
}

/**
 * [SessionStore] over a [SessionCipher] and a [slot], with the policy for a key that misbehaves:
 *
 * - what can never be read again is removed, so that it does not fail on every start;
 * - what could not be read *this time* is left alone, so that a busy keystore does not cost the login;
 * - a key that fails to encrypt is thrown away with [discardKey] and made again, once;
 * - a login that cannot be sealed is not stored, never in plain text.
 *
 * [mark] holds the number of the account whose login ended by itself. It opens nothing, so it is not sealed.
 */
internal class SealedSessionStore(
    private val slot: EnvelopeSlot,
    private val mark: EnvelopeSlot,
    private val cipher: SessionCipher,
    private val discardKey: () -> Unit,
) : SessionStore {
    override fun read(): Session? {
        val envelope = slot.get() ?: return null
        return when (val opened = cipher.open(envelope)) {
            is SessionCipher.Opened.Text ->
                try {
                    AccountJson.session(JSONObject(opened.text))
                } catch (_: JSONException) {
                    slot.remove()
                    null
                }
            SessionCipher.Opened.Unreadable -> {
                slot.remove()
                null
            }
            SessionCipher.Opened.Unavailable -> null
        }
    }

    override fun write(session: Session) {
        val plain = AccountJson.encode(session)
        val envelope =
            seal(plain) ?: run {
                // A key that fails on every use never heals by itself.
                discardKey()
                seal(plain)
            }
        if (envelope == null) slot.remove() else slot.put(envelope)
        mark.remove()
    }

    // The mark first: a process that ends in between must not leave one with nobody logged in.
    override fun clear() {
        mark.remove()
        slot.remove()
    }

    override fun end(userId: Long) {
        mark.put(userId.toString())
        slot.remove()
    }

    override fun ended(): Long? = mark.get()?.toLongOrNull()

    private fun seal(plain: String): String? =
        try {
            cipher.encrypt(plain)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            null
        }
}

/**
 * [SessionStore] in the app's private preferences, encrypted with a key that lives in the Android
 * Keystore and never leaves it (docs/passkeys.md: "keep it in the Android Keystore-backed storage").
 *
 * The key asks for no unlock: later, a recording in the pocket must be able to upload with it.
 */
class KeystoreSessionStore(
    context: Context,
) : SessionStore by SealedSessionStore(
        PreferencesSlot(preferences(context), KEY_SESSION),
        PreferencesSlot(preferences(context), KEY_ENDED),
        SessionCipher(::keystoreKey),
        ::deleteKey,
    ) {
    /** The string under [key] in the preferences file. */
    private class PreferencesSlot(
        private val preferences: SharedPreferences,
        private val key: String,
    ) : EnvelopeSlot {
        override fun get(): String? = preferences.getString(key, null)

        override fun put(value: String) = preferences.edit(commit = true) { putString(key, value) }

        // Written at once, not later in the background: "Remove everything" deletes the file right
        // after, and a late write would bring an (empty) file back. The callers are off the main thread.
        override fun remove() = preferences.edit(commit = true) { remove(key) }
    }

    companion object {
        private const val PREFS_NAME = "turlink_account"
        private const val KEY_SESSION = "session"
        private const val KEY_ENDED = "ended"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "turlink_session_v1"
        private const val KEY_BITS = 256

        private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** One thread makes or destroys the key at a time: two first uses must not make two keys. */
        private val keyLock = Any()

        /** The AES key under [KEY_ALIAS], made on first use. */
        private fun keystoreKey(): SecretKey =
            synchronized(keyLock) {
                val keystore = openKeystore()
                (keystore.getKey(KEY_ALIAS, null) as SecretKey?)?.let { return it }
                val spec =
                    KeyGenParameterSpec
                        .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(KEY_BITS)
                        .build()
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
            }

        /** Destroys the key that seals the login ("Remove everything from this device"). A new one is made on the next write. */
        fun deleteKey() {
            synchronized(keyLock) {
                try {
                    openKeystore().deleteEntry(KEY_ALIAS)
                } catch (_: GeneralSecurityException) {
                    // No keystore to speak of: there is no key to leave behind either.
                }
            }
        }

        /** The Keystore, with its `IOException` (a keystore that will not load) as the checked failure the callers expect. */
        private fun openKeystore(): KeyStore =
            try {
                KeyStore.getInstance(KEYSTORE).apply { load(null) }
            } catch (error: IOException) {
                throw KeyStoreException("The Android Keystore could not be loaded", error)
            }
    }
}
