package no.turlink.app.network

import okhttp3.Call
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The one HTTP client of the app's own API (docs/decisions.md D10 and D15), shared by the account routes and the trip routes so
 * that the rules that protect the login are written once:
 *
 *  - **no cache** (an answer holds the account), **no cookie jar** (`/api` has no session);
 *  - **no redirects** (one would carry the bearer token to wherever it points);
 *  - **no retry of a request that was already sent** (`retryOnConnectionFailure(false)`): OkHttp's default sends it again on another
 *    address or a new connection, and a register or a login may then run twice. A trip request is repeatable by contract (a batch
 *    is numbered, a `PUT` answers the current summary), but it is the uploader that decides to repeat, with its backoff, not the
 *    socket behind its back. **A read (`GET`) is the exception.** The app keeps connections, a server closes those that nobody uses, and
 *    OkHttp looks whether it has before every request but a read, which it means to send again. Without that the first read after a
 *    while failed as if there were no network, once for each connection that was kept;
 *  - **no interceptor that logs**: a header or a body holds the token.
 */
internal object ApiHttp {
    private const val CONNECT_TIMEOUT_SECONDS = 8L
    private const val READ_TIMEOUT_SECONDS = 15L
    private const val CALL_TIMEOUT_SECONDS = 25L

    /** What the app's requests are made with: the one client, in which a read alone is sent again when its connection turns out to be dead. */
    fun calls(): Call.Factory {
        val once = client()
        // The same connections and threads: only this differs.
        val reads = once.newBuilder().retryOnConnectionFailure(true).build()
        return Call.Factory { request -> if (request.method == "GET") reads.newCall(request) else once.newCall(request) }
    }

    /** The client with every rule above and no exception. */
    fun client(): OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // The whole call, so that a server that trickles bytes cannot hold a screen or a worker busy for ever.
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
}
