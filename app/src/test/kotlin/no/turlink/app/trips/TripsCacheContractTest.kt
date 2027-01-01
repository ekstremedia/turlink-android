package no.turlink.app.trips

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.RouteEntity
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomTripsCache
import no.turlink.app.recording.Owners
import no.turlink.app.routes.MarkedRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the device keeps of other trips (D31), as cases both stores must pass: per owner and invisible to another (R23), the newest
 * kept and the rest trimmed, the route being followed never trimmed away, and a heat view found again only for what it covers.
 */
abstract class TripsCacheContractTest {
    protected abstract fun cache(): TripsCache

    /** The time as the store sees it. It moves on at every write, so that "newest" is the order of the writes. */
    protected var now = 1_000L

    private fun ghost(
        uuid: String,
        started: Long,
    ) = Ghost(uuid, "Tur $uuid", started, 1000.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))

    private fun route(
        uuid: String,
        started: Long = 1,
    ) = CachedRoute(
        uuid,
        "Rute",
        started,
        1200.5,
        40.0,
        600.0,
        ServerTrack(listOf(10.0, 10.1, 10.2), listOf(60.0, 60.1, 60.2), listOf(1.0, null, 3.0), listOf(2), listOf(1000L, null, 3000L)),
    )

    @Test
    fun `ghosts come back as they were written, newest first, for their owner only`() =
        runBlocking {
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("old", 1), ghost("new", 9)))
            cache.putGhosts("a2", listOf(ghost("other", 5)))
            assertEquals(listOf("new", "old"), cache.ghosts("a1").map { it.uuid })
            assertEquals(ghost("new", 9), cache.ghosts("a1").first())
            assertEquals(listOf("other"), cache.ghosts("a2").map { it.uuid })
            assertTrue(cache.ghosts("guest").isEmpty())
        }

    @Test
    fun `a ghost of the same trip is replaced, and only the newest 300 are kept`() =
        runBlocking {
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("x", 1)))
            cache.putGhosts("a1", listOf(ghost("x", 1).copy(name = "Nytt navn")))
            assertEquals("Nytt navn", cache.ghosts("a1").single().name)
            cache.putGhosts("a1", (1..310).map { ghost("g$it", it.toLong() + 10) })
            val kept = cache.ghosts("a1")
            assertEquals(TripsCache.GHOSTS_KEPT, kept.size)
            assertTrue("the oldest went", kept.none { it.uuid == "x" || it.uuid == "g1" })
            assertEquals("g310", kept.first().uuid)
        }

    private val answered = Box(10.0, 60.0, 10.5, 60.5)

    @Test
    fun `an answered box replaces the kept ghosts that touch it, and leaves the others and other owners alone`() =
        runBlocking {
            val cache = cache()
            val inside = ghost("gone", 1)
            val outside = ghost("far", 2).copy(lines = listOf(listOf(LonLatPoint(20.0, 50.0), LonLatPoint(20.1, 50.1))))
            cache.putGhosts("a1", listOf(inside, outside, ghost("kept", 3)))
            cache.putGhosts("a2", listOf(ghost("theirs", 1)))
            val cut = ghost("kept", 3).copy(lines = listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.05, 60.05))))
            cache.replaceGhostsIn("a1", answered, listOf(cut), complete = true)
            assertEquals(setOf("far", "kept"), cache.ghosts("a1").map { it.uuid }.toSet())
            assertEquals("the answer carries the cut line", cut, cache.ghosts("a1").single { it.uuid == "kept" })
            assertEquals(listOf("theirs"), cache.ghosts("a2").map { it.uuid })
        }

    @Test
    fun `an answer that is not complete only adds`() =
        runBlocking {
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("old", 1)))
            cache.replaceGhostsIn("a1", answered, listOf(ghost("new", 2)), complete = false)
            assertEquals(setOf("old", "new"), cache.ghosts("a1").map { it.uuid }.toSet())
        }

    @Test
    fun `a rename changes the kept ghost, the kept route and the followed route`() =
        runBlocking {
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("t", 1)))
            cache.follow("a1", route("t"))
            cache.putRoute("a1", route("other"))
            cache.rename("a1", "t", "Nytt")
            assertEquals("Nytt", cache.ghosts("a1").single().name)
            assertEquals("Nytt", cache.route("a1", "t")?.name)
            assertEquals("Nytt", cache.followed("a1")?.name)
            assertEquals("Rute", cache.route("a1", "other")?.name)
            cache.rename("a2", "t", "Ikke din")
            assertEquals("Nytt", cache.route("a1", "t")?.name)
        }

    @Test
    fun `a route keeps its own offset from UTC and what the account may do with it`() =
        runBlocking {
            val cache = cache()
            cache.putRoute("a1", route("r").copy(utcOffsetS = 7200, access = "friend"))
            assertEquals(7200, cache.route("a1", "r")?.utcOffsetS)
            assertEquals("friend", cache.route("a1", "r")?.access)
            cache.follow("a1", route("f").copy(utcOffsetS = -3600, access = "owner", endedAtMs = 726000L))
            assertEquals(726000L, cache.followed("a1")?.endedAtMs)
            assertEquals(-3600, cache.followed("a1")?.utcOffsetS)
            assertEquals("owner", cache.followed("a1")?.access)
        }

    @Test
    fun `a route keeps its track with the heights that are missing`() =
        runBlocking {
            val cache = cache()
            cache.putRoute("a1", route("r"))
            assertEquals(route("r"), cache.route("a1", "r"))
            assertNull(cache.route("a2", "r"))
            assertNull(cache.followed("a1"))
        }

    @Test
    fun `the route being followed is kept whatever else is read, and stays followed when read again`() =
        runBlocking {
            val cache = cache()
            cache.follow("a1", route("walked"))
            (1..TripsCache.ROUTES_KEPT + 5).forEach { cache.putRoute("a1", route("r$it")) }
            assertEquals("walked", cache.followed("a1")?.uuid)
            cache.putRoute("a1", route("walked").copy(name = "Omdøpt"))
            assertEquals("Omdøpt", cache.followed("a1")?.name)
            val others = (1..TripsCache.ROUTES_KEPT + 5).count { cache.route("a1", "r$it") != null }
            assertEquals(TripsCache.ROUTES_KEPT, others)
            assertNull("another account has no followed route", cache.followed("a2"))
            cache.stopFollowing("a1")
            assertNull(cache.followed("a1"))
            assertNotNull("the route stays as an ordinary kept one", cache.route("a1", "walked"))
        }

    @Test
    fun `following another route lets the first one go`() =
        runBlocking {
            val cache = cache()
            cache.follow("a1", route("first"))
            cache.follow("a1", route("second"))
            assertEquals("second", cache.followed("a1")?.uuid)
        }

    @Test
    fun `a deleted trip leaves nothing, the followed route included`() =
        runBlocking {
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("t", 1)))
            cache.follow("a1", route("t"))
            cache.forgetTrip("a1", "t")
            assertTrue(cache.ghosts("a1").isEmpty())
            assertNull(cache.route("a1", "t"))
            assertNull(cache.followed("a1"))
        }

    @Test
    fun `heat is found again for the same zoom and friends flag and a view inside the box, the newest first`() =
        runBlocking {
            val cache = cache()
            val json = heatJson(3)
            cache.putHeat("a1", CachedHeat(12, false, Box(10.0, 60.0, 10.5, 60.3), json))
            assertNotNull(cache.heatCovering("a1", 12, false, Box(10.1, 60.1, 10.2, 60.2)))
            assertNull("another zoom", cache.heatCovering("a1", 11, false, Box(10.1, 60.1, 10.2, 60.2)))
            assertNull("the friends' heat is not the own heat", cache.heatCovering("a1", 12, true, Box(10.1, 60.1, 10.2, 60.2)))
            assertNull("a view that sticks out", cache.heatCovering("a1", 12, false, Box(9.9, 60.1, 10.2, 60.2)))
            assertNull("another owner", cache.heatCovering("a2", 12, false, Box(10.1, 60.1, 10.2, 60.2)))
            assertEquals(json, cache.heatCovering("a1", 12, false, Box(10.1, 60.1, 10.2, 60.2))?.json)
        }

    @Test
    fun `a deleted walk can no longer reappear through the offline heat layer`() =
        runBlocking {
            val cache = cache()
            val region = Box(10.0, 60.0, 10.5, 60.3)
            val kept = CachedHeat(CachedHeat.LINES, false, region, heatJson())
            cache.putHeat("a1", kept)
            cache.putHeat("a2", kept)
            cache.forgetTrip("a1", "other")
            assertNotNull(cache.heatCovering("a1", CachedHeat.LINES, false, region))
            cache.forgetTrip("a1", "h1")
            assertNull(cache.heatCovering("a1", CachedHeat.LINES, false, region))
            assertNotNull(cache.heatCovering("a2", CachedHeat.LINES, false, region))
        }

    @Test
    fun `only the last eight boxes of heat are kept`() =
        runBlocking {
            val cache = cache()
            val json = heatJson(1)
            (0 until TripsCache.HEAT_KEPT + 3).forEach { i ->
                val west = i * 2.0
                cache.putHeat("a1", CachedHeat(10, false, Box(west, 0.0, west + 1, 1.0), json))
            }
            var present = 0
            for (i in 0 until TripsCache.HEAT_KEPT + 3) {
                if (cache.heatCovering("a1", 10, false, Box(i * 2.0 + 0.2, 0.2, i * 2.0 + 0.4, 0.4)) != null) present++
            }
            assertEquals(TripsCache.HEAT_KEPT, present)
        }

    @Test
    fun `forgetting the friends removes their routes, the followed one too, and the heat that held their trips, for that owner only`() =
        runBlocking {
            val cache = cache()
            val json = heatJson(1)
            val view = Box(0.5, 0.5, 1.0, 1.0)
            listOf("a1", "a2").forEach { owner ->
                cache.putRoute(owner, route("own").copy(access = "owner"))
                cache.putRoute(owner, route("friends").copy(access = "friend"))
                cache.putRoute(owner, route("link").copy(access = "link"))
                cache.follow(owner, route("walked").copy(access = "friend"))
                cache.putGhosts(owner, listOf(ghost("g", 1)))
                cache.putHeat(owner, CachedHeat(10, false, Box(0.0, 0.0, 2.0, 2.0), json))
                cache.putHeat(owner, CachedHeat(10, true, Box(0.0, 0.0, 2.0, 2.0), json))
            }

            cache.forgetFriends("a1")

            assertNull(cache.route("a1", "friends"))
            assertNull("the route followed was a friend's", cache.followed("a1"))
            assertNull(cache.route("a1", "walked"))
            assertNotNull("the account's own trip stays", cache.route("a1", "own"))
            assertNotNull("a link's trip is no friend's", cache.route("a1", "link"))
            assertEquals("the account's own ghosts stay", 1, cache.ghosts("a1").size)
            assertNull("heat with the friends goes", cache.heatCovering("a1", 10, true, view))
            assertNotNull("heat of the account's own trips stays", cache.heatCovering("a1", 10, false, view))
            assertNotNull(cache.route("a2", "friends"))
            assertNotNull(cache.followed("a2"))
            assertNotNull(cache.heatCovering("a2", 10, true, view))
        }

    @Test
    fun `a route followed that is not a friend's stays followed when the friends are forgotten`() =
        runBlocking {
            val cache = cache()
            cache.follow("a1", route("mine").copy(access = "owner"))
            cache.forgetFriends("a1")
            assertEquals("mine", cache.followed("a1")?.uuid)
        }

    @Test
    fun `removing an owner removes all three kinds and leaves the others`() =
        runBlocking {
            val cache = cache()
            val json = heatJson(1)
            listOf("a1", "a2").forEach { owner ->
                cache.putGhosts(owner, listOf(ghost("g", 1)))
                cache.follow(owner, route("f"))
                cache.putHeat(owner, CachedHeat(10, false, Box(0.0, 0.0, 2.0, 2.0), json))
            }
            cache.removeOwner("a1")
            assertTrue(cache.ghosts("a1").isEmpty())
            assertNull(cache.followed("a1"))
            assertNull(cache.heatCovering("a1", 10, false, Box(0.5, 0.5, 1.0, 1.0)))
            assertEquals(1, cache.ghosts("a2").size)
            assertNotNull(cache.followed("a2"))
            assertNotNull(cache.heatCovering("a2", 10, false, Box(0.5, 0.5, 1.0, 1.0)))
        }

    private fun marked(id: String) =
        MarkedRoute(id, closed = true).let {
            CachedRoute(
                it.key,
                "Rute",
                0,
                900.0,
                null,
                null,
                ServerTrack(listOf(10.0, 10.1), listOf(60.0, 60.1), emptyList(), listOf(0)),
                marked = it,
            )
        }

    @Test
    fun `a marked route is kept while it is followed, for a guest too, with what is asked of it, and then no longer`() =
        runBlocking {
            val cache = cache()
            listOf(Owners.GUEST, "a1").forEach { owner ->
                val route = marked("m")
                cache.follow(owner, route)
                assertEquals(route, cache.followed(owner))
                val aim = FollowAim(Guide.Goal.At(512.5), tell = true)
                cache.keepAim(owner, route.uuid, aim)
                assertEquals(route.copy(aim = aim), cache.followed(owner))
                cache.keepAim(owner, "route-other", FollowAim.NONE)
                assertEquals(aim, cache.followed(owner)!!.aim)
                cache.follow(owner, marked("n"))
                assertEquals("route-n", cache.followed(owner)!!.uuid)
                cache.stopFollowing(owner)
                assertNull(cache.followed(owner))
                listOf("m", "n").forEach { assertNull(cache.route(owner, "route-$it")) }
            }
        }

    @Test
    fun `a route that branches is kept as its lines`() =
        runBlocking {
            val cache = cache()
            val marked = MarkedRoute("n", ways = true)
            val track = ServerTrack(listOf(10.0, 10.1, 10.1, 10.2), listOf(60.0, 60.1, 60.1, 60.0), emptyList(), listOf(0, 2))
            val route = CachedRoute(marked.key, "Nett", 0, null, null, null, track, marked = marked)
            cache.follow(Owners.GUEST, route)
            assertEquals(route, cache.followed(Owners.GUEST))
        }

    @Test
    fun `what is asked of a followed trip goes with the following, and not when the trip is read again`() =
        runBlocking {
            val cache = cache()
            listOf(Owners.GUEST, "a1").forEach { owner ->
                val trip = marked("t").copy(uuid = "t", marked = null)
                val aim = FollowAim(Guide.Goal.End, tell = true)
                cache.follow(owner, trip)
                cache.keepAim(owner, "t", aim)
                assertEquals(aim, cache.followed(owner)!!.aim)
                cache.putRoute(owner, trip.copy(name = "Lest igjen"))
                assertEquals("read again for a review", aim, cache.followed(owner)!!.aim)
                cache.follow(owner, trip)
                assertEquals("followed anew", FollowAim.NONE, cache.followed(owner)!!.aim)
                cache.keepAim(owner, "t", aim)
                cache.stopFollowing(owner)
                assertEquals(FollowAim.NONE, cache.route(owner, "t")?.aim ?: FollowAim.NONE)
            }
        }

    @Test
    fun `a delete made again later takes what was kept when it was asked for, and leaves what was kept since`() =
        runBlocking {
            val view = Box(10.1, 60.1, 10.2, 60.2)

            fun heat(z: Int) = CachedHeat(z, true, answered, heatJson(1))
            val cache = cache()
            cache.putGhosts("a1", listOf(ghost("mine", 1)))
            cache.putRoute("a1", route("mine"))
            cache.follow("a1", route("ann").copy(access = "friend"))
            cache.putHeat("a1", heat(10))
            val asked = now++
            cache.follow("a1", route("bo").copy(access = "friend"))
            cache.putHeat("a1", heat(11))

            cache.forgetFriends("a1", asked)
            cache.forgetTrip("a1", "mine", asked)

            assertNull(cache.route("a1", "ann"))
            assertNull(cache.heatCovering("a1", 10, true, view))
            assertEquals("another friend's route is followed by now", "bo", cache.followed("a1")?.uuid)
            assertNotNull(cache.heatCovering("a1", 11, true, view))
            assertNull(cache.route("a1", "mine"))
            assertTrue(cache.ghosts("a1").isEmpty())

            cache.putRoute("a1", route("mine"))
            cache.putGhosts("a1", listOf(ghost("mine", 1)))
            cache.forgetTrip("a1", "mine", asked)
            assertNotNull(cache.route("a1", "mine"))
            assertEquals(1, cache.ghosts("a1").size)
        }
}

