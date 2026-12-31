package no.turlink.app.sync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.links.AppLinks
import no.turlink.app.trips.Box
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.BrowseApi
import org.json.JSONArray
import org.json.JSONObject

/**
 * [TripApi] over HTTP, on the app's one client ([ApiHttp]: no cache, no redirects, no resend behind the uploader's back). Every
 * request is the one `docs/app-api.md` describes: real `PUT`, `PATCH` and `DELETE`, JSON bodies, `Authorization: Bearer`, and a
 * point carries only the keys it has.
 *
 * Nothing here logs: a header holds the token and a body holds the walk.
 */
class HttpTripApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : TripApi,
    BrowseApi,
    LiveOwnerApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun put(
        token: String,
        uuid: String,
        startedAtMs: Long,
        utcOffsetS: Int,
        live: LivePut?,
        fenceUpload: Boolean,
    ): Reply {
        val body = JSONObject().put("started_at_ms", startedAtMs).put("activity", "walking").put("utc_offset_s", utcOffsetS)
        if (fenceUpload) body.put("fence_upload", true)
        live?.secret?.let { body.put("live_secret", it) }
        return call("PUT", trip(uuid), token, body, if (live == null) emptyMap() else mapOf("revision" to "1"))
    }

    override suspend fun points(
        token: String,
        uuid: String,
        points: List<NumberedPoint>,
        live: LiveBatch?,
        uploadEpoch: Long,
    ): Reply {
        val body = JSONObject().put("points", JSONArray(points.map(TripJson::point)))
        // A walk shared before GPS has a provisional start. Sequence zero always dates it from
        // the first visible fix, even after a restart, a zone change or an unanswered batch.
        if (points.firstOrNull()?.seq == 0) body.put("start_at_first_point", true)
        if (uploadEpoch > 0) body.put("upload_epoch", uploadEpoch)
        if (live != null) {
            body.put("live_secret", live.secret).put("live_revision", live.revision)
            live.epoch?.let { body.put("live_epoch", it) }
        }
        return call("POST", "${trip(uuid)}/points", token, body)
    }

    override suspend fun liveState(
        token: String,
        uuid: String,
    ): Reply = call("GET", "${trip(uuid)}/live", token)

    override suspend fun liveConfirm(
        token: String,
        uuid: String,
        proof: ShareProof,
        choice: LiveChoice,
        eligible: String,
        confirmation: String,
    ): Reply {
        val body = proofBody(proof).put("eligible", eligible).put("confirmation", confirmation)
        val path = "${trip(uuid)}/live"
        when (choice) {
            is LiveChoice.Friends -> {
                body.put("mode", choice.mode.name.lowercase()).put("friends", JSONArray(choice.ids))
                return call("PUT", path, token, body)
            }
            is LiveChoice.Link -> {
                // An older server does not know the wish, and lets the link lapse within the minute.
                body.put("public_mask", choice.mask).put("wait_for_contact", true)
                choice.route?.let { body.put("public_route", it) }
                val password = choice.password ?: return call("PUT", "$path/public", token, body)
                // An older server must refuse a protected link, never ignore the extra field.
                return call("PUT", "$path/public/protected", token, body.put("password", password))
            }
        }
    }

    override suspend fun liveRenew(
        token: String,
        uuid: String,
        proof: ShareProof,
        pulse: Long,
    ): Reply = call("POST", "${trip(uuid)}/live/lease", token, proofBody(proof).put("pulse", pulse))

    override suspend fun liveStop(
        token: String,
        uuid: String,
        generation: String,
        epoch: Long,
    ): Reply = call("DELETE", "${trip(uuid)}/live", token, JSONObject().put("generation", generation).put("epoch", epoch))

    /** The contract's proof, in the body and never in an address. */
    private fun proofBody(proof: ShareProof) =
        JSONObject()
            .put("live_secret", proof.secret)
            .put("generation", proof.generation)
            .put("revision", proof.revision)
            .put("next_seq", proof.nextSeq)
            .put("epoch", proof.epoch)
            .put("version", proof.version)
            .put("share_from_start", true)
            .apply { if (proof.publicMask != 0) put("public_mask", proof.publicMask) }

    override suspend fun end(
        token: String,
        uuid: String,
        endedAtMs: Long,
        lang: String,
        name: String?,
    ): Reply =
        call(
            "PATCH",
            trip(uuid),
            token,
            JSONObject().put("ended_at_ms", endedAtMs).put("lang", lang).apply { if (name != null) put("name", name) },
        )

    override suspend fun deletePoints(
        token: String,
        uuid: String,
        ranges: String,
    ): Reply = call("DELETE", "${trip(uuid)}/points", token, query = mapOf("ranges" to ranges, "revision" to "1"))

    override suspend fun deleteTrip(
        token: String,
        uuid: String,
    ): Reply = call("DELETE", trip(uuid), token)

    override suspend fun list(
        token: String,
        since: String?,
        cursor: String?,
    ): Reply =
        call(
            "GET",
            "/trips",
            token,
            query =
                buildMap {
                    put("limit", "100")
                    since?.let { put("since", it) }
                    cursor?.let { put("cursor", it) }
                },
        )

    override suspend fun seqTrack(
        token: String,
        uuid: String,
    ): Reply = call("GET", trip(uuid), token, query = mapOf("fields" to "seq"))

    override suspend fun originalTrack(
        token: String,
        uuid: String,
    ): Reply = call("GET", "${trip(uuid)}/corrections", token, query = mapOf("original" to "1"))

    override suspend fun storedTrack(
        token: String,
        uuid: String,
    ): Reply = call("GET", "${trip(uuid)}/corrections", token, query = mapOf("cleanup" to "1"))

    override suspend fun summary(
        token: String,
        uuid: String,
    ): Reply = call("GET", trip(uuid), token, query = mapOf("max_points" to "2"))

    override suspend fun trimTrack(
        token: String,
        uuid: String,
    ): Reply = call("GET", trip(uuid), token, query = mapOf("fields" to "seq,speed"))

    override suspend fun trim(
        token: String,
        uuid: String,
        fromSeq: Int?,
        toSeq: Int?,
    ): Reply {
        val ends = JSONObject().put("from_seq", fromSeq ?: JSONObject.NULL).put("to_seq", toSeq ?: JSONObject.NULL)
        return call("POST", "${trip(uuid)}/trim", token, body = ends)
    }

    override suspend fun lines(
        token: String,
        box: Box,
        friends: Boolean,
        limit: Int,
    ): Reply =
        call(
            "GET",
            "/trips/lines",
            token,
            query =
                buildMap {
                    put("bbox", Boxes.text(box))
                    put("limit", limit.toString())
                    if (friends) put("friends", "1")
                },
        )

    override suspend fun heat(
        token: String,
        box: Box,
        z: Int,
        friends: Boolean,
    ): Reply =
        call(
            "GET",
            "/trips/heat",
            token,
            query =
                buildMap {
                    put("bbox", Boxes.text(box))
                    put("z", z.toString())
                    put("lines", "1")
                    if (friends) put("friends", "1")
                },
        )

    override suspend fun trip(
        token: String,
        uuid: String,
        maxPoints: Int,
    ): Reply = call("GET", trip(uuid), token, query = mapOf("max_points" to maxPoints.toString()))

    override suspend fun page(
        token: String,
        cursor: String?,
    ): Reply = call("GET", "/trips", token, query = mapOf("limit" to "100") + listOfNotNull(cursor?.let { "cursor" to it }))

    override suspend fun rename(
        token: String,
        uuid: String,
        name: String,
    ): Reply = call("PATCH", trip(uuid), token, JSONObject().put("name", name))

    override suspend fun countInStats(
        token: String,
        uuid: String,
        included: Boolean,
    ): Reply = call("PATCH", trip(uuid), token, JSONObject().put("in_stats", included))

    override suspend fun gpx(
        token: String,
        uuid: String,
    ): Reply = call("GET", "${trip(uuid)}/gpx", token)

    override suspend fun sharedTrips(token: String): Reply = call("GET", "/trips/shared", token, query = mapOf("limit" to "100"))

    override suspend fun markSharedSeen(token: String): Reply = call("POST", "/trips/shared/seen", token)

    // A code is a secret in the path and the whole authority of these two reads: no token, no cookie, and a string that is not a
    // code is never put in an address at all (it could be `../trips` or carry a query), it is a `404` like any dead code.
    override suspend fun shared(
        code: String,
        maxPoints: Int,
    ): Reply =
        if (AppLinks.CODE.matches(code)) {
            call("GET", "/shared/$code", token = null, query = mapOf("max_points" to maxPoints.toString()))
        } else {
            Reply(404)
        }

    override suspend fun sharedGpx(code: String): Reply =
        if (AppLinks.CODE.matches(code)) call("GET", "/shared/$code/gpx", token = null) else Reply(404)

    /** A trip's path. The uuid is the device's own and lower-case with hyphens; anything else is the server's `404`, not a path trick. */
    private fun trip(uuid: String) = "/trips/${java.net.URLEncoder.encode(uuid, "UTF-8")}"

    private suspend fun call(
        method: String,
        path: String,
        token: String?,
        body: JSONObject? = null,
        query: Map<String, String> = emptyMap(),
    ): Reply = caller.call(method, path, token, body, query)
}

