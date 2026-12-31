package no.turlink.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/*
 * The tables of version 3 of the database (docs/decisions.md D31): what the device keeps of **other** trips, so that the map can draw
 * them offline and a route that is being followed never asks the network. Three tables, each keyed by the owner (map-screen R23: an
 * account's data is invisible to a guest or to another account, and goes with the account):
 *
 *   ghosts      the simplified lines `GET trips/lines` answered (the newest 300 of an owner);
 *   routes      a trip read for a review or a follow, with its track (a few of the last, and the one being followed, which is kept);
 *   heat_cache  the squares of the heatmap of a view (the last few boxes).
 *
 * None of them holds an original or a hidden-zone fix: they are what the server answered, which is cut already. The lines and
 * tracks are JSON texts, written and read by [RoomTripsCache] and nothing else.
 */

/** One ghost line of an owner. */
@Entity(tableName = "ghosts", primaryKeys = ["owner", "uuid"], indices = [Index("owner", "startedAtMs")])
data class GhostEntity(
    val owner: String,
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val distanceM: Double?,
    /** `[[[lon, lat], …], …]`: the segments. */
    val lines: String,
    val savedAtMs: Long,
)

/** A trip read in full (a review or a follow): its numbers and its thinned track. */
@Entity(tableName = "routes", primaryKeys = ["owner", "uuid"], indices = [Index("owner", "followed")])
data class RouteEntity(
    val owner: String,
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val distanceM: Double?,
    val ascentM: Double?,
    val durationS: Double?,
    /** `{"lon":[…],"lat":[…],"ele":[…],"starts":[…]}`: the server's own track arrays. */
    val track: String,
    /** The route being followed: at most one for an owner, and it is never trimmed away. */
    val followed: Boolean,
    val savedAtMs: Long,
    /** The trip's own offset from UTC (version 4, D35): its day name and its file name. */
    @ColumnInfo(defaultValue = "0") val utcOffsetS: Int = 0,
    /** What the account may do with the trip (version 4): `owner`, `friend`, `link`, or null for a copy written before it was kept. */
    val access: String? = null,
    /** Of a route of the catalogue that is followed (version 5, D59): what it is, as `MarkedRoute` writes it. */
    val marked: String? = null,
    /** What the person has asked of the route they follow (version 8, D89), as `FollowAim` writes it. Null where nothing is. */
    val aim: String? = null,
)

/** Heat reuses the existing table. A zoom of -1 identifies a grouped line reply for all zoom levels. */
@Entity(tableName = "heat_cache", primaryKeys = ["owner", "key"], indices = [Index("owner", "savedAtMs")])
data class HeatEntity(
    val owner: String,
    /** The zoom, the friends flag and the box: one row for each question that was answered. */
    val key: String,
    val z: Int,
    val friends: Boolean,
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
    val cellM: Double,
    /** Validated JSON for lines, or the old cell arrays for rows saved by earlier versions. */
    val cells: String,
    val savedAtMs: Long,
)
