package no.turlink.app.recording

import java.io.IOException

/**
 * The three stores in memory, for the tests that are not about SQLite. `WalkStoreContractTest` runs every case against this and
 * against the Room stores, so that what the recorder, the upload and the library are tested on here is what the device runs on.
 */
class MemoryStores {
    private val walkRows = linkedMapOf<String, Walk>()
    private val queues = mutableMapOf<String, MutableList<QueueEntry>>()
    private val originalRows = mutableMapOf<String, MutableMap<Int, Original>>()
    private val zoneRows = linkedMapOf<Long, Zone>()
    private var nextZone = 1L
    private val discardRows = linkedSetOf<Pair<Owner, String>>()
    private val metaRows = mutableMapOf<Pair<Owner, String>, String>()

    /** When set, every write throws: a full or damaged disk. */
    var failing = false

    /** When set, every read throws too: a disk so full that the database cannot be opened. */
    var closed = false

    private fun mayWrite() {
        mayRead()
        if (failing) throw IOException("disk full")
    }

    private fun mayRead() {
        if (closed) throw IOException("unable to open the database file")
    }

    /** What is there, for a test to look at while the app cannot. */
    fun held(uuid: String): Walk? = walkRows[uuid]

    /** What a process that ends now leaves on the disk: the walks and the discards, for the process after it. */
    fun leftOnDisk(): MemoryStores =
        MemoryStores().also { next ->
            next.walkRows += walkRows
            queues.forEach { (uuid, entries) -> next.queues[uuid] = entries.toMutableList() }
            originalRows.forEach { (uuid, rows) -> next.originalRows[uuid] = rows.toMutableMap() }
            next.discardRows += discardRows
        }

    val walks: WalkStore =
        object : WalkStore {
            override suspend fun walks(owner: Owner): List<Walk> {
                mayRead()
                return walkRows.values
                    .filter { it.owner == owner }
                    .sortedWith(compareByDescending<Walk> { it.startedAtMs }.thenBy { it.uuid })
            }

            override suspend fun allWalks(): List<Walk> {
                mayRead()
                return walkRows.values.toList()
            }

            override suspend fun walk(uuid: String): Walk? {
                mayRead()
                return walkRows[uuid]
            }

            override suspend fun putWalk(walk: Walk) {
                mayWrite()
                val marked = walkRows[walk.uuid]?.zonesChanged == true
                walkRows[walk.uuid] = walk.copy(zonesChanged = walk.zonesChanged || marked)
            }

            override suspend fun updateWalk(
                uuid: String,
                change: (Walk) -> Walk,
            ): Walk? {
                mayWrite()
                val found = walkRows[uuid] ?: return null
                val changed = change(found)
                return changed
                    .copy(uuid = found.uuid, owner = found.owner, zonesChanged = found.zonesChanged || changed.zonesChanged)
                    .also { walkRows[uuid] = it }
            }

            override suspend fun updateAfterZoneCheck(
                uuid: String,
                zonesMatch: suspend () -> Boolean,
                change: (Walk) -> Walk,
            ): Walk? = if (zonesMatch()) updateWalk(uuid, change) else null

            override suspend fun deleteWalk(uuid: String) {
                mayWrite()
                walkRows.remove(uuid)
                queues.remove(uuid)
                originalRows.remove(uuid)
            }

            override suspend fun discardWalk(
                uuid: String,
                signedInAs: Owner?,
            ): Boolean {
                mayWrite()
                val walk = walkRows[uuid] ?: return false
                val server = owesServer(walk, signedInAs)
                if (server) discardRows += walk.owner to walk.uuid
                deleteWalk(uuid)
                return server
            }

            override suspend fun rekey(
                from: String,
                to: String,
            ) {
                mayWrite()
                val walk = walkRows.remove(from) ?: return
                walkRows[to] = walk.copy(uuid = to)
                queues.remove(from)?.let { queues[to] = it }
                originalRows.remove(from)?.let { originalRows[to] = it }
            }

            override suspend fun reassign(
                uuids: List<String>,
                to: Owner,
            ) {
                mayWrite()
                uuids.forEach { uuid -> walkRows[uuid]?.let { walkRows[uuid] = it.copy(owner = to) } }
            }

            override suspend fun zones(): List<Zone> {
                mayRead()
                return zoneRows.values.sortedBy { it.id }
            }

            override suspend fun putZone(zone: Zone): Zone {
                mayWrite()
                val stored = if (zone.id == 0L) zone.copy(id = nextZone++) else zone
                if (zoneRows[stored.id]?.copy(name = null) != stored.copy(name = null)) markZonesChanged()
                zoneRows[stored.id] = stored
                return stored
            }

