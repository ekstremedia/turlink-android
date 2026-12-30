package no.turlink.app.sync

import no.turlink.app.recording.Owner
import no.turlink.app.recording.QueueEntry
import org.json.JSONObject

/**
 * An answer, or the lack of one: [status] 0 is "the network failed" (no coverage, a timeout, a reset), which is what the upload's
 * backoff reads. [body] is the JSON the server sent, when it was JSON; [retryAfterS] the `Retry-After` header of a `429`. [text] is
 * the body of a successful answer that is not JSON (the GPX file of an export), and null otherwise. [etag] and [maxAgeS] are what
 * the answer says of keeping it (`ETag`, `Cache-Control: max-age`), for the client that keeps one in memory (the warnings, R52).
 */
data class Reply(
    val status: Int,
    val body: JSONObject? = null,
    val retryAfterS: Long? = null,
    val text: String? = null,
    val etag: String? = null,
    val maxAgeS: Long? = null,
) {
    /** Confirmation bodies can contain a live link's bearer code. */
    override fun toString(): String = "Reply(status=$status)"

    /** The text key a refusal carries (`message`), or null. */
    val message: String? get() = (body?.opt("message") as? String)?.takeIf { it.isNotEmpty() }
}

/** A login on this device: the token to send and the owner it makes (`Owners.account`). */
class Login(
    val token: String,
    val owner: Owner,
) {
    /** The token never reaches a log line, a crash report or a debugger's default view. */
    override fun toString(): String = "Login(owner=$owner, token=<redacted>)"
}

/**
 * Who is signed in right now, read at every request: the upload must never send under another account than the walk's own, and
 * the account can change between two requests (a log out, another login). Blocks (the token is sealed by the Keystore): called
 * off the main thread.
 */
fun interface LoginSource {
    suspend fun current(): Login?

    /**
     * With nobody signed in: the account whose login ended by itself on this device, until somebody logs in or out. What it was in
     * the middle of, a walk or a followed route, goes on for whoever holds the phone (R23); nobody else's does.
     */
    suspend fun ended(): Owner? = null
}

/** One point on the wire: its number in the upload and the queued fix. */
class NumberedPoint(
    val seq: Int,
    val entry: QueueEntry,
)

/**
 * The trip requests of `docs/app-api.md` ("Trips"), one function each. Every call answers a [Reply] and never throws: a lost network
 * is `status` 0. What each status means is the caller's business ([Uploader]). An interface so that the upload's rules are tested
 * against a script of answers, and the wire format against a loopback server ([HttpTripApi]).
 */
interface TripApi {
    /**
     * `PUT trips/{uuid}`: makes the trip; repeatable (a repeat answers the current summary and its `next_seq`). With [live] it
     * asks for the `revision` and `generation` too. [fenceUpload] rejects delayed batches before a cut.
     */
    suspend fun put(
        token: String,
        uuid: String,
        startedAtMs: Long,
        utcOffsetS: Int,
        live: LivePut? = null,
        fenceUpload: Boolean = false,
    ): Reply

    /** `POST trips/{uuid}/points`: up to 500 points with the last [uploadEpoch]. [live] requests the next `revision`. */
    suspend fun points(
        token: String,
        uuid: String,
        points: List<NumberedPoint>,
        live: LiveBatch? = null,
        uploadEpoch: Long = 0,
    ): Reply

    /** `PATCH trips/{uuid}`: ends the trip; [name] is only a name the person typed (the server never replaces it). */
    suspend fun end(
        token: String,
        uuid: String,
        endedAtMs: Long,
        lang: String,
        name: String?,
    ): Reply

    /** `DELETE trips/{uuid}/points?ranges=&revision=1`: [ranges] is the contract's `10-42,60-61`. */
    suspend fun deletePoints(
        token: String,
        uuid: String,
        ranges: String,
    ): Reply

    /** `DELETE trips/{uuid}`: the whole trip, for a walk the person discarded. `204`, or `404` when it is gone already. */
    suspend fun deleteTrip(
        token: String,
        uuid: String,
    ): Reply

    /** `GET trips?limit=100`, with `since` and `cursor` when given. */
    suspend fun list(
        token: String,
        since: String?,
        cursor: String?,
    ): Reply

    /** `GET trips/{uuid}?fields=seq`: the points of a trip as parallel arrays with their `seq`, never thinned. */
    suspend fun seqTrack(
        token: String,
        uuid: String,
    ): Reply

    /** `GET trips/{uuid}/corrections?original=1`: the points as [seqTrack] gives them, before anything was corrected. */
    suspend fun originalTrack(
        token: String,
        uuid: String,
    ): Reply

    /**
     * `GET trips/{uuid}/corrections?cleanup=1`: every position that is still stored of a corrected trip, as [seqTrack] gives the line it
     * has now. What was taken out and the old places of moved points are among them, so that one `seq` can come more than once.
     */
    suspend fun storedTrack(
        token: String,
        uuid: String,
    ): Reply

    /** `GET trips/{uuid}?max_points=2`: the trip's summary, or the `404` that says it is gone. */
    suspend fun summary(
        token: String,
        uuid: String,
    ): Reply

    /** `GET trips/{uuid}?fields=seq,speed`: the whole track as the trimmer takes it, never thinned. */
    suspend fun trimTrack(
        token: String,
        uuid: String,
    ): Reply

    /** `POST trips/{uuid}/trim`: the first and the last `seq` to keep, null for an end that is left. The rest is deleted for good. */
    suspend fun trim(
        token: String,
        uuid: String,
        fromSeq: Int?,
        toSeq: Int?,
    ): Reply
}
