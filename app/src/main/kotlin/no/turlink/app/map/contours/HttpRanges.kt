package no.turlink.app.map.contours

import kotlinx.coroutines.suspendCancellableCoroutine
import no.turlink.app.network.ApiHttp
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The file at [url] is not there (`404`): to ask for it again would be answered the same. */
class ArchiveGone(
    val url: String,
) : IOException("there is no such archive")

/** Reads parts of the file at [url] with range requests, on the app's own client (no cookies, no redirects). */
class HttpRanges(
    private val url: String,
    private val calls: Call.Factory = ApiHttp.calls(),
    /** Told when the file is not there. */
    private val gone: (url: String) -> Unit = {},
) : RangeReader {
    override suspend fun read(
        offset: Long,
        length: Int,
    ): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Range", "bytes=$offset-${offset + length - 1}")
                    .build()
            val call = calls.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) = continuation.resumeWithException(e)

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        try {
                            response.use {
                                if (it.code == NOT_FOUND) {
                                    gone(url)
                                    throw ArchiveGone(url)
                                }
                                // Anything but the part that was asked for would be read as something it is not.
                                if (it.code != PARTIAL) throw IOException("a range request answered ${it.code}")
                                continuation.resume(it.body?.bytes() ?: throw IOException("a range request answered nothing"))
                            }
                        } catch (error: IOException) {
                            continuation.resumeWithException(error)
                        }
                    }
                },
            )
        }

    private companion object {
        const val PARTIAL = 206
        const val NOT_FOUND = 404
    }
}
