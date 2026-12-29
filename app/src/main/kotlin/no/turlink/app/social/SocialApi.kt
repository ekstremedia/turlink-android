package no.turlink.app.social

import no.turlink.app.sync.Reply

/**
 * What a share is made with (`POST trips/{uuid}/shares`, `docs/app-api.md`, "Make, list, change and withdraw"): a link that works for
 * anyone with the address, one share for each chosen friend (by **friendship** number), or one for every friend, now and later.
 */
sealed interface ShareRequest {
    val hideEndsM: Int
    val gpx: Boolean

    /** [expiresInDays] is 1 to 365, or null for "never". */
    data class Link(
        override val hideEndsM: Int,
        override val gpx: Boolean,
        val expiresInDays: Int?,
    ) : ShareRequest

    data class Friends(
        val friendships: List<Int>,
        override val hideEndsM: Int,
        override val gpx: Boolean,
    ) : ShareRequest

    data class AllFriends(
        override val hideEndsM: Int,
        override val gpx: Boolean,
    ) : ShareRequest
}

/**
 * The friends, blocks, shares and recent activity of `docs/app-api.md` ("Sharing", "Friends and blocks", "The trip page for the app",
 * "Activity"), one function each,
 * on the `/api` mount with the bearer token. Every call answers a [Reply] and never throws: a lost network is status 0. The models
 * ([FriendsModel], [SharesModel]) read the answers and decide; nothing here does. An interface so that they are tested with fakes and
 * the wire format against a loopback server ([HttpSocialApi]).
 */
interface SocialApi {
    /** `GET friends`: every friendship, pending and accepted, newest first. */
    suspend fun friends(token: String): Reply

    /** `POST friends`: ask by exact username. `201` made, `200` what exists, `422` the one refusal. */
    suspend fun ask(
        token: String,
        username: String,
    ): Reply

    /** `POST friends/{id}/accept`. */
    suspend fun accept(
        token: String,
        id: Int,
    ): Reply

    /** `DELETE friends/{id}`: declines, cancels or removes, by what the friendship is. */
    suspend fun endFriendship(
        token: String,
        id: Int,
    ): Reply

    /** `GET blocks`. */
    suspend fun blocks(token: String): Reply

    /** `POST blocks`: the same lookup as [ask], counted in the same bucket. */
    suspend fun block(
        token: String,
        username: String,
    ): Reply

    /** `DELETE blocks/{id}`. */
    suspend fun unblock(
        token: String,
        id: Int,
    ): Reply

    /** `GET me`: the settings that are the share form's defaults, and the badges. */
    suspend fun me(token: String): Reply

    /** `GET trips/{uuid}/shares`: the live shares, newest first. */
    suspend fun shares(
        token: String,
        uuid: String,
    ): Reply

    /** `POST trips/{uuid}/shares`. */
    suspend fun makeShare(
        token: String,
        uuid: String,
        request: ShareRequest,
    ): Reply

    /** `PATCH trips/{uuid}/shares/{id}`: a share's hidden ends and GPX. */
    suspend fun changeShare(
        token: String,
        uuid: String,
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ): Reply

    /** `DELETE trips/{uuid}/shares/{id}`: `204` withdrawn, `404` already gone. */
    suspend fun withdrawShare(
        token: String,
        uuid: String,
        id: String,
    ): Reply

    /** `POST trips/{uuid}/view`: a ten-minute code for the trip page, for the flyover (decision 32). */
    suspend fun viewCode(
        token: String,
        uuid: String,
    ): Reply

    /** `GET activity`: twenty entries, newest first; with [before], the ones older than that. */
    suspend fun activity(
        token: String,
        before: Long?,
    ): Reply

    /** `POST activity/{id}/read`: `204` read, `404` retired or not this account's. */
    suspend fun readActivity(
        token: String,
        id: Long,
    ): Reply
}

/** A [SocialApi] with no network: every answer is "the network failed" (status 0). What a graph has before a real one is given. */
object OfflineSocialApi : SocialApi {
    override suspend fun friends(token: String) = Reply(0)

    override suspend fun ask(
        token: String,
        username: String,
    ) = Reply(0)

    override suspend fun accept(
        token: String,
        id: Int,
    ) = Reply(0)

    override suspend fun endFriendship(
        token: String,
        id: Int,
    ) = Reply(0)

    override suspend fun blocks(token: String) = Reply(0)

    override suspend fun block(
        token: String,
        username: String,
    ) = Reply(0)

    override suspend fun unblock(
        token: String,
        id: Int,
    ) = Reply(0)

    override suspend fun me(token: String) = Reply(0)

    override suspend fun shares(
        token: String,
        uuid: String,
    ) = Reply(0)

    override suspend fun makeShare(
        token: String,
        uuid: String,
        request: ShareRequest,
    ) = Reply(0)

    override suspend fun changeShare(
        token: String,
        uuid: String,
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ) = Reply(0)

    override suspend fun withdrawShare(
        token: String,
        uuid: String,
        id: String,
    ) = Reply(0)

    override suspend fun viewCode(
        token: String,
        uuid: String,
    ) = Reply(0)

    override suspend fun activity(
        token: String,
        before: Long?,
    ) = Reply(0)

    override suspend fun readActivity(
        token: String,
        id: Long,
    ) = Reply(0)
}
