package no.turlink.app.recording

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** The position feed of the recording service (9b: `FusedLocationProviderClient`). */
fun interface LocationFeed {
    /**
     * Starts the feed and returns what stops it. [onFix] may be called from any thread; fixes are handled in the order they
     * arrive. [onError] says the position cannot be had: `DENIED` is a permission that is refused or taken away (the feed is over),
     * `UNAVAILABLE` a gap that may close.
     */
    fun watch(
        onFix: (Fix) -> Unit,
        onError: (LocationError) -> Unit,
    ): () -> Unit
}

enum class LocationError { DENIED, UNAVAILABLE }

/** Where the recorder is, for the screens (R13). `RESUME` is the question after a long gap: continue, or stop and save (R15). */
enum class Phase { IDLE, RECORDING, PAUSED, RESUME }

enum class RecorderError { DENIED, UNAVAILABLE, STORAGE }

/** What the person asked of a walk that the upload may be sending: it is done when the upload lets go of it, which can take a while. */
enum class Asked { DISCARD, STILL_STOP }

/** What the recorder shows (R13, R36). */
data class RecorderState(
    val phase: Phase = Phase.IDLE,
    val walk: Walk? = null,
    /** The whole walk's distance in metres, hidden stretches included. */
    val distanceM: Double = 0.0,
    /** The walk's line, hidden stretches included: the person's own map. One list for each segment. */
    val line: List<List<LatLon>> = emptyList(),
    /** The smoothed height, profile and ascent of the line's fixes (R36, R44). The recorded heights stay in the originals, unchanged. */
    val heights: Numbers.Heights = Numbers.Heights(),
    /** The latest fix that was kept. */
    val last: Fix? = null,
    val error: RecorderError? = null,
    /** The "Still recording?" question is up (R14). */
    val still: Boolean = false,
    /** The reminder after 30 minutes of pause is up (R13). */
    val reminder: Boolean = false,
    /** Whole minutes since the last fix, while [phase] is [Phase.RESUME]. */
    val gapMinutes: Int? = null,
    /** What is still to be done when the upload lets go. It is asked of this walk alone and goes with it, and Continue takes it back. */
    val asked: Asked? = null,
)

/** What the recorder needs from its surroundings; the service gives it the real ones, a test its own. */
class RecorderDeps(
    val walks: WalkStore,
    val originals: OriginalsStore,
    val queue: UploadQueue,
    val feed: LocationFeed,
    val clock: Clock,
    val uuid: () -> String,
    val metres: Metres = Geodesy,
    val settings: () -> DeviceSettings,
    val sensors: () -> SensorSample = { SensorSample.None },
    /** The zones as they are now, read at every fix (a zone made meanwhile cuts the fixes that follow). */
    val zones: suspend () -> List<Zone>,
    /** Whose walk this is: read when a walk starts or is looked for. */
    val owner: suspend () -> Owner,
    val utcOffsetS: () -> Int,
    val lang: () -> String,
    /** The walk an owner left running, to be taken up again ([RecordingGraph.runningWalk]). */
    val running: suspend (Owner) -> Walk? = { walks.runningWalk(it, ended = null) },
    /** Told that a walk is over since a moment, and that this could not be written ([Owed.endWalk]). */
    val oweEnd: suspend (uuid: String, endedAtMs: Long) -> Unit = { _, _ -> },
)

/** A command reached a [Recorder] whose scope has ended: it can record nothing more, and a new one has to be made. */
class RecorderStoppedException : IllegalStateException("The recorder's scope has ended")

/** What [Recorder.start] said. */
enum class StartResult { STARTED, BUSY }

/** What [Recorder.recover] found. */
enum class Recovered { NONE, RESUMED, PAUSED, ASK }

