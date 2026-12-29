package no.turlink.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.trips.Box
import no.turlink.app.trips.CachedHeat
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.Ghost
import no.turlink.app.trips.HeatCells
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.ServerTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The offline copies of other trips go when the walks of their owner go (D31, map-screen R23/R24): deleting an account takes its
 * ghosts, routes and heat with it, whichever path does it (the screen's or the upload's), and "Remove everything" takes all of them;
 * another account's copies stay with it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripsCacheErasureTest {
    private lateinit var db: TurLinkDatabase

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TurLinkDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() = db.close()

    private suspend fun fill(owner: String) {
        val cache = roomTripsCache(db)
        cache.putGhosts(owner, listOf(Ghost("g", "Tur", 1, 100.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))))
        cache.follow(owner, CachedRoute("f", "Rute", 1, 10.0, null, null, ServerTrack(listOf(10.0), listOf(60.0), listOf(null), listOf(0))))
        cache.putHeat(owner, CachedHeat(10, false, Box(0.0, 0.0, 2.0, 2.0), HeatCells(100.0, listOf(1.0), listOf(1.0), listOf(1))))
    }

    @Test
    fun `removing an account's walks removes its offline copies and no other account's`() =
        runBlocking {
            fill("a1")
            fill("a2")
            roomWalkStore(db).removeOwner("a1")
            val cache = roomTripsCache(db)
            assertTrue(cache.ghosts("a1").isEmpty())
            assertNull(cache.followed("a1"))
            assertNull(cache.heatCovering("a1", 10, false, Box(0.5, 0.5, 1.0, 1.0)))
            assertEquals(1, cache.ghosts("a2").size)
            assertNotNull(cache.followed("a2"))
        }

    @Test
    fun `removing everything removes every offline copy`() =
        runBlocking {
            fill("a1")
            fill("a2")
            roomWalkStore(db).removeAll()
            val cache = roomTripsCache(db)
            listOf("a1", "a2").forEach {
                assertTrue(cache.ghosts(it).isEmpty())
                assertNull(cache.followed(it))
                assertNull(cache.heatCovering(it, 10, false, Box(0.5, 0.5, 1.0, 1.0)))
            }
        }
}
