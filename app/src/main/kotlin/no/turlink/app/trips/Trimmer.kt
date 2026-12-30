package no.turlink.app.trips

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Walk
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject

/** The server's track of a trip as the trimmer takes it. Made once, off the main thread: it can be 20,000 fixes. */
class TrimSubject(
    val fixes: List<TrimFix>,
    /** The number the server knows each fix by: what names a cut. */
    val seq: List<Int>,
    /** The summary as the server sent it, which this device's copy follows. */
    val summary: JSONObject,
) {
    val last: Int = fixes.lastIndex
    val axis: TrimAxis = TrimAxis.of(fixes)
    val profile: TrimProfile = TrimProfile.of(fixes, axis)
    val measures: TrimTrack = TrimTrack(fixes)

    companion object {
        /** Null for what is not the account's own ended trip with a whole track. */
        fun of(reply: Reply): TrimSubject? {
            val body = reply.body?.takeIf { reply.status == OK } ?: return null
            val trip = TripsJson.trip(body)?.takeIf { it.access == "owner" && it.endedAtMs != null } ?: return null
            val track = body.optJSONObject("track") ?: return null
            val size = trip.track.lat.size
            val seq = whole(track.opt("seq"), size) ?: return null
            val t = whole(track.opt("t"), size) ?: return null
            if (size < 2) return null
            val speed = track.optJSONArray("speed")
            val breaks = trip.track.starts.toSet()
            val fixes =
                List(size) { i ->
                    TrimFix(
                        trip.track.lat[i],
                        trip.track.lon[i],
                        trip.track.ele.getOrNull(i),
                        t[i],
                        (speed?.opt(i) as? Number)?.toDouble()?.takeIf { it.isFinite() },
                        i in breaks,
                    )
                }
            return TrimSubject(fixes, seq.map { it.toInt() }, body.getJSONObject("trip"))
        }

        private fun whole(
            array: Any?,
            size: Int,
        ): List<Long>? {
            if (array !is JSONArray || array.length() != size) return null
            return List(size) { (array.opt(it) as? Number)?.toLong() ?: return null }
        }
    }
}

/** What the last Save came to when it did not cut: an answer that changed nothing, or no answer, so that the trip may be cut. */
enum class TrimProblem { REFUSED, UNKNOWN }

/** "Trim turen" of one trip, as the screen shows it. */
data class Trimming(
    val uuid: String,
    /** Null while the server's track is read: the review is still what is shown. */
    val subject: TrimSubject? = null,
    val ends: TrimEnds = TrimEnds(),
    /** The numbers, and the ends they are of: while a handle is dragged they can be a moment behind it. */
    val measured: Pair<TrimEnds, TrimMeasure>? = null,
    /** The question before the cut is open. */
    val asking: Boolean = false,
    /** The device holds the walk: the question says that the whole recording stays here. */
    val keptHere: Boolean = false,
    val busy: Boolean = false,
    val problem: TrimProblem? = null,
) {
    /** What the ends lose, only when it is of the ends as they are now: a cut that cannot be told of cannot be saved. */
    val losses: TrimMeasure? get() = measured?.takeIf { it.first == ends }?.second

    val maySave: Boolean get() = !busy && ends.cut && losses != null && problem != TrimProblem.UNKNOWN
}

/** What became of a cut, for a line on the map. */
enum class TrimSaid { NOT_OPENED, SAVED, REFUSED, UNKNOWN }

/** The trimmer's world. */
interface TrimDeps {
    /** The login on this device, or null for a guest. */
    suspend fun login(): Login?

    /** `GET trips/{uuid}?fields=seq,speed`. */
    suspend fun track(
        token: String,
        uuid: String,
    ): Reply

    /** `POST trips/{uuid}/trim`: null for an end that is left. */
    suspend fun trim(
        token: String,
        uuid: String,
        fromSeq: Int?,
        toSeq: Int?,
    ): Reply

    /** This device's copy of the trip, or null. */
    suspend fun walk(uuid: String): Walk?

    /** Brings that copy, read before the server was asked, in step with the server's summary; says whether it marked anything. */
    suspend fun follow(
        walk: Walk,
        summary: JSONObject?,
    ): Boolean

    /** The trip has other ends now: whatever shows it reads it again. */
    suspend fun changed(uuid: String)

    /** The account's list of trips is read, which tells this device what was cut. */
    suspend fun lookAgain()
}

