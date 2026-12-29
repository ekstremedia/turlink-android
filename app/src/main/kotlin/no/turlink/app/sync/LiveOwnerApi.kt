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
) {
    override fun toString(): String = "ShareProof(nextSeq=$nextSeq, epoch=$epoch)"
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

    /** `PUT trips/{uuid}/live`: replaces the audience with [friends]; [all] says they are every accepted friend. */
    suspend fun liveConfirm(
        token: String,
        uuid: String,
        proof: ShareProof,
        all: Boolean,
        friends: List<Int>,
        eligible: String?,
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
        all: Boolean,
        friends: List<Int>,
        eligible: String?,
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
