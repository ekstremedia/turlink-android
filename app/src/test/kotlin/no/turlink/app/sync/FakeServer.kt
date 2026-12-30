package no.turlink.app.sync

import no.turlink.app.recording.Fix
import no.turlink.app.recording.Owner
import no.turlink.app.serverAnswer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** The login of a test that changes on the way: the one [now], and with none the account whose login [ended] by itself. */
fun loginOf(
    now: () -> Login?,
    ended: () -> Owner?,
) = object : LoginSource {
    override suspend fun current() = now()

    override suspend fun ended() = ended()
}

/**
 * A stand-in for the trip routes of `docs/app-api.md` that behaves as the server does where it matters to the upload: a trip has a
 * `next_seq`, a batch below it is ignored, a batch past it is a `409` that names it, a repeated `PUT` answers it, and a deleted
 * trip is a `404`. A test makes it fail on purpose with [fail] (a reply for the next call of an operation) or [loseReply] (the
 * request is applied and the answer never arrives, the case of a lost reply).
 *
 * It is also the owner's side of live sharing ("Live sharing and activity from the app"), as far as the app can tell: a trip holds
 * its secret and a revision that moves with every change of its points, a sharing has an `epoch`, a `version`, a `pulse`, an
 * audience and a 60 s lease measured on [now].
 */
