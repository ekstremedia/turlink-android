package no.turlink.app.recording

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import no.turlink.app.sync.Login
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.Reply
import no.turlink.app.sync.TripApi
import org.json.JSONArray
import org.json.JSONObject

/**
 * What [Library.refreshTrips] did. [status] is the answer's, or 0 for the network; [removed] is only what was taken away, and [cut] the
 * walks that were marked as cut, corrected or renamed (R44).
 */
data class Refreshed(
    val status: Int,
    val removed: List<String>,
    val cut: List<String> = emptyList(),
)

/** What [Library.cleanZone] did. */
data class Cleaned(
    /** Trips of the account that are done: looked at and with nothing left inside the zone, or gone meanwhile. */
    val trips: Int,
    /** Trips that had a stretch to delete. */
    val cleaned: Int,
    /** Why it stopped before the end, if it did: it can be run again. */
    val stopped: Stopped? = null,
    /** All the trips of the account; 0 when it stopped before they were known. */
    val total: Int = if (stopped == null) trips else 0,
) {
    enum class Stopped {
        RATE_LIMITED,
        SIGN_IN,
        FAILED,

        /** The zone was removed or resized meanwhile. */
        CHANGED,
    }
}

/**
 * What the device does with the walks it holds, besides recording and uploading them (the web's `library.ts`, `discards.ts`):
 *
 *  - the guest limit (decision 9): a guest keeps the last three finished trips and is warned before the fourth;
 *  - the first sign-in (decision 10): the guest's trips can be moved into the account, asked once for each account;
 *  - a discard or a delete of a saved trip: gone from the device at once, and the server told (a delete that is kept until it
 *    answers `204` or `404`: the upload sends it);
 *  - trips deleted elsewhere (decision 24, R24): the account's trip list says which went, and they leave the device with everything
 *    held for them, the originals included, **unless something of them was never sent**;
 *  - a zone added later (decision 21, R21): what is queued and not sent is cut from the queue, and what is on the server is deleted by `seq`
 *    ranges found from the server's own copy. The zone itself is never sent: the requests hold numbers only.
 *
 * It is given the same [WalkStore] and [UploadQueue] as the upload and **no `OriginalsStore`**: it never reads an original. Every
 * request is made with the token of the account asked about and only while that account is signed in.
 *
 * [exclusive] holds the upload off while a change runs (`Uploader.exclusive`); [settle] waits for the recorder to have written the
 * fix it was handed (`Recorder.idle`). Both are the screens' to give, so that a test needs neither.
 */