            override suspend fun deleteZone(id: Long) {
                mayWrite()
                if (zoneRows.remove(id) != null) markZonesChanged()
            }

            private fun markZonesChanged() {
                walkRows.values.filter { !it.endSent }.forEach { walkRows[it.uuid] = it.copy(zonesChanged = true) }
            }

            override suspend fun pendingDiscards(owner: Owner): List<String> {
                mayRead()
                return discardRows.filter { it.first == owner }.map { it.second }
            }

            override suspend fun queueDiscard(
                owner: Owner,
                uuid: String,
            ) {
                mayWrite()
                discardRows += owner to uuid
            }

            override suspend fun settleDiscard(
                owner: Owner,
                uuid: String,
            ) {
                mayWrite()
                discardRows -= owner to uuid
            }

            override suspend fun meta(
                owner: Owner,
                name: String,
            ): String? {
                mayRead()
                return metaRows[owner to name]
            }

            override suspend fun putMeta(
                owner: Owner,
                name: String,
                value: String,
            ) {
                mayWrite()
                metaRows[owner to name] = value
            }

            override suspend fun removeOwner(owner: Owner) {
                mayWrite()
                walkRows.values.filter { it.owner == owner }.forEach {
                    walkRows.remove(it.uuid)
                    queues.remove(it.uuid)
                    originalRows.remove(it.uuid)
                }
                discardRows.removeAll { it.first == owner }
                metaRows.keys.removeAll { it.first == owner }
            }

            override suspend fun removeAll() {
                mayWrite()
                walkRows.clear()
                queues.clear()
                originalRows.clear()
                zoneRows.clear()
                metaRows.clear()
            }
        }

    val queue: UploadQueue =
        object : UploadQueue {
            private fun list(uuid: String): MutableList<QueueEntry> {
                mayRead()
                return queues.getOrPut(uuid) { mutableListOf() }
            }

            override suspend fun append(
                uuid: String,
                entry: QueueEntry,
            ) {
                mayWrite()
                val list = list(uuid)
                val at = list.indexOfFirst { it.n == entry.n }
                if (at >= 0) list[at] = entry else list.add(entry)
                list.sortBy { it.n }
            }

            override suspend fun range(
                uuid: String,
                from: Int,
                limit: Int,
            ) = list(uuid).drop(from).take(limit)

            override suspend fun length(uuid: String) = list(uuid).size

            override suspend fun last(uuid: String) = list(uuid).lastOrNull()

            override suspend fun waiting(owner: Owner) =
                walkRows.values
                    .filter { it.owner == owner && it.failed == null && !it.endSent }
                    .sumOf { maxOf(0, list(it.uuid).size - it.nextSeq) }

            override suspend fun remove(
                uuid: String,
                positions: List<Int>,
            ) {
                mayWrite()
                val list = list(uuid)
                val doomed = positions.toSet().mapNotNull { list.getOrNull(it) }
                list.removeAll(doomed.toSet())
            }

            override suspend fun cut(
                uuid: String,
                from: Int,
                doomed: (QueueEntry) -> Boolean,
            ): Int {
                mayWrite()
                val list = list(uuid)
                var removed = 0
                val kept = mutableListOf<QueueEntry>()
                var afterRun = false
                list.forEachIndexed { position, entry ->
                    if (position >= from && doomed(entry)) {
                        removed++
                        afterRun = true
                    } else {
                        kept += if (afterRun && kept.isNotEmpty() && !entry.newSegment) entry.copy(newSegment = true) else entry
                        afterRun = false
                    }
                }
                list.clear()
                list.addAll(kept)
                return removed
            }

            override suspend fun dropAfter(
                uuid: String,
                n: Int,
            ): UploadQueue.Dropped {
                mayWrite()
                val list = list(uuid)
                val first = list.count { it.n <= n }
                val removed = list.size - first
                list.removeAll { it.n > n }
                return UploadQueue.Dropped(first, removed)
            }

            override suspend fun purge(uuid: String) {
                mayWrite()
                queues.remove(uuid)
            }
        }

    val originals: OriginalsStore =
        object : OriginalsStore {
            override suspend fun append(
                uuid: String,
                original: Original,
            ) {
                mayWrite()
                originalRows.getOrPut(uuid) { sortedMapOf() }[original.n] = original
            }

            override suspend fun originals(
                owner: Owner,
                uuid: String,
            ): List<Original> {
                mayRead()
                if (walkRows[uuid]?.owner != owner) return emptyList()
                return originalRows[uuid]?.values?.sortedBy { it.n }.orEmpty()
            }

            override suspend fun dropAfter(
                uuid: String,
                n: Int,
            ) {
                mayWrite()
                originalRows[uuid]?.keys?.removeAll { it > n }
            }
        }
}
