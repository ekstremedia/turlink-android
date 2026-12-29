package no.turlink.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert

/**
 * The walks, the zones, the discards and the owner's small answers: everything of version 2 except the two tables whose separation
 * is the privacy rule ([UploadQueueDao] and [OriginalsDao], one file each). The uploader may be handed this DAO. **No query here
 * names `fixes`** (`PrivacyBoundaryTest` reads this file): deleting a walk takes its originals along through the foreign key's
 * cascade, which is the database's doing and not a query that reads them.
 */
@Dao
interface WalkDao {
    @Query("SELECT * FROM trips WHERE owner = :owner ORDER BY startedAtMs DESC, uuid")
    suspend fun walks(owner: String): List<WalkEntity>

    @Query("SELECT * FROM trips")
    suspend fun allWalks(): List<WalkEntity>

    @Query("SELECT * FROM trips WHERE uuid = :uuid")
    suspend fun walk(uuid: String): WalkEntity?

    /** Insert or update in place: never a delete and an insert, which would take the originals and the queue with it (cascade). */
    @Upsert
    suspend fun put(walk: WalkEntity)

    @Query("DELETE FROM trips WHERE uuid = :uuid")
    suspend fun delete(uuid: String)

    /** The foreign keys of the originals and the queue follow the new uuid (`ON UPDATE CASCADE`). */
    @Query("UPDATE trips SET uuid = :to WHERE uuid = :from")
    suspend fun rekey(
        from: String,
        to: String,
    )

    @Query("UPDATE trips SET owner = :to WHERE uuid IN (:uuids)")
    suspend fun reassign(
        uuids: List<String>,
        to: String,
    )

    @Query("DELETE FROM trips WHERE owner = :owner")
    suspend fun deleteWalksOf(owner: String)

    @Query("DELETE FROM trips")
    suspend fun deleteAllWalks()

    // Hidden zones.
    @Query("SELECT * FROM zones ORDER BY id")
    suspend fun zones(): List<ZoneEntity>

    @Upsert
    suspend fun putZone(zone: ZoneEntity): Long

    @Query("SELECT * FROM zones WHERE id = :id")
    suspend fun zone(id: Long): ZoneEntity?

    /** Every walk the server does not have as ended is never shared live again (D72). In the zone change's own transaction. */
    @Query("UPDATE trips SET zonesChanged = 1 WHERE endSent = 0")
    suspend fun markZonesChanged()

    @Query("DELETE FROM zones WHERE id = :id")
    suspend fun deleteZone(id: Long)

    @Query("DELETE FROM zones")
    suspend fun deleteAllZones()

    // Discards.
    @Query("SELECT uuid FROM discards WHERE owner = :owner ORDER BY rowid")
    suspend fun discards(owner: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addDiscard(discard: DiscardEntity)

    @Query("DELETE FROM discards WHERE owner = :owner AND uuid = :uuid")
    suspend fun settleDiscard(
        owner: String,
        uuid: String,
    )

    @Query("DELETE FROM discards WHERE owner = :owner")
    suspend fun deleteDiscardsOf(owner: String)

    @Query("SELECT * FROM discards ORDER BY rowid")
    suspend fun allDiscards(): List<DiscardEntity>

    // Owner meta.
    @Query("SELECT value FROM owner_meta WHERE owner = :owner AND name = :name")
    suspend fun meta(
        owner: String,
        name: String,
    ): String?

    @Upsert
    suspend fun putMeta(meta: MetaEntity)

    /** The offline copies of other trips (version 3, D31) go with their owner and with "Remove everything": nothing of an account stays. */
    @Query("DELETE FROM ghosts WHERE owner = :owner")
    suspend fun deleteGhostsOf(owner: String)

    @Query("DELETE FROM routes WHERE owner = :owner")
    suspend fun deleteRoutesOf(owner: String)

    @Query("DELETE FROM heat_cache WHERE owner = :owner")
    suspend fun deleteHeatOf(owner: String)

    @Query("DELETE FROM ghosts")
    suspend fun deleteAllGhosts()

    @Query("DELETE FROM routes")
    suspend fun deleteAllRoutes()

    @Query("DELETE FROM heat_cache")
    suspend fun deleteAllHeat()

    @Query("DELETE FROM owner_meta WHERE owner = :owner")
    suspend fun deleteMetaOf(owner: String)

    @Query("DELETE FROM owner_meta")
    suspend fun deleteAllMeta()
}
