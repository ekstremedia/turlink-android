package no.turlink.app.sync

/*
 * The owner's side of live sharing as it goes on the wire (`docs/app-api.md`, "Live sharing and activity from the app"; D72). What
 * carries the walk's secret hides it from `toString`, so that no log line or debugger's default view can hold it.
 */

/** What a `PUT` of a walk that may be shared adds: `?revision=1`, and the secret while the server may not have the trip yet. */
class LivePut(
    val secret: String?,
) {
    override fun toString(): String = "LivePut(secret=${if (secret == null) "none" else "<redacted>"})"
}

/** What every batch of such a walk carries, and [epoch] (`live_epoch`) while a sharing stands. */
class LiveBatch(
    val secret: String,
    val revision: String,
    val epoch: Long?,
) {
    override fun toString(): String = "LiveBatch(epoch=$epoch)"
}

/** The contract's "proof": what a confirmation and a renewal show, with `share_from_start`. */
class ShareProof(
    val secret: String,
    val generation: String,
    val revision: String,
    val nextSeq: Int,
    val epoch: Long,
    val version: String,
    /** Renew a link only with its confirmed display permissions. */
    val publicMask: Int = 0,
) {
    override fun toString(): String = "ShareProof(nextSeq=$nextSeq, epoch=$epoch)"
}

/** Which of the reviewed friendships to grant at confirmation. */
enum class FriendSelection { SELECTED, ALL, ONLINE }

/** One explicit choice for one live walk. A password is only needed for this request. */
sealed interface LiveChoice {
    /** Reviewed friendship ids. Both ALL and ONLINE require the complete list. */
    class Friends(
        val ids: List<Int>,
        val mode: FriendSelection,
    ) : LiveChoice

    /** Make a link, or change the open one that stands. */
    class Link(
        /** What it shows, as [LiveLinkParts]. */
        val mask: Int,
        /** Null means the person chose an open link. An invalid password must never fall back to one. */
        val password: String?,
        /** The planned route as it is sent. A change without it takes a route that was shown away. */
        val route: String? = null,
    ) : LiveChoice {
        override fun toString(): String = "Link(protected=${password != null})"
    }
}

/**
 * The owner's live routes, one function each. Like [TripApi], every call answers a [Reply] and never throws. An interface so that
 * [LiveSharing] is tested against a fake that behaves as the server does.
 */
interface LiveOwnerApi {
    /** `GET trips/{uuid}/live`: the owner state. */
    suspend fun liveState(
        token: String,
        uuid: String,
    ): Reply

    /** Confirm exactly one friend or link choice on the corresponding live route. */
    suspend fun liveConfirm(
        token: String,
        uuid: String,
        proof: ShareProof,
        choice: LiveChoice,
        eligible: String,
        confirmation: String,
    ): Reply

    /** `POST trips/{uuid}/live/lease`. */
    suspend fun liveRenew(
        token: String,
        uuid: String,
        proof: ShareProof,
        pulse: Long,
    ): Reply

    /** `DELETE trips/{uuid}/live`: Stop, on the generation and epoch of a state just read. */
    suspend fun liveStop(
        token: String,
        uuid: String,
        generation: String,
        epoch: Long,
    ): Reply
}

/** A [LiveOwnerApi] with no network: every answer is "the network failed" (status 0). */
object OfflineLiveOwnerApi : LiveOwnerApi {
    override suspend fun liveState(
        token: String,
        uuid: String,
    ) = Reply(0)

    override suspend fun liveConfirm(
        token: String,
        uuid: String,
        proof: ShareProof,
        choice: LiveChoice,
        eligible: String,
        confirmation: String,
    ) = Reply(0)

    override suspend fun liveRenew(
        token: String,
        uuid: String,
        proof: ShareProof,
        pulse: Long,
    ) = Reply(0)

    override suspend fun liveStop(
        token: String,
        uuid: String,
        generation: String,
        epoch: Long,
    ) = Reply(0)
}
