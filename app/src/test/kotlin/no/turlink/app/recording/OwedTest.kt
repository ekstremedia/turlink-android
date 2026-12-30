package no.turlink.app.recording

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.sync.Login
import no.turlink.app.trips.MemoryTripsCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What a full storage puts off ([Owed]): it is written down, done when there is room, and not done to somebody who is back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwedTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val clock = TestClock()
    private var login: Login? = null

    private fun preferences() = PreferencesOwed(app.getSharedPreferences(PreferencesOwed.PREFS_NAME, Context.MODE_PRIVATE))

    private fun owed(store: OwedStore) = Owed(store, stores.walks, MemoryTripsCache(), { login }, clock, Dispatchers.Unconfined)

    private suspend fun walk(
        uuid: String,
        owner: Owner,
    ) = stores.walks.putWalk(Walk(uuid, owner, 5_000, running = false, endedAtMs = 6_000, nextN = 1))

    @Test
    fun `what is owed is in a file of its own until it is done`() =
        runBlocking {
            walk("w1", "a1")
            walk("w2", "a2")
            stores.failing = true
            assertFalse(owed(preferences()).removeOwner("a1"))
            val file = File(app.dataDir, "shared_prefs/${PreferencesOwed.PREFS_NAME}.xml")
            assertTrue("a new process reads it", "account/a1" in file.readText())

            val next = owed(preferences())
            assertFalse("still full", next.settle())
            assertNotNull(stores.held("w1"))
            stores.failing = false
            assertTrue(next.settle())

            assertNull(stores.held("w1"))
            assertNotNull("another account's", stores.held("w2"))
            assertEquals(emptyMap<String, Long>(), preferences().all())
            assertFalse("only once", next.settle())
        }

    @Test
    fun `the app's own wiring writes it down on the disk`() =
        runBlocking {
            try {
                RecordingGraph.get(app).owed.endWalk("w1", 9_000)
                assertEquals(mapOf("end/w1" to 9_000L), preferences().all())
            } finally {
                RecordingGraph.install(null)
            }
        }

    @Test
    fun `an account that is signed in again keeps what the device holds for it`() =
        runBlocking {
            walk("w1", "a1")
            stores.failing = true
            val owed = owed(MemoryOwed())
            owed.removeOwner("a1")
            stores.failing = false
            login = Login("made-up", "a1")
            owed.settle()
            login = null
            owed.settle()

            assertNotNull(stores.held("w1"))
        }

    @Test
    fun `one thing that cannot be done does not hold the others back`() =
        runBlocking {
            val store = MemoryOwed()
            walk("w1", "a1")
            stores.walks.putWalk(Walk("w2", "a2", 5_000, nextN = 1, clockFromMs = 5_000))
            stores.failing = true
            val owed = owed(store)
            owed.removeOwner("a1")
            owed.endWalk("w2", 9_000)
            assertTrue(owed.isOver(stores.held("w2")!!))
            stores.failing = false
            // Nothing is there any more to be ended.
            owed.endWalk("gone", 9_000)

            assertTrue(owed.settle())

            assertEquals(emptyMap<String, Long>(), store.all())
            assertEquals(9_000L, stores.held("w2")!!.endedAtMs)
            assertEquals(4_000L, stores.held("w2")!!.runMs)
        }
}
