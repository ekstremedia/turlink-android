package no.turlink.app.trips

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.RoomTripsCache
import no.turlink.app.data.db.Transactor
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomTripsCache
import no.turlink.app.data.db.transactorOf
import no.turlink.app.recording.Owners
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The kept copies on a phone whose storage is full. What is only a copy of the server's answer is a miss when it cannot be written.
 * A route to follow and a delete are not copies: their failure is told to the caller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomTripsCacheStorageTest {
    private lateinit var db: TurLinkDatabase
    private lateinit var cache: RoomTripsCache

    /** What the next transactions end with instead of being written, as SQLite does it: nothing of them stays. */
    private var refusal: Exception? = null

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TurLinkDatabase::class.java).allowMainThreadQueries().build()
        val real = transactorOf(db)
        val full =
            object : Transactor {
                override suspend fun <T> run(block: suspend () -> T): T {
                    refusal?.let { throw it }
                    return real.run(block)
                }
            }
        cache = RoomTripsCache(db.tripsCacheDao(), full)
    }

    @After
    fun close() = db.close()

    private val box = Box(9.0, 59.0, 11.0, 61.0)
    private val ghost = Ghost("g1", "Tur", 1, 100.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))
    private val heat = CachedHeat(10, false, box, HeatCells(100.0, listOf(10.0), listOf(60.0), listOf(1)))

    private fun route(uuid: String) =
        CachedRoute(uuid, "Rute", 1, 10.0, null, null, ServerTrack(listOf(10.0, 10.1), listOf(60.0, 60.1), listOf(null, null), listOf(0)))

    private fun full() {
        refusal = SQLiteFullException("database or disk is full")
    }

    @Test
    fun `a copy that cannot be written is a miss and never a crash`() =
        runBlocking {
            cache.putGhosts("a1", listOf(ghost))
            full()

            cache.putGhosts("a1", listOf(ghost.copy(uuid = "g2")))
            cache.replaceGhostsIn("a1", box, listOf(ghost.copy(uuid = "g3")), complete = true)
            cache.putRoute("a1", route("r1"))
            cache.putHeat("a1", heat)
            cache.rename("a1", "g1", "Nytt navn")

            assertEquals(listOf(ghost), cache.ghosts("a1"))
            assertEquals(null, cache.route("a1", "r1"))
            assertEquals(null, cache.heatCovering("a1", 10, false, Box(9.5, 59.5, 10.5, 60.5)))
        }

    @Test
    fun `a route that cannot be kept is told, and the one followed before stays, a guest's too`() =
        runBlocking {
            for (owner in listOf("a1", Owners.GUEST)) {
                refusal = null
                cache.follow(owner, route("before"))
                full()

                assertTrue(owner, runCatching { cache.follow(owner, route("next")) }.exceptionOrNull() is SQLiteFullException)

                assertEquals(owner, "before", cache.followed(owner)?.uuid)
            }
        }

    @Test
    fun `a delete that cannot be written is told`() =
        runBlocking {
            full()
            for (delete in listOf<suspend () -> Unit>(
                { cache.forgetTrip("a1", "g1") },
                { cache.forgetFriends("a1") },
                { cache.removeOwner("a1") },
            )) {
                assertTrue(runCatching { delete() }.exceptionOrNull() is SQLiteFullException)
            }
        }

    /** A database that has no room to be opened: here its file is a folder. */
    @Test
    fun `a copy that cannot be read is a miss, and the route that is followed is not said to be none`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            assertTrue(context.getDatabasePath("shut.db").mkdirs())
            val shut = roomTripsCache(Room.databaseBuilder(context, TurLinkDatabase::class.java, "shut.db").build())

            assertEquals(emptyList<Ghost>(), shut.ghosts("a1"))
            assertEquals(null, shut.route("a1", "r1"))
            assertEquals(null, shut.heatCovering("a1", 10, false, box))
            assertTrue(runCatching { shut.followed("a1") }.exceptionOrNull() is SQLException)
        }

    @Test
    fun `a write that is given up is given up, not a miss`() =
        runBlocking {
            refusal = CancellationException("the screen went")
            assertTrue(runCatching { cache.putRoute("a1", route("r1")) }.exceptionOrNull() is CancellationException)
        }
}
