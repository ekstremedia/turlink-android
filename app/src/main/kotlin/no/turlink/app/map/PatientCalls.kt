package no.turlink.app.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * What MapLibre asks for its map with. MapLibre gives up a piece of the map at its first failed answer, for as long as the piece stays
 * in view (maplibre-native #4773). So it is not told: the piece is asked for again when [retry] says, until it comes, or until MapLibre
 * cancels it because it left the view. No thread waits meanwhile.
 *
 * Only the ground itself waits: our own archives, and the photographs for as long as [imagery] says that they are chosen. Letters and
 * symbols fail as before, since MapLibre holds a whole tile back until its letters are answered, and so do the routes of the finder,
 * which has rules of its own for when they may be asked for.
 */
internal class PatientCalls(
    private val calls: Call.Factory,
    private val retry: MapRetry,
    private val imagery: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Told of an archive that is not there any more ([StyleLoader.gone]). */
    private val gone: (archive: String) -> Unit = {},
) : Call.Factory {
    override fun newCall(request: Request): Call = if (waits(request.url)) Patient(request) else calls.newCall(request)

    private fun archive(url: HttpUrl) = url.encodedPath.endsWith(ARCHIVE)

    private fun waits(url: HttpUrl) = archive(url) || (StyleAddress.isImagery(url.toString()) && imagery())

    /** One piece, asked for with a new call each time. */
    private inner class Patient(
        private val request: Request,
    ) : Call by calls.newCall(request) {
        private val begun = AtomicBoolean()

        @Volatile
        private var asking: Job? = null

        @Volatile
        private var cancelled = false

        override fun enqueue(responseCallback: Callback) {
            check(begun.compareAndSet(false, true)) { "Already Executed" }
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    val answer = runCatching { answer() }
                    answer.onSuccess { responseCallback.onResponse(this@Patient, it) }
                    answer.exceptionOrNull()?.let {
                        responseCallback.onFailure(
                            this@Patient,
                            it as? IOException ?: IOException("Canceled", it),
                        )
                    }
                }
            asking = job
            if (cancelled) job.cancel()
            job.start()
        }

        /** The answer that MapLibre is given: the piece, or a refusal that would be the same the next time. */
        private suspend fun answer(): Response {
            var tries = 0
            while (true) {
                val since = retry.mark()
                val answer = runCatching { calls.newCall(request).whole() }
                val response = answer.getOrNull()
                if (response != null && !passing(response.code)) {
                    if (response.code == NOT_FOUND && archive(request.url)) gone(request.url.toString())
                    return response
                }
                answer.exceptionOrNull()?.let { if (it !is IOException) throw it }
                retry.pause(tries++, since)
                // The person chose another map meanwhile: nothing more is asked of the photographs' host.
                if (!waits(request.url)) return answer.getOrThrow()
            }
        }

        override fun execute(): Response = throw UnsupportedOperationException("a piece of the map is never waited for on a thread")

        override fun cancel() {
            cancelled = true
            asking?.cancel()
        }

        override fun isExecuted(): Boolean = begun.get()

        override fun isCanceled(): Boolean = cancelled

        override fun clone(): Call = Patient(request)
    }

    companion object {
        private const val ARCHIVE = ".pmtiles"
        private const val NOT_FOUND = 404

        /** As many at a time from one host as MapLibre's own client allows itself. */
        private const val AT_ONCE = 20

        /** For the app's map. The connections are MapLibre's alone, as they were with its own client. */
        fun ofMap(imagery: () -> Boolean): Call.Factory =
            PatientCalls(
                OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = AT_ONCE }).build(),
                MapRetry.shared,
                imagery,
                gone = StyleLoader::gone,
            )
    }
}

/** Whether an answer with [code] says only that it did not work this time. */
internal fun passing(code: Int): Boolean = code == 408 || code == 429 || code >= 500

/** The answer with its body read, so that one that breaks off in the middle has failed too. Cancelled with the coroutine. */
private suspend fun Call.whole(): Response =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = continuation.resumeWithException(e)

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val read =
                        runCatching {
                            response.use {
                                val body = it.body
                                it.newBuilder().body((body?.bytes() ?: ByteArray(0)).toResponseBody(body?.contentType())).build()
                            }
                        }
                    read.onSuccess { continuation.resume(it) }.onFailure { continuation.resumeWithException(it) }
                }
            },
        )
    }