/** The contract's point (`docs/app-api.md`, "One point") as JSON: only the keys the fix has, `new_segment` only when it is true. */
internal object TripJson {
    fun point(numbered: NumberedPoint): JSONObject {
        val fix = numbered.entry.fix
        return JSONObject().apply {
            put("seq", numbered.seq)
            put("t", fix.t)
            put("lat", fix.lat)
            put("lon", fix.lon)
            fix.ele?.let { put("ele", it) }
            fix.hAcc?.let { put("h_acc", it) }
            fix.vAcc?.let { put("v_acc", it) }
            fix.speed?.let { put("speed", it) }
            fix.bearing?.let { put("bearing", it) }
            fix.compass?.let { put("compass", it) }
            fix.pressure?.let { put("pressure", it) }
            fix.steps?.let { put("steps", it) }
            fix.battery?.let { put("battery", it) }
            fix.charging?.let { put("charging", it) }
            fix.batteryTemp?.let { put("battery_temp", it) }
            fix.netTransport?.let { put("net_transport", it) }
            fix.netMetered?.let { put("net_metered", it) }
            fix.netRoaming?.let { put("net_roaming", it) }
            fix.netValidated?.let { put("net_validated", it) }
            fix.netType?.let { put("net_type", it) }
            fix.netSignalDbm?.let { put("net_signal_dbm", it) }
            fix.detectedActivity?.let { put("detected_activity", it) }
            fix.satellites?.let { put("satellites", it) }
            if (numbered.entry.newSegment) put("new_segment", true)
        }
    }
}
