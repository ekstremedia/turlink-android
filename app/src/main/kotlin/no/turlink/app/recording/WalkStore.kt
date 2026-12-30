package no.turlink.app.recording

/**
 * What a walk leaves on this device (decision 11: local first), as three interfaces so that **the type of what a component is
 * given says what it can reach** (map-screen R19):
 *
 *  - [WalkStore]: the walks (with how far the upload has got), the discards, the hidden zones and the small answers the device
 *    keeps. The uploader and the library use it.
 *  - [UploadQueue]: the fixes **after** the hidden zones cut them, in the order they are numbered 0, 1, 2 … for the server.
 *    The uploader's only source of points.
 *  - [OriginalsStore]: every fix the GPS gave, hidden-zone ones included. **Only the recorder and the person's own export read
 *    it; the uploader is never given one**, so a zone cannot be bypassed by a bug in the sync.
 *
 * `RoomStores` implements them on SQLite; the tests' memory store implements the same contract, and `WalkStoreContractTest` runs
 * every case against both so that they cannot drift apart. Everything a person owns is kept under their [Owner], and a read for
 * one owner never returns another's (R23: "invisible to a guest or another account").
 */
interface WalkStore {
    /** The owner's walks, the newest first. Another owner's are not there. */
    suspend fun walks(owner: Owner): List<Walk>

    /** Every walk of every owner: only the zone cut, which reaches every walk on the device, reads it. */
    suspend fun allWalks(): List<Walk>

    suspend fun walk(uuid: String): Walk?

    suspend fun putWalk(walk: Walk)

    /**
     * Changes a walk's record in one step: the record is read, [change] applied and written back with nothing else between. The
     * recorder, the uploader and the zone cut each own different fields of the same record, and a read-then-write of the whole
     * record by one of them could write the others' old values back. [change] must not wait. Nothing is written, and null is the
     * answer, when the walk is gone: a deleted walk is never made again by a late write.
     */
    suspend fun updateWalk(
        uuid: String,
        change: (Walk) -> Walk,
    ): Walk?

    /**
     * Recheck the zones and update the walk in the same transaction. Return null if the walk is gone or the
     * zones changed while the fence request was away. [zonesMatch] must only read this store.
     */
    suspend fun updateAfterZoneCheck(
        uuid: String,
        zonesMatch: suspend () -> Boolean,
        change: (Walk) -> Walk,
    ): Walk?

    /** The walk, its originals and its queue. */
    suspend fun deleteWalk(uuid: String)

    /**
     * Throws a walk away **and** writes down the delete the server must hear of, in one step (the web's discard marker, written
     * before the walk goes: controller.ts): the delete is queued when [owesServer] says the server may hold the trip, and the
     * walk, its originals and its queue are deleted with it. A kill between the two cannot leave a walk whose discard is already
     * written, nor a deleted walk the server never hears of. Says whether a delete was queued; false too when the walk is gone.
     */
    suspend fun discardWalk(
        uuid: String,
        signedInAs: Owner?,
    ): Boolean

    /** Gives a walk another uuid, its originals and queue with it (R24: kept as a new trip). */
    suspend fun rekey(
        from: String,
        to: String,
    )

    /**
     * Gives the walks [uuids] to [to], their queues and originals with them: the first sign-in's adoption of a guest's trips
     * (R10a). Only the owner changes; nothing else about a walk does.
     */
    suspend fun reassign(
        uuids: List<String>,
        to: Owner,
    )

    // Hidden zones: device-wide, never sent (R19).
    suspend fun zones(): List<Zone>

    /**
     * Stores a zone. When it is new, moved or resized, **the same step** marks every walk that has not ended on the server as
     * [Walk.zonesChanged], so that no walk can start between the two and go unmarked, and no kill can lose the mark
     * (`docs/app-api.md`, "Hidden zones"). A new name alone marks nothing. A mark is never taken back: [updateWalk] and
     * [putWalk] keep it.
     */
    suspend fun putZone(zone: Zone): Zone

    /** Takes a zone away, marking the walks as [putZone] does when there was one. */
    suspend fun deleteZone(id: Long)