class MemoryTripsCacheContractTest : TripsCacheContractTest() {
    override fun cache(): TripsCache = MemoryTripsCache { now++ }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomTripsCacheContractTest : TripsCacheContractTest() {
    private var database: TurLinkDatabase? = null

    override fun cache(): TripsCache {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, TurLinkDatabase::class.java).allowMainThreadQueries().build()
        database = db
        return roomTripsCache(db) { now++ }
    }

    @Test
    fun `a route kept by an older build, with no times, is read with its heights as they were recorded`() =
        runBlocking {
            val cache = cache()
            // The row as that build wrote it: a single dip among points that were recorded, and no "t".
            val track =
                """{"lon":[10.0,10.001,10.002,10.003,10.004],"lat":[60.0,60.001,60.002,60.003,60.004],
                    "ele":[100,100,60,100,null],"starts":[0]}"""
            database!!.tripsCacheDao().putRoute(RouteEntity("a1", "old", "Rute", 1, 500.0, 0.0, 60.0, track, true, 1))
            val read = cache.route("a1", "old")!!
            assertEquals(emptyList<Long?>(), read.track.t)
            assertEquals(listOf(100.0, 100.0, 60.0, 100.0, null), read.track.shownHeights())
            assertEquals("the followed route is the same row", read, cache.followed("a1"))
        }

    @After
    fun close() {
        database?.close()
    }
}
