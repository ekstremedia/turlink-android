package no.turlink.app.data.db

import no.turlink.app.recording.Owner
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.UploadQueue
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.recording.owesServer

/*
 * The two stores the upload and the library are given (map-screen R19). **This file never names the originals**: no `OriginalsDao`,
 * no `FixEntity`, no `fixes` table; the originals' store is `RoomOriginals.kt`, and `PrivacyBoundaryTest` reads both files.
 */

/**
 * [WalkStore] on SQLite. Every method that must not meet another write between its read and its write runs in one transaction
 * (`withTransaction` serialises writers), which is what the web's single IndexedDB transaction is.
 */
class RoomWalkStore(
    private val dao: WalkDao,
    private val transaction: Transactor,
) : WalkStore {
    override suspend fun walks(owner: Owner): List<Walk> = dao.walks(owner).map { it.toWalk() }

    override suspend fun allWalks(): List<Walk> = dao.allWalks().map { it.toWalk() }

    override suspend fun walk(uuid: String): Walk? = dao.walk(uuid)?.toWalk()

    override suspend fun putWalk(walk: Walk) =
        transaction.run {
            val marked = walk.zonesChanged || dao.walk(walk.uuid)?.zonesChanged == true
            dao.put(walk.copy(zonesChanged = marked).toEntity())
        }

    override suspend fun updateWalk(
        uuid: String,
        change: (Walk) -> Walk,
    ): Walk? = updateAfterZoneCheck(uuid, { true }, change)

    override suspend fun updateAfterZoneCheck(
        uuid: String,
        zonesMatch: suspend () -> Boolean,
        change: (Walk) -> Walk,
    ): Walk? =
        transaction.run {
            if (!zonesMatch()) return@run null
            val found = dao.walk(uuid)?.toWalk() ?: return@run null
            // The uuid and the owner are the walk's identity: a change function cannot move a walk out from under its keys. The
            // zone mark is never taken back (D72).
            val changed = change(found)
            changed
                .copy(uuid = found.uuid, owner = found.owner, zonesChanged = found.zonesChanged || changed.zonesChanged)
                .also { dao.put(it.toEntity()) }
        }

    override suspend fun deleteWalk(uuid: String) = dao.delete(uuid)

    override suspend fun discardWalk(
        uuid: String,
        signedInAs: Owner?,
    ): Boolean =
        transaction.run {
            val walk = dao.walk(uuid)?.toWalk() ?: return@run false
            // One step: the delete is written down and the walk goes, or neither does (a kill between them leaves nothing half done).
            val server = owesServer(walk, signedInAs)
            if (server) dao.addDiscard(DiscardEntity(walk.owner, walk.uuid))
            dao.delete(uuid)
            server
        }

    override suspend fun rekey(
        from: String,
        to: String,
    ) = dao.rekey(from, to).let { Unit }

    override suspend fun reassign(
        uuids: List<String>,
        to: Owner,
    ) {
        if (uuids.isNotEmpty()) dao.reassign(uuids, to)
    }

    override suspend fun zones(): List<Zone> = dao.zones().map { it.toZone() }

    override suspend fun putZone(zone: Zone): Zone =
        transaction.run {
            val row = zone.toEntity()
            val before = dao.zone(zone.id)
            val id = dao.putZone(row)
            // A new name alone hides nothing else.
            if (before?.copy(name = null) != row.copy(name = null)) dao.markZonesChanged()
            // An update answers -1: the zone keeps the id it came with.
            if (id > 0 && zone.id == 0L) zone.copy(id = id) else zone
        }

    override suspend fun deleteZone(id: Long) =
        transaction.run {
            val there = dao.zone(id) != null
            dao.deleteZone(id)
            if (there) dao.markZonesChanged()
        }

    override suspend fun pendingDiscards(owner: Owner): List<String> = dao.discards(owner)

    override suspend fun queueDiscard(
        owner: Owner,
        uuid: String,
    ) = dao.addDiscard(DiscardEntity(owner, uuid))

    override suspend fun settleDiscard(
        owner: Owner,
        uuid: String,
    ) = dao.settleDiscard(owner, uuid)

    override suspend fun meta(
        owner: Owner,
        name: String,
    ): String? = dao.meta(owner, name)

    override suspend fun putMeta(
        owner: Owner,
        name: String,
        value: String,
    ) = dao.putMeta(MetaEntity(owner, name, value))

    override suspend fun removeOwner(owner: Owner) =
        transaction.run {
            // The walks go, and with them their originals and queues (cascade).
            dao.deleteWalksOf(owner)
            dao.deleteDiscardsOf(owner)
            dao.deleteMetaOf(owner)
            dao.deleteGhostsOf(owner)
            dao.deleteRoutesOf(owner)
            dao.deleteHeatOf(owner)
        }

    override suspend fun removeAll() =
        transaction.run {
            dao.deleteAllWalks()
            dao.deleteAllZones()
            dao.deleteAllMeta()
            dao.deleteAllGhosts()
            dao.deleteAllRoutes()
            dao.deleteAllHeat()
            // The discards stay (see `WalkStore.removeAll`).
        }
}

/** [UploadQueue] on SQLite: `upload_queue` and nothing else. */
class RoomUploadQueue(
    private val dao: UploadQueueDao,
    private val transaction: Transactor,
) : UploadQueue {
    override suspend fun append(
        uuid: String,
        entry: QueueEntry,
    ) = dao.append(entry.toRow(uuid))

    override suspend fun range(
        uuid: String,
        from: Int,
        limit: Int,
    ): List<QueueEntry> = dao.range(uuid, from, limit).map { it.toEntry() }

    override suspend fun length(uuid: String): Int = dao.length(uuid)

    override suspend fun last(uuid: String): QueueEntry? = dao.last(uuid)?.toEntry()

    override suspend fun waiting(owner: Owner): Int = dao.waiting(owner)

    override suspend fun remove(
        uuid: String,
        positions: List<Int>,
    ) = transaction.run {
        val rows = dao.all(uuid)
        positions.toSet().forEach { position -> rows.getOrNull(position)?.let { dao.delete(uuid, it.n) } }
    }

    override suspend fun cut(
        uuid: String,
        from: Int,
        doomed: (QueueEntry) -> Boolean,
    ): Int =
        transaction.run {
            var removed = 0
            var kept = 0
            var afterRun = false
            dao.all(uuid).forEachIndexed { position, row ->
                if (position >= from && doomed(row.toEntry())) {
                    removed++
                    afterRun = true
                    dao.delete(uuid, row.n)
                } else {
                    // The first entry kept after a removed run begins a new segment, unless nothing stands before it.
                    if (afterRun && kept > 0 && !row.newSegment) dao.markBreak(uuid, row.n)
                    afterRun = false
                    kept++
                }
            }
            removed
        }

    override suspend fun dropAfter(
        uuid: String,
        n: Int,
    ): UploadQueue.Dropped =
        transaction.run {
            val first = dao.countUpTo(uuid, n)
            val removed = dao.length(uuid) - first
            if (removed > 0) dao.deleteAfter(uuid, n)
            UploadQueue.Dropped(first, removed)
        }

    override suspend fun purge(uuid: String) = dao.purge(uuid)
}
