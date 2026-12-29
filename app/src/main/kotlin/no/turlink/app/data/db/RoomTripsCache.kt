package no.turlink.app.data.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.trips.Box
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.CachedHeat
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Ghost
import no.turlink.app.trips.HeatCells
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.ServerTrack
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.touches
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** The [TripsCache] of [db]: this is where the database is turned into the one DAO and the transactions the cache is allowed. */
fun roomTripsCache(
    db: TurLinkDatabase,
    clock: () -> Long = System::currentTimeMillis,
) = RoomTripsCache(db.tripsCacheDao(), transactorOf(db), clock)

/**
 * [TripsCache] on SQLite (version 4 of the database, D31 and D35). A damaged row is a miss, never a crash: it is only a copy. So is
 * one that cannot be written, since the storage is full ([copied]), or read, since the database does not open for the same reason
 * ([found]). **The route that is followed and a delete are no copies**: their failure is the caller's to deal with.
 *
 * **A guest keeps nothing in the database** (map-screen R23, D35): a guest has no account to read other trips for, and the one thing
 * a guest can follow is a route of the device's own walks. That route is held in this object (the process: the service and the
 * screen share one cache) and not in a table, so a database that outlives the process holds no row of a guest.
 */
class RoomTripsCache(
    private val dao: TripsCacheDao,
    private val transaction: Transactor,
    private val clock: () -> Long = System::currentTimeMillis,
) : TripsCache {
    @Volatile
    private var guestFollowed: CachedRoute? = null

    /** Writes a copy of what the server said. One that cannot be written is asked for again, as one that was never kept. */
    private suspend fun copied(write: suspend () -> Unit) {
        try {
            transaction.run { write() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The storage is full: the screen has the answer itself.
        }
    }

    /** Reads a copy. One that cannot be read is a miss: the server is asked, as for one that was never kept. */
    private suspend fun <T> found(read: suspend () -> T): T? =
        try {
            read()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    // The JSON of up to 300 ghosts is parsed off the caller's thread: the caller may be the main one.
    override suspend fun ghosts(owner: Owner): List<Ghost> {
        if (owner == Owners.GUEST) return emptyList()
        val rows = found { dao.ghosts(owner) } ?: return emptyList()
        return withContext(Dispatchers.Default) { rows.mapNotNull { it.toGhost() } }
    }

    override suspend fun putGhosts(
        owner: Owner,
        ghosts: List<Ghost>,
    ) {
        if (ghosts.isEmpty() || owner == Owners.GUEST) return
        val now = clock()
        val rows =
            withContext(Dispatchers.Default) {
                ghosts.map { GhostEntity(owner, it.uuid, it.name, it.startedAtMs, it.distanceM, linesJson(it.lines), now) }
            }
        copied {
            dao.putGhosts(rows)
            dao.trimGhosts(owner, TripsCache.GHOSTS_KEPT)
        }
    }

    override suspend fun replaceGhostsIn(
        owner: Owner,
        box: Box,
        answered: List<Ghost>,
        complete: Boolean,
    ) {
        if (owner == Owners.GUEST) return
        if (complete) {
            val answeredUuids = answered.map { it.uuid }.toSet()
            val gone = ghosts(owner).filter { it.uuid !in answeredUuids && it.touches(box) }
            copied { gone.forEach { dao.deleteGhost(owner, it.uuid) } }
        }
        putGhosts(owner, answered)
    }

    override suspend fun rename(
        owner: Owner,
        uuid: String,
        name: String,
    ) {
        if (owner == Owners.GUEST) {
            guestFollowed = guestFollowed?.takeIf { it.uuid == uuid }?.copy(name = name) ?: guestFollowed
            return
        }
        copied {
            dao.renameGhost(owner, uuid, name)
            dao.renameRoute(owner, uuid, name)
        }
    }

    override suspend fun forgetTrip(
        owner: Owner,
        uuid: String,
        keptUntilMs: Long,
    ) {
        if (owner == Owners.GUEST) {
            if (guestFollowed?.uuid == uuid) guestFollowed = null
            return
        }
        transaction.run {
            dao.deleteGhost(owner, uuid, keptUntilMs)
            dao.deleteRoute(owner, uuid, keptUntilMs)
        }
    }

    override suspend fun route(
        owner: Owner,
        uuid: String,
    ): CachedRoute? {
        if (owner == Owners.GUEST) return guestFollowed?.takeIf { it.uuid == uuid }
        return found { dao.route(owner, uuid) }?.toRoute()
    }

    override suspend fun putRoute(
        owner: Owner,
        route: CachedRoute,
    ) {
        if (owner == Owners.GUEST) return
        copied {
            // A route that is being followed stays followed when the same trip is read again for a review.
            val followed = dao.route(owner, route.uuid)?.takeIf { it.followed }
            dao.putRoute(route.toEntity(owner, followed != null, clock()).copy(aim = followed?.aim))
            dao.trimRoutes(owner, TripsCache.ROUTES_KEPT)
        }
    }

    override suspend fun follow(
        owner: Owner,
        route: CachedRoute,
    ) {
        // A guest's own or a link's trip is held in memory alone. A marked route is public, and is kept so that it lasts a kill.
        val inMemory = owner == Owners.GUEST && route.marked == null
        transaction.run {
            dao.clearFollowed(owner)
            dao.deleteMarkedLeft(owner)
            if (!inMemory) dao.putRoute(route.toEntity(owner, followed = true, now = clock()))
        }
        // After the write: one that failed leaves the route followed before, here as in the database.
        if (owner == Owners.GUEST) guestFollowed = route.takeIf { inMemory }
    }

    override suspend fun followed(owner: Owner): CachedRoute? {
        if (owner == Owners.GUEST) guestFollowed?.let { return it }
        return dao.followed(owner)?.toRoute()
    }

    override suspend fun stopFollowing(owner: Owner) {
        if (owner == Owners.GUEST) guestFollowed = null
        transaction.run {
            dao.clearFollowed(owner)
            dao.deleteMarkedLeft(owner)
        }
    }

    override suspend fun keepAim(
        owner: Owner,
        uuid: String,
        aim: FollowAim,
    ) {
        guestFollowed = guestFollowed?.takeIf { owner == Owners.GUEST && it.uuid == uuid }?.copy(aim = aim) ?: guestFollowed
        dao.setAim(owner, uuid, aim.toJson())
    }

    override suspend fun putHeat(
        owner: Owner,
        heat: CachedHeat,
    ) {
        if (owner == Owners.GUEST) return
        putHeatOf(owner, heat)
    }

    private suspend fun putHeatOf(
        owner: Owner,
        heat: CachedHeat,
    ) = copied {
        val key = keyOf(heat.z, heat.friends, heat.box)
        dao.putHeat(
            HeatEntity(
                owner,
                key,
                heat.z,
                heat.friends,
                heat.box.west,
                heat.box.south,
                heat.box.east,
                heat.box.north,
                heat.cells.cellM,
                cellsJson(heat.cells),
                clock(),
            ),
        )
        dao.trimHeat(owner, TripsCache.HEAT_KEPT)
    }

    override suspend fun heatCovering(
        owner: Owner,
        z: Int,
        friends: Boolean,
        view: Box,
    ): CachedHeat? {
        val kept = found { dao.heat(owner, z, friends) }.orEmpty()
        return kept.firstOrNull { Boxes.within(view, Box(it.west, it.south, it.east, it.north)) }?.toHeat()
    }

    override suspend fun forgetFriends(
        owner: Owner,
        keptUntilMs: Long,
    ) {
        // A guest has no friends, and keeps nothing of the account's kind but the one route it follows (its own or a link's).
        if (owner == Owners.GUEST) return
        transaction.run {
            dao.deleteFriendRoutesOf(owner, keptUntilMs)
            dao.deleteFriendHeatOf(owner, keptUntilMs)
        }
    }

    override suspend fun removeOwner(owner: Owner) {
        if (owner == Owners.GUEST) guestFollowed = null
        transaction.run {
            dao.deleteGhostsOf(owner)
            dao.deleteRoutesOf(owner)
            dao.deleteHeatOf(owner)
        }
    }

    private fun keyOf(
        z: Int,
        friends: Boolean,
        box: Box,
    ) = "$z|${if (friends) 1 else 0}|" + String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f", box.west, box.south, box.east, box.north)

    // ------------------------------------------------------------------------------------------------------------------
    // The rows as JSON. A row that cannot be read is a miss: this is a copy of what the server said, and the server is asked again.

    private fun linesJson(lines: List<List<LonLatPoint>>): String =
        JSONArray(lines.map { line -> JSONArray(line.map { JSONArray().put(it.lon).put(it.lat) }) }).toString()

    private fun GhostEntity.toGhost(): Ghost? =
        runCatching {
            val array = JSONArray(lines)
            val parsed =
                (0 until array.length()).map { l ->
                    val line = array.getJSONArray(l)
                    (0 until line.length()).map { LonLatPoint(line.getJSONArray(it).getDouble(0), line.getJSONArray(it).getDouble(1)) }
                }
            Ghost(uuid, name, startedAtMs, distanceM, parsed)
        }.getOrNull()

    private fun CachedRoute.toEntity(
        owner: Owner,
        followed: Boolean,
        now: Long,
    ) = RouteEntity(
        owner,
        uuid,
        name,
        startedAtMs,
        distanceM,
        ascentM,
        durationS,
        JSONObject()
            .put("lon", JSONArray(track.lon))
            .put("lat", JSONArray(track.lat))
            .put("ele", JSONArray(track.ele.map { it ?: JSONObject.NULL }))
            .put("starts", JSONArray(track.starts))
            .put("t", JSONArray(track.t.map { it ?: JSONObject.NULL }))
            .toString(),
        followed,
        now,
        utcOffsetS,
        access,
        marked?.toJson(),
        aim.toJson(),
    )

    private fun RouteEntity.toRoute(): CachedRoute? =
        runCatching {
            val json = JSONObject(track)

            fun doubles(key: String) = json.getJSONArray(key).let { a -> (0 until a.length()).map { a.getDouble(it) } }
            val ele = json.getJSONArray("ele").let { a -> (0 until a.length()).map { if (a.isNull(it)) null else a.getDouble(it) } }
            val starts = json.getJSONArray("starts").let { a -> (0 until a.length()).map { a.getInt(it) } }
            // A row written before the times were kept has none: its heights are then shown as they are until it is read again.
            val times = json.optJSONArray("t")?.let { a -> (0 until a.length()).map { if (a.isNull(it)) null else a.getLong(it) } }
            CachedRoute(
                uuid,
                name,
                startedAtMs,
                distanceM,
                ascentM,
                durationS,
                ServerTrack(doubles("lon"), doubles("lat"), ele, starts, times.orEmpty()),
                utcOffsetS,
                access,
                marked?.let(MarkedRoute::ofJson),
                FollowAim.ofJson(aim),
            )
        }.getOrNull()

    private fun cellsJson(cells: HeatCells): String =
        JSONObject()
            .put("lon", JSONArray(cells.lon))
            .put("lat", JSONArray(cells.lat))
            .put("n", JSONArray(cells.n))
            .toString()

    private fun HeatEntity.toHeat(): CachedHeat? =
        runCatching {
            val json = JSONObject(cells)

            fun doubles(key: String) = json.getJSONArray(key).let { a -> (0 until a.length()).map { a.getDouble(it) } }
            CachedHeat(
                z,
                friends,
                Box(west, south, east, north),
                HeatCells(cellM, doubles("lon"), doubles("lat"), doubles("n").map { it.toInt() }),
            )
        }.getOrNull()
}
