package no.turlink.app.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Clock
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LiveEnd
import no.turlink.app.recording.LiveLinkAccess
import no.turlink.app.recording.LiveShare
import no.turlink.app.recording.LiveState
import no.turlink.app.recording.Owner
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadQueue
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Where the sharing of the person's own walk stands, as the person is told it. */
enum class SharePhase {
    /** Nobody sees the walk. */
    OFF,

    /** The choice is on its way. */
    STARTING,

    /** The server's last answer still covers this moment. */
    SHARING,

    /** A sharing stands that cannot be verified now: friends may or may not see the walk. */
    UNVERIFIED,

    /** Stop was sent for, and has no `204` yet: friends may still see the walk. */
    STOPPING,
}

/** Why a choice cannot be made now. */
enum class ShareBlock {
    /** Uploads are not "While I record", or the network is one the person does not allow. */
    UPLOAD,

    /** The walk has not had its first upload yet. */
    NOT_UPLOADED,

    /** The walk had its first upload without a secret: it cannot be shared. */
    NEVER,

    /** The hidden zones changed after the walk started. */
    ZONES,
}

/** How a choice ended. */
enum class ShareResult {
    SHARED,

    /** The friends or the walk moved on: look again and choose again. */
    CHANGED,

    /** None of the reviewed friends had an active map at confirmation. */
    NOBODY_ONLINE,

    /** Nothing was sent: no connection, or the walk is not all the way up yet. */
    OFFLINE,

    /** It was sent and no answer came: it is being stopped. */
    UNCONFIRMED,

    /** This walk cannot be shared now, or Stop was pressed meanwhile. */
    UNAVAILABLE,

    /** The server will never take a choice for this walk again: the section says so ([ShareBlock.NEVER]). */
    NEVER,

    /** The planned route cannot be shown: too large, or hidden zones leave nothing of it. */
    ROUTE,

    /** The link was not changed: what it showed before, it shows still. */
    UNCHANGED,

    /** A change of the link was sent and no answer came. The link stands, and what it shows is asked about again. */
    UNSETTLED,

    FAILED,
}

/** One friendship the walk is shared with. */
data class SharedWith(
    val id: Int,
    /** A friend request with the walk offered, not yet answered. */
    val pending: Boolean,
)

/** A bearer code for this process only. It must never appear in state descriptions. */
class LiveLink(
    val code: String,
    /** Names the picture of a link preview. It opens the picture alone, and is new after each change. */
    private val preview: String? = null,
) {
    /** The address on the site. What follows `#` never reaches a server's log. */
    val path: String get() = "/w" + (preview?.let { "/$it" } ?: "") + "#" + code

    override fun toString(): String = "LiveLink(<redacted>)"

    internal companion object {
        private val format = Regex("[A-Za-z0-9_-]{22}")

        fun of(
            reply: Reply,
            preview: String?,
        ): LiveLink? = (reply.body?.opt("public_short_code") as? String)?.takeIf(format::matches)?.let { LiveLink(it, preview) }
    }
}

/** Match the server's password limits without trimming or changing the chosen password. */
internal fun validLivePassword(password: String): Boolean =
    password.length in 8..72 &&
        password.codePointCount(0, password.length) >= 8 &&
        password.toByteArray().size <= 72 &&
        password.trim() == password &&
        password.none { it.isISOControl() }

/** What the screens, the notification and the service read. The optional link is memory-only. */
data class SharingState(
    /** The walk this is about: the one being recorded, or an ended one whose Stop is not through. Null when there is neither. */
    val uuid: String? = null,
    /** The walk is being recorded or is paused: it can be shared. */
    val running: Boolean = false,
    val phase: SharePhase = SharePhase.OFF,
    val block: ShareBlock? = null,
    /** Who the server's last answer named. */
    val audience: List<SharedWith> = emptyList(),
    /** When the eight hours end, on the device's clock. */
    val untilMs: Long? = null,
    /** Why the sharing stopped by itself, until the person has seen it. */
    val ended: LiveEnd? = null,
    /** A choice is being made. */
    val working: Boolean = false,
    /** On the monotonic clock: when this stops being true by itself. Null when only an answer changes it. */
    val changesAt: Long? = null,
    /** A Stop is owed and friends may still see the walk: the lease has not run out by its margin. */
    val stopping: Boolean = false,
    /** The same of another walk than [uuid]: an earlier one's Stop, which a new walk must not hide. */
    val earlierStopping: Boolean = false,
    /** The walk may be seen through a link, even after process death has lost its code. */
    val publicLink: Boolean = false,
    /** A viewer needs the password as well as the link. */
    val protectedLink: Boolean = false,
    /** What the link shows, as [LiveLinkParts]. While [changing] it is all that may be seen: the parts of before and of the change. */
    val linkMask: Int = 0,
    /** The link shows a planned route. */
    val linkRoute: Boolean = false,
    /** Which route that is ([PlannedRoute.id]), while this process knows it. */
    val linkRouteId: String? = null,
    /** A change of the link has no answer yet. */
    val changing: Boolean = false,
    /** The last change was lost, and the link shows what it did before. */
    val unchanged: Boolean = false,
    /** The link outlives a lost connection for a while, and who follows is told. */
    val waits: Boolean = false,
    /** How many pages have the link open. Null when that is not known, which is not none. */
    val viewers: Int? = null,
    /** Available only while confirmed, in the process that created this link. */
    val link: LiveLink? = null,
) {
    /** A sharing stands or is being made. */
    val standing: Boolean get() = phase == SharePhase.STARTING || phase == SharePhase.SHARING || phase == SharePhase.UNVERIFIED

    /** The phone has to run on time: a sharing stands, or a Stop has not got through yet. */
    val awake: Boolean get() = standing || stopping || earlierStopping

    /** What the signs without words of their own stand for (full screen, the notification): anybody who may see counts. */
    val sign: SharePhase get() = if (phase == SharePhase.OFF && earlierStopping) SharePhase.STOPPING else phase

    /**
     * The reason to say now. Every reason but one says that sharing **has** stopped, which is said only once nobody can see:
     * until then the phase says where the Stop stands. "Could not confirm, so it is being stopped" is true at once.
     */
    val endedToTell: LiveEnd? get() = ended?.takeIf { phase == SharePhase.OFF || it == LiveEnd.UNCONFIRMED }
}

/** What live sharing needs from its surroundings. */
class SharingDeps(
    val walks: WalkStore,
    val queue: UploadQueue,
    val api: LiveOwnerApi,
    val login: LoginSource,
    val clock: Clock,
    /** Milliseconds on a clock that never jumps and counts sleep: leases are measured on it. */
    val elapsed: () -> Long,
    val settings: () -> DeviceSettings,
    /** The phone is online, on a network the person does not let uploads use ("Wi-Fi only" on mobile data). */
    val barred: () -> Boolean = { false },
    /** The hidden zones as stored now; null when they cannot be read, and then nothing is shared. */
    val zones: suspend () -> List<Zone>?,
    val uuid: () -> String,
    /** A token the server refused: the account deals with it (D14, D15). */
    val refused: (Owner, accountDeleted: Boolean) -> Unit = { _, _ -> },
    /** A Stop is owed: asks the system for a round as soon as there is any network ([UploadScheduler.kickStop]). */
    val stopOwed: () -> Unit = {},
    val io: CoroutineDispatcher = Dispatchers.IO,
)

