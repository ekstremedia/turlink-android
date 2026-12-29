package no.turlink.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * The originals. **Reads name the owner and join to the walk**: an owner reads only its own walks' originals (map-screen R23), so a
 * guest or another account asking for a locked walk gets nothing. The recorder and the person's own export use it; **the uploader
 * is never given this DAO**.
 */
@Dao
interface OriginalsDao {
    /** A number written twice is written over, as the contract's "first copy" is the device's own record. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun append(row: FixEntity)

    @Query(
        """
        SELECT f.* FROM fixes f JOIN trips t ON t.uuid = f.tripUuid
        WHERE f.tripUuid = :uuid AND t.owner = :owner ORDER BY f.n
        """,
    )
    suspend fun originals(
        owner: String,
        uuid: String,
    ): List<FixEntity>

    @Query("DELETE FROM fixes WHERE tripUuid = :uuid AND n > :n")
    suspend fun deleteAfter(
        uuid: String,
        n: Int,
    )
}
