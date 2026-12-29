package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import kotlin.coroutines.CoroutineContext
import kotlin.math.max
import kotlin.math.min

/** After an answer the list is asked for again this long after (`docs/app-api.md`, "Friends' walks"). */
internal const val LIVE_PERIOD_MS = 10_000L

/** The most reads in a minute, under the contract's 60, so that the account's other requests keep their part of its 120. */
internal const val LIVE_READS_A_MINUTE = 50

/** A press on "Show on map" waits this long for the trail, then is given up (the web's). */
internal const val SHOW_WAIT_MS = 30_000L

private const val MINUTE_MS = 60_000L

/** After a walk's lease ran out the list is asked at once, but not more often than this. */
private const val RECHECK_MS = 3_000L

private const val ACCOUNT_DELETED = "api.error.account_deleted"

/** What the live model asks of the app around it. */
interface LiveDeps {
    val api: LiveApi

    suspend fun login(): Login?

    /** Whether a walk is recorded or paused; null where that cannot be told, which counts as one. */
    suspend fun recording(): Boolean?

    /** A request with [owner]'s token was answered `401`. */
    fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    )

    /** The map lets go of the person's own position: it is about to look at a friend. */
    fun releaseFollow()

    /** Frames a friend's dot and trail once. The person's own look (R46). */
    fun frame(points: List<LatLon>)

    /** Everything has had to go at once ([LiveState.cuts]): whatever else holds a friend's place lets go of it. */
    fun cut() = Unit
}

/** What the map and the friends screen show of friends' live walks. Held in memory alone (D70). */
data class LiveState(
    /** The walks that may be shown now: not hidden by the person, and their lease not run out. */
    val walks: List<LiveWalk> = emptyList(),
    /** The sources of those whose position is old enough to be said "Last seen". */
    val stale: Set<String> = emptySet(),
    /** The trail of the one walk that is drawn. */
    val trail: LiveTrail? = null,
    /** Whose card is open on the map. */
    val focused: LiveGrant? = null,
    /** The walks the person has hidden, by their source. Who and which, never where. */
    val hidden: Map<String, LiveGrant> = emptyMap(),
    /** The last read did not give an answer to show. With friends on the map it is said only once the quick tries are lost too. */
    val failed: Boolean = false,
    /** The map is free to be taken to a friend. */
    val canShow: Boolean = false,
    /**
     * How many times everything has had to go at once: out of sight, recording, a `401`, another account, a log out. The map
     * fades what leaves while this stands still and drops it outright when it has moved. A count, because a collector that was
     * not looking sees only the latest state.
     */
    val cuts: Int = 0,
) {
    /** The walk whose card is open, if it is one that may be shown. */
    val focusedWalk: LiveWalk? get() = focused?.let { open -> walks.firstOrNull { it.grant.sameWalk(open) } }
}

/**
 * Friends' live walks as the web's map reads and shows them (`trips/live-friends.ts`, which this ports without its socket and its
 * tabs; `docs/map-screen.md`, "As built on Android (friends' live walks)").
 *
 * A walk that is not to be shown (gone, refused, under another consent) is dropped. A lost answer says nothing of who is out: what
 * is shown stays, under its own lease, while the read is tried again after 1 s and 2 s, and goes if those are lost too. A walk whose
 * trail only could not be read is then taken off until it can be, and stays the one that is selected.
 *
 * What it promises:
 * - it asks only while [use] says something on screen shows it, the account is signed in and online, and no walk is recorded;
 * - a friend's position is in [state] and nowhere else, and leaves it as soon as it may no longer be shown: its lease ran out, it
 *   left the list, or anything above ended;
 * - the map is taken to a friend once per press of "Show on map", and never because a friend moved.
 *
 * What stays when the positions go is who and which ([LiveGrant]): what was hidden and what was selected, until another account.
 *
 * Everything runs on [scope]'s thread, but the reading of a trail's answer, which may be long and goes to [parsing]. [clock] runs
 * while the phone sleeps and never goes back. Nothing here logs.
 */