class FakeServer :
    TripApi,
    LiveOwnerApi {
    /** The server's side of one trip's sharing. */
    class Sharing {
        var secret: String? = null
        var generation = "gen-1"
        var revision = 1
        var epoch = 0L
        var consentEpoch = 0L
        var version = 1
        var pulse = 0L

        /** Friendship id to "accepted" or "pending". */
        val audience = linkedMapOf<Int, String>()
        var publicMask = 0
        var protectedLink = false
        var route: String? = null
        var waits = false
        var preview: String? = null
        var viewers: Int? = null
        val visible get() = audience.isNotEmpty() || publicMask != 0
        var grantUntilMs = 0L
        var sourceUntilMs = 0L

        /**
         * The server's `recorder_next`: how far the walk's own recorder is known to have written. A batch with a wrong or missing
         * secret or revision leaves it behind for good, and then nothing can be confirmed or renewed.
         */
        var recorderNext = 0

        /** The server's `verified_next_seq`: how far the display goes. Null when a batch without its epoch suspended it. */
        var verifiedNext: Int? = null

        /** How often a batch carried the `live_epoch` of the standing consent and was shown. */
        var publications = 0
    }

    class Trip(
        val uuid: String,
        var startedAtMs: Long,
        var nextSeq: Int = 0,
        val points: MutableList<Pair<Int, Fix>> = mutableListOf(),
        var endedAtMs: Long? = null,
        var name: String? = null,
        var lang: String? = null,
        var typedName: String? = null,
        /** The seqs that said `new_segment`. */
        val breaks: MutableList<Int> = mutableListOf(),
        val sharing: Sharing = Sharing(),
        var uploadEpoch: Long = 0,
    )

    /** One request the server got. */
    data class Call(
        val op: String,
        val token: String,
        val uuid: String?,
        /** The seqs of a batch, the ranges of a delete, the end's time. */
        val detail: String = "",
        /** The sharing fields it carried: a [LivePut], a [LiveBatch] or null. */
        val live: Any? = null,
    )

    private companion object {
        const val LEASE_MS = 60_000L
    }

    val trips = linkedMapOf<String, Trip>()

    /** Written by the requests' threads while a test reads it, as [listQueries] is. */
    val calls: MutableList<Call> = CopyOnWriteArrayList()
    val deleted = mutableSetOf<String>()
    private val forced = mutableMapOf<String, ArrayDeque<Reply>>()
    private val lost = mutableMapOf<String, Int>()

    /** Runs before each call: a test's hook (the account changes while a request is on its way). */
    var onCall: (Call) -> Unit = {}

    /** The time the caller sent when asking to fence a batch. */
    var fenceTime: Long? = null

    /**
     * The most points of a batch that the connection carries before the request is cut off. A larger one gets no answer: with
     * [storesUnanswered] it had arrived all the same, and otherwise it had not.
     */
    var carries = Int.MAX_VALUE
    var storesUnanswered = false

    /** The server's name for a trip once it ends (the web names it from where it was). */
    var serverName = "Tur ved Nordmarka"

    /** The next [times] calls of [op] are answered with [reply] and nothing happens on the server. */
    fun fail(
        op: String,
        reply: Reply,
        times: Int = 1,
    ) {
        repeat(times) { forced.getOrPut(op) { ArrayDeque() }.addLast(reply) }
    }

    /** The failures asked for and not yet used are dropped: the network is back. */
    fun clearFailures() = forced.clear()

    /** The next call of [op] is applied on the server and the answer is lost on the way back. */
    fun loseReply(
        op: String,
        times: Int = 1,
    ) {
        lost[op] = (lost[op] ?: 0) + times
    }

    /** The trip is gone on the server (deleted elsewhere): every call about it answers `404`, and a `PUT` too. */
    fun delete(uuid: String) {
        trips.remove(uuid)
        deleted += uuid
    }

    fun callsOf(op: String) = calls.filter { it.op == op }

    private fun intercept(
        op: String,
        token: String,
        uuid: String?,
        detail: String = "",
        live: Any? = null,
    ): Reply? {
        val call = Call(op, token, uuid, detail, live)
        calls += call
        onCall(call)
        return forced[op]?.removeFirstOrNull()
    }

    private fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (key, value) -> put(key, value) } }

    private fun tripBody(trip: Trip) =
        json("trip" to json("uuid" to trip.uuid, "next_seq" to trip.nextSeq, "name" to trip.name, "ended_at_ms" to trip.endedAtMs))

    private fun answer(
        op: String,
        reply: Reply,
    ): Reply {
        val remaining = lost[op] ?: 0
        if (remaining > 0) {
            lost[op] = remaining - 1
            return Reply(0)
        }
        return reply
    }

    override suspend fun put(
        token: String,
        uuid: String,
        startedAtMs: Long,
        utcOffsetS: Int,
        live: LivePut?,
        fenceUpload: Boolean,
    ): Reply {
        intercept("put", token, uuid, live = live)?.let { return it }
        if (uuid in deleted) return Reply(404, json("message" to "api.error.not_found"))
        val existing = trips[uuid]
        val trip = existing ?: Trip(uuid, startedAtMs).also { trips[uuid] = it }
        // The secret binds only when the trip is made.
        if (existing == null) trip.sharing.secret = live?.secret
        val body = tripBody(trip)
        if (fenceUpload) {
            fenceTime = startedAtMs
            trip.uploadEpoch++
            body.put("upload_epoch", trip.uploadEpoch)
        }
        if (live != null) body.put("revision", revision(trip)).put("generation", trip.sharing.generation)
        return answer("put", Reply(if (existing == null) 201 else 200, body))
    }

    override suspend fun points(
        token: String,
        uuid: String,
        points: List<NumberedPoint>,
        live: LiveBatch?,
        uploadEpoch: Long,
    ): Reply {
        intercept("points", token, uuid, points.joinToString(",") { it.seq.toString() }, live)?.let { return it }
        val cutOff = points.size > carries
        if (cutOff && !storesUnanswered) return Reply(0)
        if (uuid in deleted) return Reply(404, json("message" to "api.error.not_found"))
        val trip = trips[uuid] ?: return Reply(404, json("message" to "api.error.not_found"))
        if (uploadEpoch != trip.uploadEpoch) {
            return Reply(409, serverAnswer("upload-conflict").put("next_seq", trip.nextSeq).put("upload_epoch", trip.uploadEpoch))
        }
        if (points.isNotEmpty() && points.first().seq > trip.nextSeq) {
            return Reply(409, json("message" to "api.error.trip_seq_gap", "next_seq" to trip.nextSeq))
        }
        // A number below `next_seq` is ignored: a batch sent twice is harmless.
        val fresh = points.filter { it.seq >= trip.nextSeq }
        val old = trip.nextSeq
        val named = revision(trip)
        fresh.forEach {
            trip.points += it.seq to it.entry.fix
            if (it.entry.newSegment) trip.breaks += it.seq
            trip.nextSeq = it.seq + 1
        }
        if (fresh.isNotEmpty()) {
            appended(trip, old, named, live)
            trip.sharing.revision++
        }
        val body = json("next_seq" to trip.nextSeq)
        if (live != null) body.put("revision", revision(trip))
        return if (cutOff) Reply(0) else answer("points", Reply(200, body))
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Live sharing

    /** The server's clock: the leases are measured on it. */
    var now: () -> Long = { 1_000_000L }

    /** Friendships a confirmation answers as still pending, so that nothing is as chosen. */
    val notAccepted = mutableSetOf<Int>()

    /** An ONLINE choice snapshots these ids once. */
    val online = mutableSetOf<Int>()

    /** False for a server from before a link could wait for the phone. */
    var knowsWaiting = true
    private var previews = 0

    /** Mutate a successful answer to test the recorder's checks. */
    var changeConfirmation: (JSONObject) -> Unit = {}

    fun revision(trip: Trip) = "r${trip.sharing.revision}"

    private fun leaseOf(sharing: Sharing) = if (sharing.waits) 30 * 60_000L else LEASE_MS

    private fun leases(sharing: Sharing) = sharing.sourceUntilMs > now() && sharing.grantUntilMs > now()

    private fun Trip.shown() = sharing.verifiedNext == nextSeq

    private fun active(trip: Trip) = trip.sharing.visible && leases(trip.sharing) && trip.shown()

    /**
     * `live_projection.rs`, `appended`: only a batch of the walk's own recorder under the current revision moves `recorder_next`;
     * it is shown only with the standing consent's epoch while a lease stands, which it never extends; one without suspends the
     * display.
     */
    private fun appended(
        trip: Trip,
        old: Int,
        revision: String,
        live: LiveBatch?,
    ) {
        val sharing = trip.sharing
        if (sharing.secret == null || sharing.recorderNext != old) return
        val proves = live != null && live.secret == sharing.secret && live.revision == revision
        if (proves) sharing.recorderNext = trip.nextSeq
        val standing = sharing.verifiedNext == old && leases(sharing)
        val epoch = live?.epoch
        if (proves && standing && epoch != null && epoch in sharing.consentEpoch..sharing.epoch) {
            sharing.publications++
            sharing.verifiedNext = trip.nextSeq
        } else if (standing) {
            sharing.verifiedNext = null
        }
    }

    private fun state(trip: Trip): JSONObject {
        val sharing = trip.sharing
        return json(
            "generation" to sharing.generation,
            "epoch" to sharing.epoch,
            "consent_epoch" to sharing.consentEpoch,
            "version" to "v${sharing.version}",
            "pulse" to sharing.pulse,
            "active" to active(trip),
            "public_mask" to sharing.publicMask,
            "public_protected" to sharing.protectedLink,
            "public_has_route" to (sharing.route != null),
            "public_waits" to sharing.waits.takeIf { knowsWaiting },
            "public_preview" to sharing.preview,
            "audience" to JSONArray(sharing.audience.map { json("id" to it.key, "state" to it.value) }),
            "server_ms" to now(),
            "grant_until_ms" to sharing.grantUntilMs.takeIf { sharing.visible },
            "source_until_ms" to sharing.sourceUntilMs.takeIf { sharing.visible },
        )
    }

    private fun conflict() = Reply(412, json("message" to "api.error.live_conflict"))

    private fun missing() = Reply(404, json("message" to "api.error.not_found"))

    override suspend fun liveState(
        token: String,
        uuid: String,
    ): Reply {
        intercept("liveState", token, uuid)?.let { return it }
        val trip = trips[uuid] ?: return missing()
        if (trip.endedAtMs != null) return conflict()
        return answer("liveState", Reply(200, state(trip).put("public_viewers", trip.sharing.viewers)))
    }

    private fun proves(
        trip: Trip,
        proof: ShareProof,
    ) = proof.secret == trip.sharing.secret &&
        trip.sharing.recorderNext == trip.nextSeq &&
        proof.generation == trip.sharing.generation &&
        proof.revision == revision(trip) &&
        proof.nextSeq == trip.nextSeq &&
        proof.epoch == trip.sharing.epoch &&
        proof.version == "v${trip.sharing.version}"

    override suspend fun liveConfirm(
        token: String,
        uuid: String,
        proof: ShareProof,
        choice: LiveChoice,
        eligible: String,
        confirmation: String,
    ): Reply {
        val detail =
            when (choice) {
                is LiveChoice.Friends -> "${choice.mode.name.lowercase()}:${choice.ids.joinToString(",")}:$eligible"
                is LiveChoice.Link -> "link:$eligible"
            }
        intercept("liveConfirm", token, uuid, detail)?.let { return it }
        val friends =
            when {
                choice !is LiveChoice.Friends -> emptyList()
                choice.mode == FriendSelection.ONLINE -> choice.ids.filter { it in online }.ifEmpty { return Reply(409) }
                else -> choice.ids
            }
        val trip = trips[uuid] ?: return missing()
        if (!proves(trip, proof)) return conflict()
        val sharing = trip.sharing
        val link = choice as? LiveChoice.Link
        // `live_walk.rs`, `public`: what the mask may be, and that a password link is never changed or made of another.
        if (link != null && !LiveLinkParts.valid(link.mask, link.password != null)) return Reply(422)
        if (link != null && (sharing.protectedLink || (link.password != null && sharing.publicMask != 0))) return conflict()
        val changed = link != null && sharing.publicMask != 0
        if (changed && !active(trip)) return conflict()
        sharing.epoch++
        sharing.consentEpoch = sharing.epoch
        sharing.pulse = 0
        sharing.version++
        sharing.audience.clear()
        sharing.publicMask = link?.mask ?: 0
        sharing.protectedLink = link?.password != null
        sharing.route = link?.route
        sharing.waits = link != null && knowsWaiting
        sharing.preview =
            if (link != null && link.mask and LiveLinkParts.PICTURE != 0) (++previews).toString().padStart(24, 'p') else null
        friends.forEach { sharing.audience[it] = if (it in notAccepted) "pending" else "accepted" }
        if (!changed) sharing.grantUntilMs = now() + LiveSharing.EIGHT_HOURS_MS
        sharing.sourceUntilMs = now() + leaseOf(sharing)
        sharing.verifiedNext = trip.nextSeq
        val reply = state(trip)
        if (choice is LiveChoice.Link) reply.put("public_short_code", "a".repeat(20) + "_-")
        changeConfirmation(reply)
        return answer("liveConfirm", Reply(200, reply))
    }

    override suspend fun liveRenew(
        token: String,
        uuid: String,
        proof: ShareProof,
        pulse: Long,
    ): Reply {
        intercept("liveRenew", token, uuid, pulse.toString(), proof)?.let { return it }
        val trip = trips[uuid] ?: return missing()
        if (proof.publicMask != trip.sharing.publicMask) return conflict()
        if (!proves(trip, proof) || !active(trip) || pulse != trip.sharing.pulse) return conflict()
        trip.sharing.pulse++
        trip.sharing.sourceUntilMs = now() + leaseOf(trip.sharing)
        return answer("liveRenew", Reply(200, state(trip)))
    }

    override suspend fun liveStop(
        token: String,
        uuid: String,
        generation: String,
        epoch: Long,
    ): Reply {
        intercept("liveStop", token, uuid, "$generation:$epoch")?.let { return it }
        val trip = trips[uuid] ?: return missing()
        val sharing = trip.sharing
        if (generation != sharing.generation || epoch != sharing.epoch) return conflict()
        sharing.epoch++
        sharing.version++
        sharing.audience.clear()
        sharing.publicMask = 0
        sharing.protectedLink = false
        sharing.route = null
        sharing.waits = false
        sharing.preview = null
        return answer("liveStop", Reply(204))
    }

    override suspend fun end(
        token: String,
        uuid: String,
        endedAtMs: Long,
        lang: String,
        name: String?,
    ): Reply {
        intercept("end", token, uuid, endedAtMs.toString())?.let { return it }
        if (uuid in deleted) return Reply(404, json("message" to "api.error.not_found"))
        val trip = trips[uuid] ?: return Reply(404, json("message" to "api.error.not_found"))
        // The server's own rule for a name (`EditTrip`): at most 120 characters, no control character. Refused, nothing stored.
        if (name != null && (name.codePointCount(0, name.length) > 120 || name.any { Character.isISOControl(it) })) {
            return Reply(422, json("message" to "api.error.invalid", "errors" to json("name" to JSONArray(listOf("api.error.invalid")))))
        }
        trip.endedAtMs = endedAtMs
        trip.lang = lang
        trip.typedName = name
        trip.name = name ?: serverName
        return answer("end", Reply(200, tripBody(trip)))
    }

    override suspend fun deletePoints(
        token: String,
        uuid: String,
        ranges: String,
    ): Reply {
        intercept("deletePoints", token, uuid, ranges)?.let { return it }
        if (uuid in deleted) return Reply(404, json("message" to "api.error.not_found"))
        val trip = trips[uuid] ?: return Reply(404, json("message" to "api.error.not_found"))
        val parts = ranges.split(',').map { it.substringBefore('-').toInt()..it.substringAfter('-').toInt() }
        val previous = revision(trip)
        trip.points.removeAll { (seq, _) -> parts.any { seq in it } }
        trip.sharing.revision++
        val body =
            json("deleted" to 0, "previous_revision" to previous, "revision" to revision(trip), "generation" to trip.sharing.generation)
        return answer("deletePoints", Reply(200, body))
    }

    override suspend fun deleteTrip(
        token: String,
        uuid: String,
    ): Reply {
        intercept("deleteTrip", token, uuid)?.let { return it }
        val existed = trips.remove(uuid) != null
        deleted += uuid
        return answer("deleteTrip", if (existed) Reply(204) else Reply(404, json("message" to "api.error.not_found")))
    }

    /** Trips the account holds, for the trip list: set by a test. */
    var listed: List<String> = emptyList()
    var tombstones: List<String> = emptyList()
    var full = false
    var serverTime = "2026-12-18T10:00:00Z"
    var pages: List<List<String>>? = null
    val listQueries: MutableList<Pair<String?, String?>> = CopyOnWriteArrayList()

    override suspend fun list(
        token: String,
        since: String?,
        cursor: String?,
    ): Reply {
        intercept("list", token, null)?.let { return it }
        listQueries += since to cursor
        val all = pages ?: listOf(listed)
        val page = cursor?.toInt() ?: 0
        val body = json("trips" to JSONArray(all[page].map { summaries[it] ?: json("uuid" to it) }), "server_time" to serverTime)
        if (page == 0) {
            body.put("deleted", JSONArray(tombstones.map { json("uuid" to it) }))
            if (full) body.put("full", true)
        }
        if (page + 1 < all.size) body.put("next_cursor", (page + 1).toString())
        return Reply(200, body)
    }

    /** The points the server holds of trips, for the zone clean: set by a test as parallel arrays. */
    val tracks = mutableMapOf<String, Triple<List<Int>, List<Double>, List<Double>>>()

    /** A `track` object as the server wrote it, with whatever is in it (a JSON null in an array): checked before [tracks]. */
    val rawTracks = mutableMapOf<String, JSONObject>()

    /** What the list and a single read say of a trip besides its uuid: set by a test. */
    val summaries = mutableMapOf<String, JSONObject>()

    /** Trips the server has though the list leaves them out. */
    val missed = mutableSetOf<String>()

    override suspend fun summary(
        token: String,
        uuid: String,
    ): Reply {
        intercept("summary", token, uuid)?.let { return it }
        // A trip that was made while the list was read is not in the list, and the server has it all the same.
        if (uuid !in missed && uuid !in trips) return Reply(404, json("message" to "api.error.not_found"))
        return Reply(200, json("trip" to (summaries[uuid] ?: json("uuid" to uuid))))
    }

    /** `GET trips/{uuid}?fields=seq,speed`, whole: set by a test. */
    val trimTracks = mutableMapOf<String, JSONObject>()

    /** What that answer waits for: nothing, until a test keeps the trimmer opening. */
    var beforeTrimTrack: suspend () -> Unit = {}

    override suspend fun trimTrack(
        token: String,
        uuid: String,
    ): Reply {
        intercept("trimTrack", token, uuid)?.let { return it }
        beforeTrimTrack()
        return trimTracks[uuid]?.let { Reply(200, it) } ?: Reply(404, json("message" to "api.error.not_found"))
    }

    /** What a cut does on this server, for the ends asked for; the answer is the summary it gives. */
    var onTrim: (Int?, Int?) -> JSONObject = { _, _ -> JSONObject() }

    override suspend fun trim(
        token: String,
        uuid: String,
        fromSeq: Int?,
        toSeq: Int?,
    ): Reply {
        intercept("trim", token, uuid, "$fromSeq-$toSeq")?.let { return it }
        return answer("trim", Reply(200, json("trip" to onTrim(fromSeq, toSeq))))
    }

    /** Whole answers to [seqTrack] and to [originalTrack]: set by a test. */
    val lines = mutableMapOf<String, JSONObject>()
    val originalLines = mutableMapOf<String, JSONObject>()

    override suspend fun originalTrack(
        token: String,
        uuid: String,
    ): Reply {
        intercept("originalTrack", token, uuid)?.let { return it }
        return originalLines[uuid]?.let { Reply(200, it) } ?: Reply(404, json("message" to "api.error.not_found"))
    }

    override suspend fun seqTrack(
        token: String,
        uuid: String,
    ): Reply {
        intercept("seqTrack", token, uuid)?.let { return it }
        lines[uuid]?.let { return Reply(200, it) }
        rawTracks[uuid]?.let { return Reply(200, json("track" to it)) }
        val track = tracks[uuid] ?: return Reply(404, json("message" to "api.error.not_found"))
        return Reply(200, json("trip" to (editedSince[uuid] ?: json("uuid" to uuid)), "track" to seqs(track)))
    }

    private fun seqs(track: Triple<List<Int>, List<Double>, List<Double>>) =
        json("seq" to JSONArray(track.first), "lat" to JSONArray(track.second), "lon" to JSONArray(track.third))

    /** What the track's own answer says of a trip, when it was corrected after the list was read. */
    val editedSince = mutableMapOf<String, JSONObject>()

    /** Every position the server still stores of a corrected trip: what was taken out and the old places of moved points too. */
    val storedTracks = mutableMapOf<String, Triple<List<Int>, List<Double>, List<Double>>>()

    override suspend fun storedTrack(
        token: String,
        uuid: String,
    ): Reply {
        intercept("storedTrack", token, uuid)?.let { return it }
        val track = storedTracks[uuid] ?: return Reply(404, json("message" to "api.error.not_found"))
        return Reply(200, json("track" to seqs(track)))
    }
}
