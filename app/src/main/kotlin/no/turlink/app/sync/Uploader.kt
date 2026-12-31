package no.turlink.app.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Clock
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LiveEnd
import no.turlink.app.recording.LiveState
import no.turlink.app.recording.Metres
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.SeqRange
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadQueue
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.trips.WalkStats
import no.turlink.app.trips.ownerStats
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** What the screens are told happened (the web's `SyncEvent`). */
sealed interface SyncEvent {
    /** Only the matching just-saved walk may display the finish reply, never a later walk or another account. */
    data class Finished(
        val owner: Owner,
        val uuid: String,
        val stats: WalkStats,
    ) : SyncEvent

    /** The server refused the token (a plain `401`): everything stays on the device, and the person is asked to sign in again. */
    data class SignInNeeded(
        val owner: Owner,
    ) : SyncEvent

    /** The account was deleted elsewhere (`401 api.error.account_deleted`): what the device held for it is removed (R24). */
    data class AccountDeleted(
        val owner: Owner,
    ) : SyncEvent

    /** The server no longer had the trip being recorded: it goes on under a new uuid and is sent whole (R11). */
    data class KeptAsNew(
        val from: String,
        val to: String,
    ) : SyncEvent

    /** The server will not take this walk (a refusal of the trip itself). The walk and its GPX stay. */
    data class Failed(
        val uuid: String,
    ) : SyncEvent

    /** The server does not have this ended walk any more: the trip list takes it away once nothing of it is unsent (R24). */
    data class Gone(
        val uuid: String,
    ) : SyncEvent
}

/** What the screens read about the upload. */
data class SyncState(
    val status: Status = Status.IDLE,
    /** Points that are queued and not yet on the server, over the signed-in owner's walks. */
    val waiting: Int = 0,
    /** When a pause ends, UTC milliseconds, while [status] is [Status.WAITING]. */
    val retryAtMs: Long? = null,
) {
    /** [WAITING] is a pause after a failure, [SIGN_IN] a stop until the person signs in again. */
    enum class Status { IDLE, SENDING, WAITING, SIGN_IN }
}

/** What the upload needs from its surroundings. Note what is **not** here: the originals (map-screen R19). */
class UploaderDeps(
    val walks: WalkStore,
    val queue: UploadQueue,
    val api: TripApi,
    val login: LoginSource,
    val clock: Clock,
    val uuid: () -> String,
    val settings: () -> DeviceSettings,
    /**
     * The last gate: the zones as they are stored now, asked before every batch. Null says they cannot be read, and then nothing is
     * sent (a point that cannot be checked is not sent).
     */
    val zones: suspend () -> List<Zone>?,
    val metres: Metres = Geodesy,
    /** Whether the network the phone is on is one the person allows (decision 25: "mobile data or Wi-Fi only"). */
    val network: () -> Boolean = { true },
    /** Gives a walk another uuid. 9b passes the recorder's, so that the recorder follows a walk that is being recorded. */
    val rekey: (suspend (from: String, to: String) -> Unit)? = null,
    /** Awaited before a deleted account's walks are removed: the recording that belongs to it is stopped first. */
    val beforeDelete: (suspend (Owner) -> Unit)? = null,
    val onEvent: (SyncEvent) -> Unit = {},
    /** The dispatcher the login is read on (the Keystore blocks). */
    val io: CoroutineDispatcher = Dispatchers.IO,
    /** One round at a time on this device: the service's and the worker's share it. */
    val lock: Mutex = processLock,
    /** Makes a walk's live secret (D72): 32 random bytes, base64url without padding. */
    val newSecret: () -> String = ::randomSecret,
    /** Whether a live sharing stands: its batches are then never held back longer than [Uploader.SHARING_RETRY_S]. */
    val sharing: () -> Boolean = { false },
    /** Delivers the pending Stops of live sharing ([LiveSharing.stopHeld]), under the round's lock. */
    val stops: (suspend () -> Unit)? = null,
    /** Whether a Stop of the walk is held in memory ([LiveSharing.holdsStop]), whatever its record says: no `live_epoch`. */
    val stopped: (uuid: String) -> Boolean = { false },
) {
    companion object {
        /** Shared by every [Uploader] of the process: the foreground service's and the worker's. */
        val processLock = Mutex()

        /** The contract's `live_secret`: 43 characters. */
        fun randomSecret(): String {
            val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}

/**
 * The upload (decision 11; map-screen R11, R19, R24; the trip contract of `docs/app-api.md`): a port of
 * `resources/js/record/sync.ts`, with the same rules for each refusal. It reads **the queue** the recorder leaves, the cut fixes,
 * and sends them to the account in numbered batches:
 *
 *     PUT trips/{uuid}  ->  POST trips/{uuid}/points (500 at a time, `seq` = place in the queue)  ->  PATCH trips/{uuid} (end)
 *
 * A point's `seq` is its position in the queue, so dropping a point the server refused renumbers the rest by itself, and a batch
 * sent twice is harmless. What each refusal does is in [refused]: the network and a 5xx back off for the whole round
 * (`min(300, 15 x 2^(n-1))` seconds), a 429 waits for `Retry-After`, a plain 401 stops and asks for a sign-in (nothing is lost), a
 * deleted account removes what the device holds for it, a 404 starts a running walk again under a new uuid and leaves an ended one
 * for the trip list, a 409 goes on from the server's `next_seq`, a 422 that names a point drops it, and a 4xx of the `PUT` or the
 * `PATCH` marks the walk rejected.
 *
 * **Privacy.** The uploader is given [WalkStore] and [UploadQueue] and no `OriginalsStore`: there is no path from it to a fix
 * inside a hidden zone. On top of that the last gate re-reads the zones before every batch and takes out of the queue any point
 * inside one. A walk is sent only with the token of the account it belongs to, read again at every request; an answer that comes
 * while another account is signed in is not believed.
 *
 * All of it runs under [UploaderDeps.lock], so the service's rounds and the worker's never meet a batch in flight, and
 * [exclusive] is how a change that must not meet one (a zone cut, a stretch of standing still taken back) waits for its turn.
 *
 * **A round stands back.** Walks from before can take minutes to send, and a live sharing must be renewed within the minute (D72). So
 * the walk that is shared goes first, and between two requests of any other the round gives the lock to who waits in [exclusive], and
 * goes on after them.
 */
class Uploader(
    private val deps: UploaderDeps,
) {
    private val mutable = MutableStateFlow(SyncState())

    /** What the screen reads. */
    val state: StateFlow<SyncState> = mutable.asStateFlow()

    private val mutableSettled = MutableStateFlow(0)

    /**
     * Moves each time a walk's upload is settled (sent and ended, refused, or gone), so that what says a trip is not sent (R46)
     * looks again at once. [state] cannot say it: two rounds may end in equal states.
     */
    val settled: StateFlow<Int> = mutableSettled.asStateFlow()

    private var failures = 0
    private var blockedUntil = 0L

    /** A `429`'s own wait, which also a send outside the rounds keeps ([sendHeld]). */
    private var rateLimitedUntil = 0L

    /**
     * How many points the next new batch has (R11): fewer after one that got no answer, which a weak signal may never carry whole, and
     * more again with each full one that is taken: the few points of a walk under way get through on any signal. Null until this
     * process has learnt anything from one: what a batch in doubt says is then all there is to go by.
     */
    private var batchSize: Int? = null

    /** The token a plain 401 refused: nothing is sent with it until the person signs in again (another token). */
    private var refusedToken: String? = null

    /** The token of the request [asOwner] sent last: a `401` speaks of that one. Requests go one at a time, under the lock. */
    private var sentToken: String? = null

    /** When each walk was last tried: the cadence. */
    private val lastTry = mutableMapOf<String, Long>()

    /** A walk that waits on its own (a numbering that does not mend, a refusal that is not the trip's): its failures and its end. */
    private val walkWaits = mutableMapOf<String, Wait>()

    private class Wait(
        val failures: Int,
        val until: Long,
    )

    /** Who waits for the lock in [exclusive]. */
    private val waiters = AtomicInteger()

    /** The round has sent something, so that it gets on however often it stands back. */
    private var sentSome = false

    /** The last round stood back, or was called off, with walks left to send. Read and written under the lock. */
    private var unfinished = false

    /** The last round stood back when only the shared walk had had its turn: the others come first in the one that goes on. */
    private var othersNext = false

    /** How one walk's turn went: [BACK] is a round that lets another go first. */
    private enum class Turn { DONE, STOP, BACK }

    /** What a refusal makes the sender do. */
    private enum class Next { STOP, SKIP, AGAIN }

    /** The walk was deleted (the person, a logout, a deleted account) while a round worked on it: the round leaves it. */
    private class WalkGone : Exception()

    private val now get() = deps.clock.now()

    // ------------------------------------------------------------------------------------------------------------------
    // The entry points

    /** Sends what is due now. A round that is already running is waited for, not doubled. Never throws (but for a cancellation). */
    suspend fun tick() = run(force = false)

    /** Sends everything now, through the pause and the cadence (a sign-out, a "Send now"; R23). */
    suspend fun flush() = run(force = true)

    /**
     * A round that forgets the pauses after earlier failures, which say nothing any more: the network came back, or somebody signed in
     * (R11). The wait a `429` asked for stands.
     */
    suspend fun sendAfresh() =
        run(force = false, joins = false) {
            reached()
            walkWaits.clear()
        }

    /** Counts what is waiting without sending. */
    suspend fun refresh() {
        val waiting = countWaiting()
        mutable.update { it.copy(waiting = waiting) }
    }

    /**
     * Does [work] while no round sends and starts none meanwhile: the changes that must not meet a batch in flight (a stretch of
     * standing still taken back, a hidden zone cut out of what is not yet sent), and what live sharing asks the server. A round that
     * is sending older walks stands back for it after the request that is out.
     */
    suspend fun <T> exclusive(work: suspend () -> T): T {
        waiters.incrementAndGet()
        try {
            deps.lock.lock()
        } finally {
            waiters.decrementAndGet()
        }
        return try {
            work()
        } finally {
            deps.lock.unlock()
        }
    }

    /**
     * The server answered well, to the upload or to a request of live sharing: a pause after a failure is over. The wait a
     * `429` asked for stands.
     */
    fun reached() {
        failures = 0
        blockedUntil = rateLimitedUntil
    }

    /**
     * For a caller that holds the lock ([exclusive]): sends what is queued of the walk [uuid] now, as a forced round does, and
     * reads its upload revision again when that is owed. Live sharing does this before a confirmation, so that the server holds
     * what is about to be shown. **A walk being recorded goes this way only while uploads are "While I record"**: anything else
     * would send it against the person's choice.
     */
    suspend fun sendHeld(
        uuid: String,
        prepareLive: Boolean = false,
    ) {
        val login = currentLogin() ?: return
        if (refusedToken == login.token || deps.settings().upload == UploadMode.NEVER || !deps.network()) return
        // The server's "wait" is kept, also by the beat of a sharing.
        if (rateLimitedUntil > now) return
        val walk = deps.walks.walk(uuid)?.takeIf { it.owner == login.owner && it.failed == null } ?: return
        if (walk.running && deps.settings().upload != UploadMode.LIVE) return
        try {
            sendWalk(walk, force = true, prepareLive = prepareLive)
        } catch (_: WalkGone) {
            // It went away under us: there is nothing to send.
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            backOff()
        }
    }

    /**
     * Rounds until one is through. Where another is sending already, one that [joins] it only waits: what it would add is a second voice
     * on the same walk. It does go on with what that one left when it stood back or was called off, so that who waited finds everything
     * sent, but not before the one that it stood back for.
     */
    private suspend fun run(
        force: Boolean,
        joins: Boolean = !force,
        first: () -> Unit = {},
    ) {
        val busy = !deps.lock.tryLock()
        if (busy) deps.lock.lock()
        val own = !(busy && joins)

        suspend fun leaves(again: Boolean): Boolean {
            if (own || (unfinished && waiters.get() == 0)) guarded(force, again || !own)
            return unfinished
        }
        var left =
            try {
                first()
                leaves(again = false)
            } finally {
                deps.lock.unlock()
            }
        // The lock goes to who has waited longest, so this one has it back after all that it stood back for.
        while (left) left = deps.lock.withLock { leaves(again = true) }
    }

    /** One round, in which a store that fails is a pause like a lost network, never a crash of the service or the worker. */
    private suspend fun guarded(
        force: Boolean,
        again: Boolean = false,
    ) {
        try {
            round(force, again)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            unfinished = false
            backOff()
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The waits

    private fun change(next: (SyncState) -> SyncState) = mutable.update(next)

    /** Waits as for a lost reply: `min(300, 15 x 2^(n-1))` seconds after the n-th failure in a row, the whole round with it. */
    private fun backOff(): Turn {
        failures++
        // While friends watch, a long pause would show them an old place as live: the walk is tried again within the lease.
        val seconds = backoffSeconds(failures).let { if (deps.sharing()) minOf(it, SHARING_RETRY_S) else it }
        blockedUntil = now + seconds * 1000
        change { it.copy(status = SyncState.Status.WAITING, retryAtMs = blockedUntil) }
        return Turn.STOP
    }

    /** The same wait for ONE walk, with its own count: the round goes on with the walks behind it. */
    private fun backOffWalk(uuid: String): Turn {
        val count = (walkWaits[uuid]?.failures ?: 0) + 1
        walkWaits[uuid] = Wait(count, now + backoffSeconds(count) * 1000)
        return Turn.DONE
    }

    private suspend fun countWaiting(): Int = currentLogin()?.let { deps.queue.waiting(it.owner) } ?: 0

    private suspend fun currentLogin(): Login? = withContext(deps.io) { deps.login.current() }

    // Held only inside exclusive, never inherited by a scheduled round or a different recording.
    private var requestedWalk: String? = null

    /** Explicit consent to upload just this finished walk, even when automatic uploads are off. */
    internal suspend fun uploadOnce(
        owner: Owner,
        uuid: String,
    ) = exclusive {
        val login = currentLogin() ?: return@exclusive
        if (login.owner != owner ||
            owner == Owners.GUEST ||
            refusedToken == login.token ||
            !deps.network() ||
            rateLimitedUntil > now
        ) {
            return@exclusive
        }
        val walk = deps.walks.walk(uuid) ?: return@exclusive
        if (walk.owner != owner || walk.running || walk.endSent || walk.failed != null) return@exclusive
        requestedWalk = uuid
        try {
            sendWalk(walk, force = true)
        } finally {
            requestedWalk = null
        }
    }

    /** The walk belongs to the account that is signed in now, and the person lets walks go up. */
    private suspend fun forThisAccount(walk: Walk): Boolean =
        currentLogin()?.owner == walk.owner && (deps.settings().upload != UploadMode.NEVER || (!walk.running && requestedWalk == walk.uuid))

    /**
     * Sends a request with the token of [owner], and only if [owner] is signed in now: a walk is never sent under another account
     * (R23). Null says it was not sent.
     */
    private suspend fun asOwner(
        owner: Owner,
        request: suspend (token: String) -> Reply,
    ): Reply? {
        val login = currentLogin()?.takeIf { it.owner == owner } ?: return null
        sentToken = login.token
        sentSome = true
        return request(login.token)
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Refusals

    /** One refusal, and what to do about it. [request] is the one that was refused. */
    private suspend fun refused(
        reply: Reply,
        walk: Walk,
        request: Request,
    ): Next {
        val status = reply.status
        // The account changed under the request: the answer is another account's, and says nothing of this walk.
        val same = if (request == Request.DISCARD) currentLogin()?.owner == walk.owner else forThisAccount(walk)
        if (!same) return Next.STOP
        if (status == 0 || status >= 500) {
            backOff()
            return Next.STOP
        }
        if (status == 429) {
            blockedUntil = now + (reply.retryAfterS ?: DEFAULT_RETRY_AFTER_S) * 1000
            rateLimitedUntil = blockedUntil
            change { it.copy(status = SyncState.Status.WAITING, retryAtMs = blockedUntil) }
            return Next.STOP
        }
        if (status == 401) {
            if (reply.message == ACCOUNT_DELETED) {
                // The walk being recorded for this account stops first: a fix written after the removal would make the walk again.
                deps.beforeDelete?.invoke(walk.owner)
                deps.walks.removeOwner(walk.owner)
                deps.onEvent(SyncEvent.AccountDeleted(walk.owner))
            } else {
                // A late refusal of an older token says nothing of the sign-in made since.
                if (currentLogin()?.token != sentToken) return Next.STOP
                refusedToken = sentToken
                change { it.copy(status = SyncState.Status.SIGN_IN) }
                deps.onEvent(SyncEvent.SignInNeeded(walk.owner))
            }
            return Next.STOP
        }
        if (status == 404) {
            // Deleted elsewhere. A walk still being recorded goes on as a new trip (R11); one that ended was deleted on purpose
            // (decision 24), and sending it again would bring it back: it stays out of the upload until the trip list, which
            // carries the tombstone, takes it away. Decided on the walk as it is now, not as the round found it.
            if (deps.walks.walk(walk.uuid)?.running == true) return Next.AGAIN
            patch(walk.uuid) { it.copy(failed = UploadFailure.GONE) }
            deps.onEvent(SyncEvent.Gone(walk.uuid))
            return Next.SKIP
        }
        // Only a 4xx of the PUT or the PATCH is a refusal of the trip itself: the server will not take this walk, and will not
        // take it later either. Any other (a batch, a delete of a stretch) may be a bug on one side and is waited out.
        if (request == Request.PUT || request == Request.END) {
            patch(walk.uuid) { it.copy(failed = UploadFailure.REJECTED) }
            deps.onEvent(SyncEvent.Failed(walk.uuid))
        } else {
            backOffWalk(walk.uuid)
        }
        return Next.SKIP
    }

    private enum class Request { PUT, POINTS, DELETE, END, DISCARD }

    /** Changes the upload's own fields of the walk's record, in one step; throws [WalkGone] when it is not there. */
    private suspend fun patch(
        uuid: String,
        change: (Walk) -> Walk,
    ): Walk {
        var done = false
        val next =
            deps.walks.updateWalk(uuid) { before ->
                change(before).also { done = it.endSent != before.endSent || it.failed != before.failed }
            } ?: throw WalkGone()
        if (done) mutableSettled.update { it + 1 }
        return next
    }

    /** The walk was deleted elsewhere: it goes on as a new trip with a new uuid (R24). */
    private suspend fun keepAsNew(walk: Walk): Walk {
        if (deps.walks.walk(walk.uuid) == null) throw WalkGone()
        val to = deps.uuid()
        (deps.rekey ?: deps.walks::rekey)(walk.uuid, to)
        deps.onEvent(SyncEvent.KeptAsNew(walk.uuid, to))
        return patch(to) {
            it.copy(
                created = false,
                // The new uuid was not sent anywhere yet: the server holds nothing under it.
                putSent = false,
                nextSeq = 0,
                uploadEpoch = 0,
                hiddenRanges = emptyList(),
                maybeSentTo = null,
                endSent = false,
                pendingDeletes = emptyList(),
                failed = null,
                // The old trip is gone and its sharing with it; the new one gets its own secret before its `PUT` (D72).
                live =
                    it.live?.let { live ->
                        // A sharing that stood ends by itself here; one the person was already stopping keeps what it says.
                        val stood = live.share != null && !live.stop && !deps.stopped(walk.uuid)
                        LiveState(ended = if (stood) LiveEnd.FAILED else live.ended)
                    },
            )
        }
    }

    /** The walk may be shared live: it is running, has its secret, and the hidden zones have not changed since it started (D72). */
    private fun shareable(walk: Walk): Boolean = walk.running && !walk.zonesChanged && walk.live?.secret != null

    /** The upload revision has to be read again before anything else of the walk is sent (`docs/app-api.md`, step 5). */
    private fun owesRevision(walk: Walk): Boolean =
        shareable(walk) && walk.created && walk.live?.revision == null && walk.maybeSentTo == null

    /**
     * What a batch of [walk] carries for live sharing, read from the walk as it is now: nothing once the zones have changed or
     * the walk has ended, and `live_epoch` only while a confirmed sharing stands and is not being stopped.
     */
    private fun liveBatch(walk: Walk): LiveBatch? {
        val live = walk.live?.takeIf { shareable(walk) } ?: return null
        val share = live.share?.takeIf { !it.pending && !live.stop && !deps.stopped(walk.uuid) }
        return LiveBatch(live.secret ?: return null, live.revision ?: return null, share?.epoch)
    }

    /** Whether a `422` refuses the field `name` and nothing else (the end's only free text). */
    private fun namesOnlyName(body: JSONObject?): Boolean {
        val errors = body?.optJSONObject("errors") ?: return false
        return errors.keys().asSequence().toSet() == setOf("name")
    }

    /** Which points of a batch a `422` names (positions in the batch), and whether it also names the numbering. */
    private fun named(body: JSONObject?): Pair<Set<Int>, Boolean> {
        val points = linkedSetOf<Int>()
        var numbering = false
        val errors = body?.optJSONObject("errors")
        errors?.keys()?.forEach { key ->
            val match = POINT_ERROR.matchEntire(key)
            if (match != null && match.groupValues[2] != "seq") points += match.groupValues[1].toInt() else numbering = true
        }
        return points to numbering
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One walk

    /** Half of what got no answer, and never fewer than the smallest batch. */
    private fun halfOf(points: Int): Int = maxOf(SMALLEST_BATCH, (points + 1) / 2)

    /** How many points the next batch of a walk has, of which the server may hold [doubtful] already. */
    private fun nextBatch(doubtful: Int): Int = batchSize ?: if (doubtful > 0) halfOf(doubtful) else BATCH_SIZE

    /**
     * A fence settles only the prefix the server accepted. The rest can now be cut, renumbered and sent in smaller batches.
     *
     * A batch is taken whole or not at all. Any number but the old one and the end of the batch in doubt says that somebody else wrote
     * to the walk, so the proof that it is this recorder's goes, and a live sharing ends with it (D72).
     */
    private fun Walk.fenced(
        epoch: Long,
        accepted: Int,
        next: Int,
        entries: List<QueueEntry>,
        hidden: (QueueEntry) -> Boolean,
        revision: String?,
    ): Walk {
        val whole = accepted == nextSeq || accepted == maybeSentTo
        val removed = mutableListOf<SeqRange>()
        for (seq in nextSeq until next) {
            if (hidden(entries[seq - nextSeq])) {
                val last = removed.lastOrNull()
                if (last?.to == seq - 1) removed[removed.lastIndex] = last.copy(to = seq) else removed += SeqRange(seq, seq)
            }
        }
        return copy(
            nextSeq = next,
            maybeSentTo = null,
            uploadEpoch = epoch,
            hiddenRanges = hiddenRanges + removed,
            pendingDeletes = pendingDeletes + removed,
            live = live?.run { if (whole) copy(revision = revision) else copy(secret = null, revision = null) },
        )
    }

    /** Whether the round lets another go first now: after a request of its own at least. */
    private fun standsBack(): Boolean = sentSome && waiters.get() > 0

    /** Sends one walk as far as it may go now, or as far as who waits for the lock lets it where it [givesWay]. */
    private suspend fun sendWalk(
        first: Walk,
        force: Boolean,
        kept: Boolean = false,
        prepareLive: Boolean = false,
        givesWay: Boolean = false,
    ): Turn {
        var walk = first
        val uuid = walk.uuid
        val waiting = deps.queue.length(uuid) - walk.nextSeq

        // A walk that is waiting on its own (not the network's wait: the others went on) is left until its time, but a forced
        // round tries it once more.
        val wait = walkWaits[uuid]
        if (!force && wait != null && wait.until > now) return Turn.DONE
        if (!forThisAccount(walk)) return Turn.STOP

        if (walk.running && !force) {
            if (deps.settings().upload != UploadMode.LIVE || (waiting <= 0 && walk.pendingDeletes.isEmpty())) return Turn.DONE
            val since = lastTry[uuid] ?: walk.startedAtMs
            if (waiting < SEND_AT_WAITING && now - since < CADENCE_MS) return Turn.DONE
        }
        if (!walk.running && walk.endSent) return Turn.DONE
        // Which epoch the link has is not known until its change is settled, and a batch under the wrong one would end the link.
        val unsettled = walk.live?.takeIf { it.share?.replaces != null && !it.stop && !deps.stopped(uuid) } != null
        if (walk.running && !walk.zonesChanged && unsettled) return Turn.DONE
        val openEmpty = prepareLive && walk.running && !walk.created
        if (walk.running && waiting <= 0 && walk.pendingDeletes.isEmpty() && !owesRevision(walk) && !openEmpty) return Turn.DONE
        lastTry[uuid] = now

        suspend fun giveUp(): Turn {
            patch(walk.uuid) { it.copy(failed = UploadFailure.REJECTED) }
            deps.onEvent(SyncEvent.Failed(walk.uuid))
            return Turn.DONE
        }

        /** Handles a refusal of [request] in this turn. A 404 starts the walk again under a new uuid, once. */
        suspend fun handle(
            reply: Reply,
            request: Request,
        ): Turn =
            when (refused(reply, walk, request)) {
                Next.AGAIN -> if (kept) giveUp() else sendWalk(keepAsNew(walk), force = true, kept = true, givesWay = givesWay)
                Next.STOP -> Turn.STOP
                Next.SKIP -> Turn.DONE
            }

        /** The server answered well: the network is up, and this walk's own wait is over. */
        fun ok() {
            reached()
            walkWaits.remove(uuid)
        }

        /** The request went nowhere because the account is not this walk's any more: nothing is sent, nothing is marked. */
        val notSent = Reply(NOT_SENT)

        // R14 and R21: a delete survives a lost reply and a restart, and goes before more points or the end.
        suspend fun deletePending(): Turn? {
            while (walk.pendingDeletes.isNotEmpty()) {
                val chunk = walk.pendingDeletes.take(RANGES_PER_REQUEST)
                val ranges = chunk.joinToString(",") { "${it.from}-${it.to}" }
                val reply = asOwner(walk.owner) { deps.api.deletePoints(it, uuid, ranges) } ?: notSent
                if (reply.status == NOT_SENT) return Turn.STOP
                if (reply.status != 200) return handle(reply, Request.DELETE)
                ok()
                val before = reply.body?.opt("previous_revision") as? String
                val after = reply.body?.opt("revision") as? String
                val generation = reply.body?.opt("generation") as? String
                walk =
                    patch(uuid) {
                        // The revision moves on only when the delete started from the one held, of the same stored trip.
                        val live =
                            it.live?.let { live ->
                                val follows = live.revision != null && live.revision == before && live.generation == generation
                                live.copy(revision = if (follows) after else null)
                            }
                        it.copy(pendingDeletes = it.pendingDeletes.drop(chunk.size), live = live)
                    }
            }

            return null
        }
        // Still-stop shortened the queue. A delayed batch could recreate the dropped stretch after its DELETE.
        var truncated = !walk.running && walk.pendingDeletes.isNotEmpty() && (walk.maybeSentTo ?: 0) > walk.nextSeq + waiting
        if (!truncated) deletePending()?.let { return it }

        /**
         * `PUT`: makes the trip, or says where the server stands (its `next_seq`, and its revision for a walk that may be
         * shared). The walk's secret is made and stored here, before the first `PUT` (D72). Null when the walk's turn goes on.
         */
        suspend fun put(provisional: Boolean = false): Turn? {
            // A repeated PUT changes nothing and answers the server's `next_seq`: how a lost reply and a numbering bug are mended.
            val startedAt =
                if (walk.created || provisional) {
                    now
                } else {
                    deps.queue
                        .range(uuid, 0, 1)
                        .firstOrNull()
                        ?.fix
                        ?.t ?: now
                }
            // Written down before the request goes: a reply that is lost still leaves the server holding the trip, and a
            // Discard (R13) must then delete it there.
            if (!walk.putSent) {
                val mayShare = deps.settings().upload == UploadMode.LIVE
                walk =
                    patch(uuid) {
                        val secret =
                            if (mayShare && it.running && !it.zonesChanged && it.live?.secret == null) deps.newSecret() else null
                        it.copy(
                            putSent = true,
                            live = if (secret == null) it.live else (it.live ?: LiveState()).copy(secret = secret),
                        )
                    }
            }
            // The secret goes only while the server may not have the trip yet; afterwards a `PUT` binds nothing.
            val live = if (shareable(walk)) LivePut(walk.live?.secret.takeIf { !walk.created }) else null
            val reply =
                asOwner(walk.owner) { deps.api.put(it, uuid, startedAt, walk.utcOffsetS, live) } ?: return Turn.STOP
            if (reply.status != 200 && reply.status != 201) return handle(reply, Request.PUT)
            ok()
            val serverNext = reply.body?.optJSONObject("trip")?.optInt("next_seq", 0) ?: 0
            val revision = reply.body?.opt("revision") as? String
            val generation = reply.body?.opt("generation") as? String
            // The server said where it stands: whatever was in doubt is settled.
            walk =
                patch(uuid) {
                    val held = it.live
                    it.copy(
                        created = true,
                        nextSeq = serverNext,
                        maybeSentTo = null,
                        live =
                            if (live != null && held?.secret != null) {
                                held.copy(revision = revision, generation = generation)
                            } else {
                                held
                            },
                    )
                }
            return null
        }

        // A rename, or an answer that named no revision: it is read before anything else of the walk is sent.
        if (owesRevision(walk) && walk.maybeSentTo == null) {
            put()?.let { return it }
            // Without one in the answer the walk is uploaded as before, and can no longer be shared.
        }

        // 2. Create the trip with the time of its first queued point, then send the queue in batches. A walk that is being recorded
        // grows meanwhile: what comes now goes in its next turn. On a slow connection this one would else never end, and with it the
        // round, which a renewal of the sharing waits for.
        val until = if (walk.running) walk.nextSeq + waiting else Int.MAX_VALUE
        var numbering = 0
        var gaps = 0
        var reread = owesRevision(walk) && walk.maybeSentTo != null
        var stale = false
        var rejected = emptyList<Int>()
        while (truncated || (walk.nextSeq < until && deps.queue.length(uuid) > walk.nextSeq)) {
            // A batch that was sent and not answered goes again exactly as it was, nothing added, or the walk can no longer be
            // shared (`docs/app-api.md`, step 4). One that is too large for the signal is settled with a fence instead: it would
            // be cut off each time, and nothing behind it would ever go.
            val doubt = walk.maybeSentTo
            val doubtful = maxOf(0, (doubt ?: walk.nextSeq) - walk.nextSeq)
            val tooLarge = doubtful > nextBatch(doubtful)
            if (tooLarge) batchSize = nextBatch(doubtful)
            val size =
                when {
                    tooLarge -> BATCH_SIZE
                    shareable(walk) && doubtful > 0 -> doubtful
                    else -> nextBatch(doubtful)
                }
            val entries = deps.queue.range(uuid, walk.nextSeq, size)
            if (entries.isEmpty() && !truncated) break

            // The last gate: nothing inside a zone as stored NOW goes up, whatever put it in the queue.
            // Keep the queue and any uncertain batch intact until every stored zone can be checked.
            val zones = deps.zones()?.takeIf(Zones::usable) ?: return Turn.STOP
            val doomed = { entry: QueueEntry -> Zones.insideAny(zones, entry.fix.place, deps.metres) }
            val recut = entries.any(doomed)
            if (truncated || stale || tooLarge || rejected.isNotEmpty() || (recut && doubt != null)) {
                // A read alone can pass the batch whose reply was lost. The fence also stops it from committing later.
                // The PUT repeats an existing trip, so do not send a newly hidden first fix's time.
                val reply =
                    asOwner(walk.owner) {
                        deps.api.put(it, uuid, now, walk.utcOffsetS, if (shareable(walk)) LivePut(null) else null, fenceUpload = true)
                    } ?: return Turn.STOP
                if (reply.status != 200) return handle(reply, Request.POINTS)
                val body = reply.body ?: return backOffWalk(uuid)
                val epoch =
                    when (val value = body.opt("upload_epoch")) {
                        is Long -> value
                        is Int -> value.toLong()
                        else -> return backOffWalk(uuid)
                    }
                val accepted = body.optJSONObject("trip")?.opt("next_seq") as? Int ?: return backOffWalk(uuid)
                // The batch in doubt could still arrive under this epoch. Each try raises the server's, so that this ends.
                if (epoch <= walk.uploadEpoch) return backOffWalk(uuid)
                // The walk goes on from the server's number, whatever it is, as after a 409. It is past the batch in doubt when
                // somebody else wrote to the walk: those points are read too, for the hidden zones. It is never past the queue.
                val confirmed = deps.queue.range(uuid, walk.nextSeq, maxOf(0, accepted - walk.nextSeq))
                val next = minOf(accepted, walk.nextSeq + confirmed.size)
                // A zone can be saved while the request is in flight, before the library obtains the upload lock.
                // Persist the deletes and epoch with the checkpoint only while this zone snapshot is current.
                walk = deps.walks.updateAfterZoneCheck(uuid, { deps.zones() == zones }) {
                    it.fenced(epoch, accepted, next, confirmed, doomed, body.opt("revision") as? String)
                } ?: return Turn.DONE
                val unsent = rejected.filter { it >= next }
                if (unsent.isNotEmpty()) deps.queue.remove(uuid, unsent)
                rejected = emptyList()
                truncated = false
                ok()
                stale = false
                reread = false
                deletePending()?.let { return it }
                continue
            }
            if (recut) {
                deps.queue.cut(uuid, walk.nextSeq, doomed)
                continue
            }

            if (!walk.created || reread) {
                // Not after one that only read the numbering again: how often that was tried is counted within the turn.
                val made = !walk.created
                put()?.let { return it }
                reread = false
                if (made && givesWay && standsBack()) return Turn.BACK
                continue
            }

            // Until the answer comes the server may hold these points: a zone cut leaves them alone (`Library.cutUnsent`). The
            // larger doubt stays: a shorter batch tried after a lost longer one does not settle the longer.
            val from = walk.nextSeq
            walk = patch(uuid) { it.copy(maybeSentTo = maxOf(it.maybeSentTo ?: 0, it.nextSeq + entries.size)) }
            val numbered =
                entries.mapIndexed { i, entry ->
                    val afterCut = i == 0 && walk.deletedTail in 1 until from
                    NumberedPoint(from + i, if (afterCut) entry.copy(newSegment = true) else entry)
                }
            // The zone mark and the Stop are looked at last, just before the request (D72).
            val live = liveBatch(deps.walks.walk(uuid) ?: throw WalkGone())
            val reply = asOwner(walk.owner) { deps.api.points(it, uuid, numbered, live, walk.uploadEpoch) } ?: return Turn.STOP
            batchSize =
                when (reply.status) {
                    0 -> halfOf(entries.size)
                    200 -> if (entries.size < nextBatch(0)) batchSize else minOf(BATCH_SIZE, nextBatch(0) * 2)
                    else -> nextBatch(0)
                }
            if (reply.status == 200) {
                ok()
                val next = reply.body?.takeIf { it.has("next_seq") }?.optInt("next_seq", from + entries.size) ?: (from + entries.size)
                val revision = reply.body?.opt("revision") as? String
                walk =
                    patch(uuid) {
                        val held = it.live
                        it.copy(
                            nextSeq = next,
                            maybeSentTo = null,
                            live = if (live != null && held?.secret != null) held.copy(revision = revision) else held,
                        )
                    }
                if (givesWay && standsBack()) return Turn.BACK
                continue
            }
            // The doubt ends only with an answer that says where the server stands (a 200, the PUT, a 409's `next_seq`): a 429, a
            // 401, a 5xx or a lost reply say nothing of it.
            if (reply.status == 409 && ++gaps <= NUMBERING_TRIES + 2) {
                if (reply.body?.has("upload_epoch") == true && reply.body.optLong("upload_epoch", -1) != walk.uploadEpoch) {
                    stale = true
                    continue
                }
                val next = reply.body?.optInt("next_seq", 0) ?: 0
                // The revision held belongs to another number: it is read again.
                walk = patch(uuid) { it.copy(nextSeq = next, maybeSentTo = null, live = it.live?.copy(revision = null)) }
                if (owesRevision(walk)) reread = true
                continue
            }
            // A numbering that does not mend is a bug on one side, never a reason to lose the walk: this walk waits and asks again.
            if (reply.status == 409) return backOffWalk(uuid)
            if (reply.status == 422) {
                val (points, renumber) = named(reply.body)
                if (points.isNotEmpty()) {
                    // The refusal settles this attempt only. A previous, unanswered batch may still take these positions.
                    val bad = points.filter { it in entries.indices }.map { from + it }
                    if (bad.isEmpty()) return backOffWalk(uuid)
                    walk = patch(uuid) { it.copy(maybeSentTo = doubt) }
                    if (doubt != null && bad.any { it < doubt }) {
                        rejected = bad
                    } else {
                        deps.queue.remove(uuid, bad)
                    }
                    continue
                }
                if (renumber && ++numbering <= NUMBERING_TRIES) {
                    reread = true
                    continue
                }
                // Drop nothing: the contract's 422 for a number or a batch is a numbering bug (`docs/app-api.md`), and a 422 that
                // names nothing is no refusal of the trip either. The walk waits, alone.
                return backOffWalk(uuid)
            }
            return handle(reply, Request.POINTS)
        }

        // Only an explicit choice can open an empty walk. A fix may arrive while we wait,
        // so use the request time until the first batch has passed the hidden-zone check.
        if (openEmpty && !walk.created && !walk.zonesChanged && Zones.usable(deps.zones())) {
            put(provisional = true)?.let { return it }
        }

        // 3. End it last, with the time of the last point that went up (R19).
        if (!walk.running && !walk.endSent && deps.queue.length(uuid) <= walk.nextSeq) {
            if (walk.nextSeq == walk.deletedTail) {
                if (walk.maybeSentTo != null) return backOffWalk(uuid)
                if (walk.putSent) {
                    // Detach first: a refresh that sees the tombstone must not delete the originals on this device.
                    walk = patch(uuid) { it.copy(created = false) }
                    val reply = asOwner(walk.owner) { deps.api.deleteTrip(it, uuid) } ?: return Turn.STOP
                    if (!forThisAccount(walk)) return Turn.STOP
                    if (reply.status != 204 && reply.status != 404) return handle(reply, Request.DISCARD)
                    ok()
                }
                patch(uuid) { it.copy(endSent = true, putSent = false, live = null) }
                deps.queue.purge(uuid)
                return Turn.DONE
            }
            val last =
                if (walk.deletedTail > 0) {
                    deps.queue.range(uuid, walk.nextSeq - walk.deletedTail - 1, 1).singleOrNull()
                } else {
                    deps.queue.last(uuid)
                }
            // A name the person typed travels with the end, in the same request: the server keeps it (R16, R37). Tidied once more
            // here, whoever wrote it (a walk saved by an older build): the server refuses a name above 120 characters or with a
            // control character with a 4xx of this very request, which would mark the whole walk rejected.
            val endedAt = last?.fix?.t ?: return backOffWalk(uuid)
            val typed = walk.typedName?.let(NumbersFormat::tidyName)?.takeIf(String::isNotEmpty)
            var reply =
                asOwner(walk.owner) { deps.api.end(it, uuid, endedAt, walk.lang, typed) } ?: return Turn.STOP
            if (reply.status == 422 && typed != null && namesOnlyName(reply.body)) {
                // The backstop: a name the server will not have must not keep the trip running there for ever. The end goes again
                // with no name (the server names the trip), and the refused name leaves the device's record too, so that the device
                // does not show a name the server never held.
                walk = patch(uuid) { it.copy(typedName = null) }
                reply = asOwner(walk.owner) { deps.api.end(it, uuid, endedAt, walk.lang, null) } ?: return Turn.STOP
            }
            if (reply.status != 200) return handle(reply, Request.END)
            ok()
            // The server's name for the trip (R16): the device shows the answer.
            val name = reply.body?.optJSONObject("trip")?.opt("name") as? String
            // The end stops the sharing on the server: nothing is left to tell it (D72).
            patch(uuid) { it.copy(endSent = true, name = name?.takeIf(String::isNotEmpty) ?: it.name, live = null) }
            reply.ownerStats(uuid)?.let { deps.onEvent(SyncEvent.Finished(walk.owner, uuid, it)) }
            deps.queue.purge(uuid)
        }
        return Turn.DONE
    }

    /**
     * The deletes of the walks the person discarded (R13), oldest first: each walk goes off the device first, then its trip's
     * delete is sent; `204` and `404` are done. A refusal is waited out like a batch's, and a network that fails or a sign-in that
     * is needed stops the round.
     */
    private suspend fun sendDiscards(
        owner: Owner,
        force: Boolean,
    ): Turn {
        // The account can change at any moment: an entry is the owner's, and a delete is sent, and an answer believed, only while
        // the account is still that owner's. A `404` under another account says nothing of this trip.
        suspend fun still() = currentLogin()?.owner == owner
        for (uuid in deps.walks.pendingDiscards(owner)) {
            if (!still()) return Turn.STOP
            if (standsBack()) return Turn.BACK
            val wait = walkWaits[uuid]
            if (!force && wait != null && wait.until > now) continue
            // Nothing of a discarded walk is ever sent: its queue goes before the delete does (it already went with the walk).
            deps.walks.deleteWalk(uuid)
            val reply = asOwner(owner) { deps.api.deleteTrip(it, uuid) } ?: return Turn.STOP
            if (!still()) return Turn.STOP
            if (reply.status in 200..299 || reply.status == 404) {
                reached()
                walkWaits.remove(uuid)
                deps.walks.settleDiscard(owner, uuid)
                continue
            }
            // Only the walk's owner is read of the record: it is gone, so a stand-in carries it.
            if (refused(reply, Walk(uuid = uuid, owner = owner, startedAtMs = 0), Request.DISCARD) == Next.STOP) return Turn.STOP
        }
        return Turn.DONE
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A round

    /** The walks of [owner] that may go up, oldest first: the one that is [shared] live, or the others. */
    private suspend fun sendWalks(
        owner: Owner,
        force: Boolean,
        shared: Boolean,
    ): Turn {
        val walks =
            deps.walks
                .walks(owner)
                .filter { it.failed == null && (it.running && it.live?.share != null) == shared }
                .sortedBy { it.startedAtMs }
        for (walk in walks) {
            if (!shared && standsBack()) return Turn.BACK
            try {
                val turn = sendWalk(walk, force, givesWay = !shared)
                if (turn != Turn.DONE) return turn
            } catch (_: WalkGone) {
                // A walk that went away under the round (deleted, or moved) is left; anything else is the store's.
            }
        }
        return Turn.DONE
    }

    /**
     * One round over the owner's walks: the shared one, the deletes that are owed, and the others. The caller holds the lock. A round
     * that goes on [again] sends the shared walk at its own pace, also where it is forced, and after a turn of the others: on a slow
     * connection the shared walk is due again after each of its own requests, and the others would never get on.
     */
    private suspend fun round(
        force: Boolean,
        again: Boolean,
    ) {
        val skipsShared = again && othersNext
        sentSome = false
        unfinished = false
        othersNext = false
        val login = currentLogin()
        val owner = login?.owner ?: Owners.GUEST
        // A plain 401 refused this token: nothing goes until the person signs in again (another token).
        if (refusedToken != null && refusedToken == login?.token) {
            val waiting = countWaiting()
            return change { it.copy(status = SyncState.Status.SIGN_IN, waiting = waiting) }
        }
        refusedToken = null
        // A Stop of a live sharing goes first, whatever the upload's mode and pause: it sends no position.
        deps.stops?.invoke()
        val mode = deps.settings().upload
        val uploads = owner != Owners.GUEST && mode != UploadMode.NEVER && deps.network()
        // A discard's delete is an answer the person gave, not recording: the upload mode does not hold it, the network does.
        val discards = owner != Owners.GUEST && deps.network() && deps.walks.pendingDiscards(owner).isNotEmpty()
        if (!uploads && !discards) {
            val waiting = countWaiting()
            return change { it.copy(status = SyncState.Status.IDLE, retryAtMs = null, waiting = waiting) }
        }
        if (!force && blockedUntil > now) return change { it.copy(status = SyncState.Status.WAITING, retryAtMs = blockedUntil) }

        change { it.copy(status = SyncState.Status.SENDING, retryAtMs = null) }
        // So that whoever waited for this round goes on with it, should it be called off in the middle of a request.
        unfinished = true
        var turn = if (uploads && !skipsShared) sendWalks(owner, force && !again, shared = true) else Turn.DONE
        if (turn == Turn.DONE && standsBack()) {
            othersNext = true
            turn = Turn.BACK
        }
        // From here only what is sent of the others counts, so that each round gets on with them.
        sentSome = false
        if (turn == Turn.DONE && discards) turn = sendDiscards(owner, force)
        if (turn == Turn.DONE && uploads) turn = sendWalks(owner, force, shared = false)
        unfinished = turn == Turn.BACK
        val waiting = countWaiting()
        // A stop sets its own status. Otherwise the round ended well, unless a walk waits on its own: that is shown as a pause.
        val ends = walkWaits.values.map { it.until }.filter { it > now }
        change {
            when {
                unfinished || it.status != SyncState.Status.SENDING -> it.copy(waiting = waiting)
                ends.isNotEmpty() -> it.copy(waiting = waiting, status = SyncState.Status.WAITING, retryAtMs = ends.min())
                else -> it.copy(waiting = waiting, status = SyncState.Status.IDLE)
            }
        }
    }

    companion object {
        /** A running walk is sent about this often (R11). */
        const val CADENCE_MS = 15_000L

        /** The longest pause after a lost reply while a live sharing stands (D72). */
        const val SHARING_RETRY_S = 15L

        /** A batch has at most this many points (the contract's limit). */
        const val BATCH_SIZE = 500

        /** A batch that got no answer is halved down to this many: with all sensors on, 8 kbit/s carries it before the request is cut off. */
        const val SMALLEST_BATCH = 50

        /** This many waiting, and a running walk is sent without waiting for the cadence. */
        private const val SEND_AT_WAITING = BATCH_SIZE

        /** A number the server refuses this many times in a row. */
        private const val NUMBERING_TRIES = 3

        /** A `429` that names no time. */
        private const val DEFAULT_RETRY_AFTER_S = 60L

        /** At most this many pairs in one `DELETE .../points?ranges=` (the contract's limit). */
        const val RANGES_PER_REQUEST = 100

        /** The text key of the refusal of a deleted account. */
        const val ACCOUNT_DELETED = "api.error.account_deleted"

        /** A status that no server sends: the request was not made, because the walk's account is not signed in. */
        private const val NOT_SENT = -1

        private val POINT_ERROR = Regex("""^points\.(\d+)\.(.+)$""")

        /** The seconds to wait after the n-th failure in a row: 15, 30, 60, 120, 240, then 300. */
        fun backoffSeconds(failures: Int): Long = minOf(300L, 15L shl (failures - 1).coerceIn(0, 10))
    }
}
