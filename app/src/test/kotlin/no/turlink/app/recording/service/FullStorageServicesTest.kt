package no.turlink.app.recording.service

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.UncaughtErrors
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.sync.FakeServer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the system starts by itself on a phone so full that the database cannot be opened: nothing of it ends the app, which may be
 * recording a walk at that moment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FullStorageServicesTest {
    @get:Rule
    val errors = UncaughtErrors()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()

    @Before
    fun setUp() {
        runBlocking { stores.walks.putWalk(Walk("w1", Owners.GUEST, 5_000, nextN = 1)) }
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { null },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
            ),
        )
    }

    @After
    fun tearDown() = RecordingGraph.install(null)

    private fun resumeNote() =
        shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(RecordingNotifications.id(NotificationKind.RESUME))

    private fun until(done: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return true
            Thread.sleep(10)
        }
        return false
    }

    private fun restart() {
        val intent = Intent(Intent.ACTION_BOOT_COMPLETED)
        BootReceiver().also { receiver -> app.registerReceiver(receiver, android.content.IntentFilter(Intent.ACTION_BOOT_COMPLETED)) }
        app.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `a restart of the phone tells of the walk, and with a storage that cannot be read it is quiet`() {
        restart()
        assertTrue(until { resumeNote() != null })

        stores.closed = true
        restart()
        Thread.sleep(300)
        errors.none()
    }

    @Test
    fun `a recording the system refuses to start ends its service though the walk cannot be read`() {
        stores.closed = true
        val service = Robolectric.buildService(RecordingService::class.java).create().get()
        shadowOf(service).setThrowInStartForeground(SecurityException("no location permission"))

        service.onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_START), 0, 1)

        assertTrue(until { shadowOf(service).isStoppedBySelf })
        Thread.sleep(100)
        errors.none()
    }
}