class Library(
    private val walks: WalkStore,
    private val queue: UploadQueue,
    private val api: TripApi,
    private val login: LoginSource,
    private val metres: Metres = Geodesy,
    private val exclusive: suspend (suspend () -> Any?) -> Any? = { it() },
    private val settle: suspend () -> Unit = {},
    /** [CutFollower.follow]: marks what the server's summary says was cut off a walk, corrected in it or renamed. */
    private val followCut: suspend (Walk, JSONObject?, suspend (original: Boolean) -> Reply?) -> Boolean = { _, _, _ -> false },
    /** Told every answer with the token it was asked with, so that a `401` reaches the login (`RecordingGraph.heard`). */
    private val heard: suspend (token: String, reply: Reply) -> Unit = { _, _ -> },
) {
    private suspend fun <T> held(work: suspend () -> T): T {
        @Suppress("UNCHECKED_CAST")
        return exclusive { work() } as T
    }

    private fun finished(walk: Walk) = !walk.running

    /** The guest's finished trips, the oldest first. */
    private suspend fun guestWalks(): List<Walk> = walks.walks(Owners.GUEST).filter(::finished).sortedBy { it.startedAtMs }

    // ------------------------------------------------------------------------------------------------------------------
    // The guest

    /** Whether the next recording needs the warning: three finished guest trips are on the device already. */
    suspend fun guestLimitReached(): Boolean = guestWalks().size >= GUEST_LIMIT

    /** "Continue and delete the oldest": leaves room for one more, which is to say two. */
    suspend fun makeRoomForGuest() {
        val trips = guestWalks()
        trips.take(maxOf(0, trips.size - (GUEST_LIMIT - 1))).forEach { walks.deleteWalk(it.uuid) }
    }

    /**
     * The guest's finished trips that [owner] is to be asked about, the oldest first (R10a): all but those it has said no to. A trip
     * recorded after an answer is a new question. One that is being deleted is none.
     *
     * Earlier versions noted only that the question had been asked, under another name (`adopt-asked`). That note says nothing of
     * which trips, so it is not read, and what it hid is asked about.
     */
    suspend fun adoptable(owner: Owner): List<String> {
        if (owner == Owners.GUEST) return emptyList()
        val declined = declined(owner)
        return movable().filter { it !in declined }
    }

    private suspend fun movable(): List<String> = guestWalks().filter { it.failed != UploadFailure.DISCARDED }.map { it.uuid }

    private suspend fun declined(owner: Owner): List<String> = walks.meta(owner, ADOPT_DECLINED).orEmpty().split(',')

    /**
     * The yes: moves those of [uuids], the trips that were asked about, that still are a guest's finished trips to the account; they go
     * up like any trip. Says how many. Only the owner changes: a guest's trip is never sent under another account's token by anything
     * but this (R10a).
     */
    suspend fun adopt(
        owner: Owner,
        uuids: List<String>,
    ): Int {
        val trips = movable().filter { it in uuids }
        walks.reassign(trips, owner)
        return trips.size
    }

    /** The no: this account is not asked about [uuids] again. Only trips that are still here are remembered, so the note stays short. */
    suspend fun declineAdopt(
        owner: Owner,
        uuids: List<String>,
    ) {
        val declined = declined(owner) + uuids
        walks.putMeta(owner, ADOPT_DECLINED, movable().filter { it in declined }.joinToString(","))
    }

    /**
     * When the newest of the guest's favourite routes that [owner] has been asked about was saved (R10a, R51), in milliseconds; null
     * when it was never asked. Unlike the trips' question it comes again for what is saved after.
     */
    suspend fun favouritesAskedUntil(owner: Owner): Long? = walks.meta(owner, FAVOURITES_ASKED)?.toLongOrNull()

    /** [owner] is not asked again about the favourites saved up to [untilMs]. An older answer moves nothing back. */
    suspend fun markFavouritesAsked(
        owner: Owner,
        untilMs: Long,
    ) {
        if (untilMs > (favouritesAskedUntil(owner) ?: Long.MIN_VALUE)) walks.putMeta(owner, FAVOURITES_ASKED, untilMs.toString())
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Discards

    /**
     * Throws a walk away (Discard, R13, or the trip menu's delete): gone from the device at once, with its originals and queue, and,
     * when the server may hold the trip (its `PUT` was sent, answered or not) and the person is signed in as its owner, a delete is
     * written down for the upload to send until the server answers. No round of the upload runs meanwhile.
     *
     * A round can hold this up for as long as a request may take. The wish is therefore on the disk before the wait
     * ([markDiscarded]), and the wait is not given up with the screen that asked. A process that ends first leaves the walk
     * to [finishDiscards].
     *
     * A running walk is not deleted here (it is the recorder's). Says whether anything was done.
     */
    suspend fun discard(
        uuid: String,
        signedInAs: Owner?,
    ): Boolean =
        withContext(NonCancellable) {
            markDiscarded(uuid)
            held {
                val walk = walks.walk(uuid) ?: return@held false
                if (walk.running) return@held false
                // The delete is written down and the walk goes in one step, read as it is now (the upload is held off).
                walks.discardWalk(uuid, signedInAs)
                true
            }
        }

    /** Writes down that the person deleted the finished walk [uuid]. Says whether it is here. */
    suspend fun markDiscarded(uuid: String): Boolean {
        if (walks.walk(uuid)?.running != false) return false
        return walks.updateWalk(uuid) { it.copy(failed = UploadFailure.DISCARDED) } != null
    }

    /** Does the deletes that an ended process left undone, and gives the walks that went. */
    suspend fun finishDiscards(): List<Walk> {
        if (walks.allWalks().none { it.failed == UploadFailure.DISCARDED }) return emptyList()
        return held {
            walks
                .allWalks()
                .filter { it.failed == UploadFailure.DISCARDED && !it.running }
                .onEach { walks.discardWalk(it.uuid, it.owner) }
        }
    }

    /**
     * Discard of the walk being recorded (the web's controller.ts: the marker first, then the walk, both with the upload held
     * off). [drop] is the recorder's own `discardWalk(signedInAs)` (the graph's `discardRecording` passes the signed-in owner), which writes the delete for the server and deletes the walk in one
     * step (`WalkStore.discardWalk`) and gives the walk's record, or null when there was none. Held off the upload, so that a round
     * that is sending the trip's `PUT` finishes first and the delete is decided on what the server may hold by then (the race that
     * left a trip on the account). Says whether there was a walk.
     */
    suspend fun discardRecording(drop: suspend () -> Walk?): Boolean = held { drop() != null }

    // ------------------------------------------------------------------------------------------------------------------
    // The trip list

    /**
     * Reads the account's trip list the way a second device follows it (`docs/app-api.md`, "My trips"): with the `server_time` of
     * the last first page as `since`, and trips this account deleted since come back as tombstones. Without a `since`, or when the
     * server says `full`, it pages through all of it and removes every synced trip that is not there. A walk being recorded, or
     * one the server was never told of, is never removed by this.
     *
     * A walk with fixes the server never got is never removed either (a deleted trip is no reason to lose walking): it is marked
     * `GONE`, stays with its originals and its GPX, and the screen says so. A walk the upload already marked `GONE` (its `404`) is
     * removed here once nothing of it is unsent, whether or not the list still names it.
     *
     * A walk whose ends were cut since, here or elsewhere, is marked so ([Cut]), and one that was corrected or renamed follows too.
     */
    suspend fun refreshTrips(owner: Owner): Refreshed {
        val since = walks.meta(owner, LAST_LIST)
        // A name given here while the list is on its way is newer than the list.
        val before = walks.walks(owner).associateBy { it.uuid }
        // The trips the list named, with the summaries it gave of them.
        val present = mutableMapOf<String, JSONObject>()
        val deleted = mutableSetOf<String>()
        var full = false
        var serverTime: String? = null
        var cursor: String? = null
        var page = 0
        while (true) {
            val reply = asking(owner) { api.list(it, if (page == 0) since else null, cursor) } ?: return Refreshed(0, emptyList())
            val body = reply.body
            if (reply.status != 200 || body == null) return Refreshed(reply.status, emptyList())
            if (page == 0) {
                full = body.optBoolean("full", false) || since == null
                serverTime = body.opt("server_time") as? String
                // `deleted` is the first page only.
                uuids(body.optJSONArray("deleted")).forEach(deleted::add)
            }
            trips(body.optJSONArray("trips")).forEach { (uuid, trip) -> present[uuid] = trip }
            cursor = (body.opt("next_cursor") as? String)?.takeIf { it.isNotEmpty() }
            page++
            if (cursor == null) break
        }

        // The list was read as one account: it says nothing of the walks of another, which the person may have switched to meanwhile.
        if (login.current()?.owner != owner) return Refreshed(0, emptyList())

        val removed = mutableListOf<String>()
        val cut = mutableListOf<String>()
        // A walk that could not be judged: the next list starts where this one did, so that it is named again.
        var unjudged = false
        for (walk in walks.walks(owner)) {
            if (walk.running) continue
            var summary = present[walk.uuid]
            var left = walk.created && full && summary == null && walk.uuid !in deleted
            if (left) {
                // A trip whose start is cut while the list is read moves in it and can be missed on every page: only a list left
                // it out, so the server is asked about the trip itself before anything of it goes.
                val reply = asking(owner) { api.summary(it, walk.uuid) }
                summary = reply?.takeIf { it.status == 200 }?.body?.optJSONObject("trip")
                left = reply?.status == NOT_FOUND
                if (!left && summary == null) unjudged = true
            }
            // One walk that cannot be judged must not stop the rest of the list.
            val asked = before[walk.uuid]
            if (summary != null && walk.created && asked != null) {
                runCatching { follow(asked, summary) }.onSuccess { if (it) cut += walk.uuid }.onFailure { unjudged = true }
            }
            val listedGone = left || (walk.created && walk.uuid in deleted)
            if (!listedGone && walk.failed == UploadFailure.GONE && summary != null) {
                // The list has it after all (the 404 was a restore, a mistake of a proxy): it is no longer gone, and goes up again.
                walks.updateWalk(walk.uuid) { it.copy(failed = null) }
                continue
            }
            if (!listedGone && walk.failed != UploadFailure.GONE) continue
            if (queue.length(walk.uuid) > walk.nextSeq) {
                // Unsent fixes: the walk stays, and GONE is what tells the screen and keeps the upload away from it.
                if (walk.failed != UploadFailure.GONE) walks.updateWalk(walk.uuid) { it.copy(failed = UploadFailure.GONE) }
                continue
            }
            walks.deleteWalk(walk.uuid)
            removed += walk.uuid
        }
        if (!unjudged) serverTime?.let { walks.putMeta(owner, LAST_LIST, it) }
        return Refreshed(200, removed, cut)
    }

    /**
     * Marks on [walk], as it was before the server was asked, what the server's [summary] says of it ([CutFollower.follow]); the line of
     * a corrected one is asked for as its owner. Says whether anything was marked, and throws when that cannot be told.
     */
    suspend fun follow(
        walk: Walk,
        summary: JSONObject?,
    ): Boolean =
        followCut(walk, summary) { original ->
            asking(walk.owner) { if (original) api.originalTrack(it, walk.uuid) else api.seqTrack(it, walk.uuid) }
        }

    private fun uuids(array: JSONArray?): List<String> = trips(array).map { it.first }

    private fun trips(array: JSONArray?): List<Pair<String, JSONObject>> =
        (0 until (array?.length() ?: 0)).mapNotNull { at ->
            (array?.opt(at) as? JSONObject)?.let { trip -> (trip.opt("uuid") as? String)?.let { it to trip } }
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Hidden zones

    /**
     * A hidden zone made or resized reaches what is queued and not yet sent, for every owner on the device (R21). The zone is saved
     * first, so that the fixes from now on are cut by it; the fix being written finishes, the upload is held off, and then the queue
     * is cut. Says the zone as stored (a new one has its id).
     */
    suspend fun saveZone(zone: Zone): Zone {
        val stored = walks.putZone(zone)
        settle()
        held { cutUnsent(stored) }
        return stored
    }

    /** Takes a zone away. What was cut stays cut: the queue and the server never get those points back. */
    suspend fun deleteZone(id: Long) = walks.deleteZone(id)

    /**
     * Each unsent entry (from the walk's `nextSeq` on, or from where the server may hold points, whichever is later) that lies
     * inside the cut circle is taken out of the queue, and the first entry kept after a removed run begins a new segment, so the
     * server learns a break and nothing else. The originals stay: the person's own line and export are the whole walk. What was sent
     * already is [cleanZone]'s. The caller holds the upload off ([saveZone] does). Says how many entries went.
     */
    suspend fun cutUnsent(zone: Zone): Int {
        if (Zones.checkedCircle(zone) == null) return 0
        var removed = 0
        for (walk in walks.allWalks()) {
            if (walk.endSent) continue
            val from = maxOf(walk.nextSeq, walk.maybeSentTo ?: 0)
            removed += queue.cut(walk.uuid, from) { Zones.insideCut(zone, it.fix.place, metres) }
        }
        return removed
    }

    /**
     * "Remove from uploaded trips" (R21): finds, for every trip of the account, the points inside the zone's cut circle from the
     * server's own copy (a trip recorded on another device has no originals here) and deletes those stretches by `seq`. The zone
     * never leaves the device; the requests hold numbers.
     *
     * A trip that was corrected on the web still has what was taken out of it, for Undo: it is read with that. A `429` is waited out
     * ([Cleaning]), without holding the upload off. It stops at anything else that is refused, and when the zone is not on the device
     * any more as it was: nothing is deleted then that the person no longer asks for. [told] hears of each trip that is done, with the
     * number there are.
     */
    suspend fun cleanZone(
        owner: Owner,
        zone: Zone,
        told: (looked: Int, total: Int) -> Unit = { _, _ -> },
    ): Cleaned {
        if (Zones.checkedCircle(zone) == null) return Cleaned(0, 0, Cleaned.Stopped.FAILED)
        val server = Cleaning(owner, zone)
        // Each trip with whether it has been corrected.
        val listed = linkedMapOf<String, Boolean>()
        var cursor: String? = null
        do {
            val reply = server.read { api.list(it, null, cursor) }
            val body = reply?.body
            if (reply?.status != 200 || body == null) return Cleaned(0, 0, server.stoppedBy(reply))
            trips(body.optJSONArray("trips")).forEach { (uuid, trip) -> listed[uuid] = corrected(trip) }
            cursor = (body.opt("next_cursor") as? String)?.takeIf { it.isNotEmpty() }
        } while (cursor != null)

        var looked = 0
        var cleaned = 0
        told(0, listed.size)
        for ((uuid, corrected) in listed) {
            val done = server.clean(uuid, corrected)
            if (done.stopped != null) return Cleaned(looked, cleaned, done.stopped, listed.size)
            if (done.cut) cleaned++
            told(++looked, listed.size)
        }
        return Cleaned(looked, cleaned, null)
    }

    private class CleanedTrip(
        val cut: Boolean = false,
        val stopped: Cleaned.Stopped? = null,
    )

    /** Whether the server says of [trip] that it was corrected: an `edit_version` is there only then. */
    private fun corrected(trip: JSONObject?): Boolean = trip != null && !trip.isNull("edit_version")

    /**
     * One clean and its requests, which can be more than the server takes in a minute. A `429` is waited out as long as it says and
     * the same request made again. After the first one the reads come one a second, so that a walk that is sent meanwhile has room.
     * After [WAITS] waits in a row with no other answer the `429` is the answer.
     */
    private inner class Cleaning(
        private val owner: Owner,
        private val zone: Zone,
    ) {
        private var slow = false

        suspend fun clean(
            uuid: String,
            corrected: Boolean,
        ): CleanedTrip {
            var read = read { if (corrected) api.storedTrack(it, uuid) else api.seqTrack(it, uuid) }
            // The first correction can come after the list was read.
            if (!corrected && read?.status == 200 && corrected(read.body?.optJSONObject("trip"))) read = read { api.storedTrack(it, uuid) }
            // Gone since the list was read, and all that was in the zone with it.
            if (read?.status == NOT_FOUND) return CleanedTrip()
            if (read?.status != 200) return CleanedTrip(stopped = stoppedBy(read))
            val ranges =
                trackOf(read.body)?.let { Zones.stretchesInside(it, zone, metres) } ?: return CleanedTrip(stopped = Cleaned.Stopped.FAILED)
            for (chunk in ranges.chunked(RANGES_PER_REQUEST)) {
                val text = chunk.joinToString(",") { "${it.from}-${it.to}" }
                val reply = ask { api.deletePoints(it, uuid, text) }
                if (reply?.status == NOT_FOUND) return CleanedTrip()
                if (reply?.status != 200) return CleanedTrip(stopped = stoppedBy(reply))
            }
            return CleanedTrip(cut = ranges.isNotEmpty())
        }

        suspend fun read(request: suspend (token: String) -> Reply): Reply? {
            if (slow) delay(READ_EVERY_MS)
            return ask(request)
        }

        private suspend fun ask(request: suspend (token: String) -> Reply): Reply? {
            repeat(WAITS) {
                val reply = once(request)
                if (reply?.status != TOO_MANY) return reply
                slow = true
                delay((reply.retryAfterS ?: DEFAULT_RETRY_AFTER_S).coerceAtLeast(1) * 1000)
            }
            return once(request)
        }

        /** Null when it was not made: the account or the zone is not the one any more that the clean was asked for. */
        private suspend fun once(request: suspend (token: String) -> Reply): Reply? = if (stands()) asking(owner, request) else null

        /** Whether the zone is on the device as it was when the clean began. A name is no part of what it hides. */
        private suspend fun stands(): Boolean = walks.zones().any { it.copy(name = null) == zone.copy(name = null) }

        suspend fun stoppedBy(reply: Reply?): Cleaned.Stopped =
            when {
                reply?.status == TOO_MANY -> Cleaned.Stopped.RATE_LIMITED
                reply == null && !stands() -> Cleaned.Stopped.CHANGED
                reply == null || reply.status == 401 -> Cleaned.Stopped.SIGN_IN
                else -> Cleaned.Stopped.FAILED
            }
    }

    /**
     * The server's `seq` track, read strictly (as `AccountJson` reads the account's): a JSON null, a text or a number out of range in
     * an element is a track that cannot be trusted, and the answer is null (`Cleaned.Stopped.FAILED`), never an exception. Android's
     * `getInt` and `getDouble` turn a null into 0 on a phone and throw on the JVM, and a 0 would read as a place and a number.
     */
    private fun trackOf(body: JSONObject?): Zones.SeqTrack? {
        val track = body?.optJSONObject("track") ?: return null

        fun numbers(key: String): List<Number>? {
            val array = track.optJSONArray(key) ?: return null
            return (0 until array.length()).map { array.opt(it) as? Number ?: return null }
        }

        // A position in the queue: a whole number from 0 up (org.json reads 3 as an Int, 3000000000 as a Long and 3.5 as a Double).
        fun wholeNumber(value: Number): Int? {
            val whole =
                when (value) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> return null
                }
            return whole.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
        }

        val seq = (numbers("seq") ?: return null).map { wholeNumber(it) ?: return null }
        val lat = (numbers("lat") ?: return null).map { it.toDouble().takeIf { value -> value in -90.0..90.0 } ?: return null }
        val lon = (numbers("lon") ?: return null).map { it.toDouble().takeIf { value -> value in -180.0..180.0 } ?: return null }
        if (seq.size != lat.size || seq.size != lon.size) return null
        return Zones.SeqTrack(seq, lat, lon)
    }

    /** A request with [owner]'s token, only while [owner] is signed in: null says it was not made. */
    private suspend fun asking(
        owner: Owner,
        request: suspend (token: String) -> Reply,
    ): Reply? {
        val current: Login = login.current()?.takeIf { it.owner == owner } ?: return null
        return request(current.token).also { heard(current.token, it) }
    }

    companion object {
        private const val NOT_FOUND = 404
        private const val TOO_MANY = 429

        /** The waits in a row, with nothing but a `429` after each, that a clean goes through before it stops. */
        private const val WAITS = 5
        private const val READ_EVERY_MS = 1_000L

        /** For a `429` that does not say how long. */
        private const val DEFAULT_RETRY_AFTER_S = 60L

        /** A guest keeps this many finished trips on the device (decision 9). */
        const val GUEST_LIMIT = 3

        /** Pairs of `seq` a `DELETE .../points?ranges=` takes at most. */
        const val RANGES_PER_REQUEST = 100

        /** The owner's meta keys. */
        const val ADOPT_DECLINED = "adopt-declined"
        const val FAVOURITES_ASKED = "favourites-asked"

        /**
         * The `server_time` of the last list that was read whole. Earlier versions kept it as `lastSync` and passed over corrections and
         * names: without that mark the whole list is read once more, and what was changed meanwhile is caught up with.
         */
        const val LAST_LIST = "lastList"
    }
}
