package no.turlink.app.radar

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.sync.Reply
import java.net.HttpURLConnection
import kotlin.math.max

/** What the client holds. */
data class RadarShown(
    /** The last list that was had; null before the first, and when it was too old to say anything as somebody looked again. */
    val list: RadarList? = null,
    /** The last try failed. */
    val failed: Boolean = false,
    /** The site has no radar: it answered `404`. */
    val off: Boolean = false,
    /** How long after [list] came it is worth asking again, in ms: at once, while the server is still fetching the hour. */
    val wait: Long = 0,
)

/**
 * Asks our own server for the radar's pictures and keeps them in memory while they are wanted: a port of
 * `resources/js/radar/client.ts` (map-screen R54). The phone never asks MET, and nothing is kept on it.
 *
 * What it promises (`docs/app-api.md`, "The radar"):
 * - every picture is the whole country and no request names a place. This class is told only **whether** somebody looks ([want]) and
 *   whether the map is in front ([use]), never where;
 * - the list is read when somebody begins to look, then when it says itself that it is worth it (`next`), and only while the map is in
 *   front. After a failure it waits a minute, or until the network is back ([online]);
 * - a list is had when its newest picture is here too: one without it is a failure. A failure leaves the last list, whose age is told
 *   by [clock], and one that has become too old to say anything is let go when somebody looks again;
 * - when to ask again is told by the answer's own `max-age` and a clock that never jumps: a phone whose time of day is ahead would
 *   else find every `next` long gone, and ask every other second;
 * - a picture is fetched when it is to be drawn or read, once, and held as it came until the list no longer names it. One that could
 *   not be had is asked for again after a minute, or when the network is back. As soon as nobody looks, what has not come is let go;
 * - a `404` for the list means that the site has no radar: nothing is held, and it is asked again only when somebody begins to look, no
 *   sooner than after [MOST_MS], or after [retry].
 *
 * Nothing is logged. Everything is called on [scope]'s thread, which is the main one.
 */
