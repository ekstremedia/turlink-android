package no.turlink.app.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What of its view the map drew when MapLibre was to ask once more. Behind a screen it draws nothing. */
internal enum class Drew { NOTHING, SOME, ALL }

/**
 * What MapLibre asks for its map with. MapLibre gives up a piece of the map at its first failed answer, for as long as the piece stays
 * in view (maplibre-native #4773). So what failed is asked for again when [retry] says, in one of two ways:
 *
 * - The newest [HELD] failed pieces of each archive, and of the photographs, are held: MapLibre is not told, and is given them when they
 *   come. Only a few, since each takes one of the 20 places that MapLibre has for all it asks for, and since MapLibre does not cancel a
 *   piece of an archive that left the view. What it asks of an archive first is always held: until it has come nothing else is asked.
 * - Of the others MapLibre is told that they failed, and [rounds] says when it is to ask once more for those still in view ([askAgain]).
 *
 * Letters are among the others, since MapLibre holds a whole tile back until its letters are answered. A tile drawn without them is done
 * to MapLibre, so they are asked for again here, and [rounds] says when they have come. No thread waits meanwhile.
 * A photograph is asked for, and handed on, only while [imagery] says that they are chosen.
 *
 * There is one for the app ([shared]), whichever map is shown: the 20 places are the process's, and the pieces of a map that was thrown
 * away keep theirs.
 */