class LiveFriends(
    private val scope: CoroutineScope,
    private val deps: LiveDeps,
    private val clock: () -> Long,
    private val parsing: CoroutineContext = Dispatchers.Default,
) {
    private val mutable = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = mutable.asStateFlow()

    private var used = false
    private var online = true
    private var recording = false
    private var free = false
    private var owner: Owner = Owners.GUEST

    private var loop: Job? = null
    private var expiry: Job? = null

    /** A press that asks for a read now. */
    private val now = Channel<Unit>(Channel.CONFLATED)

    /** When the reads of the last minute were sent. */
    private val sent = ArrayDeque<Long>()
    private var holdUntil = 0L
    private var retries = 0
    private var recheckAt = 0L

    /** A token the server refused: nothing more is asked with it. */
    private var refusedToken: String? = null

    /** The walk whose trail is drawn, or is to be. */
    private var selected: LiveGrant? = null

    /** Until a trail has been drawn or the person chose, the first walk with a position has its trail previewed. */
    private var preview = true

    /** A press on "Show on map" that waits for the trail. */
    private class Request(
        val grant: LiveGrant,
    ) {
        val done = CompletableDeferred<Boolean>()
    }

    private var request: Request? = null

    /** Whether the map or the friends screen is in front. */
    fun use(on: Boolean) {
        used = on
        settle()
    }

    fun setOnline(on: Boolean) {
        online = on
        settle()
    }

    /** A walk is recorded or paused: the friends are put away, as on the web. */
    fun setRecording(on: Boolean) {
        recording = on
        settle()
    }

    /** Whether the map is free to be taken to a friend: no zone being placed, no route followed, no review, finder or own list. */
    fun setFree(on: Boolean) {
        free = on
        if (!on) cancelShow()
        mutable.update { it.copy(canShow = on) }
    }

    /** Whose session it is now. Another account forgets everything of the one before, what was hidden and selected too. */
    fun setOwner(next: Owner) {
        if (next == owner) return
        forget()
        owner = next
        settle()
    }

    /** Everything goes: another account, a log out, "Remove everything". */
    fun forget() {
        stop(atOnce = true)
        owner = Owners.GUEST
        selected = null
        preview = true
        refusedToken = null
        holdUntil = 0
        retries = 0
        mutable.value = LiveState(canShow = free, cuts = mutable.value.cuts)
    }

    /** A press on "Try again": the next read now, within the minute's budget and a `429`'s wait. */
    fun retry() {
        now.trySend(Unit)
    }

    /** A friendship was ended: what was read goes, and is read anew. */
    fun reload() {
        stop(atOnce = false)
        settle()
    }

    /** A press on a friend's dot: opens its card and draws its trail, or closes the card that is open. */
    fun pick(source: String) {
        val walk = mutable.value.walks.firstOrNull { it.grant.source == source } ?: return
        if (mutable.value.focused?.sameWalk(walk.grant) == true) return dismiss()
        val drawn = selected == walk.grant && mutable.value.trail != null
        mutable.update { it.copy(focused = walk.grant) }
        if (drawn) return
        preview = false
        cancelShow()
        selected = walk.grant
        mutable.update { it.copy(trail = it.trail?.takeIf { trail -> trail.walk.grant == walk.grant }) }
        now.trySend(Unit)
    }

    /** The card is closed. */
    fun dismiss() {
        mutable.update { it.copy(focused = null) }
    }

    /** Puts a walk away on this phone. Nothing is asked for it, and nothing of its place is kept. */
    fun hide(source: String) {
        val walk = mutable.value.walks.firstOrNull { it.grant.source == source } ?: return
        if (request?.grant?.source == source) cancelShow()
        if (selected?.source == source) selected = null
        mutable.update {
            it.copy(
                walks = it.walks.filter { one -> one.grant.source != source },
                hidden = it.hidden + (source to walk.grant),
                trail = it.trail?.takeIf { trail -> trail.walk.grant.source != source },
                focused = it.focused?.takeIf { open -> open.source != source },
            )
        }
        scheduleExpiry()
    }

    /**
     * "Show on map": the walk is authorized and read anew, and the map is then framed on its dot and trail, once. Says whether it
     * was: false where the map is not free, the walk is gone, or the press was called off.
     */
    suspend fun show(source: String): Boolean {
        val held = mutable.value
        if (!held.canShow || loop == null) return false
        val grant = held.walks.firstOrNull { it.grant.source == source }?.grant ?: held.hidden[source] ?: return false
        cancelShow()
        deps.releaseFollow()
        val asked = Request(grant)
        request = asked
        preview = false
        now.trySend(Unit)
        return try {
            withTimeoutOrNull(SHOW_WAIT_MS) { asked.done.await() } ?: false
        } finally {
            if (request === asked) request = null
        }
    }

    /** A press that waits no longer takes the map anywhere: the person moved it, left the screen, or something else did. */
    fun cancelShow() {
        request?.done?.complete(false)
        request = null
    }

    private val running: Boolean get() = used && online && !recording && owner != Owners.GUEST

    private fun settle() {
        if (!running) {
            // Offline alone leaves what was there to fade; out of sight, recording and a guest do not.
            stop(atOnce = !used || recording || owner == Owners.GUEST)
        } else if (loop == null) {
            loop =
                scope.launch {
                    while (isActive) {
                        now.tryReceive()
                        val wait = read()
                        withTimeoutOrNull(wait) { now.receive() }
                    }
                }
        }
    }

    /** Asks no more, and nothing of anyone's place stays. */
    private fun stop(atOnce: Boolean) {
        loop?.cancel()
        loop = null
        clearShown(failed = false, atOnce = atOnce)
    }

    private fun clearShown(
        failed: Boolean,
        atOnce: Boolean,
    ) {
        expiry?.cancel()
        cancelShow()
        mutable.update {
            it.copy(
                walks = emptyList(),
                stale = emptySet(),
                trail = null,
                focused = null,
                failed = failed,
                cuts = if (atOnce) it.cuts + 1 else it.cuts,
            )
        }
        if (atOnce) deps.cut()
    }

    /** The budget of reads: null where one may be sent now, else how long until one may. */
    private fun admit(): Long? {
        val at = clock()
        while (sent.isNotEmpty() && at - sent.first() >= MINUTE_MS) sent.removeFirst()
        if (sent.size >= LIVE_READS_A_MINUTE) return sent.first() + MINUTE_MS - at
        sent.addLast(at)
        return null
    }

    /** One read of the list, and of the one trail that is drawn. Says how long to wait until the next. */
    private suspend fun read(): Long {
        // Looked at here too, not only when the recorder tells: a walk kept from before a restart is not in the recorder yet.
        if (deps.recording() != false) {
            clearShown(failed = false, atOnce = true)
            return LIVE_PERIOD_MS
        }
        if (clock() < holdUntil) return holdUntil - clock()
        val login = deps.login() ?: return LIVE_PERIOD_MS
        if (login.owner != owner || login.token == refusedToken) return LIVE_PERIOD_MS
        admit()?.let { return it }
        val asked = request
        val askedMs = clock()
        val reply = deps.api.walks(login.token)
        currentCoroutineContext().ensureActive()
        if (reply.status == 401) return refused(login, reply)
        val rows = if (reply.status == 200) LiveJson.walks(reply.body, askedMs) else null
        if (rows == null || goesBack(rows)) return failure(reply)
        return take(login, rows, asked)
    }

    /** An older answer than what is held: a newer consent or version has been seen. */
    private fun goesBack(rows: List<LiveWalk>): Boolean =
        rows.any { row ->
            mutable.value.walks.any { held ->
                held.grant.source == row.grant.source &&
                    (held.grant.epoch > row.grant.epoch || (held.grant == row.grant && held.projectionVersion > row.projectionVersion))
            }
        }

    private fun failure(reply: Reply): Long {
        // With nobody on the map there is nothing to keep: that the read failed is said at once.
        if (!triedSoon(reply) || mutable.value.walks.isEmpty()) clearShown(failed = true, atOnce = false)
        return backoff(reply)
    }

    /** Whether a read that ended in [reply] is tried again in a second or two: a lost answer or a `5xx`, twice in a row at most. */
    private fun triedSoon(reply: Reply): Boolean = (reply.status == 0 || reply.status >= 500) && retries < 2

    /**
     * How long to wait after a read that failed, of the list or of a trail: what a `429` asks for, else 1 s and 2 s for one that is
     * [triedSoon], else as usual.
     */
    private fun backoff(reply: Reply): Long {
        if (reply.status == 429) {
            holdUntil = clock() + max(1, reply.retryAfterS ?: 60) * 1000
            return holdUntil - clock()
        }
        return if (triedSoon(reply)) 1000L shl retries++ else LIVE_PERIOD_MS
    }

    /** `401`: everything goes, and the login is dealt with where every other `401` is. */
    private suspend fun refused(
        login: Login,
        reply: Reply,
    ): Long {
        refusedToken = login.token
        selected = null
        clearShown(failed = false, atOnce = true)
        mutable.update { it.copy(hidden = emptyMap()) }
        // A late answer about a login that is over says nothing about the one there is now.
        if (deps.login()?.token == login.token) deps.refused(login.owner, reply.message == ACCOUNT_DELETED)
        return LIVE_PERIOD_MS
    }

    /**
     * What the trail's read came to: the trail, that the walk is not to be shown, that it could not be read, that it was not asked,
     * or that the login is over.
     */
    private sealed interface Detail {
        class Read(
            val trail: LiveTrail,
        ) : Detail

        /** Not there, not for this account, or under another consent than the one asked for, or one that is over. */
        data object Dropped : Detail

        /** A lost answer, a server that could not, or one too big or garbled to read: nothing is known about the walk. */
        class Unread(
            val reply: Reply,
        ) : Detail

        /** Nothing was asked: the minute's budget is used up. */
        data object Waits : Detail

        class Refused(
            val reply: Reply,
        ) : Detail
    }

    private suspend fun take(
        login: Login,
        rows: List<LiveWalk>,
        asked: Request?,
    ): Long {
        val alive = rows.filter { it.remainingMs(clock()) > 0 }
        val hidden = stillHidden(mutable.value.hidden, rows)
        val previewed =
            alive
                .firstOrNull { it.position != null && it.grant.source !in hidden }
                ?.takeIf { preview && asked == null && selected == null }
        val choice = asked?.grant ?: selected ?: previewed?.grant
        // Only an established selection goes on to a new consent; a press is for the one it was made on.
        val follows = asked == null && selected != null
        val active =
            choice
                ?.takeIf { asked != null || it.source !in hidden }
                ?.let { wanted ->
                    alive.firstOrNull {
                        it.grant.sameWalk(wanted) && (it.grant.epoch == wanted.epoch || (follows && it.grant.epoch > wanted.epoch))
                    }
                }
        val held = mutable.value.trail?.takeIf { it.walk.grant == active?.grant && it.walk.remainingMs(clock()) > 0 }
        // The dots are shown before the trail is asked for: a slow one must not keep them waiting.
        publish(alive.filter { it.grant.source !in hidden }, held, hidden, mutable.value.failed)

        val selectedBefore = selected
        val cutsBefore = mutable.value.cuts
        var trail: LiveTrail? = null
        var kept: LiveTrail? = null
        var gone: String? = null
        var unread: Reply? = null
        var soon = false
        if (active != null) {
            when (val detail = detail(login, active, held, follows)) {
                is Detail.Read -> trail = detail.trail
                Detail.Dropped -> gone = active.grant.source
                is Detail.Unread -> {
                    unread = detail.reply
                    soon = triedSoon(detail.reply)
                    // The list has just said that the walk may be shown: its dot stays, and the trail as far as it was read.
                    if (soon) kept = held else gone = active.grant.source
                }
                // No room in this minute: what is held stays, under the lease it was read with.
                Detail.Waits -> kept = held
                is Detail.Refused -> return refused(login, detail.reply)
            }
        }
        // Nothing that was read before everything had to go is put back after it.
        currentCoroutineContext().ensureActive()
        if (mutable.value.cuts != cutsBefore) return LIVE_PERIOD_MS
        if (unread == null) retries = 0
        // What the person pressed while the trail was on its way holds: another walk picked, or one hidden.
        val repicked = selected != selectedBefore
        if (repicked) {
            trail = null
            kept = null
        }
        val wanted = asked?.takeIf { it === request }
        val now = stillHidden(mutable.value.hidden, rows)
        val shownHidden = if (wanted != null && trail != null) now - wanted.grant.source else now
        val shown =
            alive
                .map { if (it.grant.source == trail?.walk?.grant?.source) trail.walk else it }
                .filter { it.grant.source != gone && it.grant.source !in shownHidden && it.remainingMs(clock()) > 0 }
        val drawn =
            (trail ?: kept?.takeIf { it.walk.remainingMs(clock()) > 0 })
                ?.takeIf { read -> shown.any { it.grant == read.walk.grant } }
        // A walk that only could not be read stays the selected one, and is asked for again.
        if (!repicked && unread == null) {
            selected = drawn?.walk?.grant ?: selected?.takeIf { one -> shown.any { it.grant.sameWalk(one) } }
        }
        if (drawn != null) preview = false
        publish(shown, drawn, shownHidden, failed = unread != null && !soon, awaited = active?.grant?.takeIf { unread != null })
        // A press is for a trail read anew, not for one held from before, and waits for the quick tries as the map does.
        if (wanted != null && !soon) frame(wanted, trail?.takeIf { it === drawn })
        return unread?.let(::backoff) ?: LIVE_PERIOD_MS
    }

    /** The trail of [active]: what is [held] of it, brought up to date, or read whole. */
    private suspend fun detail(
        login: Login,
        active: LiveWalk,
        held: LiveTrail?,
        follows: Boolean,
    ): Detail {
        if (held != null && held.walk.projectionVersion == active.projectionVersion) return Detail.Read(held.with(active))
        if (admit() != null) return Detail.Waits
        val askedMs = clock()
        val reply =
            if (held == null) deps.api.walk(login.token, active.grant.uuid) else deps.api.changes(login.token, held.walk)
        currentCoroutineContext().ensureActive()
        return when (reply.status) {
            200 -> {
                val now = clock()
                withContext(parsing) { parse(reply, askedMs, now, active, held, follows) }
            }
            401 -> Detail.Refused(reply)
            403, 404 -> Detail.Dropped
            else -> Detail.Unread(reply)
        }
    }

    /** What a `200` for [active]'s trail says. It runs off the main thread, and touches nothing of the model. */
    private fun parse(
        reply: Reply,
        askedMs: Long,
        now: Long,
        active: LiveWalk,
        held: LiveTrail?,
        follows: Boolean,
    ): Detail {
        val snapshot = LiveJson.walk(reply.body, askedMs) ?: return Detail.Unread(reply)
        // The consent can move between the list and the trail: a selection goes on into it, a press does not.
        val advanced = follows && snapshot.grant.sameWalk(active.grant) && snapshot.grant.epoch > active.grant.epoch
        if (snapshot.remainingMs(now) <= 0 || (!advanced && snapshot.grant != active.grant)) return Detail.Dropped
        val listed = if (advanced) snapshot else active
        return LiveJson.trail(reply.body, askedMs, now, listed, held)?.let { Detail.Read(it) } ?: Detail.Unread(reply)
    }

    /** What stays hidden: the walk the choice was made on. One that is gone from a list that had room for it is forgotten. */
    private fun stillHidden(
        hidden: Map<String, LiveGrant>,
        rows: List<LiveWalk>,
    ): Map<String, LiveGrant> =
        buildMap {
            hidden.forEach { (source, choice) ->
                val row = rows.firstOrNull { it.grant.source == source }
                if (row != null && row.grant.sameWalk(choice)) {
                    put(source, row.grant)
                } else if (row == null && rows.none { it.grant.uuid == choice.uuid } && rows.size >= LiveJson.MAX_WALKS) {
                    put(source, choice)
                }
            }
        }

    private fun publish(
        walks: List<LiveWalk>,
        trail: LiveTrail?,
        hidden: Map<String, LiveGrant>,
        failed: Boolean,
        /** A walk that is off only until its trail can be read: a card open on it stays open, and shows nothing meanwhile. */
        awaited: LiveGrant? = null,
    ) {
        mutable.update {
            it.copy(
                walks = walks,
                stale = staleNow(walks),
                trail = trail,
                focused = it.focused?.takeIf { open -> awaited?.sameWalk(open) == true || walks.any { walk -> walk.grant.sameWalk(open) } },
                hidden = hidden,
                failed = failed,
            )
        }
        scheduleExpiry()
    }

    private fun frame(
        asked: Request,
        trail: LiveTrail?,
    ) {
        val at = trail?.walk?.position?.at
        val ok = at != null && trail.walk.grant.sameWalk(asked.grant) && free
        if (ok) {
            selected = trail.walk.grant
            deps.frame(listOf(at) + trail.lines.flatten())
        }
        asked.done.complete(ok)
        request = null
    }

    private fun staleNow(walks: List<LiveWalk>): Set<String> = walks.filter { it.stale(clock()) }.map { it.grant.source }.toSet()

    /** Wakes when the next lease runs out or the next position turns old. */
    private fun scheduleExpiry() {
        expiry?.cancel()
        val at = clock()
        val next =
            mutable.value.walks.minOfOrNull { walk ->
                val age = walk.ageS(at)
                val toStale = if (age != null && age < STALE_AFTER_S) (STALE_AFTER_S - age) * 1000 else Long.MAX_VALUE
                min(walk.remainingMs(at), toStale)
            } ?: return
        // A trail held from an earlier read ends by its own lease, which may be before the walk's.
        val trailEnds =
            mutable.value.trail
                ?.walk
                ?.remainingMs(at) ?: Long.MAX_VALUE
        expiry =
            scope.launch {
                delay(max(1, min(next, trailEnds)))
                expire()
            }
    }

    private fun expire() {
        val at = clock()
        val walks = mutable.value.walks
        val alive = walks.filter { it.remainingMs(at) > 0 }
        if (alive.size != walks.size) {
            if (alive.none { it.grant == request?.grant } && walks.any { it.grant == request?.grant }) cancelShow()
            // Perhaps the friend's renewal is only a moment late: one read now, not one for every walk.
            if (at >= recheckAt) {
                recheckAt = at + RECHECK_MS
                now.trySend(Unit)
            }
        }
        mutable.update {
            it.copy(
                walks = alive,
                stale = staleNow(alive),
                trail =
                    it.trail?.takeIf { trail ->
                        trail.walk.remainingMs(at) > 0 && alive.any { walk -> walk.grant == trail.walk.grant }
                    },
                // Only a walk that ran out here closes its card: one that is off for its trail is not among them.
                focused = it.focused?.takeIf { open -> walks.none { walk -> walk.grant.sameWalk(open) && walk.remainingMs(at) <= 0 } },
            )
        }
        scheduleExpiry()
    }
}
