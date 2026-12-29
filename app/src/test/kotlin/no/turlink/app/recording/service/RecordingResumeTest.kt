package no.turlink.app.recording.service

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.loginOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whose walk the notification of a killed recording is posted for (R15, R23): after a restart of the phone, and where the service may
 * not start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingResumeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private var login: Login? = null
    private var ended: Owner? = null

    @Before
    fun setUp() {
        val server = FakeServer()
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = loginOf({ login }, { ended }),
                api = server,
                liveOwner = server,
                clock = TestClock(),
                io = Dispatchers.Unconfined,
            ),
        )
    }

    @After
    fun tearDown() {
        RecordingGraph.install(null)
    }

    private fun walk(
        owner: Owner,
        pausedAt: Long? = null,
    ) = runBlocking { stores.walks.putWalk(Walk("w1", owner, TestClock.START, running = true, pausedAtMs = pausedAt)) }

    /** The notifications that stand after a restart of the phone. */
    private fun posted(): List<Int> {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        runBlocking { RecordingResume.postIfWalkRunning(context) }
        return manager.activeNotifications.map { it.id }
    }

    private val resume = listOf(RecordingNotifications.id(NotificationKind.RESUME))

    @Test
    fun `the walk of whoever is signed in is offered, and a guest's own`() {
        walk("a1")
        login = Login("tok-a1", "a1")
        assertEquals(resume, posted())
        login = null
        walk(Owners.GUEST)
        assertEquals(resume, posted())
    }

    @Test
    fun `the walk of a login that ended by itself is still offered to who holds the phone`() {
        walk("a1")
        ended = "a1"
        assertEquals(resume, posted())
    }

    @Test
    fun `a guest is offered no walk of an account that logged out, nor of another than the one that ended`() {
        walk("a1")
        assertEquals("logged out", emptyList<Int>(), posted())
        ended = "a2"
        assertEquals(emptyList<Int>(), posted())
    }

    @Test
    fun `a paused walk is not, whoever's it is`() {
        walk("a1", pausedAt = TestClock.START + 60_000)
        ended = "a1"
        assertEquals(emptyList<Int>(), posted())
    }
}
