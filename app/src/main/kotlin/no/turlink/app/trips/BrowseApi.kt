package no.turlink.app.trips

import no.turlink.app.sync.Reply

/** A [BrowseApi] with no network: every answer is "the network failed" (status 0). What a graph has before a real one is given. */
object OfflineBrowseApi : BrowseApi {
    override suspend fun lines(
        token: String,
        box: Box,
        friends: Boolean,
        limit: Int,
    ) = Reply(0)

    override suspend fun heat(
        token: String,
        box: Box,
        z: Int,
        friends: Boolean,
    ) = Reply(0)

    override suspend fun trip(
        token: String,
        uuid: String,
        maxPoints: Int,
    ) = Reply(0)

    override suspend fun page(
        token: String,
        cursor: String?,
    ) = Reply(0)

    override suspend fun rename(
        token: String,
        uuid: String,
        name: String,
    ) = Reply(0)

    override suspend fun gpx(
        token: String,
        uuid: String,
    ) = Reply(0)

    override suspend fun sharedTrips(token: String) = Reply(0)

    override suspend fun markSharedSeen(token: String) = Reply(0)

    override suspend fun shared(
        code: String,
        maxPoints: Int,
    ) = Reply(0)

    override suspend fun sharedGpx(code: String) = Reply(0)
}

/**
 * The reads of a share **by its code**, which need no account (`docs/app-api.md`, "By link or view code"): no token, no cookie, nothing
 * of the app in the request. A code is a bearer secret, so it is in the path of exactly these two requests and nowhere else.
 */
interface SharedReads {
    /** `GET shared/{code}?max_points=`: the cut trip a link or a view code reads. `404` for every code that is dead, whatever the reason. */
    suspend fun shared(
        code: String,
        maxPoints: Int,
    ): Reply

    /** `GET shared/{code}/gpx`: the file as text in [Reply.text] where the share allows it, `403` `api.error.share_no_gpx` where not. */
    suspend fun sharedGpx(code: String): Reply
}

/**
 * What the map asks of the server about trips the device did not record (`docs/app-api.md`, "Old trips on the map", "One trip and
 * its track", "My trips", "Export"): a seam next to `TripApi` (the upload's) so that the upload's fakes stay as they are and the
 * model's tests get a fake of their own. Every method returns the [Reply] and decides nothing: the model reads it with `TripsJson`.
 *
 * **A box given here has already been through `BoxPrivacy`** (the model does it; this interface is the wire and never a place to
 * decide). The token goes to the API host and nowhere else.
 */
interface BrowseApi : SharedReads {
    /** `GET trips/shared?limit=100`: the trips friends shared with the account, newest share first (the cut trips' summaries). */
    suspend fun sharedTrips(token: String): Reply

    /** `POST trips/shared/seen`: the list was read; `204` clears the "shared with you" count. */
    suspend fun markSharedSeen(token: String): Reply

    /** `GET trips/lines`: the ghost lines inside [box], [friends] adding the trips friends share (10b). */
    suspend fun lines(
        token: String,
        box: Box,
        friends: Boolean,
        limit: Int,
    ): Reply

    /** `GET trips/heat`: grouped walk lines in [box]. [z] only limits the request extent. */
    suspend fun heat(
        token: String,
        box: Box,
        z: Int,
        friends: Boolean,
    ): Reply

    /** `GET trips/{uuid}?max_points=`: one trip and its track, thinned to [maxPoints]. */
    suspend fun trip(
        token: String,
        uuid: String,
        maxPoints: Int,
    ): Reply

    /** `GET trips`: a page of the account's trips, newest first; the first without a [cursor], the next with what the last one gave. */
    suspend fun page(
        token: String,
        cursor: String?,
    ): Reply

    /** `PATCH trips/{uuid}` with a new `name`. */
    suspend fun rename(
        token: String,
        uuid: String,
        name: String,
    ): Reply

    /** `PATCH trips/{uuid}` with the owner's calendar choice only. */
    suspend fun countInStats(
        token: String,
        uuid: String,
        included: Boolean,
    ): Reply = Reply(0)

    /** `GET trips/{uuid}/gpx`: the file as text in [Reply.text] when the status is 200. */
    suspend fun gpx(
        token: String,
        uuid: String,
    ): Reply
}
