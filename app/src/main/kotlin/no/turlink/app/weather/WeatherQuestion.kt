package no.turlink.app.weather

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/*
 * One question to our own server about one cell, and what is kept of its answer: a port of `resources/js/weather/question.ts`.
 * It holds the request, when the cell may be asked about again, what a failure holds back and how long an old answer is shown.
 * What may be asked at all is not decided here: the gate ([WeatherClient]) says which cell, is asked once more before a request
 * leaves, and hears of every time that comes.
 */

/** How long the map must have stayed on a new cell: a run of flicks asks once. */
internal const val SETTLE_MS = 400L

/** After this long a request is given up. */
internal const val TIMEOUT_MS = 10_000L

/** The wait after a failure, and before an old forecast is asked about again. */
internal const val RETRY_MS = 5 * 60_000L

/** The longest a timer is set for, so that a clock that was wrong is read again. */
private const val LONGEST_WAIT_MS = 60 * 60_000L

/** A time that never comes. */
private const val NEVER = Long.MAX_VALUE

/** What is particular to one of the questions. */
internal class QuestionKind<A : Any>(
    val ask: suspend (WeatherCell) -> Reply,
    /** The body as an answer, or null when it is not one. */
    val parse: (JSONObject) -> A?,
    val expires: (A) -> Long,
    /** How long past its expiry an answer is shown. */
    val keptFor: Long,
    /** When the cell of an answer may be asked about again, from the time it came. */
    val again: (A, Long) -> Long,
    /** The server said that the answer is an old one. */
    val stale: (A) -> Boolean = { false },
    /** The next time that what is shown of an answer changes by itself, before it expires. */
    val changes: (A, Long) -> Long? = { _, _ -> null },
)

/** An answer as it is held: [old] where no newer one was to be had. */
internal class Held<A>(
    val answer: A,
    val old: Boolean,
)

/** What answers a question before anything is sent. */
internal interface QuestionGate {
    /** The hidden zones as stored now, or null where they cannot be read, or nothing may be asked at all. */
    suspend fun zones(): List<Zone>?

    /** Whether [cell] is now protected for this question or a zone edit holds [name] ([WeatherMemory]). */
    fun holds(
        zones: List<Zone>,
        name: String,
        cell: WeatherCell,
    ): Boolean

    /** A request about [name] is leaving; false where it must not. */
    fun told(name: String): Boolean

    /** What was about to leave may not any more: the gate looks again. */
    fun refused()

    /** A time has come: what is shown changes, or the cell may be asked about again. */
    fun due()
}

/**
 * Until when nothing may be asked of one route, after a `429` or a `404` (never again). The server counts by route, so every
 * question to the same one is given the same.
 */
internal class RouteHold {
    var until = 0L
}

/**
 * One question. [changed] hears what is held for a cell, null for nothing, and whether a newer answer is on its way to being
 * asked for. Everything runs on [scope]'s thread, and only the answer is read off it, on [parsing].
 */