/**
 * "Trim turen" (map-screen R44): the server's track of a finished trip, its two ends, and Save. The server alone cuts. This device's copy
 * is not told what was asked; it follows the server's summary, whichever answer brings it. A port of the web's `TrimPanel.vue` and
 * `trim-save.ts`. Everything here is the main thread's, but for the counting, which is [compute]'s.
 */
class Trimmer(
    private val deps: TrimDeps,
    private val scope: CoroutineScope,
    private val say: (TrimSaid) -> Unit,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) {
    private val mutable = MutableStateFlow<Trimming?>(null)
    val state: StateFlow<Trimming?> = mutable.asStateFlow()

    /** Moves when another account has the screen: what was asked for the one before says and marks nothing. */
    private var epoch = 0

    /** Moves with each opening and leaving: an answer to the one before is not shown in the next. */
    private var opening = 0
    private var counting: Job? = null

    /** The numbers of the cut that was last asked for. */
    private var sent: Pair<Int?, Int?>? = null

    /** Reads the trip's track and shows the trimmer; with [suggest] the end has the suggestion taken, where there is one. */
    fun open(
        uuid: String,
        suggest: Boolean = false,
    ) {
        if (mutable.value?.uuid == uuid) return
        close()
        val mine = ++opening
        mutable.value = Trimming(uuid)
        scope.launch {
            val session = epoch
            val login = deps.login()
            val walk = login?.let { held(it, uuid) }
            val subject = login?.let { read(it, uuid) }
            if (mine != opening) return@launch
            if (subject == null) {
                mutable.value = null
                say(TrimSaid.NOT_OPENED)
                return@launch
            }
            // A cut made elsewhere reaches this device's copy before another is made on top of it.
            val followed = walk != null && quietly { deps.follow(walk, subject.summary) } == true
            if (session != epoch) return@launch
            if (followed) deps.changed(uuid)
            val to = if (suggest) withContext(compute) { subject.measures.suggest().to } else null
            if (mine != opening) return@launch
            val ends = if (to == null) TrimEnds() else TrimEnds().moved(TrimEnds.End.TO, to, subject.last)
            mutable.value = Trimming(uuid, subject, ends, keptHere = walk != null)
            count()
        }
    }

    /**
     * This device's copy, read before the server is asked: what it says is compared with that ([TrimDeps.follow]). One that cannot be
     * read (the storage is full) is not in the way of looking: a cut reads it again, and is refused then.
     */
    private suspend fun held(
        login: Login,
        uuid: String,
    ): Walk? = quietly { deps.walk(uuid) }?.takeIf { it.owner == login.owner }

    private suspend fun read(
        login: Login,
        uuid: String,
    ): TrimSubject? = quietly { deps.track(login.token, uuid) }?.let { withContext(compute) { TrimSubject.of(it) } }

    /** The handle of [end] goes to the fix [index], or as near as it may. */
    fun move(
        end: TrimEnds.End,
        index: Int,
    ) {
        val now = mutable.value ?: return
        val subject = now.subject ?: return
        if (now.busy) return
        val ends = now.ends.moved(end, index, subject.last)
        if (ends == now.ends) return
        mutable.value = now.copy(ends = ends, problem = now.problem.takeIf { it == TrimProblem.UNKNOWN })
        count()
    }

    /** Counts the numbers of the ends as they are, one count at a time: a drag gives many ends, and the latest is what is counted next. */
    private fun count() {
        if (counting?.isActive == true) return
        counting =
            scope.launch {
                while (true) {
                    val now = mutable.value ?: break
                    val subject = now.subject ?: break
                    val ends = now.ends
                    if (now.measured?.first == ends) break
                    val measure =
                        withContext(compute) {
                            subject.measures.measure(
                                ends.at(TrimEnds.End.FROM, subject.last),
                                ends.at(TrimEnds.End.TO, subject.last),
                            )
                        } ?: break
                    mutable.update { if (it?.subject === subject) it.copy(measured = ends to measure) else it }
                }
            }
    }

    /** "Lagre": the question what goes, first. */
    fun ask(open: Boolean) = mutable.update { if (it != null && (!open || it.maySave)) it.copy(asking = open) else it }

    /** The answer was yes: the server is asked to cut. */
    fun save() {
        val now = mutable.value ?: return
        val subject = now.subject ?: return
        if (!now.maySave) return
        mutable.value = now.copy(asking = false, busy = true, problem = null)
        val cut = now.ends.from?.let(subject.seq::get) to now.ends.to?.let(subject.seq::get)
        sent = cut
        val mine = opening
        val session = epoch
        scope.launch {
            // What fails before the request (the device's storage) has cut nothing.
            val outcome = quietly { cut(now.uuid, cut, session) } ?: TrimSaid.REFUSED
            if (session != epoch) return@launch
            if (outcome == TrimSaid.SAVED) return@launch done(now.uuid, mine)
            if (mine != opening) {
                // Left while the server was asked.
                say(outcome)
                if (outcome == TrimSaid.UNKNOWN) lookAgain(now.uuid)
                return@launch
            }
            val problem = if (outcome == TrimSaid.UNKNOWN) TrimProblem.UNKNOWN else TrimProblem.REFUSED
            mutable.update { it?.copy(busy = false, problem = problem) }
        }
    }

    private suspend fun cut(
        uuid: String,
        ends: Pair<Int?, Int?>,
        session: Int,
    ): TrimSaid {
        val login = deps.login() ?: return TrimSaid.REFUSED
        val walk = deps.walk(uuid)
        // A walk with points still to send is not cut: the queue would not know of it.
        if (session != epoch || walk != null && (walk.owner != login.owner || walk.running || !walk.endSent)) return TrimSaid.REFUSED
        val reply = quietly { deps.trim(login.token, uuid, ends.first, ends.second) } ?: return TrimSaid.UNKNOWN
        return when (reply.status) {
            OK -> {
                // Should the mark not be written, the next list of trips brings it: the cut moved the trip's `updated_at`.
                if (walk != null) quietly { deps.follow(walk, reply.body?.optJSONObject("trip")) }
                TrimSaid.SAVED
            }
            in REFUSALS -> TrimSaid.REFUSED
            else -> TrimSaid.UNKNOWN
        }
    }

    /** The trip is cut: the review reads it again and comes back. */
    private suspend fun done(
        uuid: String,
        mine: Int,
    ) {
        // Nothing is in doubt any more, so leaving asks nothing again.
        mutable.update { if (mine == opening) it?.copy(problem = null) else it }
        say(TrimSaid.SAVED)
        deps.changed(uuid)
        if (mine == opening) leave()
    }

    /** After a lost answer: the server's track says whether the cut was made. */
    fun retry() {
        val now = mutable.value?.takeIf { it.problem == TrimProblem.UNKNOWN && !it.busy } ?: return
        val asked = sent ?: return
        mutable.value = now.copy(busy = true)
        val mine = opening
        val session = epoch
        scope.launch {
            val login = deps.login()
            val walk = login?.let { held(it, now.uuid) }
            val subject = login?.let { read(it, now.uuid) }
            if (session != epoch) return@launch
            if (subject == null) {
                if (mine == opening) mutable.update { it?.copy(busy = false) }
                return@launch
            }
            if (walk != null) quietly { deps.follow(walk, subject.summary) }
            if (session != epoch) return@launch
            if (isCut(asked, subject.seq)) return@launch done(now.uuid, mine)
            // Not cut: the person may save again.
            if (mine == opening) mutable.update { it?.copy(busy = false, problem = TrimProblem.REFUSED) }
        }
    }

    /** Whether nothing outside the two ends is left on the server. */
    private fun isCut(
        ends: Pair<Int?, Int?>,
        seq: List<Int>,
    ) = (ends.first?.let { seq.first() >= it } ?: true) && (ends.second?.let { seq.last() <= it } ?: true)

    /** Cancel and Back: nothing is cut, and the review is back. While the server is asked there is nothing to cancel. */
    fun cancel() {
        if (mutable.value?.busy != true) close()
    }

    /** The review is closed, whatever goes on: a cut that is on its way goes on, and is told of when it comes. */
    fun close() {
        val left = mutable.value ?: return
        leave()
        // Left with no answer to a cut.
        if (left.problem == TrimProblem.UNKNOWN) scope.launch { lookAgain(left.uuid) }
    }

    private fun leave() {
        opening++
        mutable.value = null
    }

    /** Another account, or none: nothing of the one before is shown, said or marked. */
    fun drop() {
        epoch++
        leave()
    }

    /** After a cut with no answer: the list of trips tells this device whether it was made, and the trip is read again. */
    private suspend fun lookAgain(uuid: String) {
        val session = epoch
        quietly { deps.lookAgain() }
        if (session == epoch) deps.changed(uuid)
    }

    private suspend fun <T> quietly(work: suspend () -> T): T? =
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private companion object {
        val REFUSALS = 400..499
    }
}

private const val OK = 200
