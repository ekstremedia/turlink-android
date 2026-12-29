package no.turlink.app.account

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.network.ApiHttp
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resume

/**
 * [AccountApi] over HTTP, with OkHttp and `org.json` (docs/decisions.md D10): the contract needs a
 * real `PATCH`, and a `DELETE` that carries a body, which `HttpURLConnection` cannot send.
 *
 * The client is plain on purpose: no cache (an answer holds the account), no cookie jar (`/api` has
 * no session), no redirects (one would carry the bearer token to wherever it points) and no
 * interceptor that logs. Nothing here logs: a request line would be harmless, but a body or a
 * header holds the token or the password.
 */
class HttpAccountApi(
    apiBaseUrl: String,
    private val appVersion: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AccountApi {
    private val baseUrl = ApiEndpoint.normalizeApiBaseUrl(apiBaseUrl)

    // The same client as the trip routes' (`ApiHttp`): no cache, no redirects, no resend behind the person's back but of a read.
    private val calls = ApiHttp.calls()

    override suspend fun passkeyLoginOptions(): ApiResult<PasskeyCeremony> =
        call("POST", "/auth/passkey/options") { AccountJson.ceremony(JSONObject(it)) }

    override suspend fun loginWithPasskey(
        ceremony: String,
        credentialJson: String,
        device: String,
    ): ApiResult<Session> =
        call(
            "POST",
            "/auth/passkey",
            body = {
                JSONObject()
                    .put("ceremony", ceremony)
                    .put("credential", JSONObject(credentialJson))
                    .put("device", device.take(MAX_NAME_LENGTH))
            },
        ) { AccountJson.session(JSONObject(it)) }

    override suspend fun loginWithPassword(
        email: String,
        password: String,
        device: String,
    ): ApiResult<Session> =
        call(
            "POST",
            "/auth/login",
            body = {
                JSONObject()
                    .put("email", email)
                    .put("password", password)
                    .put("device", device.take(MAX_NAME_LENGTH))
            },
        ) { AccountJson.session(JSONObject(it)) }

    override suspend fun registrationTerms(): ApiResult<RegistrationTerms> =
        request("GET", "$baseUrl/auth/terms", limit = SIGNUP_BYTES) { RegistrationTerms.read(JSONObject(it)) }

    // A check and a registration are separate protected requests. Neither can spend the other's proof.
    private suspend fun <T> withSignupProof(
        required: Boolean,
        send: suspend (String?) -> ApiResult<T>,
    ): ApiResult<T> {
        if (!required) return send(null)
        val proof =
            when (val challenge = request("GET", "$baseUrl/auth/altcha", limit = SIGNUP_BYTES) { it }) {
                is ApiResult.Ok -> SignupChallenge.proof(challenge.value) ?: return ApiResult.Refused("account.error.altcha")
                ApiResult.NotFound -> return ApiResult.Refused("account.error.registration_closed")
                ApiResult.Throttled -> return ApiResult.Throttled
                ApiResult.Unreachable -> return ApiResult.Unreachable
                else -> return ApiResult.Refused("account.error.altcha")
            }
        return send(proof)
    }

    override suspend fun availableUsername(candidate: String): String? {
        if (!Regex("[a-z0-9]{3,24}").matches(candidate)) return null
        val result =
            withSignupProof(required = true) { proof ->
                request(
                    "POST",
                    "$baseUrl/auth/username",
                    body = { JSONObject().put("username", candidate).put("altcha", proof) },
                    limit = SIGNUP_BYTES,
                ) { JSONObject(it).opt("username") as? String }
            }
        val suggestion = (result as? ApiResult.Ok)?.value ?: return null
        return checkedUsername(candidate, suggestion)
    }

    override suspend fun register(
        name: String,
        username: String,
        email: String,
        password: String,
        device: String,
        approval: RegistrationApproval,
    ): ApiResult<Session> =
        withSignupProof(approval.terms.altchaRequired) { proof ->
            call(
                "POST",
                "/auth/register",
                body = {
                    JSONObject()
                        .put("name", name)
                        .put("username", username)
                        .put("email", email)
                        .put("password", password)
                        .put("device", device.take(MAX_NAME_LENGTH))
                        .apply {
                            approval.terms.version?.let {
                                put("terms_version", it)
                                put("terms_locale", approval.locale)
                            }
                            proof?.let { put("altcha", it) }
                        }
                },
            ) { AccountJson.session(JSONObject(it)) }
        }

    override suspend fun me(token: String): ApiResult<AccountProfile> = call("GET", "/me", token) { AccountJson.profile(JSONObject(it)) }

    override suspend fun updateProfile(
        token: String,
        patch: ProfilePatch,
        currentPassword: String?,
    ): ApiResult<AccountProfile> =
        call(
            "PATCH",
            "/me",
            token,
            body = { AccountJson.patch(patch).apply { currentPassword?.let { put("current_password", it) } } },
        ) {
            val profile = AccountJson.profile(JSONObject(it))
            val edits = patch.settings
            // An older site can ignore unknown keys. Never announce a measurement as saved in that case.
            if (edits != null && (edits.weightKg != null || edits.heightCm != null)) {
                val settings = profile.settings ?: throw JSONException("Missing settings")
                if (settings.with(edits) != settings) throw JSONException("Measurement was not saved")
            }
            profile
        }

    override suspend fun deleteAccount(
        token: String,
        password: String,
    ): ApiResult<Unit> = call("DELETE", "/me", token, body = { JSONObject().put("password", password) }) {}

    override suspend fun logout(token: String): ApiResult<Unit> = call("DELETE", "/auth/token", token) {}

    override suspend fun passkeys(token: String): ApiResult<List<Passkey>> =
        call("GET", "/passkeys", token) {
            val list = JSONObject(it).getJSONArray("passkeys")
            List(list.length()) { index -> AccountJson.passkey(list.getJSONObject(index)) }
        }

    override suspend fun passkeyRegistrationOptions(
        token: String,
        password: String?,
    ): ApiResult<PasskeyCeremony> =
        call(
            "POST",
            "/passkeys/options",
            token,
            body = password?.let { { JSONObject().put("password", it) } },
        ) { AccountJson.ceremony(JSONObject(it)) }

    override suspend fun addPasskey(
        token: String,
        ceremony: String,
        credentialJson: String,
        name: String,
    ): ApiResult<Passkey> =
        call(
            "POST",
            "/passkeys",
            token,
            body = {
                JSONObject()
                    .put("ceremony", ceremony)
                    .put("credential", JSONObject(credentialJson))
                    .put("name", name.take(MAX_NAME_LENGTH))
            },
        ) { AccountJson.passkey(JSONObject(it).getJSONObject("passkey")) }

    override suspend fun renamePasskey(
        token: String,
        id: Long,
        name: String,
    ): ApiResult<Passkey> =
        call(
            "PATCH",
            "/passkeys/$id",
            token,
            body = { JSONObject().put("name", name) },
        ) { AccountJson.passkey(JSONObject(it).getJSONObject("passkey")) }

    override suspend fun removePasskey(
        token: String,
        id: Long,
    ): ApiResult<Unit> = call("DELETE", "/passkeys/$id", token) {}

    override suspend fun signIns(token: String): ApiResult<List<SignIn>> =
        call("GET", "/sign-ins", token) {
            val list = JSONObject(it).getJSONArray("sign_ins")
            List(list.length()) { index -> AccountJson.signIn(list.getJSONObject(index)) }
        }

    override suspend fun endSignIn(
        token: String,
        id: String,
    ): ApiResult<Unit> =
        // The id is the server's text: whatever it holds, it stays one segment of the path.
        call("DELETE", "/sign-ins/" + URLEncoder.encode(id, "UTF-8").replace("+", "%20"), token) {}

    override suspend fun endOtherSignIns(token: String): ApiResult<Unit> = call("DELETE", "/sign-ins", token) {}

    override suspend fun offersPasswordReset(): Boolean =
        request("HEAD", ApiEndpoint.passwordResetUrl(baseUrl), accept = "text/html") {} is ApiResult.Ok

    /**
     * One request and its answer as an [ApiResult].
     *
     * [body] and [parse] may throw [JSONException]; that becomes [ApiResult.Unexpected], with status
     * 0 when the request was never sent (a device answer that is not JSON).
     */
    private suspend fun <T> call(
        method: String,
        path: String,
        token: String? = null,
        body: (() -> JSONObject)? = null,
        parse: (String) -> T,
    ): ApiResult<T> = request(method, baseUrl + path, token, body, parse = parse)

    private suspend fun <T> request(
        method: String,
        url: String,
        token: String? = null,
        body: (() -> JSONObject)? = null,
        accept: String = "application/json",
        limit: Long? = null,
        parse: (String) -> T,
    ): ApiResult<T> =
        withContext<ApiResult<T>>(io) {
            val payload =
                try {
                    body?.invoke()?.toString()
                } catch (_: JSONException) {
                    return@withContext ApiResult.Unexpected(0)
                }
            val request =
                Request
                    .Builder()
                    .url(url)
                    .method(method, requestBody(method, payload))
                    .header("Accept", accept)
                    .header("User-Agent", "TurLink-Android/$appVersion")
                    .apply { token?.let { header("Authorization", "Bearer $it") } }
                    .build()
            val call = calls.newCall(request)
            // A cancelled screen (or a log-out) abandons the call at once instead of waiting for the socket.
            suspendCancellableCoroutine<ApiResult<T>> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(
                    object : Callback {
                        override fun onFailure(
                            call: Call,
                            e: IOException,
                        ) {
                            continuation.resume(ApiResult.Unreachable)
                        }

                        override fun onResponse(
                            call: Call,
                            response: Response,
                        ) {
                            val result =
                                try {
                                    response.use {
                                        if (limit != null && it.body?.source()?.request(limit + 1) == true) {
                                            ApiResult.Unexpected(it.code)
                                        } else {
                                            answer(it, parse)
                                        }
                                    }
                                } catch (_: IOException) {
                                    // The body broke off while it was read.
                                    ApiResult.Unreachable
                                }
                            continuation.resume(result)
                        }
                    },
                )
            }
        }

    /**
     * The body a request carries. A `POST` always has one, empty for the routes that take none, so the
     * request says `Content-Length: 0` and no `Content-Type`; a `PATCH` always has one, and a `DELETE`
     * only when it has something to say (the password).
     */
    private fun requestBody(
        method: String,
        payload: String?,
    ): RequestBody? =
        when {
            payload != null -> payload.toRequestBody(JSON)
            method == "POST" -> ByteArray(0).toRequestBody()
            else -> null
        }

    /** What [response] came to. A body that is not what the contract says is [ApiResult.Unexpected]. */
    private fun <T> answer(
        response: Response,
        parse: (String) -> T,
    ): ApiResult<T> {
        val status = response.code
        return try {
            when (status) {
                in 200..299 -> ApiResult.Ok(parse(response.body?.string().orEmpty()))
                HTTP_UNAUTHORIZED -> unauthorized(response)
                HTTP_NOT_FOUND -> ApiResult.NotFound
                HTTP_REFUSED -> refusal(response)
                // docs/passkeys.md does not say which key a 429 carries, so the status alone decides.
                HTTP_THROTTLED -> ApiResult.Throttled
                else -> ApiResult.Unexpected(status)
            }
        } catch (_: JSONException) {
            ApiResult.Unexpected(status)
        }
    }

    /** A `401`: the account no longer exists, or only the token is no longer good (map-screen R23, R24). */
    private fun unauthorized(response: Response): ApiResult<Nothing> =
        if (errorBody(response).optString("message") == ACCOUNT_DELETED) ApiResult.AccountDeleted else ApiResult.Unauthorized

    /** A `422`: its text key, or an empty one (shown as the generic line) when there is none, and the address of a closed account's. */
    private fun refusal(response: Response): ApiResult.Refused {
        val body = errorBody(response)
        if (response.request.url.encodedPath
                .endsWith("/auth/register")
        ) {
            // A validation response can also have a generic top-level message.
            val fields = body.optJSONObject("errors")
            if (fields?.optJSONArray("altcha")?.opt(0) == "account.error.altcha") return ApiResult.Refused("account.error.altcha")
            if (fields?.optJSONArray("terms_version")?.opt(0) == "account.error.terms") return ApiResult.Refused("account.error.terms")
        }
        return ApiResult.Refused(
            key = body.optString("message"),
            contactEmail = (body.opt("contact_email") as? String)?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /** The JSON of an error answer, empty when it has none (a proxy's page). */
    private fun errorBody(response: Response): JSONObject =
        try {
            JSONObject(response.body?.string().orEmpty())
        } catch (_: JSONException) {
            JSONObject()
        }

    companion object {
        /** `device` and `name` hold at most 60 characters (docs/passkeys.md). */
        const val MAX_NAME_LENGTH = 60

        private const val SIGNUP_BYTES = 4096L
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_REFUSED = 422
        private const val HTTP_THROTTLED = 429
        private const val ACCOUNT_DELETED = "api.error.account_deleted"
    }
}