/**
 * The recorder: a walk, fix by fix (decisions 11 to 18; R11 to R19, R14 and R15 of `docs/map-screen.md`). A state machine over a
 * position feed with everything it touches handed in (the clock, the feed, the stores, the sensors, the zones), so that a test
 * drives it without a phone and the recording service gives it the real ones. A port of `resources/js/record/recorder.ts`,
 * and it makes the same promises:
 *
 *  - a fix is in the database before the next one is taken (fixes, and every command, run one at a time in the order they
 *    arrived: an actor), so a kill loses at most the fix in flight;
 *  - a fix worse than 150 m is dropped before anything sees it, and fixes come no faster than the person's interval (R18);
 *  - a fix inside a hidden zone is kept as an original for the person's own line and export, and is **never queued**: the queue
 *    is the only thing the upload reads (R19);
 *  - after a break (a zone, a restart, a pause) the next queued point says `newSegment`, and no distance is counted across it;
 *  - a recording left running is found again after a kill ([recover]), asking first when more than 30 minutes have passed (R15);
 *  - a recording left alone is asked about once and never stopped by itself (R14, [Still]), and not while it is paused;
 *  - a walk is `IDLE`, `RECORDING` or `PAUSED` (R13). Pause stops the feed and the clock and drops every fix that arrives after the
 *    press; Continue starts a new segment; a paused walk comes back paused after a kill and records nothing until Continue; a
 *    pause that lasts 30 minutes is reminded of once ([tick]). Finish is not here: the screen asks the person first, and then calls
 *    [stop] (Save) or [discardWalk].
 *
 * The upload is not here: it reads the queue and the walk's record ([no.turlink.app.sync.Uploader]). The notifications, the
 * foreground service and the screens are 9b's: they read [state] and call these functions.
 */