internal class WeatherQuestion<A : Any>(
    private val scope: CoroutineScope,
    private val kind: QuestionKind<A>,
    private val gate: QuestionGate,
    private val now: () -> Long,
    private val parsing: CoroutineDispatcher,
    private val hold: RouteHold = RouteHold(),
    private val changed: (WeatherCell, Held<A>?, Boolean) -> Unit,
) {
    private var timer: Job? = null

    /** A request that waits to leave ([sent] false) or for its answer. */
    private class Asking(
        val cell: WeatherCell,
    ) {
        var job: Job? = null
        var sent = false
    }

    private var asking: Asking? = null

    /** Since when the map has stood on the cell that waits to leave: looking there again does not start the wait over. */
    private var settling: Pair<WeatherCell, Long>? = null

    /** The last answer, and when its cell may be asked about again. */
    private class Kept<A>(
        val cell: WeatherCell,
        val answer: A,
        var again: Long,
    )

    private var kept: Kept<A>? = null

    /** The cells that failed, and until when they are left alone. */
    private val failed = HashMap<WeatherCell, Long>()

    /**
     * A new look begins: no timer of the last one runs on, and what has not left waits for it. With the map out of use
     * ([inUse] false), everything on its way is taken back.
     */
    fun halt(inUse: Boolean) {
        timer?.cancel()
        if (!inUse || asking?.sent != true) drop()
        if (!inUse) settling = null
    }

    /**
     * The gate found [cell], called [name], allowed to be shown; [holding], that nothing may be asked about it, at an expiry
     * either.
     */
    fun consider(
        cell: WeatherCell,
        name: String,
        holding: Boolean,
    ) {
        // A request that has already left for this cell is waited for, whatever has changed since. What is shown of the cell
        // meanwhile is shown again.
        if (asking?.cell == cell) {
            if (kept?.cell == cell) present(cell, NEVER, renewing = true)
            return
        }
        drop()
        // What the phone has for a held cell stays while it lasts.
        if (holding) return present(cell, NEVER)
        kept?.let { if (it.cell == cell && now() < it.again) return present(cell, it.again) }
        val wait = max(hold.until, failed[cell] ?: 0)
        if (now() < wait) return present(cell, wait)
        // While the newer one is fetched: what is kept of this cell, as it is now. Another cell's answer stays for that
        // moment, unless it has been kept too long.
        kept?.let { if (it.cell == cell || tooOld(it.answer, now())) present(cell, NEVER, renewing = true) }
        ask(cell, name)
    }

    /** Takes back what waits or is on its way. */
    fun drop() {
        asking?.job?.cancel()
        asking = null
    }

    /** A preview's start that a zone reaches now loses its cached answer too. */
    fun dropReached(zones: List<Zone>) {
        if (kept?.cell?.clearOf(zones) == false) kept = null
    }

    /** The answer goes, with the waits left as they were: the map is another owner's. */
    fun forgetAnswer() {
        kept = null
    }

    /** "Remove everything from this device": the answers and the failures say where the map looked. */
    fun forget() {
        halt(inUse = false)
        kept = null
        failed.clear()
    }

    /**
     * Shows what is held for [cell], and comes back when that changes by itself, when it expires or gets too old, or at
     * [again]. An answer past its expiry is old, except for the moment a newer one is [renewing] it.
     */
    private fun present(
        cell: WeatherCell,
        again: Long,
        renewing: Boolean = false,
    ) {
        val time = now()
        val answer = kept?.takeIf { it.cell == cell }?.answer?.takeUnless { tooOld(it, time) }
        var changes = NEVER
        if (answer != null) {
            val expires = kind.expires(answer)
            val expired = time >= expires
            val old = kind.stale(answer) || cell in failed || (expired && !renewing)
            changed(cell, Held(answer, old), renewing)
            val expiry = if (expired) expires + kind.keptFor else expires
            changes = min(kind.changes(answer, time) ?: NEVER, expiry)
        } else {
            changed(cell, null, renewing)
        }
        val at = min(changes, again)
        timer?.cancel()
        if (at != NEVER) {
            val wait = (at - time).coerceIn(1000L, LONGEST_WAIT_MS)
            timer =
                scope.launch {
                    delay(wait)
                    gate.due()
                }
        }
    }

    private fun ask(
        cell: WeatherCell,
        name: String,
    ) {
        val mine = Asking(cell)
        asking = mine
        val since = settling?.takeIf { it.first == cell }?.second ?: now()
        settling = cell to since
        mine.job =
            scope.launch {
                delay(since + SETTLE_MS - now())
                if (asking !== mine) return@launch
                // The zones may have changed while it waited, with nothing to say so: it leaves only if they are as they were.
                val known = gate.zones()
                if (asking !== mine) return@launch
                if (known == null || gate.holds(known, name, cell)) return@launch refuse()
                // Another question to the route may have been told to wait while this one did.
                if (now() < hold.until) {
                    asking = null
                    return@launch present(cell, hold.until)
                }
                if (!gate.told(name)) return@launch refuse()
                mine.sent = true
                settling = null
                val reply = withTimeoutOrNull(TIMEOUT_MS) { kind.ask(cell) } ?: Reply(0)
                val body = reply.body?.takeIf { reply.status in 200..299 }
                val answer = body?.let { withContext(parsing) { kind.parse(it) } }
                // A newer place, or a map no longer in use, took this question back.
                if (asking !== mine) return@launch
                asking = null
                answered(cell, reply, answer)
            }
    }

    private fun refuse() {
        asking = null
        gate.refused()
    }

    private fun answered(
        cell: WeatherCell,
        reply: Reply,
        answer: A?,
    ) {
        val time = now()
        val again: Long
        if (answer != null) {
            again = kind.again(answer, time)
            failed.remove(cell)
            kept = Kept(cell, answer, again)
        } else {
            if (reply.status == 429) hold.until = max(hold.until, time + max(RETRY_MS, (reply.retryAfterS ?: 0) * 1000))
            again = if (reply.status == 404) NEVER else max(hold.until, time + RETRY_MS)
            if (reply.status == 404) hold.until = NEVER
            failed[cell] = again
            kept?.takeIf { it.cell == cell }?.again = again
        }
        present(cell, again)
    }

    private fun tooOld(
        answer: A,
        time: Long,
    ) = time >= kind.expires(answer) + kind.keptFor
}
