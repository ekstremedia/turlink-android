package no.turlink.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/**
 * The offline copies of other trips (version 3, D31): ghosts, routes and heat, each read and written for one owner. **No query here
 * names `fixes` or `upload_queue`**: what is kept is what the server answered, already cut by its policy.
 */
@Dao
interface TripsCacheDao {
    @Query("SELECT * FROM ghosts WHERE owner = :owner ORDER BY startedAtMs DESC, uuid")
    suspend fun ghosts(owner: String): List<GhostEntity>

    @Upsert
    suspend fun putGhosts(ghosts: List<GhostEntity>)

    /** Keeps the newest [keep] of an owner. */
    @Query(
        "DELETE FROM ghosts WHERE owner = :owner AND uuid NOT IN " +
            "(SELECT uuid FROM ghosts WHERE owner = :owner ORDER BY startedAtMs DESC, uuid LIMIT :keep)",
    )
    suspend fun trimGhosts(
        owner: String,
        keep: Int,
    )

    /** One that was kept again after [until] stays, here as in the deletes below that say so. */
    @Query("DELETE FROM ghosts WHERE owner = :owner AND uuid = :uuid AND savedAtMs <= :until")
    suspend fun deleteGhost(
        owner: String,
        uuid: String,
        until: Long = Long.MAX_VALUE,
    )

    @Query("SELECT * FROM routes WHERE owner = :owner AND uuid = :uuid")
    suspend fun route(
        owner: String,
        uuid: String,
    ): RouteEntity?

    @Query("SELECT * FROM routes WHERE owner = :owner AND followed = 1 LIMIT 1")
    suspend fun followed(owner: String): RouteEntity?

    @Upsert
    suspend fun putRoute(route: RouteEntity)

    @Query("UPDATE routes SET followed = 0, aim = NULL WHERE owner = :owner AND followed = 1")
    suspend fun clearFollowed(owner: String)

    /** A marked route is kept only while it is followed. */
    @Query("DELETE FROM routes WHERE owner = :owner AND marked IS NOT NULL AND followed = 0")
    suspend fun deleteMarkedLeft(owner: String)

    @Query("UPDATE routes SET aim = :aim WHERE owner = :owner AND uuid = :uuid AND followed = 1")
    suspend fun setAim(
        owner: String,
        uuid: String,
        aim: String?,
    )

    @Query("UPDATE routes SET followed = 1 WHERE owner = :owner AND uuid = :uuid")
    suspend fun setFollowed(
        owner: String,
        uuid: String,
    )

    /** Keeps the route being followed and the [keep] latest others. */
    @Query(
        "DELETE FROM routes WHERE owner = :owner AND followed = 0 AND uuid NOT IN " +
            "(SELECT uuid FROM routes WHERE owner = :owner AND followed = 0 ORDER BY savedAtMs DESC, uuid LIMIT :keep)",
    )
    suspend fun trimRoutes(
        owner: String,
        keep: Int,
    )

    @Query("UPDATE ghosts SET name = :name WHERE owner = :owner AND uuid = :uuid")
    suspend fun renameGhost(
        owner: String,
        uuid: String,
        name: String,
    )

    @Query("UPDATE routes SET name = :name WHERE owner = :owner AND uuid = :uuid")
    suspend fun renameRoute(
        owner: String,
        uuid: String,
        name: String,
    )

    @Query("DELETE FROM routes WHERE owner = :owner AND uuid = :uuid AND savedAtMs <= :until")
    suspend fun deleteRoute(
        owner: String,
        uuid: String,
        until: Long,
    )

    @Query("SELECT * FROM heat_cache WHERE owner = :owner AND z = :z AND friends = :friends ORDER BY savedAtMs DESC")
    suspend fun heat(
        owner: String,
        z: Int,
        friends: Boolean,
    ): List<HeatEntity>

    @Upsert
    suspend fun putHeat(heat: HeatEntity)

    /** Keeps the newest [keep] boxes of an owner. */
    @Query(
        "DELETE FROM heat_cache WHERE owner = :owner AND `key` NOT IN " +
            "(SELECT `key` FROM heat_cache WHERE owner = :owner ORDER BY savedAtMs DESC LIMIT :keep)",
    )
    suspend fun trimHeat(
        owner: String,
        keep: Int,
    )

    /** The routes kept as a friend's (`access` `friend`), the one being followed too. */
    @Query("DELETE FROM routes WHERE owner = :owner AND access = 'friend' AND savedAtMs <= :until")
    suspend fun deleteFriendRoutesOf(
        owner: String,
        until: Long,
    )

    /** Discard the complete region when a walk is erased. Its neighbours' counts need a new answer too. */
    @Query("DELETE FROM heat_cache WHERE owner = :owner AND savedAtMs <= :until AND instr(cells, :uuid) > 0")
    suspend fun deleteHeatContaining(
        owner: String,
        uuid: String,
        until: Long,
    )

    /** The heat views that counted the friends' trips. */
    @Query("DELETE FROM heat_cache WHERE owner = :owner AND friends = 1 AND savedAtMs <= :until")
    suspend fun deleteFriendHeatOf(
        owner: String,
        until: Long,
    )

    @Query("DELETE FROM ghosts WHERE owner = :owner")
    suspend fun deleteGhostsOf(owner: String)

    @Query("DELETE FROM routes WHERE owner = :owner")
    suspend fun deleteRoutesOf(owner: String)

    @Query("DELETE FROM heat_cache WHERE owner = :owner")
    suspend fun deleteHeatOf(owner: String)
}