/**
 * Sharing the person's own walk live with friends or by link (D72; `docs/app-api.md`, "Sharing my own walk" and "Hidden zones"). The
 * positions themselves go up with the upload ([Uploader]), which puts the walk's secret, its revision and `live_epoch` on each
 * batch; this makes the choice, renews the lease and stops.
 *
 * The rules that keep a person from being seen when they did not mean to be:
 *
 *  - off for every walk until [share], and nothing starts it again;
 *  - every request that could let somebody see more goes under the upload's lock, after the walk's record is read again: a walk
 *    whose zones have changed ([Walk.zonesChanged]) is never confirmed or renewed;
 *  - a Stop is written on the walk first, which takes `live_epoch` off the next batch, and is then repeated until the server's
 *    `204`, also from the background rounds;
 *  - a lost reply to a choice is never guessed at: the sharing is stopped. After a change of a link the server is asked what stands,
 *    and until it says, no point goes up.
 *
 * [state] says what the person is told, and errs towards "may be seen": only an answer of the server that still covers the moment
 * says [SharePhase.SHARING], and [SharePhase.OFF] waits for the `204` or for the lease to have run out by a whole lease's margin.
 */
class LiveSharing(
    private val deps: SharingDeps,
    private val uploader: Uploader,
) {
    private val mutable = MutableStateFlow(SharingState())

    val state: StateFlow<SharingState> = mutable.asStateFlow()

    /** What the server last said of a walk's sharing, and the times that follow from it. Never stored. */
    private class Seen(
        var lapsesAt: Long,
    ) {
        var owner: OwnerState? = null

        @Volatile
        var link: LiveLink? = null
        var verifiedUntil: Long? = null
        var renewSentAt: Long? = null
        var waitUntil = 0L

        /** A Stop the server refused, once nobody can see: not before this, and each refusal in a row puts it further off. */
        var stopAt = 0L
        var refusals = 0

        /** The planned route this process put in the link, and how many follow it as last told, with when. */
        var routeId: String? = null

        /** The same of the choice last sent, which becomes [routeId] when the server is known to hold it. */
        var nextRouteId: String? = null

        /** The last change did not get through: the link shows what it showed. */
        var unchanged = false
        var viewers: Pair<Int, Long>? = null

        /** How long the walk's queue was, and when it was first that long (monotonic), for the points not yet sent. */
        val unsent = ArrayDeque<Pair<Int, Long>>()
    }

    /** A Stop as memory holds it, so that it stands also when the walk's record cannot be written (or read). */
    private class Held(
        val owner: Owner,
        @Volatile var why: LiveEnd?,
    ) {
        /** The server holds no sharing any more: only the walk's record is left to say so. */
        @Volatile
        var through = false
    }

    private val seen = mutableMapOf<String, Seen>()
    private val held = ConcurrentHashMap<String, Held>()
    private val publishing = Mutex()

    /** The walk the published state is about, and its owner: what a Stop can hold without reading anything. */
    @Volatile
    private var shown: Pair<String, Owner>? = null

    /** That walk as last read, and the ended ones that may still be seen, to say the state again when its time runs out. Guarded by [publishing]. */
    private var shownWalk: Walk? = null
    private var earlierWalks: List<Walk> = emptyList()

    /** Nobody was signed in as they were read. */
    private var signedOut = false

    /** The token a `401` refused: no Stop is tried with it again, nor is one work for the system until there is another. */
    @Volatile
    private var refusedToken: String? = null

    /** Counts the presses of Stop: a choice that was being prepared when one came is not sent. */
    @Volatile
    private var stops = 0

    /**
     * Whether a Stop of the walk is held here, whatever its record says: nothing is renewed, and no batch carries `live_epoch`
     * (the upload asks this before each batch).
     */
    fun holdsStop(uuid: String): Boolean = held.containsKey(uuid)

    private fun seen(uuid: String): Seen = synchronized(seen) { seen.getOrPut(uuid) { Seen(deps.elapsed() + 2 * LEASE_MS) } }

    /** What is known of a shared walk's lease. After a restart that is nothing, and one as long as its kind can be is counted from now. */
    private fun seen(walk: Walk): Seen =
        synchronized(seen) {
            seen.getOrPut(walk.uuid) {
                Seen(deps.elapsed() + LEASE_MS + if (walk.live?.share?.mayWait == true) WAIT_MS else LEASE_MS)
            }
        }

    private fun leaseKnown(uuid: String): Boolean = synchronized(seen) { uuid in seen }

    private fun forget(uuid: String) {
        synchronized(seen) { seen.remove(uuid) }
    }

    private suspend fun login(): Login? = withContext(deps.io) { deps.login.current() }

    private fun owe() {
        runCatching { deps.stopOwed() }
    }

    /**
     * One request as [login]. It is not made once somebody else is signed in (or nobody), and a `401` for a token that is no
     * longer the current one says nothing about the account: both read as no answer.
     */
    private suspend fun ask(
        login: Login,
        request: suspend (token: String) -> Reply,
    ): Reply {
        if (login()?.token != login.token) return Reply(0)
        val reply = request(login.token)
        return if (reply.status == 401 && login()?.token != login.token) Reply(0) else reply
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The walks, with what memory holds laid over them

    private suspend fun walksOf(owner: Owner): List<Walk> = deps.walks.walks(owner).map { asHeld(it) }

    private suspend fun walk(uuid: String): Walk? =
        deps.walks
            .walk(uuid)
            ?.let(::asHeld)
            ?.also(::countLease)

    /**
     * Whatever acts on a shared walk first after a restart, a Stop too, its lease is counted by what the walk's record says. Not when
     * the walks are only read to be told of: with nobody signed in, a lease this process does not know stays unknown.
     */
    private fun countLease(walk: Walk) {
        if (walk.live?.share != null) seen(walk)
    }

    /** The walks of [owner], or none when they cannot be read: a Stop held in memory is sent without them. */
    private suspend fun readableWalksOf(owner: Owner): List<Walk> =
        try {
            walksOf(owner).onEach(::countLease)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }

    /** A Stop held here has its own reason, none included, whatever an answer that came later wrote on the walk. */
    private fun asHeld(walk: Walk): Walk {
        val hold = held[walk.uuid] ?: return walk
        val live = walk.live ?: return walk
        return walk.copy(
            live =
                when {
                    hold.through -> live.copy(share = null, stop = false, ended = hold.why)
                    live.share != null -> live.copy(stop = true, ended = hold.why)
                    else -> live
                },
        )
    }

    /** Changes the walk's record; false when it could not be written, and then memory goes on holding what it said. */
    private suspend fun write(
        uuid: String,
        change: (LiveState) -> LiveState,
    ): Boolean =
        try {
            deps.walks.updateWalk(uuid) { walk -> walk.live?.let { walk.copy(live = change(it)) } ?: walk }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }

    // The reason is read as the write is made: the person's Stop may have taken it away meanwhile.
    private fun stopped(hold: Held): (LiveState) -> LiveState = { if (it.share == null) it else it.copy(stop = true, ended = hold.why) }

    private fun nothingStands(hold: Held): (LiveState) -> LiveState = { it.copy(share = null, stop = false, ended = hold.why) }

    /** What memory holds and the records do not yet say is written again. */
    private suspend fun writeHeld() {
        for ((uuid, hold) in held) {
            if (!hold.through) {
                write(uuid, stopped(hold))
            } else if (write(uuid, nothingStands(hold))) {
                held.remove(uuid)
            }
        }
    }

    /**
     * The Stop memory holds of the walk, made with [why] when there is none. One that is already written on the walk keeps its
     * own reason, none included: it may have been the person's.
     */
    private suspend fun holdFor(
        uuid: String,
        owner: Owner,
        why: LiveEnd?,
    ): Held {
        held[uuid]?.let { return it }
        var written: LiveState? = null
        guarded {
            written =
                deps.walks
                    .walk(uuid)
                    ?.live
                    ?.takeIf { it.stop }
        }
        val own = written
        return held.getOrPut(uuid) { Held(owner, if (own != null) own.ended else why) }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the person is told

    /**
     * Reads the walks again without sending anything. A failed read preserves the warning for the same
     * account. A different account must never inherit the previous account's link or friends.
     */
    suspend fun refresh() {
        guarded { publish() }
    }

    private suspend fun publish() {
        publishing.withLock {
            val login = login()
            signedOut = login == null
            val owner = login?.owner ?: deps.login.ended()
            // Drop the previous account's bearer code before any fallible read of the new one's walks.
            if (shown != null && shown?.second != owner) show(null, emptyList())
            // Nobody hands out the link of an account that is not signed in.
            if (login == null) synchronized(seen) { seen.values.forEach { it.link = null } }
            // With the login gone the walk goes on, and can be shared no more: it is here for as long as there is something to tell. Of
            // one that is over that is the lease, where this process knows it: a later one has nothing to say of it, and no Stop to send.
            val walks =
                owner
                    ?.let { walksOf(it) }
                    .orEmpty()
                    .filter { login != null || it.running || leaseKnown(it.uuid) }
            val walk =
                walks.firstOrNull { it.running && (login != null || it.live?.ended != null) }
                    ?: walks.firstOrNull { it.live?.share != null && phaseOf(it) != SharePhase.OFF }
            show(walk, walks)
        }
    }

    /** Replace all the inputs of a timed reassessment together under the publishing lock. */
    private fun show(
        walk: Walk?,
        walks: List<Walk>,
    ) {
        val next = walk?.let { it.uuid to it.owner }
        shown?.takeIf { it != next }?.let { (uuid, _) -> synchronized(seen) { seen[uuid]?.link = null } }
        shown = next
        shownWalk = walk
        earlierWalks = walks.filter { !it.running && it.uuid != walk?.uuid && it.live?.share != null }
        mutable.update { said(walk, earlierWalks, it.working) }
    }

    /** The state of [walk], with what the ended walks [earlier] still add to it. */
    private fun said(
        walk: Walk?,
        earlier: List<Walk>,
        working: Boolean,
    ): SharingState {
        val over = walk == null || (!walk.running && phaseOf(walk) == SharePhase.OFF)
        val state = if (walk == null || over) SharingState(working = working) else stateOf(walk, working)
        // Said until the lease has run out by its margin, whatever the new walk does.
        val open =
            earlier
                .filter { it.live?.share != null }
                .map { seen(it).lapsesAt }
                .filter { deps.elapsed() < it }
        if (open.isEmpty()) return state
        return state.copy(earlierStopping = true, changesAt = (open + listOfNotNull(state.changesAt)).min())
    }

    /**
     * Says the state again when its own time runs out ([SharingState.changesAt]), whether or not a beat or a request is under way:
     * "sharing" never outlasts what the server's last answer covers. Never returns.
     */
    suspend fun watch() {
        state.map { it.changesAt }.distinctUntilChanged().collectLatest { at ->
            if (at == null) return@collectLatest
            while (deps.elapsed() < at) delay(at - deps.elapsed())
            reassess()
        }
    }

    /** From memory alone: no read and no request. */
    private suspend fun reassess() {
        publishing.withLock {
            val walk = shownWalk?.let(::asHeld)
            val earlier = earlierWalks.map(::asHeld)
            mutable.update { said(walk, earlier, it.working) }
        }
    }

    private fun stateOf(
        walk: Walk,
        working: Boolean,
    ): SharingState {
        val live = walk.live
        val share = live?.share
        val phase = phaseOf(walk)
        val times = synchronized(seen) { seen[walk.uuid] }
        val lapsesAt = times?.lapsesAt?.takeIf { deps.elapsed() < it }
        return SharingState(
            uuid = walk.uuid,
            running = walk.running,
            phase = phase,
            block = if (walk.running) blockOf(walk) else null,
            audience = if (phase == SharePhase.OFF) emptyList() else times?.owner?.audience.orEmpty(),
            untilMs = share?.untilMs?.takeIf { phase != SharePhase.OFF },
            publicLink = phase != SharePhase.OFF && share?.link != null,
            protectedLink = phase != SharePhase.OFF && share?.link == LiveLinkAccess.PASSWORD,
            linkMask = share?.takeIf { phase != SharePhase.OFF }?.let { it.mask or (it.replaces?.mask ?: 0) } ?: 0,
            linkRoute = phase != SharePhase.OFF && (share?.route == true || share?.replaces?.route == true),
            linkRouteId = times?.routeId?.takeIf { share?.route == true && share.replaces == null },
            changing = phase != SharePhase.OFF && share?.replaces != null,
            unchanged = phase != SharePhase.OFF && share?.link != null && times?.unchanged == true,
            waits = phase != SharePhase.OFF && share?.mayWait == true,
            viewers = times?.viewers?.takeIf { (_, at) -> phase == SharePhase.SHARING && deps.elapsed() - at < VIEWERS_MS }?.first,
            link = times?.link?.takeIf { share?.link != null && phase == SharePhase.SHARING },
            ended = live?.ended,
            working = working,
            changesAt =
                when (phase) {
                    SharePhase.SHARING -> times?.verifiedUntil
                    SharePhase.UNVERIFIED, SharePhase.STOPPING -> lapsesAt
                    else -> null
                },
            stopping = phase == SharePhase.STOPPING && lapsesAt != null,
        )
    }

    private fun phaseOf(walk: Walk): SharePhase {
        val live = walk.live ?: return SharePhase.OFF
        val share = live.share ?: return SharePhase.OFF
        val seen = seen(walk)
        // A change of a link leaves the one before standing, so it is told by what the server last said of that.
        val unanswered = share.pending && share.replaces == null
        // A choice that was never answered has no known start: only the server's own word ends it, which nobody asks for once the login
        // is gone. The lease that was counted from the question is then all there is to go by.
        if ((!unanswered || signedOut) && deps.elapsed() >= seen.lapsesAt) return SharePhase.OFF
        return when {
            live.stop -> SharePhase.STOPPING
            unanswered -> SharePhase.STARTING
            seen.verifiedUntil?.let { deps.elapsed() < it } == true -> SharePhase.SHARING
            else -> SharePhase.UNVERIFIED
        }
    }

    private fun blockOf(walk: Walk): ShareBlock? =
        when {
            walk.zonesChanged -> ShareBlock.ZONES
            deps.settings().upload != UploadMode.LIVE || deps.barred() -> ShareBlock.UPLOAD
            walk.putSent && walk.live?.secret == null -> ShareBlock.NEVER
            // Confirmation can open a provisional walk before the first visible fix.
            walk.created && (walk.live?.secret == null || walk.live.generation == null) -> ShareBlock.NOT_UPLOADED
            else -> null
        }

    /** The person has seen why it stopped. */
    suspend fun dismiss() {
        guarded {
            val owner = login()?.owner ?: deps.login.ended() ?: return@guarded
            walksOf(owner).filter { it.live?.ended != null }.forEach { walk ->
                held[walk.uuid]?.why = null
                write(walk.uuid) { it.copy(ended = null) }
            }
        }
        refresh()
    }

    /**
     * Whether a Stop of the signed-in account has no `204` yet, held here or written on a walk. It is work of its own: the
     * system's rounds are asked for until it is through, whatever the upload's mode.
     */
    suspend fun owesStop(): Boolean {
        var owes = false
        guarded {
            val login = login() ?: return@guarded
            // A refused token sends nothing: work for the system again when there is another.
            if (login.token == refusedToken) return@guarded
            owes = held.values.any { it.owner == login.owner && !it.through } ||
                walksOf(login.owner).any { it.live?.share != null && (it.live.stop || !it.running) }
        }
        return owes
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The beat

    /**
     * The service's beat: renews a sharing that stands (about every 15 s, paused or not), ends one that may not stand any longer,
     * and repeats a Stop that has no `204`. A walk with no sharing costs one read of the device's own database.
     */
    suspend fun beat() {
        guarded {
            val owner = login()?.owner ?: return@guarded signInEnded()
            if (held.isNotEmpty() || walksOf(owner).any { it.live?.share != null }) {
                // Read again under the lock: the account may have changed while this waited for it.
                uploader.exclusive { login()?.let { maintain(it) } }
            }
        }
        refresh()
    }

    /**
     * The login ended by itself during a walk that is shared: nothing renews it, so friends lose it when the lease runs out, and the
     * person is to be told. The Stop is written down and goes with the account's next login; it is no work for the system until then.
     */
    private suspend fun signInEnded() {
        val owner = deps.login.ended() ?: return
        for (walk in walksOf(owner).filter { it.running && it.live?.share != null && !it.live.stop }) {
            write(walk.uuid, stopped(holdFor(walk.uuid, owner, LiveEnd.FAILED)))
        }
    }

    /** A friend was removed or blocked here, or the list moved: the audience is asked about at once. */
    suspend fun friendsChanged() {
        synchronized(seen) {
            seen.values.forEach {
                it.owner = null
                it.renewSentAt = null
            }
        }
        beat()
    }

    /** A store that fails is a beat that did nothing, never a crash of the service: the lease then runs out by itself. */
    private suspend fun guarded(work: suspend () -> Unit) {
        try {
            work()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Nothing to do: the next beat tries again.
        }
    }

    private suspend fun maintain(login: Login) {
        writeHeld()
        for (walk in readableWalksOf(login.owner)) {
            val live = walk.live ?: continue
            val share = live.share ?: continue
            if (live.stop) continue
            val why = if (walk.running) reasonToStop(walk, share) else null
            when {
                !walk.running || why != null -> fence(walk.uuid, login.owner, why)
                share.replaces != null -> settle(walk.uuid, login, share)
                else -> renew(walk.uuid, login)
            }
        }
        // The Stops last, the ones just decided among them.
        deliverAll(login)
    }

    private suspend fun reasonToStop(
        walk: Walk,
        share: LiveShare,
    ): LiveEnd? =
        when {
            // Without its secret nothing proves that a batch is this recorder's ([Uploader] takes it away when somebody else wrote).
            walk.failed != null || walk.live?.secret == null -> LiveEnd.FAILED
            walk.zonesChanged || !Zones.usable(deps.zones()) -> LiveEnd.ZONES
            deps.settings().upload != UploadMode.LIVE || deps.barred() -> LiveEnd.UPLOAD
            // Only a choice whose answer never came is still pending here: the request holds the lock while it is out.
            share.pending && share.replaces == null -> LiveEnd.UNCONFIRMED
            deps.clock.now() >= share.untilMs -> LiveEnd.EXPIRED
            deps.elapsed() >= seen(walk).lapsesAt -> LiveEnd.LAPSED
            // Points that do not get through would leave friends an old place shown as live. A link that waits says how old it is.
            staleUpload(walk, if (share.waits) WAIT_MS else STALE_MS) -> LiveEnd.LAPSED
            else -> null
        }

    /**
     * Whether a point has waited too long to be sent. The wait is measured on the monotonic clock, from when the queue was first
     * seen to hold it: the fix's own time is the wall clock's, and the positioning's, and either may be far off.
     */
    private suspend fun staleUpload(
        walk: Walk,
        after: Long,
    ): Boolean {
        val length = deps.queue.length(walk.uuid)
        val now = deps.elapsed()
        val marks = seen(walk.uuid).unsent
        // Points can be cut from the queue again (a stretch of standing still taken back): what is left keeps the time it waited.
        var since: Long? = null
        while ((marks.lastOrNull()?.first ?: 0) > length) since = marks.removeLast().second
        if (length > walk.nextSeq && marks.lastOrNull()?.first != length) marks.addLast(length to (since ?: now))
        while (marks.isNotEmpty() && marks.first().first <= walk.nextSeq) marks.removeFirst()
        return marks.isNotEmpty() && now - marks.first().second >= after
    }

    /**
     * Takes `live_epoch` off the walk's next batch and asks for the Stop: held in memory first, then written. A write that fails
     * changes nothing of that. The first reason stays.
     */
    private suspend fun fence(
        uuid: String,
        owner: Owner,
        why: LiveEnd?,
    ) {
        seen(uuid).link = null
        val hold = holdFor(uuid, owner, why)
        owe()
        write(uuid, stopped(hold))
    }

    /** The server holds no sharing of this walk: nothing is left to stop. */
    private suspend fun done(
        uuid: String,
        owner: Owner,
        why: LiveEnd? = null,
    ) {
        val hold = holdFor(uuid, owner, why)
        hold.through = true
        forget(uuid)
        if (write(uuid, nothingStands(hold))) held.remove(uuid)
    }

    /** Check the walk after any preparation that could have suspended while the person changed a zone or pressed Stop. */
    private suspend fun checkedWalk(
        uuid: String,
        owner: Owner,
        share: LiveShare,
    ): Walk? {
        val zones = deps.zones()
        // A zone edit marks the walk in the same transaction. Read the walk last.
        val current = walk(uuid)
        val why =
            when {
                holdsStop(uuid) || current?.live?.stop == true || current?.running == false -> null
                current == null || current.owner != owner || current.live?.share != share || current.failed != null -> LiveEnd.FAILED
                current.zonesChanged || !Zones.usable(zones) -> LiveEnd.ZONES
                deps.settings().upload != UploadMode.LIVE || deps.barred() -> LiveEnd.UPLOAD
                else -> return current
            }
        fence(uuid, owner, why)
        return null
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Renewal

    private suspend fun renew(
        uuid: String,
        login: Login,
    ) {
        val seen = seen(uuid)
        if (deps.elapsed() < seen.waitUntil) return
        var walk = walk(uuid) ?: return
        // A batch without its answer, or a rename, leaves the revision unknown: that is settled first (one at a time).
        if (walk.maybeSentTo != null || walk.live?.revision == null) {
            uploader.sendHeld(uuid)
            walk = walk(uuid) ?: return
            if (walk.maybeSentTo != null || walk.live?.revision == null) return
        }
        val share = walk.live.share ?: return
        val sent = seen.renewSentAt
        if (seen.owner != null && sent != null && deps.elapsed() - sent < RENEW_MS) return
        val state = seen.owner ?: read(uuid, login) ?: return
        fault(state, share)?.let { return fence(uuid, login.owner, it) }

        val asked = stops
        val fresh = checkedWalk(uuid, login.owner, share) ?: return
        val proof = proof(fresh, state) ?: return fence(uuid, login.owner, LiveEnd.FAILED)
        val sentAt = deps.elapsed()
        seen.renewSentAt = sentAt
        val reply =
            ask(login) {
                // The login lookup can suspend. Stop takes effect in memory before its first suspension.
                if (stops != asked || holdsStop(uuid)) Reply(0) else deps.api.liveRenew(it, uuid, proof, state.pulse)
            }
        when (reply.status) {
            200 -> {
                uploader.reached()
                val next = OwnerState.of(reply) ?: return
                accept(uuid, next, sentAt)
                fault(next, share)?.let { fence(uuid, login.owner, it) }
            }
            412 -> {
                // Something moved: a friend accepted or left, or a renewal whose answer was lost.
                val next = read(uuid, login) ?: return
                val why = fault(next, share)
                if (why != null) {
                    fence(uuid, login.owner, why)
                } else if (next.version == state.version && next.pulse == state.pulse) {
                    // Nothing that can be seen moved: the walk's revision is no longer the server's.
                    fence(uuid, login.owner, LiveEnd.FAILED)
                } else {
                    seen.renewSentAt = null
                }
            }
            404 -> done(uuid, login.owner, LiveEnd.FAILED)
            401, 429 -> troubled(reply, login, uuid)
            // Any other refusal would be refused again.
            in 400..499 -> fence(uuid, login.owner, LiveEnd.FAILED)
            // A lost answer or a fault of the server: the next beat tries again, well inside the lease.
            else -> seen.renewSentAt = null
        }
    }

    private suspend fun end(
        uuid: String,
        login: Login,
        why: LiveEnd?,
    ) {
        fence(uuid, login.owner, why)
        deliver(uuid, login)
    }

    /** Why [state] may not be renewed for what the person chose, or null when it may. */
    private fun fault(
        state: OwnerState,
        share: LiveShare,
    ): LiveEnd? =
        when {
            state.audience.isEmpty() && share.link == null -> LiveEnd.NOBODY
            state.consentEpoch != share.epoch -> LiveEnd.FAILED
            !state.active ->
                when {
                    state.sourceUntilMs == null || state.sourceUntilMs <= state.serverMs -> LiveEnd.LAPSED
                    state.grantUntilMs == null || state.grantUntilMs <= state.serverMs -> LiveEnd.EXPIRED
                    else -> LiveEnd.FAILED
                }
            !state.matchesLink(share) -> LiveEnd.FAILED
            state.audience.any { it.pending || it.id !in share.friends } -> LiveEnd.FAILED
            else -> null
        }

    private fun proof(
        walk: Walk,
        state: OwnerState,
    ): ShareProof? {
        val live = walk.live ?: return null
        if (walk.maybeSentTo != null || live.generation != state.generation) return null
        return ShareProof(
            secret = live.secret ?: return null,
            generation = live.generation,
            revision = live.revision ?: return null,
            nextSeq = walk.nextSeq,
            epoch = state.epoch,
            version = state.version,
            publicMask = state.publicMask,
        )
    }

    /** `GET trips/{uuid}/live`, taken in; null when there was no state to take. A walk with nothing to share is done with. */
    private suspend fun read(
        uuid: String,
        login: Login,
    ): OwnerState? {
        val sentAt = deps.elapsed()
        val reply = ask(login) { deps.api.liveState(it, uuid) }
        if (reply.status == 404 || reply.status == 412) {
            done(uuid, login.owner, LiveEnd.FAILED)
            return null
        }
        if (reply.status != 200) {
            troubled(reply, login, uuid)
            return null
        }
        uploader.reached()
        return OwnerState.of(reply)?.also { accept(uuid, it, sentAt) }
    }

    /** Verified for as long as the server said, counted from when the request was sent. */
    private fun accept(
        uuid: String,
        state: OwnerState,
        sentAt: Long,
    ) {
        val seen = seen(uuid)
        seen.owner = state
        val until = listOfNotNull(state.sourceUntilMs, state.grantUntilMs).takeIf { it.size == 2 }?.min()
        val left = until?.takeIf { state.active }?.let { it - state.serverMs }
        // "Sharing" is said for a minute at most, also of a link that then waits for the phone.
        seen.verifiedUntil = left?.let { sentAt + it.coerceIn(0, LEASE_MS) }
        left?.let { seen.lapsesAt = sentAt + it.coerceIn(0, if (state.waits) WAIT_MS else LEASE_MS) + LEASE_MS }
    }

    private suspend fun troubled(
        reply: Reply,
        login: Login,
        uuid: String,
    ) {
        when (reply.status) {
            401 -> {
                refusedToken = login.token
                if (walk(uuid)?.live?.share != null) fence(uuid, login.owner, LiveEnd.FAILED)
                deps.refused(login.owner, reply.message == Uploader.ACCOUNT_DELETED)
            }
            429 -> seen(uuid).waitUntil = deps.elapsed() + (reply.retryAfterS ?: DEFAULT_RETRY_AFTER_S) * 1000
            // A lost answer or a fault of the server: the next beat asks again.
            else -> Unit
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Stop

    /**
     * The person's Stop, and a log out's: written on the walk first, which holds whatever happens next, then sent. A Stop that
     * does not get its `204` is repeated by the beat and the upload's rounds.
     */
    suspend fun stop() {
        stops++
        // Memory first, from what is on the screen: the Stop holds whatever the store does next.
        val about = mutable.value
        shown?.let { (uuid, owner) ->
            if (about.uuid == uuid && (about.phase != SharePhase.OFF || about.working)) {
                // The person's own Stop needs no reason told, whatever stood there.
                held.getOrPut(uuid) { Held(owner, null) }.why = null
                atOnce(uuid)
                owe()
                seen(uuid).link = null
                if (about.phase != SharePhase.OFF) mutable.update { it.copy(phase = SharePhase.STOPPING, stopping = true, link = null) }
            }
        }
        guarded {
            val login = login() ?: return@guarded
            for (walk in readableWalksOf(login.owner).filter { it.live?.share != null }) {
                held.getOrPut(walk.uuid) { Held(login.owner, null) }.why = null
                atOnce(walk.uuid)
                owe()
                write(walk.uuid) { it.copy(stop = it.share != null, ended = null) }
            }
            refresh()
            uploader.exclusive { login()?.let { deliverAll(it) } }
        }
        refresh()
    }

    /** The upload round's part, under its lock: the Stops that are owed. */
    suspend fun stopHeld() {
        guarded {
            val login = login() ?: return@guarded
            writeHeld()
            readableWalksOf(login.owner)
                .filter { !it.running && it.live?.share != null && !it.live.stop }
                .forEach { fence(it.uuid, login.owner, null) }
            deliverAll(login)
        }
        refresh()
    }

    /** Every Stop that is owed: the ones the walks' records say, and the ones only memory holds. */
    private suspend fun deliverAll(login: Login) {
        val written = readableWalksOf(login.owner).filter { it.live?.share != null && it.live.stop }.map { it.uuid }
        val kept = held.filterValues { it.owner == login.owner && !it.through }.keys
        (written + kept).distinct().forEach { deliver(it, login) }
    }

    /** `DELETE` on a state just read, until it has its `204`. A `412` waits for the next beat, which reads again. */
    private suspend fun deliver(
        uuid: String,
        login: Login,
    ) {
        if (login.token == refusedToken) return
        val times = seen(uuid)
        if (deps.elapsed() < maxOf(times.waitUntil, times.stopAt)) return
        val reply = ask(login) { deps.api.liveState(it, uuid) }
        if (reply.status == 404 || reply.status == 412) return done(uuid, login.owner)
        if (reply.status != 200) return stopTroubled(reply, login, uuid)
        uploader.reached()
        // Refusing an unfamiliar audience must never prevent the one action that reduces access.
        val body = reply.body ?: return
        val generation = (body.opt("generation") as? String)?.takeIf { it.isNotEmpty() } ?: return
        val epoch = (body.opt("epoch") as? Number)?.toLong() ?: return
        val stopped = ask(login) { deps.api.liveStop(it, uuid, generation, epoch) }
        if (stopped.status == 204 || stopped.status == 404) {
            done(uuid, login.owner)
        } else {
            stopTroubled(stopped, login, uuid)
        }
    }

    private fun stopTroubled(
        reply: Reply,
        login: Login,
        uuid: String,
    ) {
        if (reply.status == 401) {
            refusedToken = login.token
            deps.refused(login.owner, reply.message == Uploader.ACCOUNT_DELETED)
            return
        }
        owe()
        val times = seen(uuid)
        if (reply.status == 429) {
            times.waitUntil = deps.elapsed() + (reply.retryAfterS ?: DEFAULT_RETRY_AFTER_S) * 1000
        } else if (reply.status > 0 && deps.elapsed() >= times.lapsesAt) {
            // The server refuses, and nobody can see any more: asked less and less often. While somebody may, and for a lost
            // answer (status 0), the next beat tries again.
            times.stopAt = deps.elapsed() + minOf(STOP_BACKOFF_MS shl times.refusals, STOP_BACKOFF_MAX_MS)
            times.refusals = minOf(times.refusals + 1, STOP_BACKOFF_STEPS)
        }
    }

    /** A new press of Stop is tried at once, however often the last was refused. */
    private fun atOnce(uuid: String) {
        seen(uuid).apply {
            stopAt = 0
            refusals = 0
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The choice

    /** Sends what is queued, so that the walk has its first upload when the person looks at who may see it. */
    suspend fun prepare() {
        guarded {
            uploader.exclusive {
                val owner = login()?.owner ?: return@exclusive
                walksOf(owner).firstOrNull { it.running }?.let { uploader.sendHeld(it.uuid) }
            }
        }
        beat()
    }

    /**
     * The person's choice: share the walk being recorded with exactly the friendships [friends] ([all]: they are every accepted
     * friend). It replaces whatever was chosen before.
     */
    suspend fun share(
        uuid: String,
        friends: List<Int>,
        all: Boolean,
    ): ShareResult =
        choose(uuid, LiveChoice.Friends(friends.distinct().sorted(), if (all) FriendSelection.ALL else FriendSelection.SELECTED))

    /** Ask for a single snapshot of the reviewed friends who have a map open now. */
    suspend fun shareOnline(
        uuid: String,
        friends: List<Int>,
    ): ShareResult = choose(uuid, LiveChoice.Friends(friends.distinct().sorted(), FriendSelection.ONLINE))

    /**
     * Make a link that shows [mask], or make the open one that stands show it. A null password explicitly requests an open link. A
     * [route] is cut where hidden zones reach it before it is sent. One that was shown goes when it is left out.
     */
    suspend fun shareLink(
        uuid: String,
        mask: Int,
        password: String?,
        route: PlannedRoute? = null,
    ): ShareResult {
        if (password != null && !validLivePassword(password)) return ShareResult.UNAVAILABLE
        if (!LiveLinkParts.valid(mask, protected = password != null)) return ShareResult.UNAVAILABLE
        val line =
            route?.let {
                val zones = deps.zones()
                if (zones == null || !Zones.usable(zones)) return ShareResult.UNAVAILABLE
                withContext(deps.io) { it.encoded(zones) } ?: return ShareResult.ROUTE
            }
        return choose(uuid, LiveChoice.Link(mask, password, line), route?.id)
    }

    /** How many have the link open, asked while the person looks at it. A renewal does not say. */
    suspend fun countViewers() {
        val uuid = mutable.value.takeIf { it.publicLink && it.phase == SharePhase.SHARING }?.uuid ?: return
        val login = login() ?: return
        if (deps.elapsed() < seen(uuid).waitUntil) return
        val reply = ask(login) { deps.api.liveState(it, uuid) }
        if (reply.status == 429) return troubled(reply, login, uuid)
        val count = (reply.body?.opt("public_viewers") as? Int)?.takeIf { reply.status == 200 && it >= 0 }
        synchronized(seen) { seen[uuid] }?.let { if (reply.status == 200) it.viewers = count?.to(deps.elapsed()) }
        refresh()
    }

    private suspend fun choose(
        uuid: String,
        choice: LiveChoice,
        routeId: String? = null,
    ): ShareResult {
        val asked = stops
        mutable.update { it.copy(working = true) }
        return try {
            uploader.exclusive { confirm(uuid, choice, asked, routeId) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            ShareResult.FAILED
        } finally {
            mutable.update { it.copy(working = false) }
            refresh()
        }
    }

    private suspend fun confirm(
        uuid: String,
        choice: LiveChoice,
        asked: Int,
        routeId: String?,
    ): ShareResult {
        if (choice is LiveChoice.Friends && choice.ids.isEmpty()) return ShareResult.UNAVAILABLE
        val login = login() ?: return ShareResult.UNAVAILABLE
        // The walk the person was shown, and no other: it may have ended while this waited for the upload.
        var walk = walksOf(login.owner).firstOrNull { it.running && it.uuid == uuid } ?: return ShareResult.UNAVAILABLE
        countLease(walk)
        // A new choice waits until a Stop is through, and written down.
        if (holdsStop(uuid) || walk.live?.stop == true) {
            // A press: the Stop is tried now, however often it was refused. A wait the server asked for still stands.
            atOnce(uuid)
            deliver(uuid, login)
            writeHeld()
            walk = walk(uuid) ?: return ShareResult.UNAVAILABLE
            if (holdsStop(uuid) || walk.live?.stop == true) return ShareResult.OFFLINE
        }
        if (blockOf(walk).let { it != null && it != ShareBlock.NOT_UPLOADED }) return ShareResult.UNAVAILABLE
        // An open link can be made to show something else. Its password, or friends in its place, need a Stop first.
        val standing = walk.live?.share
        val changes =
            choice is LiveChoice.Link && choice.password == null && standing?.link == LiveLinkAccess.ANYONE && !standing.pending
        if (stops != asked || (!changes && (standing?.link != null || (choice is LiveChoice.Link && standing != null)))) {
            return ShareResult.UNAVAILABLE
        }
        uploader.sendHeld(uuid, prepareLive = true)
        walk = walk(uuid) ?: return ShareResult.UNAVAILABLE
        blockOf(walk)?.let { return if (it == ShareBlock.NOT_UPLOADED) ShareResult.OFFLINE else ShareResult.UNAVAILABLE }
        if (!walk.created || walk.maybeSentTo != null || walk.live?.revision == null) return ShareResult.OFFLINE

        val readAt = deps.elapsed()
        val answer = ask(login) { deps.api.liveState(it, uuid) }
        if (answer.status != 200) {
            troubled(answer, login, uuid)
            return if (answer.status == 404 || answer.status == 412) ShareResult.UNAVAILABLE else ShareResult.OFFLINE
        }
        uploader.reached()
        val state = OwnerState.of(answer) ?: return ShareResult.FAILED
        // The web can combine a link with friends. Here each choice is exclusive, so
        // never extend a previous link or add a link to an existing grant.
        if (changes) {
            // The link as the person sees it, and no other, is changed. What is wrong with it is for the next beat to act on.
            if (walk(uuid)?.live?.share != standing || fault(state, checkNotNull(standing)) != null) return ShareResult.UNCHANGED
        } else if (state.publicMask != 0 || (choice is LiveChoice.Link && state.audience.isNotEmpty())) {
            return ShareResult.CHANGED
        }
        accept(uuid, state, readAt)

        // Check the zones and Stop before writing the pending choice.
        walk = walk(uuid) ?: return ShareResult.UNAVAILABLE
        if (walk.zonesChanged || !Zones.usable(deps.zones())) {
            if (walk.live?.share != null) fence(uuid, login.owner, LiveEnd.ZONES)
            return ShareResult.UNAVAILABLE
        }
        if (stops != asked || holdsStop(uuid)) return ShareResult.UNAVAILABLE
        val proof = proof(walk, state) ?: return ShareResult.OFFLINE
        val previous = walk.live?.share
        val attempt =
            LiveShare(
                epoch = state.epoch + 1,
                friends = (choice as? LiveChoice.Friends)?.ids.orEmpty(),
                // A change does not make the eight hours longer.
                untilMs = previous?.takeIf { changes }?.untilMs ?: (deps.clock.now() + EIGHT_HOURS_MS),
                pending = true,
                link = (choice as? LiveChoice.Link)?.let { if (it.password == null) LiveLinkAccess.ANYONE else LiveLinkAccess.PASSWORD },
                mask = (choice as? LiveChoice.Link)?.mask ?: 0,
                route = (choice as? LiveChoice.Link)?.route != null,
                waits = changes && previous?.waits == true,
                replaces = previous?.takeIf { changes },
            )
        // Written down before it goes: a kill or a lost reply leaves a sharing to stop, never one to renew.
        val stored =
            deps.walks.updateWalk(uuid) {
                val live = it.live
                val free = stops == asked && !holdsStop(uuid)
                if (free && it.running && !it.zonesChanged && live != null && !live.stop && live.share == previous) {
                    it.copy(live = live.copy(share = attempt, ended = null))
                } else {
                    it
                }
            }
        if (stored?.live?.share != attempt) return ShareResult.UNAVAILABLE
        // From here the choice may stand on the server: until it is answered, friends may see for as long as a lease made now
        // could last, however long ago the last one was.
        val times = seen(uuid)
        val lapsed = times.lapsesAt
        times.lapsesAt = maxOf(lapsed, deps.elapsed() + LEASE_MS + if (choice is LiveChoice.Link) WAIT_MS else LEASE_MS)
        times.nextRouteId = routeId
        times.unchanged = false
        atOnce(uuid)
        refresh()

        val eligible = if (walk.nextSeq > 0) "0-${walk.nextSeq - 1}" else "-"
        val operation = deps.uuid()
        val online = choice is LiveChoice.Friends && choice.mode == FriendSelection.ONLINE
        if (checkedWalk(uuid, login.owner, attempt) == null) {
            deliver(uuid, login)
            return ShareResult.UNAVAILABLE
        }
        val sentAt = deps.elapsed()
        val reply =
            ask(login) {
                if (stops != asked || holdsStop(uuid)) Reply(0) else deps.api.liveConfirm(it, uuid, proof, choice, eligible, operation)
            }
        if (stops != asked || holdsStop(uuid)) {
            end(uuid, login, null)
            return ShareResult.UNAVAILABLE
        }
        return when {
            reply.status == 200 ->
                confirmed(uuid, login, state, attempt, reply, online, sentAt, asked).also {
                    if (it == ShareResult.SHARED) seen(uuid).routeId = routeId
                }
            // Refused: the server changed nothing, and what stood before stands.
            reply.status in 400..499 -> {
                // A write that fails leaves the attempt pending, and a pending choice is stopped at the next beat.
                write(uuid) { if (it.share != attempt) it else it.copy(share = previous, stop = previous != null && it.stop) }
                times.lapsesAt = lapsed
                troubled(reply, login, uuid)
                if (online && reply.status == 409) {
                    ShareResult.NOBODY_ONLINE
                } else if (reply.status == 412) {
                    seen(uuid).owner = null
                    if (lostToRename(uuid, login, state)) {
                        ShareResult.NEVER
                    } else if (changes) {
                        ShareResult.UNCHANGED
                    } else {
                        ShareResult.CHANGED
                    }
                } else {
                    if (changes) ShareResult.UNCHANGED else ShareResult.FAILED
                }
            }
            // A link that was sent out must not end because one answer was lost: what stands is asked about, now and at each beat.
            changes -> settle(uuid, login, attempt)
            // No answer: what the server holds is unknown.
            else -> {
                end(uuid, login, LiveEnd.UNCONFIRMED)
                ShareResult.UNCONFIRMED
            }
        }
    }

    /**
     * A change of a link that got no answer: the server holds either [attempt] or what it [LiveShare.replaces], and says which.
     * Until it does, no batch goes ([Uploader]) and nothing is renewed, and the lease runs on.
     */
    private suspend fun settle(
        uuid: String,
        login: Login,
        attempt: LiveShare,
    ): ShareResult {
        val before = attempt.replaces ?: return ShareResult.FAILED
        if (deps.elapsed() < seen(uuid).waitUntil) return ShareResult.UNSETTLED
        val state = read(uuid, login)
        if (holdsStop(uuid)) return ShareResult.UNAVAILABLE
        if (state == null) return ShareResult.UNSETTLED
        val stands =
            when {
                fault(state, attempt) == null -> attempt.copy(pending = false, replaces = null, waits = state.waits)
                fault(state, before) == null -> before
                else -> {
                    end(uuid, login, fault(state, before))
                    return ShareResult.UNCONFIRMED
                }
            }
        write(uuid) { if (it.share != attempt) it else it.copy(share = stands) }
        val times = seen(uuid)
        // The code is the same after a change. Only the address of the picture is new.
        times.link = times.link?.let { LiveLink(it.code, state.preview) }
        times.unchanged = stands === before
        if (!times.unchanged) times.routeId = times.nextRouteId
        return if (stands === before) ShareResult.UNCHANGED else ShareResult.SHARED
    }

    /**
     * Whether a choice refused with `412` was refused for good: a rename went past a batch in doubt without an answer
     * ([LiveState.renameUnsure]) and nothing that can be seen has moved since [before] was read, so the revision the server has
     * is not the one the batch went under. The walk's secret is then dropped.
     */
    private suspend fun lostToRename(
        uuid: String,
        login: Login,
        before: OwnerState,
    ): Boolean {
        val live = walk(uuid)?.live ?: return false
        if (!live.renameUnsure || live.share != null) return false
        val now = read(uuid, login) ?: return false
        if (now.version != before.version || now.pulse != before.pulse) return false
        return write(uuid) { LiveState(ended = it.ended) }
    }

    private suspend fun confirmed(
        uuid: String,
        login: Login,
        before: OwnerState,
        attempt: LiveShare,
        reply: Reply,
        online: Boolean,
        sentAt: Long,
        asked: Int,
    ): ShareResult {
        val next = OwnerState.of(reply)
        val link = if (attempt.link == null) null else LiveLink.of(reply, next?.preview)
        // A change keeps the code people already have. Another one would leave them behind.
        val held = seen(uuid).link?.takeIf { attempt.replaces != null }
        val accepted =
            next
                ?.audience
                .orEmpty()
                .map { it.id }
                .sorted()
        // The server took the proof: whatever a rename may have done, the revision held is the right one.
        write(uuid) { it.copy(renameUnsure = false) }
        val asChosen =
            next != null &&
                next.generation == before.generation &&
                next.consentEpoch == attempt.epoch &&
                next.active &&
                next.sourceUntilMs != null &&
                next.sourceUntilMs > next.serverMs &&
                next.grantUntilMs != null &&
                next.grantUntilMs > next.serverMs &&
                next.matchesLink(attempt) &&
                (attempt.link == null || link != null) &&
                (held == null || held.code == link?.code) &&
                next.audience.none { it.pending } &&
                (if (online) accepted.isNotEmpty() && attempt.friends.containsAll(accepted) else accepted == attempt.friends) &&
                login()?.token == login.token
        if (!asChosen) {
            end(uuid, login, LiveEnd.UNCONFIRMED)
            return ShareResult.UNCONFIRMED
        }
        val left = next.grantUntilMs - next.serverMs
        val until = minOf(attempt.untilMs, deps.clock.now() + left)
        uploader.reached()
        // A friend coming online later has no grant. Renew only the exact snapshot returned now.
        val chosen = attempt.copy(friends = accepted, pending = false, untilMs = until, waits = next.waits, replaces = null)
        val written = write(uuid) { if (it.share != attempt) it else it.copy(share = chosen) }
        accept(uuid, next, sentAt)
        seen(uuid).renewSentAt = sentAt
        val after = walk(uuid)
        return when {
            after?.zonesChanged == true || !Zones.usable(deps.zones()) -> {
                end(uuid, login, LiveEnd.ZONES)
                ShareResult.UNAVAILABLE
            }
            // Stop was pressed while the choice was out. Its own look may have been too early to mark it on the walk.
            stops != asked || holdsStop(uuid) || after?.live?.stop != false -> {
                fence(uuid, login.owner, null)
                deliver(uuid, login)
                ShareResult.UNAVAILABLE
            }
            // A choice that cannot be written down would be taken for an unanswered one later.
            !written || after.live.share != chosen -> {
                end(uuid, login, LiveEnd.UNCONFIRMED)
                ShareResult.UNCONFIRMED
            }
            else -> {
                seen(uuid).link = link
                ShareResult.SHARED
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A rename

    /**
     * A rename changes the walk's revision (`docs/app-api.md`, step 5): one of the walk being recorded waits its turn with the
     * batches, after any whose reply was lost, and the revision is read again before anything else is sent. [send] is the rename.
     * A batch in doubt that may not be sent (uploads switched off, a network the person does not allow) does not hold the name
     * back for ever: see [pastDoubt].
     */
    suspend fun renaming(
        uuid: String,
        send: suspend () -> Reply,
    ): Reply {
        // A walk that cannot be read may be a shared one: the rename is not sent, and reads as no connection.
        var reply = Reply(0)
        guarded {
            val first = deps.walks.walk(uuid)
            reply =
                if (first == null || !first.running || first.live?.secret == null) {
                    send()
                } else {
                    uploader.exclusive {
                        if (deps.walks.walk(uuid)?.maybeSentTo != null) uploader.sendHeld(uuid)
                        val now = walk(uuid)
                        if (now?.maybeSentTo != null) {
                            pastDoubt(now, send)
                        } else {
                            deps.walks.updateWalk(uuid) { it.copy(live = it.live?.copy(revision = null)) }
                            send()
                        }
                    }
                }
        }
        return reply
    }

    /**
     * The rename of a walk with a batch in doubt. While that batch may go, the name waits for it. While it may not: a shared walk
     * keeps the name waiting until its sharing has stopped; one that is not shared gets the name, and, once the server has taken
     * it, can never be shared again, since its batch can no longer be sent under the revision it names. A name that gets no
     * answer may have been taken: that is written down, and a later refused choice then settles it ([lostToRename]).
     */
    private suspend fun pastDoubt(
        walk: Walk,
        send: suspend () -> Reply,
    ): Reply {
        val mayGo = deps.settings().upload == UploadMode.LIVE && !deps.barred()
        if (mayGo) return Reply(0)
        if (walk.live?.share != null) return Reply(RENAME_WHILE_SHARED)
        // Written down before the name goes, so that a kill or a lost reply cannot forget it.
        if (!write(walk.uuid) { it.copy(renameUnsure = true) }) return Reply(0)
        val reply = send()
        when (reply.status) {
            200 -> write(walk.uuid) { LiveState(ended = it.ended) }
            // Refused: this name was not taken. What was unsure before stays so.
            in 400..499 -> write(walk.uuid) { it.copy(renameUnsure = walk.live?.renameUnsure == true) }
        }
        return reply
    }

    companion object {
        /**
         * Not a status of the server: [renaming] did not send the name, because a batch is in doubt that may not be sent while the
         * walk is shared. It goes once the sharing has stopped.
         */
        const val RENAME_WHILE_SHARED = -2

        /** A renewal this long after the last: with the service's beat of 5 s it goes every 15 to 20 s. */
        const val RENEW_MS = 15_000L

        /** The server's source lease. */
        const val LEASE_MS = 60_000L

        /** How long the server keeps a link without word from the phone. Who follows is told, and goes on with the same link. */
        const val WAIT_MS = 30 * 60_000L

        /** A count of viewers is shown this long. The section asks every [VIEWERS_EVERY_MS]. */
        const val VIEWERS_MS = 30_000L
        const val VIEWERS_EVERY_MS = 15_000L

        /** A choice holds this long (the server's grant). */
        const val EIGHT_HOURS_MS = 8 * 60 * 60_000L

        /** A point that has waited this long ends the sharing: friends would see an old place as live. */
        const val STALE_MS = 90_000L

        private const val DEFAULT_RETRY_AFTER_S = 60L

        /** The first pause after a refused Stop that nobody can see by any more, doubled each time up to the longest. */
        private const val STOP_BACKOFF_MS = 30_000L
        private const val STOP_BACKOFF_MAX_MS = 15 * 60_000L
        private const val STOP_BACKOFF_STEPS = 5
    }
}

/** The owner state of `GET trips/{uuid}/live`, read strictly: anything short of it is no state. */
internal data class OwnerState(
    val generation: String,
    val epoch: Long,
    val consentEpoch: Long,
    val version: String,
    val pulse: Long,
    val active: Boolean,
    val audience: List<SharedWith>,
    val serverMs: Long,
    val grantUntilMs: Long?,
    val sourceUntilMs: Long?,
    val publicMask: Int,
    val protectedLink: Boolean,
    val hasRoute: Boolean,
    /** The server keeps the link through a lost connection. An older one does not say. */
    val waits: Boolean,
    val preview: String?,
) {
    /** A changed mask, another route than chosen or missing password protection invalidates the choice. */
    fun matchesLink(share: LiveShare): Boolean =
        publicMask == share.mask && protectedLink == (share.link == LiveLinkAccess.PASSWORD) && hasRoute == share.route

    // The preview is an address of its own: it stays out of every description, as the code does.
    override fun toString(): String = "OwnerState(epoch=$epoch, mask=$publicMask)"

    companion object {
        private val previewFormat = Regex("[A-Za-z0-9]{24}")

        fun of(reply: Reply): OwnerState? {
            val body = reply.body ?: return null

            fun text(key: String) = (body.opt(key) as? String)?.takeIf { it.isNotEmpty() }

            fun number(
                from: JSONObject,
                key: String,
            ) = (from.opt(key) as? Number)?.toLong()
            val audience = body.optJSONArray("audience") ?: return null
            val ids = mutableSetOf<Int>()
            val people =
                (0 until audience.length()).map { at ->
                    val one = audience.optJSONObject(at) ?: return null
                    val pending =
                        when (one.opt("state")) {
                            "accepted" -> false
                            "pending" -> true
                            else -> return null
                        }
                    // Never truncate a larger id into a different, reviewed friendship.
                    val id = one.opt("id") as? Int ?: return null
                    if (id <= 0 || !ids.add(id)) return null
                    SharedWith(id, pending)
                }
            return OwnerState(
                generation = text("generation") ?: return null,
                epoch = number(body, "epoch") ?: return null,
                consentEpoch = number(body, "consent_epoch") ?: return null,
                version = text("version") ?: return null,
                pulse = number(body, "pulse") ?: return null,
                active = body.opt("active") as? Boolean ?: return null,
                audience = people,
                serverMs = number(body, "server_ms") ?: return null,
                grantUntilMs = number(body, "grant_until_ms"),
                sourceUntilMs = number(body, "source_until_ms"),
                publicMask = body.opt("public_mask") as? Int ?: return null,
                protectedLink = if (body.has("public_protected")) body.opt("public_protected") as? Boolean ?: return null else false,
                hasRoute = body.opt("public_has_route") as? Boolean ?: return null,
                waits = body.opt("public_waits") == true,
                preview = (body.opt("public_preview") as? String)?.takeIf(previewFormat::matches),
            )
        }
    }
}