class RadarClient(
    private val scope: CoroutineScope,
    private val api: RadarApi,
    /** Whether the phone has a network, now and each time it changes. */
    val online: Flow<Boolean> = emptyFlow(),
    /** The time of day, ms since the epoch: the pictures have theirs from the server. */
    private val now: () -> Long = System::currentTimeMillis,
    /** A clock that never jumps and counts sleep: when to ask again, and that nothing grows younger. */
    private val elapsed: () -> Long = now,
    private val reading: CoroutineDispatcher = Dispatchers.Default,
) {
    private var wanted = false
    private var front = false
    private var busy = false

    /** The network came back while the list was asked for, which may have left on the dead one. */
    private var again = false
    private var etag: String? = null

    /** When the list is to be read again, by [elapsed]; 0 at once. */
    private var due = 0L

    /** Both clocks as the last list came. */
    private var came = 0L to 0L
    private var timer: Job? = null
    private var watching: Job? = null
    private val held = HashMap<String, Deferred<RadarPicture?>>()

    /** Of those, the ones that could not be had. */
    private val missing = HashSet<String>()

    private val mutableShown = MutableStateFlow(RadarShown())

    /** What the screen reads. */
    val shown: StateFlow<RadarShown> = mutableShown.asStateFlow()

    private val looking get() = wanted && front

    /** The time of day, never earlier than the time that has gone since the last list says: a clock set back makes no picture new. */
    fun clock(): Long = max(now(), came.first + (elapsed() - came.second))

    /** Somebody looks, or nobody does any more. */
    fun want(on: Boolean) {
        if (on == wanted) return
        wanted = on
        look()
    }

    /** Whether the map is in front of the person. */
    fun use(inFront: Boolean) {
        if (inFront == front) return
        front = inFront
        look()
    }

    /** A site that said it has no radar may have one by now. */
    fun retry() {
        if (!mutableShown.value.off) return
        mutableShown.value = RadarShown()
        due = 0
        plan()
    }

    /** The picture at [url] of the list; null where it cannot be had, which is the answer for a minute, and while nobody looks. */
    suspend fun picture(url: String): RadarPicture? = coming(url)?.let { had(it) }

    private fun coming(url: String): Deferred<RadarPicture?>? = held[url] ?: if (looking) fetch(url).also { held[url] = it } else null

    private suspend fun had(coming: Deferred<RadarPicture?>): RadarPicture? =
        try {
            coming.await()
        } catch (e: CancellationException) {
            // Whoever asks may live on after the picture, or this client, was let go.
            currentCoroutineContext().ensureActive()
            null
        }

    /** Nobody looks: what has not come is let go, also what still waits for its turn. Who looks next asks for it again. */
    private fun letGo() {
        val unfinished = held.filterValues { !it.isCompleted }
        unfinished.keys.forEach(held::remove)
        unfinished.values.forEach { it.cancel() }
    }

    private fun fetch(url: String): Deferred<RadarPicture?> {
        val coming =
            scope.async {
                try {
                    val png = radarFile(url)?.let { api.picture(it) }
                    png?.let { withContext(reading) { RadarPicture.of(it) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Whatever is wrong with a picture, it is one that cannot be had.
                    null
                }
            }
        scope.launch {
            if (coming.await() != null) return@launch
            missing += url
            delay(AGAIN_MS)
            missing -= url
            if (held[url] === coming) held.remove(url)
        }
        return coming
    }

    /** Somebody looks, or looks again: what is held may be from long ago. */
    private fun look() {
        if (looking) {
            val before = mutableShown.value
            // Where it is asked at once an earlier failure says nothing of now.
            val failed = before.failed && due > elapsed()
            if (before.list?.stateAt(clock()) == RadarState.UNAVAILABLE) {
                etag = null
                mutableShown.value = RadarShown(failed = failed, off = before.off)
            } else {
                mutableShown.value = before.copy(failed = failed)
            }
        }
        plan()
    }

    /** One timer at the most, and none while nobody looks. */
    private fun plan() {
        timer?.cancel()
        timer = null
        if (!looking) {
            watching?.cancel()
            watching = null
            letGo()
            return
        }
        watch()
        // No radar here: only a new look asks again, not the clock.
        val wait = max(0, due - elapsed())
        if (busy || (mutableShown.value.off && wait > 0)) return
        timer =
            scope.launch {
                delay(wait)
                // Not from within the timer, which [plan] cancels.
                scope.launch { ask() }
            }
    }

    private fun watch() {
        if (watching != null) return
        watching =
            scope.launch {
                online.distinctUntilChanged().drop(1).filter { it }.collect {
                    again = busy
                    // What could not be had without a network can be asked for at once.
                    missing.forEach(held::remove)
                    missing.clear()
                    if (mutableShown.value.failed) {
                        due = 0
                        plan()
                    }
                }
            }
    }

    private suspend fun ask() {
        if (busy || !looking) return
        busy = true
        again = false
        try {
            val reply = api.list(etag)
            val before = mutableShown.value.list
            when {
                reply.status == HttpURLConnection.HTTP_NOT_FOUND -> off()
                reply.status == HttpURLConnection.HTTP_NOT_MODIFIED && before != null -> take(before, etag, reply)
                else -> take(RadarList.of(reply.body.takeIf { reply.status == HttpURLConnection.HTTP_OK }), reply.etag, reply)
            }
        } finally {
            busy = false
        }
        plan()
    }

    /** A list counts when its newest picture is here too. */
    private suspend fun take(
        list: RadarList?,
        tag: String?,
        reply: Reply,
    ) {
        val newest = list?.newest
        val coming = newest?.let { coming(it.url) }
        val here = list != null && (newest == null || coming?.let { had(it) } != null)
        // Nobody looks any more, so its picture was not asked for, or was let go. That is no failure: who looks next reads it anew.
        if (newest != null && (coming == null || coming.isCancelled)) {
            due = 0
            return
        }
        if (list == null || !here) {
            // It is the next list's to try again.
            newest?.let { held.remove(it.url) }
            due = if (again) 0 else elapsed() + max(AGAIN_MS, (reply.retryAfterS ?: 0) * 1000)
            mutableShown.value = mutableShown.value.copy(failed = true)
            return
        }
        etag = tag
        val named = list.pictures.mapTo(HashSet()) { it.url }
        held.keys.retainAll(named)
        came = now() to elapsed()
        val wait = (reply.maxAgeS?.let { it * 1000 } ?: (list.next - now())).coerceIn(LEAST_MS, MOST_MS)
        due = elapsed() + wait
        mutableShown.value = RadarShown(list, wait = wait)
    }

    private fun off() {
        etag = null
        held.clear()
        due = elapsed() + MOST_MS
        mutableShown.value = RadarShown(off = true)
    }

    internal companion object {
        /** How long a failure is left alone. */
        const val AGAIN_MS = 60_000L

        /** The list is never asked for more often than this, nor more seldom, whatever `next` and the phone's clock say. */
        const val LEAST_MS = 2_000L
        const val MOST_MS = 6 * 60_000L
    }
}
