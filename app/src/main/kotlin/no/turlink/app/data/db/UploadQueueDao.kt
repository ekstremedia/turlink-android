package no.turlink.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * The upload queue, and nothing else of the recording: the only DAO of points the uploader is given (map-screen R19). Its queries
 * name this table and the walks' own, and no other table of points: `PrivacyBoundaryTest` reads this file's queries to prove it.
 *
 * An entry's position in `ORDER BY n` is its `seq`, so a removal closes the numbering up by itself. `OFFSET` walks the entries
 * before the batch, which for the thousands of fixes of a long day is nothing next to the network round trip it precedes.
 */
@Dao
interface UploadQueueDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun append(row: QueueRow)

    @Query("SELECT * FROM upload_queue WHERE tripUuid = :uuid ORDER BY n LIMIT :limit OFFSET :from")
    suspend fun range(
        uuid: String,
        from: Int,
        limit: Int,
    ): List<QueueRow>

    @Query("SELECT * FROM upload_queue WHERE tripUuid = :uuid ORDER BY n")
    suspend fun all(uuid: String): List<QueueRow>

    @Query("SELECT COUNT(*) FROM upload_queue WHERE tripUuid = :uuid")
    suspend fun length(uuid: String): Int

    @Query("SELECT * FROM upload_queue WHERE tripUuid = :uuid ORDER BY n DESC LIMIT 1")
    suspend fun last(uuid: String): QueueRow?

    @Query("DELETE FROM upload_queue WHERE tripUuid = :uuid AND n = :n")
    suspend fun delete(
        uuid: String,
        n: Int,
    )

    @Query("UPDATE upload_queue SET newSegment = 1 WHERE tripUuid = :uuid AND n = :n")
    suspend fun markBreak(
        uuid: String,
        n: Int,
    )

    /** How many entries stand at or before the entry numbered [n]: where the first entry after it stands. */
    @Query("SELECT COUNT(*) FROM upload_queue WHERE tripUuid = :uuid AND n <= :n")
    suspend fun countUpTo(
        uuid: String,
        n: Int,
    ): Int

    @Query("DELETE FROM upload_queue WHERE tripUuid = :uuid AND n > :n")
    suspend fun deleteAfter(
        uuid: String,
        n: Int,
    )

    @Query("DELETE FROM upload_queue WHERE tripUuid = :uuid")
    suspend fun purge(uuid: String)

    /** Points queued and not yet on the server, over the owner's walks that are still being sent. */
    @Query(
        """
        SELECT COALESCE(SUM(MAX((SELECT COUNT(*) FROM upload_queue q WHERE q.tripUuid = t.uuid) - t.nextSeq, 0)), 0)
        FROM trips t WHERE t.owner = :owner AND t.failed IS NULL AND t.endSent = 0
        """,
    )
    suspend fun waiting(owner: String): Int
}