class Recorder(
    private val deps: RecorderDeps,
    scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow(RecorderState())

    /** What the screens draw. */
    val state: StateFlow<RecorderState> = mutable.asStateFlow()

    /** Commands and fixes, run one at a time in the order they arrived. */
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private var stopWatching: (() -> Unit)? = null

    // The walk in progress, as the next fix needs it:
    private var lastKept: Original? = null
    private var rule: Still.State? = null
    private var walkHeights = WalkHeights()

    /** The next fix follows a break of the recording (a kill, a pause): it starts a new segment. */
    private var afterGap = false

    /**
     * The feed's fixes are taken. False from the press of Pause (or Discard) on: what the feed delivers after it, whatever its time,
     * is dropped, while what was handed over before it is still written.
     */
    @Volatile
    private var accepting = false

    /** What was asked and has no answer yet: each is failed when the recorder's scope ends, so that nobody waits for a reader that is gone. */
    private val pending: MutableSet<CompletableDeferred<*>> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var ended = false

    /** False once the scope the recorder runs in has ended: every command then throws [RecorderStoppedException] at once. */
    val isActive: Boolean get() = !ended

    init {
        scope.launch { for (job in jobs) job() }.invokeOnCompletion { end() }
    }

    /**
     * The scope ended (the service was destroyed, the process is going down): the feed is let go, nothing more is accepted, and
     * every command still waiting fails instead of waiting for a reader that no longer reads. An unbounded channel accepts a send
     * with nobody to take it, which is why this is explicit.
     */
    private fun end() {
        ended = true
        accepting = false
        runCatching { stopWatching?.invoke() }
        stopWatching = null
        jobs.close()
        pending.forEach { it.completeExceptionally(RecorderStoppedException()) }
    }

    /** Runs [block] after everything asked before it, and gives back what it gave (or throws what it threw). */
    private suspend fun <T> serial(block: suspend () -> T): T {
        if (ended) throw RecorderStoppedException()
        val answer = CompletableDeferred<T>()
        pending += answer
        try {
            // The scope may have ended between the check above and the registration: nobody would fail this one.
            if (ended) throw RecorderStoppedException()
            val sent =
                jobs.trySend {
                    try {
                        answer.complete(block())
                    } catch (error: CancellationException) {
                        answer.completeExceptionally(RecorderStoppedException())
                        throw error
                    } catch (error: Exception) {
                        answer.completeExceptionally(error)
                    }
                }
            if (sent.isFailure) throw RecorderStoppedException()
            return answer.await()
        } finally {
            pending -= answer
        }
    }

    /** Whether [write] was carried out: false when the store refused it (the storage is full). */
    private suspend fun written(write: suspend () -> Unit): Boolean =
        try {
            write()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }

    /** What the person asked for could not be written, and the walk goes on: the screen says why (the next fix kept takes it away). */
    fun couldNotWrite() = change { if (it.phase == Phase.IDLE) it else it.copy(error = RecorderError.STORAGE) }

    /** Resolves when everything that has arrived is written. */
    suspend fun idle() = serial {}

    private fun change(next: (RecorderState) -> RecorderState) = mutable.update(next)

    private val metres get() = deps.metres
    private val now get() = deps.clock.now()

    // ------------------------------------------------------------------------------------------------------------------
    // The feed

    private fun offer(fix: Fix) {
        if (!accepting) return
        jobs.trySend {
            try {
                take(fix)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                change { it.copy(error = RecorderError.STORAGE) }
            }
        }
    }

    private fun offerError(code: LocationError) {
        if (!accepting) return
        jobs.trySend {
            try {
                lose(code)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                change { it.copy(error = RecorderError.STORAGE) }
            }
        }
    }

    /** Starts the feed for [walk]. */
    private fun begin(walk: Walk) {
        accepting = true
        stopWatching = deps.feed.watch(::offer, ::offerError)
        change { it.copy(phase = Phase.RECORDING, walk = walk, error = null, reminder = false, asked = null) }
    }

    /** Lets the feed go. */
    private fun quiet() {
        accepting = false
        stopWatching?.invoke()
        stopWatching = null
    }

    private fun idleState() = RecorderState(error = state.value.error)

    private fun reset() {
        walkHeights = WalkHeights()
        lastKept = null
        rule = null
        afterGap = false
        change { idleState() }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One fix

    /** A fix as the contract accepts it: a place, and only optional keys within their ranges. Null for a fix with no valid place. */
    private fun sanitized(fix: Fix): Fix? {
        if (!fix.lat.isFinite() || !fix.lon.isFinite() || fix.lat !in -90.0..90.0 || fix.lon !in -180.0..180.0) return null

        fun Double?.within(range: ClosedFloatingPointRange<Double>) = takeIf { it != null && it.isFinite() && it in range }
        return fix.copy(
            ele = fix.ele.within(-500.0..9000.0),
            hAcc = fix.hAcc.within(0.0..10000.0),
            vAcc = fix.vAcc.within(0.0..10000.0),
            speed = fix.speed.within(0.0..350.0),
            bearing = fix.bearing.within(0.0..359.999999),
        )
    }

    private suspend fun take(raw: Fix) {
        val walk = state.value.walk
        if (walk == null || state.value.phase != Phase.RECORDING) return
        val fix = sanitized(raw) ?: return
        // A fix worse than 150 m is dropped before it is stored or drawn (R18).
        if (fix.hAcc != null && fix.hAcc > MAX_H_ACC_M) return
        val settings = deps.settings()
        val interval = settings.interval.seconds
        val previous = lastKept
        if (previous != null && fix.t - previous.fix.t < interval * 1000L) return

        val hidden = Zones.insideAny(deps.zones(), fix.place, metres)
        val gap = afterGap && previous != null
        val merged = SensorMerge.merge(fix, runCatching(deps.sensors).getOrDefault(SensorSample.None), settings.sensors, interval)

        // Steps are the recorder's own count (not merged as a reading): since the recording began, and not the steps in a zone.
        val counter = if (SensorKey.STEPS in settings.sensors) runCatching { deps.sensors().stepCounter() }.getOrNull() else null
        val counted =
            SensorMerge.countSteps(
                // A gap is a break in the counting too: steps taken while paused or while the app was dead are not the walk's.
                if (gap) walk.copy(lastStepCounter = null) else walk,
                counter,
                hiddenNow = hidden,
                hiddenBefore = previous?.hidden ?: false,
            )
        val original =
            Original(
                n = walk.nextN,
                fix = merged.copy(steps = if (counter != null) counted.stepsTotal else null),
                hidden = hidden,
                gap = gap,
            )

        // A break shows in the upload only after something was queued: the first point of a track is not a continuation. The
        // queue's own tail is read, not remembered: a zone made meanwhile may have cut the points before this one, and a point that
        // does not follow the queue's tail does not continue its line.
        val tail = deps.queue.last(walk.uuid)
        val breaks = tail != null && (gap || (previous?.hidden ?: false) || tail.n != previous?.n)

        deps.originals.append(walk.uuid, original)
        // The original is written, so its number is spent whatever happens to its queueing: the next fix must not take it (it would be
        // written over the original) and the record moves on below even when the queueing failed.
        var refused: Exception? = null
        if (!hidden) {
            try {
                deps.queue.append(
                    walk.uuid,
                    QueueEntry(original.n, merged.copy(steps = if (counter != null) counted.stepsOutside else null), breaks),
                )
            } catch (error: Exception) {
                refused = error
            }
        }
        val stepM = if (previous != null && !gap) metres.between(previous.fix.place, fix.place) else 0.0
        // The upload changes its own fields of the same record meanwhile (`created`, `nextSeq`) and the end may come: only the fields of
        // this fix are changed, in one step. A walk that is gone (dropped with its account) is not made again. The first fix kept
        // starts the clock: waiting for the position is not running time (R13).
        val updated =
            deps.walks.updateWalk(walk.uuid) { held ->
                held.copy(
                    nextN = original.n + 1,
                    lastFixMs = fix.t,
                    distanceM = held.distanceM + stepM,
                    lastStepCounter = counted.lastStepCounter,
                    stepsTotal = counted.stepsTotal,
                    stepsOutside = counted.stepsOutside,
                    clockFromMs =
                        if (original.n == 0 && held.clockFromMs == null && held.pausedAtMs == null) now else held.clockFromMs,
                )
            }
        if (updated == null) {
            deps.walks.deleteWalk(walk.uuid)
            return
        }
        if (refused != null) {
            // The next fix numbers itself from the record in the state, which must say the number was spent.
            change { it.copy(walk = updated) }
            throw refused
        }

        val step = Still.step(rule, original.n, merged, metres)
        rule = step.state
        lastKept = original
        afterGap = false

        // Only this queue changes the line, so what it says now is what the update below sees.
        val startsSegment = gap || state.value.line.isEmpty()
        walkHeights.add(HeightFix(merged.ele, merged.t), startsSegment)
        val heights = walkHeights.shown()

        change { current ->
            current.copy(
                walk = updated,
                distanceM = updated.distanceM,
                line = current.line.append(fix.place, startsSegment),
                heights = heights,
                last = merged,
                error = null,
                still = current.still || step.prompt,
            )
        }
    }

    /**
     * [value] at the end of the last segment, or alone in a new one. The segment is a [SnapshotList], so a fix costs one `add` and
     * not a copy of the segment: a walk of twenty thousand fixes, and the finding of one after a kill, stay linear.
     */
    private fun <T> List<List<T>>.append(
        value: T,
        newSegment: Boolean,
    ): List<List<T>> {
        val tail = lastOrNull()
        if (newSegment || tail == null) return this + listOf(SnapshotList.of(value))
        val grown = (tail as? SnapshotList<T>)?.appended(value) ?: (tail + value)
        return ArrayList<List<T>>(size).also { it.addAll(subList(0, size - 1)) }.also { it.add(grown) }
    }

    /**
     * The feed failed. Permission refused or taken away ends the feed for good: a walk with no fix yet is dropped, one with fixes is
     * paused (R13) and Continue asks again. "Unavailable" is a gap the feed may close.
     */
    private suspend fun lose(code: LocationError) {
        val current = state.value
        if (current.phase != Phase.RECORDING) return
        if (code == LocationError.DENIED) {
            val walk = current.walk
            // One that cannot be dropped (the storage is full) is paused too: nothing records any more, and it must not look as if.
            val dropped = walk == null || (walk.nextN == 0 && written { deps.walks.deleteWalk(walk.uuid) })
            if (dropped) {
                quiet()
                reset()
                change { it.copy(error = RecorderError.DENIED) }
            } else {
                enterPause(now, RecorderError.DENIED)
            }
            return
        }
        change { it.copy(error = RecorderError.UNAVAILABLE) }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Start, pause, continue, finish, discard

    /**
     * Starts a walk for whoever is signed in now (or the guest) and the feed with it (R13). The walk is **waiting** until the first
     * fix arrives: `phase` is [Phase.RECORDING] and `walk.nextN` is 0, and the clock has not started (waiting for the position is
     * not running time). The walk is written before the feed is asked, so a kill in the first second still leaves it to be found.
     * Says `BUSY` when a walk is in progress already (or being asked about after a kill): there is one at a time.
     */
    suspend fun start(): StartResult =
        serial {
            if (state.value.phase != Phase.IDLE) return@serial StartResult.BUSY
            val at = now
            val walk =
                Walk(
                    uuid = deps.uuid(),
                    owner = deps.owner(),
                    startedAtMs = at,
                    utcOffsetS = deps.utcOffsetS(),
                    lang = deps.lang(),
                    lastFixMs = at,
                )
            deps.walks.putWalk(walk)
            lastKept = null
            rule = null
            walkHeights = WalkHeights()
            afterGap = false
            begin(walk)
            StartResult.STARTED
        }

    /**
     * Pauses the walk at [at]: the feed goes, the running time up to [at] is stored with the moment of the pause, and the 30-minute
     * reminder starts counting. A pause that cannot be written is one all the same, in memory: the feed is off, and a walk that said
     * it was recorded would lose its track unseen. What is written next (Continue, Save) reads the pause from there.
     */
    private suspend fun enterPause(
        at: Long,
        error: RecorderError? = null,
    ) {
        quiet()
        val held = state.value.walk!!

        fun paused(walk: Walk) = walk.copy(runMs = walk.runningMs(at), clockFromMs = null, pausedAtMs = at, pauseReminded = false)
        var updated: Walk? = null
        val kept = written { updated = deps.walks.updateWalk(held.uuid, ::paused) ?: held }
        val why = error ?: if (kept) state.value.error else RecorderError.STORAGE
        // The "Still recording?" question and the reminder belong to a recording: a pause takes them away.
        change { it.copy(phase = Phase.PAUSED, walk = updated ?: paused(held), still = false, reminder = false, error = why) }
    }

    /**
     * Pauses the walk (R13): the feed and the clock stop, a fix that arrives after the press is dropped, and the walk stays open.
     * The fix being written when the press comes is written first.
     */
    suspend fun pause() {
        val at = now
        // From the press on nothing the feed delivers is taken; what it delivered before is written first. Whether there is a
        // recording to pause is decided in the queue, behind everything asked before: a Pause tapped while a Continue is still
        // waiting is not lost (and a Continue that begins the feed again lifts this).
        accepting = false
        serial {
            // A lost permission may have paused the walk while the last fix was being written.
            if (state.value.phase == Phase.RECORDING) enterPause(at)
        }
    }

    /**
     * Goes on after a pause: the position is asked for again, and the first fix kept starts a new segment. Throws, the walk still
     * paused, when it cannot be written.
     */
    suspend fun continueAfterPause() =
        serial {
            val held = state.value.walk
            if (state.value.phase != Phase.PAUSED || held == null) return@serial
            val clock = if (held.nextN > 0) now else null
            val updated =
                deps.walks.updateWalk(held.uuid) {
                    // The running time is the state's: the pause itself may not have been written ([enterPause]).
                    it.copy(runMs = held.runMs, pausedAtMs = null, pauseReminded = false, clockFromMs = clock)
                }
            // A walk that is gone from the store (its account was deleted) is not taken up again.
            if (updated == null) return@serial
            // The first fix after a pause starts a new segment, is not measured from the last one before it, and the "Still
            // recording?" window begins empty (R13, R14).
            afterGap = true
            rule = null
            begin(updated)
        }

    /** Writes the walk's end at [endedAtMs] and gives it back. */
    private suspend fun finish(
        endedAtMs: Long,
        name: String?,
    ): Walk {
        val held = state.value.walk!!
        val ended =
            deps.walks.updateWalk(held.uuid) {
                it.over(endedAtMs).copy(typedName = name?.takeIf(String::isNotEmpty) ?: it.typedName)
            }
        quiet()
        reset()
        return ended ?: held.copy(running = false, endedAtMs = endedAtMs)
    }

    /**
     * Ends the walk now (Save, R13), with the name the person typed if any (stored as typed, never replaced). A paused walk ends
     * at the moment of the pause. Null when it never had a fix, and nothing is kept. Throws, the walk still going, when the end
     * cannot be written.
     */
    suspend fun stop(name: String? = null): Walk? =
        serial {
            val current = state.value
            if (current.phase != Phase.RECORDING && current.phase != Phase.PAUSED) return@serial null
            // A Discard that waits is taken back by the press, also when the end cannot be written.
            change { it.copy(asked = null) }
            val walk = current.walk!!
            if (walk.nextN == 0) {
                deps.walks.deleteWalk(walk.uuid)
                quiet()
                reset()
                return@serial null
            }
            // A paused walk ends at the moment of its pause: the time since is not walking.
            finish(if (current.phase == Phase.PAUSED) walk.pausedAtMs ?: now else now, name?.let(NumbersFormat::tidyName))
        }

    /**
     * Stops the walk and deletes it, for an account or a device whose data goes: the recording ends also when the delete cannot be
     * written, since a fix after it would make the walk again.
     */
    private suspend fun drop() {
        val current = state.value
        val held = current.walk
        if (current.phase == Phase.IDLE || held == null) return
        quiet()
        val gone =
            try {
                written { deps.walks.deleteWalk(held.uuid) }
            } finally {
                reset()
            }
        if (!gone) change { it.copy(error = RecorderError.STORAGE) }
    }

    /**
     * Discard was pressed (R13), and has to wait for the upload before [discardWalk]: nothing more is recorded meanwhile. The walk is
     * paused, which is also what a kill then leaves. Save and Continue take the wish back: losing a walk is worse than keeping one.
     */
    suspend fun askDiscard() {
        val at = now
        accepting = false
        serial {
            val phase = state.value.phase
            if (phase == Phase.IDLE) return@serial
            change { it.copy(asked = Asked.DISCARD) }
            if (phase == Phase.RECORDING) enterPause(at)
        }
    }

    /**
     * Throws the walk away: the trip, its originals and its queue are deleted, and, when [signedInAs] is the walk's account and the
     * server may hold the trip, the delete for the server is written down **in the same step**. Gives the walk's record as the store
     * held it (whether the server may hold the trip is in it), or null for a walk of which it was not asked ([askDiscard]) or no
     * longer is. The screen calls [Library.discardRecording], which holds the upload off meanwhile; this alone does not.
     *
     * Throws, **the walk still there and as it was**, when the delete cannot be written: one that was only forgotten here would be
     * found again as a running walk at the next start.
     */
    suspend fun discardWalk(signedInAs: Owner? = null): Walk? =
        serial {
            val held = state.value.walk
            if (state.value.asked != Asked.DISCARD || held == null) return@serial null
            val record =
                try {
                    // The server's delete is written down and the walk deleted in one step, read from the store as it is now: the
                    // upload may have sent the `PUT` since the state was drawn.
                    val stored = deps.walks.walk(held.uuid)
                    if (signedInAs != null) deps.walks.discardWalk(held.uuid, signedInAs) else deps.walks.deleteWalk(held.uuid)
                    stored ?: held
                } catch (error: Exception) {
                    // It was not done, and the person is told: what they do next is asked anew.
                    change { it.copy(asked = null) }
                    throw error
                }
            quiet()
            reset()
            record
        }

    /**
     * Stops the walk being recorded for [owner] and throws it away, the fix being written included: the account was deleted (R24),
     * and a fix written after its data was removed would make the walk again. Another owner's walk is left alone.
     */
    suspend fun dropFor(owner: Owner) =
        serial {
            val current = state.value
            if (current.phase != Phase.IDLE && current.walk?.owner == owner) drop()
        }

    /**
     * Stops the walk being recorded and throws it away **whoever's it is**: "Remove everything" (R23) wipes the device, a guest's
     * walk included, and a fix written after the database is gone would make the walk again.
     */
    suspend fun dropAny() =
        serial {
            if (state.value.phase != Phase.IDLE) drop()
        }

    /**
     * Stops the walk that does not belong to [owner] and keeps it, locked to its own owner (R23): the account changed under a
     * recording. A guest's walk is nobody's account's, so it is not stopped by a late answer that confirms an account. Says whether a
     * walk was kept.
     *
     * With no room to write the end the recording is let go all the same, for nobody is there to press again and nothing of the walk may
     * be recorded for whoever comes next. The end is then written later ([RecorderDeps.oweEnd]).
     */
    suspend fun stopIfNotOf(owner: Owner): Boolean =
        serial {
            val current = state.value
            val walk = current.walk
            if (current.phase == Phase.IDLE || walk == null || walk.owner == Owners.GUEST || walk.owner == owner) return@serial false
            val endedAtMs =
                when (current.phase) {
                    // A paused walk ends at the moment of its pause, and one found after a long gap at its last fix.
                    Phase.PAUSED -> walk.pausedAtMs ?: now
                    Phase.RESUME -> walk.lastFixMs
                    else -> now
                }
            val ended = written { if (walk.nextN == 0) deps.walks.deleteWalk(walk.uuid) else finish(endedAtMs, null) }
            quiet()
            if (!ended) deps.oweEnd(walk.uuid, endedAtMs)
            reset()
            walk.nextN > 0
        }

    /** Moves a walk to another uuid. The upload does it when the server no longer has the trip (R24); the recorder follows between two fixes. */
    suspend fun rekey(
        from: String,
        to: String,
    ) = serial {
        deps.walks.rekey(from, to)
        change { current -> if (current.walk?.uuid == from) current.copy(walk = current.walk.copy(uuid = to)) else current }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // After a kill

    /** Loads a walk's originals into the state the next fix reads. */
    private suspend fun load(walk: Walk): Walk {
        val originals = deps.originals.originals(walk.owner, walk.uuid)
        // A crash between writing an original and queueing it: the original is the truth, the queue catches up.
        val tailOf = originals.lastOrNull()
        val queuedLast = deps.queue.last(walk.uuid)
        // Only a fix outside every zone as they are NOW: a zone made after the write cut the entry from the queue and left the
        // original `hidden = false`, and queueing it again would send the point the person cut (R21).
        if (tailOf != null &&
            !tailOf.hidden &&
            (queuedLast?.n ?: -1) < tailOf.n &&
            !Zones.insideAny(deps.zones(), tailOf.fix.place, metres)
        ) {
            // With the break the fix would have had (as in `take`): after a hidden stretch, a gap, or a cut that took the point before
            // it (the queue's tail is not that point), and only when something is queued before it.
            val before = originals.getOrNull(originals.size - 2)
            val breaks = queuedLast != null && (tailOf.gap || before?.hidden == true || queuedLast.n != before?.n)
            deps.queue.append(walk.uuid, QueueEntry(tailOf.n, tailOf.fix.copy(steps = null), breaks))
        }
        lastKept = tailOf
        var step: Still.State? = null
        var line = emptyList<List<LatLon>>()
        walkHeights = WalkHeights()
        for (original in originals) {
            val startsSegment = original.gap || line.isEmpty()
            line = line.append(original.fix.place, startsSegment)
            walkHeights.add(HeightFix(original.fix.ele, original.fix.t), startsSegment)
            step = Still.step(step, original.n, original.fix, metres).state
        }
        // The question was asked (or not) before the kill: asking at the first fix again is better than never, so the replay's own
        // "asked" is not kept (decision 14).
        rule = step?.copy(prompted = false)
        var next = if (tailOf != null) walk.copy(nextN = tailOf.n + 1) else walk
        // A recording found again: its clock ran to the last fix, and stops there until the walk goes on (R13). A paused walk's clock
        // stopped at the pause already.
        if (walk.pausedAtMs == null && walk.clockFromMs != null) {
            val folded = walk.runningMs(maxOf(walk.clockFromMs, walk.lastFixMs))
            deps.walks.updateWalk(walk.uuid) { it.copy(runMs = folded, clockFromMs = null) }
            next = next.copy(runMs = folded, clockFromMs = null)
        }
        change {
            it.copy(
                walk = next,
                distanceM = walk.distanceM,
                line = line,
                heights = walkHeights.shown(),
                last = tailOf?.fix,
                still = false,
                reminder = false,
            )
        }
        return next
    }

    /** The clock starts now for a walk that goes on, when it has a fix to count from (else the first fix starts it). */
    private suspend fun startClock(walk: Walk): Walk {
        if (walk.nextN == 0) return walk
        val at = now
        deps.walks.updateWalk(walk.uuid) { it.copy(clockFromMs = at) }
        return walk.copy(clockFromMs = at)
    }

    /**
     * Looks for a walk this owner left running or paused (decision 15: after a kill or a restart a running recording continues by
     * itself where Android allows it, with a break in the track) and picks it up. A paused walk comes back paused and asks nothing;
     * a gap of more than 30 minutes asks first ([Phase.RESUME]); another account's walk is never found (R23, [runningWalk]).
     *
     * Throws, with nothing taken up, when the clock cannot be written (the storage is full): the walk stays to be found.
     */
    suspend fun recover(): Recovered =
        serial {
            if (state.value.phase != Phase.IDLE) return@serial Recovered.NONE
            val running = deps.running(deps.owner()) ?: return@serial Recovered.NONE
            try {
                takeUp(running)
            } catch (error: Exception) {
                // What was read of it belongs to no walk now, and the next one would be drawn on from it.
                quiet()
                reset()
                throw error
            }
        }

    private suspend fun takeUp(running: Walk): Recovered {
        val walk = load(running)
        afterGap = true
        if (walk.paused) {
            // Asks nothing and records nothing: only Continue records (R13).
            change { it.copy(phase = Phase.PAUSED, error = null) }
            return Recovered.PAUSED
        }
        val gap = now - walk.lastFixMs
        if (gap > RESUME_ASK_AFTER_MS) {
            change { it.copy(phase = Phase.RESUME, gapMinutes = (gap / 60_000).toInt()) }
            return Recovered.ASK
        }
        begin(startClock(walk))
        return Recovered.RESUMED
    }

    /** Answer "continue" to the question after a long gap. */
    suspend fun resumeAfterGap() =
        serial {
            val walk = state.value.walk
            if (state.value.phase != Phase.RESUME || walk == null) return@serial
            val started = startClock(walk)
            change { it.copy(gapMinutes = null) }
            begin(started)
        }

    /** Answer "stop" to the question after a long gap: the walk ends at its last fix. */
    suspend fun stopFromResume(): Walk? =
        serial {
            val walk = state.value.walk
            if (state.value.phase != Phase.RESUME || walk == null) return@serial null
            if (walk.nextN > 0) return@serial finish(walk.lastFixMs, null)
            deps.walks.deleteWalk(walk.uuid)
            quiet()
            reset()
            null
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The 30-minute reminder of a pause (R13)

    /**
     * Looks at the wall clock: a paused walk that has been paused for 30 minutes gets its one reminder ([RecorderState.reminder]).
     * The service calls it on its beat; a walk found paused long ago shows it at once.
     */
    fun tick() {
        val current = state.value
        val walk = current.walk
        val pausedAt = walk?.pausedAtMs
        if (current.phase != Phase.PAUSED || walk == null || pausedAt == null) return
        if (walk.pauseReminded || current.reminder) return
        if (now - pausedAt < PAUSE_REMIND_AFTER_MS) return
        // Raised only: it is "given" (once for each pause, also across a kill) when the notification says it showed it (`reminded`),
        // so that one the system dropped is still due after a restart.
        change { it.copy(reminder = true) }
    }

    /** The notification was shown: only now is it written down as given. */
    suspend fun reminded() = serial { markReminded() }

    /** The reminder was answered or closed: it is not shown again for this pause. */
    suspend fun dismissReminder() =
        serial {
            if (!state.value.reminder) return@serial
            // A reminder that is closed has been seen.
            markReminded()
            change { it.copy(reminder = false) }
        }

    private suspend fun markReminded() {
        val walk = state.value.walk
        if (state.value.phase != Phase.PAUSED || walk == null || walk.pauseReminded) return
        change { it.copy(walk = walk.copy(pauseReminded = true)) }
        // One that cannot be written down is only given again after a kill.
        written { deps.walks.updateWalk(walk.uuid) { it.copy(pauseReminded = true) } }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // "Still recording?" (R14)

    /** Answer "continue" to "Still recording?". */
    fun stillContinue() = change { it.copy(still = false, asked = it.asked.takeIf { asked -> asked != Asked.STILL_STOP }) }

    /** "Stop" was pressed: the question goes at once, so that no second answer can be given, and [stillStop] does the rest. */
    fun askStillStop() = change { it.copy(still = false, asked = if (it.phase == Phase.RECORDING) Asked.STILL_STOP else it.asked) }

    /** The stop could not be carried out. Where it is still asked for and the walk goes on, the question is open again. */
    fun stillUnanswered() = change { if (it.asked == Asked.STILL_STOP) it.copy(still = it.phase == Phase.RECORDING, asked = null) else it }

    /**
     * Answer "stop" to "Still recording?": the walk ends where the movement ended, and the stretch after it is dropped from the
     * originals and the queue. What the server already holds of the stretch is deleted there by `seq` before anything else is sent
     * ([Walk.pendingDeletes]), as far as the doubt of a lost reply reaches. Null, and nothing done, for a walk of which it was not
     * asked ([askStillStop]) or no longer is.
     */
    suspend fun stillStop(): Walk? =
        serial {
            val current = state.value
            val anchor = rule?.anchorN
            val anchorT = rule?.anchorT
            if (current.asked != Asked.STILL_STOP ||
                current.phase != Phase.RECORDING ||
                anchor == null ||
                anchorT == null
            ) {
                return@serial null
            }
            val uuid = current.walk!!.uuid
            deps.originals.dropAfter(uuid, anchor)
            val dropped = deps.queue.dropAfter(uuid, anchor)
            val originals = deps.originals.originals(current.walk.owner, uuid)
            var distanceM = 0.0
            originals.forEachIndexed { i, original ->
                if (i > 0 && !original.gap) distanceM += metres.between(originals[i - 1].fix.place, original.fix.place)
            }
            // The record as it is now, in one step: the upload's `nextSeq` is read here, not before the queue was cut. (The caller holds
            // the upload off meanwhile: `Uploader.exclusive`.) After a lost reply the server may hold more than `nextSeq` says
            // (`maybeSentTo`): the delete reaches as far as that, and a range past what exists is harmless.
            val updated =
                deps.walks.updateWalk(uuid) { walk ->
                    val sentTo = maxOf(walk.nextSeq, walk.maybeSentTo ?: 0)
                    walk.copy(
                        nextN = anchor + 1,
                        lastFixMs = anchorT,
                        distanceM = distanceM,
                        nextSeq = minOf(walk.nextSeq, dropped.first),
                        // Leave the original upper bound in place until a fence rules out a delayed batch.
                        pendingDeletes =
                            if (dropped.removed > 0 && walk.created && dropped.first < sentTo) {
                                walk.pendingDeletes + SeqRange(dropped.first, sentTo - 1)
                            } else {
                                walk.pendingDeletes
                            },
                    )
                }
            if (updated != null) change { it.copy(walk = updated) }
            finish(anchorT, null)
        }

    companion object {
        /** A fix worse than this is dropped (R18, the app's rule too). */
        const val MAX_H_ACC_M = 150.0

        /** More than this since the last fix of a recording found after a kill, and the person is asked first (R15). */
        const val RESUME_ASK_AFTER_MS = 30 * 60_000L

        /** A walk paused for this long gets one reminder (R13). */
        const val PAUSE_REMIND_AFTER_MS = 30 * 60_000L
    }
}
