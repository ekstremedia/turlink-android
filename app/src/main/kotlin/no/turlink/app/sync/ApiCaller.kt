package no.turlink.app.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.network.ApiHttp
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

/**
 * The one way the app's trip, friend and share clients put a request on the wire: the app's client ([ApiHttp]: no cache, no cookie jar,
 * no redirects, no resend but of a read), JSON bodies, and an answer that is always a [Reply] and never an exception (a lost network is status 0).
 *
 * With a `token` the request carries `Authorization: Bearer`. **Without one it carries no credential at all**: that is how a share is
 * read by its code (R28), where the code in the path is the whole authority and no account's token may go along with it.
 *
 * Nothing here logs: a header holds the token and a path may hold a share code.
 */
internal class ApiCaller(
    apiBaseUrl: String,
    private val appVersion: String,
    private val io: CoroutineDispatcher,
    /** For a test that has an answer go wrong as it is read. */
    private val calls: Call.Factory = ApiHttp.calls(),
) {
    private val baseUrl = ApiEndpoint.normalizeApiBaseUrl(apiBaseUrl)

    suspend fun call(
        method: String,
        path: String,
        token: String?,
        body: JSONObject? = null,
        query: Map<String, String> = emptyMap(),
        /** The most that is read of the answer, decoded. A longer one is dropped unread, and its [Reply] has no body. */
        maxBytes: Long = Long.MAX_VALUE,
        /** The `ETag` of an answer the caller still holds: sent as `If-None-Match`, and a `304` then has no body. */
        etag: String? = null,
    ): Reply =
        withContext(io) {
            val url: HttpUrl =
                try {
                    (baseUrl + path)
                        .toHttpUrl()
                        .newBuilder()
                        .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
                        .build()
                } catch (_: IllegalArgumentException) {
                    return@withContext Reply(0)
                }
            val request =
                Request
                    .Builder()
                    .url(url)
                    .method(method, requestBody(method, body))
                    .header("Accept", "application/json")
                    .header("User-Agent", "TurLink-Android/$appVersion")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .apply { if (etag != null) header("If-None-Match", etag) }
                    .build()
            send(request, Reply(0)) { reply(it, maxBytes) }
        }

    /**
     * `GET` [path] as bytes, anonymous unless the owner requests a private image: null where it cannot be had, or is longer than [maxBytes], of which no
     * more is then read.
     */
    suspend fun file(
        path: String,
        accept: String,
        maxBytes: Long,
        token: String? = null,
    ): ByteArray? =
        withContext(io) {
            val url = (baseUrl + path).toHttpUrlOrNull() ?: return@withContext null
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", accept)
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .header("User-Agent", "TurLink-Android/$appVersion")
                    .build()
            send(request, null) { response ->
                val body = response.body?.source()
                if (!response.isSuccessful || body == null || body.request(maxBytes + 1)) null else body.readByteArray()
            }
        }

    /** What [read] makes of the answer to [request], or [lost] where there is none or it broke off. */
    private suspend fun <T> send(
        request: Request,
        lost: T,
        read: (Response) -> T,
    ): T {
        val call = calls.newCall(request)
        // A cancelled worker (the system stops it, the person signs out) abandons the call at once.
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) = continuation.resume(lost)

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        val answer =
                            try {
                                response.use(read)
                            } catch (e: CancellationException) {
                                continuation.cancel(e)
                                return
                            } catch (_: Throwable) {
                                // The body broke off, or reading it took more memory or stack than there is. Nothing
                                // may get out on this thread of OkHttp's: it would end the process, and with it a walk
                                // being recorded.
                                lost
                            }
                        continuation.resume(answer)
                    }
                },
            )
        }
    }

    private fun requestBody(
        method: String,
        body: JSONObject?,
    ): RequestBody? =
        when {
            body != null -> body.toString().toRequestBody(JSON)
            // A PUT, POST or PATCH always has a body; a GET and a DELETE have none.
            method == "PUT" || method == "POST" || method == "PATCH" -> ByteArray(0).toRequestBody()
            else -> null
        }

    private fun reply(
        response: Response,
        maxBytes: Long,
    ): Reply {
        if (maxBytes < Long.MAX_VALUE && response.body?.source()?.request(maxBytes + 1) == true) return Reply(response.code)
        val text = response.body?.string().orEmpty()
        val json =
            try {
                if (text.isBlank()) null else JSONObject(text)
            } catch (_: JSONException) {
                // Not JSON (a proxy's page): the status says what happened.
                null
            }
        // A file (the GPX of an export) is kept as text, but only when it is a success: a refusal's page is of no use to anyone.
        val file = if (json == null && response.isSuccessful && text.isNotBlank()) text else null
        return Reply(
            response.code,
            json,
            response.header("Retry-After")?.trim()?.toLongOrNull(),
            file,
            response.header("ETag"),
            response.cacheControl.maxAgeSeconds
                .takeIf { it >= 0 }
                ?.toLong(),
        )
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