internal class PatientCalls(
    private val calls: Call.Factory,
    private val retry: MapRetry,
    @Volatile var imagery: () -> Boolean = { false },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Told of an archive that is not there any more ([StyleLoader.gone]). */
    private val gone: (archive: String) -> Unit = {},
) : Call.Factory {
    /** Applied on the worker thread also to retries and calls queued before a walk began. */
    @Volatile
    var routes: () -> Boolean = { false }

    /** A retired publication, without the location of the tile that returned 404. */
    val retiredRoutes = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** The pieces that are held, by what they are pieces of, the oldest first. */
    private val held = mutableMapOf<String, LinkedHashSet<Job>>()

    /** What MapLibre was told has failed: the [MapRetry.mark] it was asked for at. */
    private val lost = Channel<Int>(Channel.CONFLATED)

    /** The letters that failed and have not come since, by address. */
    private val lettersLost = ConcurrentHashMap<HttpUrl, Request>()

    /** The letters, and the pieces of archives that names are written on, that are asked for still or were lost since a round began. */
    private val missing = ConcurrentHashMap.newKeySet<Patient>()

    /** How many requests are out on the network. */
    private val out = MutableStateFlow(0)

    override fun newCall(request: Request): Call = Patient(request)

    private fun isArchive(url: HttpUrl) = url.encodedPath.endsWith(ARCHIVE)

    private fun isPhotograph(url: HttpUrl) = StyleAddress.isImagery(url.toString())

    /**
     * Has the map that is shown [ask] once more while something is lost, as often as a held piece is asked for, for as long as this runs.
     * [ask] is told whether there are letters now for names that the map was drawn without, and says what the map drew. When that was
     * nothing the round is still to be done, and the names are also when a piece that they are written on did not come in time, up to
     * [NAMES_LOOKS] times.
     */
    @OptIn(FlowPreview::class)
    suspend fun rounds(ask: suspend (names: Boolean) -> Drew) {
        // A map made anew asks for everything by itself.
        lettersLost.clear()
        lost.tryReceive()
        var names = false
        var looks = 0
        var tries = 0
        var since = lost.receive()
        while (true) {
            retry.pause(tries, since)
            val mark = retry.mark()
            if (lettersCame()) {
                names = true
                looks = 0
            }
            // MapLibre begins anew with all that has not come yet, so what is on its way comes first.
            out.debounce(QUIET_MS).first { it == 0 }
            // The map can have gone behind a screen meanwhile, where it draws nothing.
            retry.front()
            lost.tryReceive()
            missing.removeIf { it.over }
            val drew = ask(names)
            if (names && drew != Drew.NOTHING) looks++
            names = names && looks < NAMES_LOOKS && nameless(drew)
            if (drew == Drew.NOTHING || names || lettersLost.isNotEmpty()) lost.trySend(mark)
            val next = withTimeoutOrNull(CALM_MS) { lost.receive() }
            tries = if (next == null) 0 else tries + 1
            since = next ?: lost.receive()
        }
    }

    /** Whether names can be missing still in what the map [drew]. */
    private fun nameless(drew: Drew) =
        when (drew) {
            Drew.NOTHING -> true
            // It can have waited in vain for something else, like a photograph.
            Drew.SOME -> missing.isNotEmpty()
            // MapLibre is done with a piece that was let go. One that is still asked for is of a tile that has left the view.
            Drew.ALL -> missing.any { it.over }
        }

    /** Asks once for the letters that failed, and says whether any came. MapLibre then asks itself, for the tiles that need them. */
    private suspend fun lettersCame(): Boolean {
        suspend fun came(letters: Request): Boolean {
            val answer =
                try {
                    asked(letters)
                } catch (_: IOException) {
                    return false
                }
            return !passing(answer.code) && lettersLost.remove(letters.url) != null
        }
        return coroutineScope {
            val answers = lettersLost.values.map { async { came(it) } }
            answers.awaitAll().any { it }
        }
    }

    private suspend fun asked(request: Request): Response {
        out.update { it + 1 }
        try {
            return calls.newCall(request).whole()
        } finally {
            out.update { it - 1 }
        }
    }

    /** Has [piece] of [whole] wait among the newest, and lets go of the oldest when they are too many: most likely it left the view. */
    private fun hold(
        whole: String,
        piece: Job,
        since: Int,
    ) {
        val oldest =
            synchronized(held) {
                val pieces = held.getOrPut(whole, ::LinkedHashSet)
                if (pieces.add(piece) && pieces.size > HELD) pieces.first().also(pieces::remove) else null
            }
        if (oldest == null) return
        oldest.cancel()
        lost.trySend(since)
    }

    /** One request of MapLibre's, asked with a new call each time. */
    private inner class Patient(
        private val request: Request,
    ) : Call by calls.newCall(request) {
        private val url = request.url

        private val letters = MapStyles.isLetters(url.toString())
        private val route = url.encodedPath.contains("/api/routes/map/")

        /** What this is a piece of, if it is one that can be held. */
        private val whole =
            when {
                isArchive(url) -> url.toString()
                isPhotograph(url) -> url.host
                else -> null
            }
        private val begun = AtomicBoolean()

        /** MapLibre has been told how it went. */
        val over get() = asking?.isCompleted == true

        @Volatile
        private var asking: Job? = null

        @Volatile
        private var cancelled = false

        override fun enqueue(responseCallback: Callback) {
            check(begun.compareAndSet(false, true)) { "Already Executed" }
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    val answer = runCatching { answer() }
                    answer.onSuccess {
                        missing -= this@Patient
                        responseCallback.onResponse(this@Patient, it)
                    }
                    // A piece let go of has failed as "Canceled", which MapLibre does not try again by itself: it would go on for good.
                    answer.exceptionOrNull()?.let {
                        responseCallback.onFailure(
                            this@Patient,
                            it as? IOException ?: IOException("Canceled", it),
                        )
                    }
                }
            asking = job
            if (letters || isArchive(url)) missing += this
            if (whole != null) job.invokeOnCompletion { synchronized(held) { held[whole]?.remove(job) } }
            if (cancelled) job.cancel()
            job.start()
        }

        /** The answer that MapLibre is given: what it asked for, a refusal that would be the same the next time, or that it failed. */
        private suspend fun answer(): Response {
            var tries = 0
            while (true) {
                checkChosen()
                val since = retry.mark()
                val answer = runCatching { asked(request) }
                val response = answer.getOrNull()
                if (response != null && !passing(response.code)) {
                    if (response.code == NOT_FOUND && isArchive(url)) gone(url.toString())
                    // MapLibre keeps what it is handed. Behind a screen it takes nothing, and the next choice could come before that.
                    if (isPhotograph(url)) retry.front()
                    checkChosen()
                    if (route && response.code == NOT_FOUND) {
                        val prefix =
                            url
                                .newBuilder()
                                .query(null)
                                .build()
                                .toString()
                        retiredRoutes.tryEmit(prefix.split('/').dropLast(3).joinToString("/") + "/")
                    }
                    return response
                }
                answer.exceptionOrNull()?.let { if (it !is IOException) throw it }
                if (whole == null) {
                    if (letters) {
                        // From here on they are waited for by themselves.
                        lettersLost[url] = request
                        missing -= this
                    }
                    lost.trySend(since)
                    return answer.getOrThrow()
                }
                hold(whole, currentCoroutineContext().job, since)
                retry.pause(tries++, since)
            }
        }

        /** Nothing is asked of the photographs' host once another map is chosen, also not what MapLibre still had waiting. */
        private fun checkChosen() {
            if (route && !routes()) throw IOException("route discovery is off")
            if (isPhotograph(url) && !imagery()) throw IOException("the photographs are not chosen")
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

        /** Two archives and the photographs hold at most twelve of MapLibre's 20 places. */
        private const val HELD = 4

        /** A piece of an archive is asked for in up to three steps: only when nothing has followed for so long is nothing on its way. */
        private const val QUIET_MS = 300L

        /** When nothing has been lost for so long, the next is a new matter, and is not to wait as long as the last. */
        private const val CALM_MS = 60_000L

        /**
         * So often the map is to look for its names at the most. Each time it can be drawn coarser for a moment, and photographs are asked
         * for anew, which are not kept on the phone.
         */
        private const val NAMES_LOOKS = 3

        /** As many at a time from one host as MapLibre's own client allows itself. */
        private const val AT_ONCE = 20

        /** The one of the app. The connections are MapLibre's alone, as they were with its own client. */
        val shared =
            PatientCalls(
                OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = AT_ONCE }).build(),
                MapRetry.shared,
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
