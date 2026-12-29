package no.turlink.app.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.altcha.altcha.v2.Altcha
import org.json.JSONException
import org.json.JSONObject
import java.text.Normalizer
import java.util.Base64

/** An editable signup suggestion from the whole name, in the same alphabet as the site's suggestions. */
internal fun suggestedUsername(name: String): String {
    // Compose letters first so Å and A followed by a combining ring both expand to aa.
    val expanded =
        Normalizer
            .normalize(name, Normalizer.Form.NFC)
            .lowercase()
            .replace("æ", "ae")
            .replace("ø", "o")
            .replace("å", "aa")
            .replace("ß", "ss")
    return Normalizer
        .normalize(expanded, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^a-z0-9]+"), "")
        .take(24)
        .takeIf { it.length >= 3 }
        .orEmpty()
}

/** The site either confirms the candidate or adds four digits, making room inside the 24-character limit. */
internal fun checkedUsername(
    candidate: String,
    suggestion: String,
): String? {
    if (suggestion == candidate) return candidate
    val prefix = candidate.take(20)
    return suggestion.takeIf {
        it.length == prefix.length + 4 && it.startsWith(prefix) && it.takeLast(4).all { digit -> digit in '0'..'9' }
    }
}

/** The requirements returned to this visit of the registration form. A null version needs no consent. */
data class RegistrationTerms(
    val version: String?,
    val altchaRequired: Boolean,
    val usernameSuggestions: Boolean = false,
) {
    /** Keep the locale of the agreement together with the exact version displayed. */
    fun approve(
        language: String,
        accepted: Boolean,
    ): RegistrationApproval? {
        if (version != null && (!accepted || language !in setOf("nb", "nn", "en", "es"))) return null
        return RegistrationApproval(this, language.takeIf { version != null })
    }

    internal companion object {
        /** Only an absent ALTCHA field identifies an older server. Broken fields must not disable checks. */
        fun read(json: JSONObject): RegistrationTerms {
            val version = json.get("version")
            if (version !== JSONObject.NULL && (version !is String || version.isBlank())) throw JSONException("Invalid version")
            val required = if (json.has("altcha_required")) json.opt("altcha_required") else false
            if (required !is Boolean) throw JSONException("Invalid signup requirements")
            return RegistrationTerms(version as? String, required, usernameSuggestions = json.opt("username_suggestions") == true)
        }
    }
}

/** A single submission. Never store the agreement in preferences or saved instance state. */
class RegistrationApproval internal constructor(
    val terms: RegistrationTerms,
    val locale: String?,
)

/** Solve only the site's fixed ALTCHA v2 profile. All protocol and key derivation work stays in the official client. */
internal object SignupChallenge {
    private const val ALGORITHM = "PBKDF2/SHA-256"
    private const val COST = 2000
    private const val KEY_LENGTH = 32
    private const val FIRST = 300
    private const val LAST = 900
    private const val TIMEOUT_MS = 20_000L

    // The server enforces its five-minute lifetime. Allow a phone clock up to one minute behind it.
    private const val MAX_FUTURE_SECONDS = 300L + 60L
    private val hex = Regex("[0-9a-fA-F]+")

    /** A short-lived base64 payload for the immediately following POST, or null if the check failed. */
    suspend fun proof(raw: String): String? =
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(TIMEOUT_MS) {
                try {
                    val json = JSONObject(raw)
                    val challenge = challenge(json)
                    val kdf = Altcha.kdf(ALGORITHM)
                    var remaining = LAST + 1
                    // This Android-compatible client has no built-in timeout. Check cancellation between library calls.
                    val bounded =
                        Altcha.KeyDerivationFunction { parameters, salt, password ->
                            ensureActive()
                            check(remaining-- > 0)
                            kdf.deriveKey(parameters, salt, password)
                        }
                    val result = Altcha.solveChallenge(challenge, bounded)
                    ensureActive()
                    check(result.counter() in FIRST..LAST && challenge.parameters().expiresAt() > now())
                    val solution = JSONObject().put("counter", result.counter()).put("derivedKey", result.derivedKey())
                    val payload = JSONObject().put("challenge", json).put("solution", solution)
                    Base64.getEncoder().encodeToString(payload.toString().toByteArray(Charsets.UTF_8)).takeIf { it.length <= 4096 }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Never show the challenge, proof or a library error in a log or on the screen.
                    null
                }
            }
        }

    private fun challenge(root: JSONObject): Altcha.Challenge {
        val p = root.getJSONObject("parameters")
        require(root.length() == 2 && p.length() == 8)
        require(p.opt("algorithm") == ALGORITHM && p.opt("cost") == COST && p.opt("keyLength") == KEY_LENGTH)
        val expires = p.get("expiresAt")
        require(expires is Int || expires is Long)
        val until = (expires as Number).toLong()
        require(until - now() in 1..MAX_FUTURE_SECONDS)
        val parameters =
            Altcha.ChallengeParameters(
                ALGORITHM,
                p.hex("nonce", 32),
                p.hex("salt", 32),
                COST,
                KEY_LENGTH,
                p.hex("keyPrefix", 32),
                p.hex("keySignature", 64),
                null,
                null,
                until,
                null,
            )
        return Altcha.Challenge(parameters, root.hex("signature", 64))
    }

    private fun JSONObject.hex(
        key: String,
        length: Int,
    ): String {
        val value = get(key)
        require(value is String && value.length == length && hex.matches(value))
        return value
    }

    private fun now() = System.currentTimeMillis() / 1000L
}
