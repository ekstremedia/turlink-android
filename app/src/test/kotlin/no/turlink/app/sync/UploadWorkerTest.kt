package no.turlink.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LiveShare
import no.turlink.app.recording.LiveState
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadNetwork
import no.turlink.app.recording.Walk
import no.turlink.app.recording.fixAt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The system's part of the upload (decision 25, R11): the worker runs one round of the same [Uploader] the service uses, answers
 * `retry` while the round is waiting out a failure and `success` otherwise, and the scheduler asks for rounds under the network
 * the person allows, with the one they left cancelled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UploadWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val server = FakeServer()
    private val clock = TestClock()
    private var login: Login? = Login("tok-a1", "a1")

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { login },
                api = server,
                liveOwner = server,
                clock = clock,
                io = Dispatchers.Unconfined,
            ),
        )
    }

    @After
    fun tearDown() {
        RecordingGraph.install(null)
    }

    private fun seed(uuid: String) =
        runBlocking {
            stores.walks.putWalk(Walk(uuid, "a1", TestClock.START, running = false, endedAtMs = TestClock.START + 5_000, nextN = 2))
            stores.queue.append(uuid, QueueEntry(0, fixAt(0, metresNorth = 100.0)))
            stores.queue.append(uuid, QueueEntry(1, fixAt(1, metresNorth = 200.0)))
        }

    private fun work() = runBlocking { TestListenableWorkerBuilder<UploadWorker>(context).build().doWork() }

    @Test
    fun `a round of the worker sends the queue and succeeds`() {
        seed("w1")
        assertEquals(ListenableWorker.Result.success(), work())
        assertTrue(runBlocking { stores.walks.walk("w1")!!.endSent })
        assertEquals(listOf("put", "points", "end"), server.calls.map { it.op })
    }

    @Test
    fun `a round that fails on the network asks the system to come back`() {
        seed("w1")
        server.fail("put", Reply(0))
        assertEquals(ListenableWorker.Result.retry(), work())
        assertEquals(false, runBlocking { stores.walks.walk("w1")!!.endSent })
    }

    @Test
    fun `nothing to send is a success, and so is a stop for a sign-in`() {
        assertEquals(ListenableWorker.Result.success(), work())
        seed("w1")
        server.fail("put", Reply(401, org.json.JSONObject().put("message", "api.error.unauthenticated")))
        assertEquals(ListenableWorker.Result.success(), work())
    }

    @Test
    fun `a signed-out device sends nothing and succeeds`() {
        seed("w1")
        login = null
        assertEquals(ListenableWorker.Result.success(), work())
        assertEquals(0, server.calls.size)
    }

    @Test
    fun `a trip deleted as the process ended is deleted here and on the server by the next round, with uploads off too`() {
        seed("w1")
        work()
        server.calls.clear()
        val graph = RecordingGraph.current()!!
        graph.settings.update { it.copy(upload = UploadMode.NEVER) }
        assertTrue(runBlocking { graph.library.markDiscarded("w1") })
        assertTrue("a round is asked for", runBlocking { graph.needsRounds() && graph.hasDiscards() })

        assertEquals(ListenableWorker.Result.success(), work())

        assertEquals(null, runBlocking { stores.walks.walk("w1") })
        assertEquals(listOf("deleteTrip"), server.calls.map { it.op })
    }

    @Test
    fun `a round is made and is asked for though the storage is full or cannot be read`() {
        seed("w1")
        val graph = RecordingGraph.current()!!
        runBlocking { graph.library.markDiscarded("w1") }
        // A round that throws is a failure to the system, which then never makes it again.
        stores.failing = true
        assertNotEquals(ListenableWorker.Result.failure(), work())
        stores.closed = true
        assertNotEquals(ListenableWorker.Result.failure(), work())

        // Whoever changes a setting or ends a walk asks this: what may wait is asked for.
        runBlocking { graph.scheduleUpload(context) }
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-any").single().state)
    }

    // The scheduler -----------------------------------------------------------------------------------------------------

    private fun infos(name: String): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    @Test
    fun `any network asks for a connected network and Wi-Fi only for an unmetered one`() {
        UploadScheduler.kick(context, UploadNetwork.ANY)
        assertEquals(NetworkType.CONNECTED, infos("turlink-upload-any").single().constraints.requiredNetworkType)
        UploadScheduler.kick(context, UploadNetwork.WIFI)
        assertEquals(NetworkType.UNMETERED, infos("turlink-upload-wifi").single().constraints.requiredNetworkType)
    }

    /** The seconds the system waits after the [attempts]th `retry` in a row. */
    private fun waits(
        name: String,
        vararg attempts: Int,
    ): List<Long> {
        val specs = (WorkManager.getInstance(context) as WorkManagerImpl).workDatabase.workSpecDao()
        val spec = specs.getWorkSpec(infos(name).single().id.toString())!!
        return attempts.map { spec.copy(runAttemptCount = it, lastEnqueueTime = 0).calculateNextRunTime() / 1000 }
    }

    /** With a wait that doubles, the ninth was over an hour and the longest five (R11). */
    @Test
    fun `a round that keeps failing is tried again within minutes, however long it has been failing`() {
        UploadScheduler.kick(context, UploadNetwork.ANY)
        UploadScheduler.kickStop(context)
        UploadScheduler.keepDraining(context, UploadNetwork.ANY)
        for (name in listOf("turlink-upload-any", "turlink-upload-stop", "turlink-upload-periodic")) {
            // Nine failures are 11 minutes of them, and thirty are nearly two hours.
            assertEquals(name, listOf(15L, 135L, 450L), waits(name, 1, 9, 30))
        }
    }

    @Test
    fun `changing the network cancels the round the person left`() {
        UploadScheduler.kick(context, UploadNetwork.ANY)
        UploadScheduler.kick(context, UploadNetwork.WIFI)
        assertEquals(WorkInfo.State.CANCELLED, infos("turlink-upload-any").single().state)
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-wifi").single().state)
    }

    @Test
    fun `asking twice adds nothing and the safety net is one periodic job that follows the network`() {
        UploadScheduler.kick(context, UploadNetwork.ANY)
        UploadScheduler.kick(context, UploadNetwork.ANY)
        assertEquals(1, infos("turlink-upload-any").size)

        UploadScheduler.keepDraining(context, UploadNetwork.ANY)
        UploadScheduler.keepDraining(context, UploadNetwork.WIFI)
        val periodic = infos("turlink-upload-periodic")
        assertEquals(1, periodic.size)
        assertEquals(NetworkType.UNMETERED, periodic.single().constraints.requiredNetworkType)
    }

    @Test
    fun `the safety net is for the modes that send, and for a delete that is waiting in the mode that does not`() {
        assertTrue(UploadScheduler.drains(UploadMode.LIVE, owed = false))
        assertTrue(UploadScheduler.drains(UploadMode.AFTER, owed = false))
        assertTrue(UploadScheduler.drains(UploadMode.NEVER, owed = true))
        assertEquals(false, UploadScheduler.drains(UploadMode.NEVER, owed = false))
    }

    /** A walk whose live sharing was stopped while nothing could be sent. */
    private fun stopOwed() =
        runBlocking {
            val share = LiveShare(epoch = 1, friends = listOf(7), untilMs = TestClock.START + 3_600_000, pending = false)
            stores.walks.putWalk(
                Walk(
                    "w1",
                    "a1",
                    TestClock.START,
                    running = false,
                    endedAtMs = TestClock.START + 5_000,
                    putSent = true,
                    created = true,
                    endSent = true,
                    live = LiveState(share = share, stop = true),
                ),
            )
        }

    @Test
    fun `an owed Stop is asked for on any network, also with uploads off and Wi-Fi only`() {
        stopOwed()
        val graph = RecordingGraph.current()!!
        graph.settings.update { it.copy(upload = UploadMode.NEVER, network = UploadNetwork.WIFI) }
        assertTrue(runBlocking { graph.needsRounds() })
        runBlocking { graph.scheduleUpload(context) }
        assertEquals(NetworkType.CONNECTED, infos("turlink-upload-stop").single().constraints.requiredNetworkType)
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-periodic").single().state)
        UploadScheduler.cancelAll(context)
        assertEquals(WorkInfo.State.CANCELLED, infos("turlink-upload-stop").single().state)
    }

    @Test
    fun `the worker comes back until a Stop has its 204, with uploads off`() {
        stopOwed()
        RecordingGraph.current()!!.settings.update { it.copy(upload = UploadMode.NEVER) }
        server.fail("liveState", Reply(0))
        assertEquals(ListenableWorker.Result.retry(), work())
        // The server has no such trip: there is nothing left to stop.
        assertEquals(ListenableWorker.Result.success(), work())
        assertEquals(
            null,
            runBlocking {
                stores.walks
                    .walk("w1")!!
                    .live!!
                    .share
            },
        )
    }

    @Test
    fun `in the never mode with nothing to tell the server the device is not woken every quarter of an hour`() {
        UploadScheduler.apply(context, DeviceSettings(upload = UploadMode.LIVE), owed = false)
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-periodic").single().state)

        UploadScheduler.apply(context, DeviceSettings(upload = UploadMode.NEVER), owed = false)
        assertTrue(infos("turlink-upload-periodic").all { it.state == WorkInfo.State.CANCELLED })

        // A delete is waiting: the net is back, so that the server hears of it, and goes again when it is told.
        UploadScheduler.apply(context, DeviceSettings(upload = UploadMode.NEVER), owed = true)
        assertEquals(1, infos("turlink-upload-periodic").count { it.state == WorkInfo.State.ENQUEUED })
        UploadScheduler.apply(context, DeviceSettings(upload = UploadMode.NEVER), owed = false)
        assertTrue(infos("turlink-upload-periodic").all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun `the graph asks for the safety net by what is waiting`() {
        val graph = RecordingGraph.current()!!
        // Never mode, no delete waiting: nothing is scheduled at all.
        graph.settings.update { it.copy(upload = UploadMode.NEVER) }
        runBlocking { graph.scheduleUpload(context) }
        assertTrue(infos("turlink-upload-periodic").all { it.state == WorkInfo.State.CANCELLED })
        assertTrue(infos("turlink-upload-any").isEmpty())

        // A discard is written down: the net and one round come.
        runBlocking { stores.walks.queueDiscard("a1", "gone") }
        runBlocking { graph.scheduleUpload(context) }
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-periodic").single().state)
        assertEquals(WorkInfo.State.ENQUEUED, infos("turlink-upload-any").single().state)
    }

    @Test
    fun `cancelling stops every round that was asked for`() {
        UploadScheduler.kick(context, UploadNetwork.ANY)
        UploadScheduler.keepDraining(context, UploadNetwork.ANY)
        UploadScheduler.cancelAll(context)
        assertTrue(infos("turlink-upload-any").all { it.state == WorkInfo.State.CANCELLED })
        assertTrue(infos("turlink-upload-periodic").all { it.state == WorkInfo.State.CANCELLED })
    }
}
