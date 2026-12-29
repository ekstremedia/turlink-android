package no.turlink.app.social

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply

/**
 * The three routes a friend's live walk is read through (`docs/app-api.md`, "Live sharing and activity from the app"), and no
 * other. An interface so that [LiveFriends] is tested with a fake.
 */
interface LiveApi {
    /** `GET live`: the walks shared with this account, at most 100, each with its position. */
    suspend fun walks(token: String): Reply

    /** `GET live/{uuid}`: one walk with its whole trail. */
    suspend fun walk(
        token: String,
        uuid: String,
    ): Reply

    /** `GET live/{uuid}/changes`: what is new of the trail that is held, or the whole of it where that no longer holds. */
    suspend fun changes(
        token: String,
        held: LiveWalk,
    ): Reply
}

/** A [LiveApi] with no network: every answer is "the network failed" (status 0). */
object OfflineLiveApi : LiveApi {
    override suspend fun walks(token: String) = Reply(0)

    override suspend fun walk(
        token: String,
        uuid: String,
    ) = Reply(0)

    override suspend fun changes(
        token: String,
        held: LiveWalk,
    ) = Reply(0)
}

/**
 * [LiveApi] over HTTP on the app's one client ([ApiCaller]: no cache, no cookies, no redirects, nothing logged). An answer is read
 * up to a bound, so that no server can fill the phone's memory through it.
 */
class HttpLiveApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : LiveApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun walks(token: String): Reply = caller.call("GET", "/live", token, maxBytes = LIST_BYTES)

    override suspend fun walk(
        token: String,
        uuid: String,
    ): Reply = caller.call("GET", "/live/$uuid", token, maxBytes = TRAIL_BYTES)

    // The uuid is one [LiveJson] has checked, so it is put in the path as it is.
    override suspend fun changes(
        token: String,
        held: LiveWalk,
    ): Reply =
        caller.call(
            "GET",
            "/live/${held.grant.uuid}/changes",
            token,
            query =
                mapOf(
                    "source" to held.grant.source,
                    "epoch" to held.grant.epoch.toString(),
                    "since" to held.projectionVersion.toString(),
                ),
            maxBytes = TRAIL_BYTES,
        )

    private companion object {
        const val LIST_BYTES = 512L * 1024
        const val TRAIL_BYTES = 4L * 1024 * 1024
    }
}