    // The deletes that follow a Discard (R13): a trip's uuid the server must hear of, kept until it answers 204 or 404.
    suspend fun pendingDiscards(owner: Owner): List<String>

    suspend fun queueDiscard(
        owner: Owner,
        uuid: String,
    )

    suspend fun settleDiscard(
        owner: Owner,
        uuid: String,
    )

    // Small answers the device keeps for an owner ("adopt-declined", the last `server_time` of the trip list).
    suspend fun meta(
        owner: Owner,
        name: String,
    ): String?

    suspend fun putMeta(
        owner: Owner,
        name: String,
        value: String,
    )

    /** Everything this device holds for an owner: walks, originals, queues, discards and the owner's own meta. */
    suspend fun removeOwner(owner: Owner)

    /**
     * Everything, of every owner and the guest, zones too ("Remove everything from this device"). **The discards stay**: they
     * hold only trip uuids, the server still has to hear them, and a discard on its way must not turn into a trip that stays.
     */
    suspend fun removeAll()
}

/**
 * The walk to take up again for [owner] after a kill (R15): their own that was running or paused. For an account it is then a guest's,
 * since a guest who signs in during a walk goes on with it as the guest's (R10a). With nobody signed in it is also that of the account
 * whose login [ended] by itself on this device ([no.turlink.app.sync.LoginSource.ended]), which is no reason to lose a walk (R23).
 * Nobody finds a walk of any other account. [isOver] says which ones are over though that could not be written ([Owed.isOver]).
 */
suspend fun WalkStore.runningWalk(
    owner: Owner,
    ended: Owner?,
    isOver: (Walk) -> Boolean = { false },
): Walk? =
    listOfNotNull(owner, if (owner == Owners.GUEST) ended else Owners.GUEST).firstNotNullOfOrNull { by ->
        walks(by).firstOrNull { it.running && !isOver(it) }
    }

/** The upload queue (see [WalkStore]): the cut fixes of each walk, numbered by position. */
interface UploadQueue {
    suspend fun append(
        uuid: String,
        entry: QueueEntry,
    )

    /** [limit] entries from position [from] (an entry's `seq`). */
    suspend fun range(
        uuid: String,
        from: Int,
        limit: Int,
    ): List<QueueEntry>

    suspend fun length(uuid: String): Int

    /** The last entry of the queue, or null. */
    suspend fun last(uuid: String): QueueEntry?

    /** Takes away the entries at these positions: the rest close up, which is the renumbering. */
    suspend fun remove(
        uuid: String,
        positions: List<Int>,
    )

    /**
     * Takes away, from position [from] on, every entry [doomed] says yes to (a hidden zone added after they were queued), in one
     * step so that no point is queued between the reading and the removal. The first entry kept after a removed run says
     * `newSegment` (the server learns a break and nothing else), unless nothing stands before it. Says how many went.
     */
    suspend fun cut(
        uuid: String,
        from: Int,
        doomed: (QueueEntry) -> Boolean,
    ): Int

    /** Takes away every entry that came from an original after number [n]; says where the first of them stood and how many went. */
    suspend fun dropAfter(
        uuid: String,
        n: Int,
    ): Dropped

    /** Takes the whole queue away: the walk is sent and ended. */
    suspend fun purge(uuid: String)

    /** Points queued and not yet on the server, over [owner]'s walks that are still being sent (not refused, gone or ended). */
    suspend fun waiting(owner: Owner): Int

    /** Where the first removed entry stood and how many went. */
    data class Dropped(
        val first: Int,
        val removed: Int,
    )
}

/**
 * The originals (see [WalkStore]). Reads name the owner: **an owner reads only its own walks' originals** (R23), so a guest or
 * another account asking for a locked walk gets nothing.
 */
interface OriginalsStore {
    suspend fun append(
        uuid: String,
        original: Original,
    )

    /** Every original of the walk in the order it was taken, if the walk is [owner]'s; empty otherwise. */
    suspend fun originals(
        owner: Owner,
        uuid: String,
    ): List<Original>

    /** Takes away the originals after number [n] (the stretch of standing still, R14). */
    suspend fun dropAfter(
        uuid: String,
        n: Int,
    )
}
