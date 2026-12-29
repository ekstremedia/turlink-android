package no.turlink.app.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import no.turlink.app.account.AndroidLocalData
import no.turlink.app.favourites.PreferencesGuestFavourites
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.OneWay
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.Fix
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Original
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.PreferencesSettingsStore
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadNetwork
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.recording.fixAt
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.UploadScheduler
import no.turlink.app.sync.UploadWorker
import no.turlink.app.weather.PreferencesWeatherStore
import no.turlink.app.weather.WeatherMemory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.concurrent.thread

/**
 * What leaves the device when an account is deleted and when "Remove everything" is chosen (map-screen R13, R23, R24), on the
 * real database file: one account's walks are not another's, and the trips thrown away but not yet told to the server survive as
 * bare uuids, because forgetting them would leave a trip the person deleted on the account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ErasureTest {
    private companion object {
        /** Long enough for a graph to be made, were one made. */
        const val ASK_MS = 2_000L
        const val WAIT_MS = 10_000L
    }

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun fresh() {
        // The device's own routine also stops the upload's rounds, which asks WorkManager.
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        wipe()
    }

    @After
    fun clean() {
        RecordingGraph.install(null)
        wipe()
    }

    /**
     * Nothing from another test: the process-wide database is emptied first (the discards survive a plain erase on purpose, and the
     * instance outlives a test), then erased, which leaves no file behind.
     */
    private fun wipe() {
        runBlocking(Dispatchers.IO) { TurLinkDatabase.getInstance(context).clearAllTables() }
        TurLinkDatabase.erase(context)
    }

    private fun walks() = roomWalkStore(TurLinkDatabase.getInstance(context))

    private fun queue() = roomUploadQueue(TurLinkDatabase.getInstance(context))

    private fun originals() = roomOriginals(TurLinkDatabase.getInstance(context))

    private suspend fun seed(
        uuid: String,
        owner: String,
    ) {
        walks().putWalk(Walk(uuid, owner, 1_000, running = false, nextN = 1))
        queue().append(uuid, QueueEntry(0, Fix(t = 1_000, lat = 60.0, lon = 10.0)))
        originals().append(uuid, Original(0, Fix(t = 1_000, lat = 60.0, lon = 10.0), hidden = false))
    }

    @Test
    fun `deleting an account erases its walks, queues, originals and discards and no one else's`() =
        runBlocking {
            seed("mine", Owners.account(7))
            seed("theirs", Owners.account(8))
            seed("guest", Owners.GUEST)
            walks().queueDiscard(Owners.account(7), "thrown-away")
            walks().queueDiscard(Owners.account(8), "theirs-thrown-away")
            walks().putMeta(Owners.account(7), "adopt-asked", "1")
            val choices = RecordingGraph.get(context).trackChoices
            choices.choose(Owners.account(7), "mine", false)
            choices.choose(Owners.account(8), "theirs", false)

            AndroidLocalData(context).eraseAccountData(7)

            assertEquals(setOf(Owners.account(8)), choices.choices.value.keys)

            assertNull(walks().walk("mine"))
            assertEquals(0, queue().length("mine"))
            assertEquals(emptyList<Original>(), originals().originals(Owners.account(7), "mine"))
            assertEquals(emptyList<String>(), walks().pendingDiscards(Owners.account(7)))
            assertNull(walks().meta(Owners.account(7), "adopt-asked"))
            assertNotNull(walks().walk("theirs"))
            assertNotNull(walks().walk("guest"))
            assertEquals(listOf("theirs-thrown-away"), walks().pendingDiscards(Owners.account(8)))
        }

    @Test
    fun `no storage is opened while remove everything erases it, and whoever asked gets the new one`() {
        graph()
        var asked: RecordingGraph? = null
        var asker: Thread? = null
        var madeMeanwhile: RecordingGraph? = null

        AndroidLocalData(context) { app ->
            // As the upload's worker, or a service that starts, asks in the middle of the erase.
            asker = thread { asked = RecordingGraph.get(context) }.also { it.join(ASK_MS) }
            madeMeanwhile = RecordingGraph.current()
            TurLinkDatabase.erase(app)
        }.eraseEverything()
        asker?.join(WAIT_MS)

        assertNull(madeMeanwhile)
        assertNotNull(asked)
        assertSame(RecordingGraph.current(), asked)
    }

    @Test
    fun `a round asked for as the recording is dropped is cancelled with the rest`() {
        val stores = MemoryStores()
        // The recording service hears its recorder go idle, and asks for a round as its walk ends.
        val walks =
            object : WalkStore by stores.walks {
                override suspend fun deleteWalk(uuid: String) {
                    stores.walks.deleteWalk(uuid)
                    UploadScheduler.kick(context, UploadNetwork.ANY)
                }
            }
        val graph = memoryGraph(stores, walks)
        val feed = FakeFeed()
        val scope = CoroutineScope(Dispatchers.Default + Job())
        try {
            runBlocking {
                val recorder = graph.newRecorder(feed, scope)
                recorder.start()
                feed.deliver(fixAt(0))
                recorder.idle()
            }

            AndroidLocalData(context).eraseEverything()

            assertTrue(infos("turlink-upload-any").isNotEmpty())
            assertTrue(infos("turlink-upload-any").all { it.state == WorkInfo.State.CANCELLED })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `remove everything clears the warnings' layers with the other choices`() {
        fun store() = PreferencesSettingsStore(context.getSharedPreferences(PreferencesSettingsStore.PREFS_NAME, Context.MODE_PRIVATE))
        store().update { it.copy(avalanche = true, flood = true, landslide = true, heat = true) }

        AndroidLocalData(context).eraseEverything()

        assertEquals(DeviceSettings(), store().settings.value)
    }

    @Test
    fun `a graph that remove everything has taken asks for no round`() =
        runBlocking {
            val stores = MemoryStores()
            // A delete the server has not heard of: the graph would ask for a round of it.
            stores.walks.queueDiscard(Owners.account(7), "thrown-away")
            val graph = memoryGraph(stores)
            AndroidLocalData(context).eraseEverything()

            // As the recording service does on its way down, with the graph it has held since it started.
            graph.scheduleUpload(context)

            assertTrue(infos("turlink-upload-any").none { it.state == WorkInfo.State.ENQUEUED })
            assertTrue(infos("turlink-upload-periodic").none { it.state == WorkInfo.State.ENQUEUED })
        }

    private fun memoryGraph(
        stores: MemoryStores,
        walks: WalkStore = stores.walks,
    ): RecordingGraph =
        RecordingGraph(
            walks = walks,
            queue = stores.queue,
            originals = stores.originals,
            settings = MemorySettingsStore(),
            login = { login },
            api = FakeServer(),
            clock = TestClock(),
            io = Dispatchers.Unconfined,
        ).also { RecordingGraph.install(it) }

    @Test
    fun `remove everything keeps only the trips discarded and not yet told to the server`() =
        runBlocking {
            seed("w1", Owners.account(7))
            walks().queueDiscard(Owners.account(7), "thrown-away")

            val kept = TurLinkDatabase.erase(context)

            assertTrue(kept)
            assertNull(walks().walk("w1"))
            assertEquals(0, queue().length("w1"))
            assertEquals(emptyList<Original>(), originals().originals(Owners.account(7), "w1"))
            assertEquals(listOf("thrown-away"), walks().pendingDiscards(Owners.account(7)))
        }

    @Test
    fun `remove everything that cannot read the discards throws, deletes nothing and can be run again`() =
        runBlocking {
            seed("w1", Owners.account(7))
            walks().queueDiscard(Owners.account(7), "thrown-away")
            val sql = TurLinkDatabase.getInstance(context).openHelper.writableDatabase
            // The read of the discards fails (the table is not where it should be): not "there are none".
            sql.execSQL("ALTER TABLE discards RENAME TO discards_away")

            val failure = runCatching { TurLinkDatabase.erase(context) }.exceptionOrNull()

            assertNotNull("the erase said it finished", failure)
            assertTrue(context.getDatabasePath(TurLinkDatabase.DB_NAME).exists())
            // Nothing was deleted, and the process's own database is still the one in use.
            assertNotNull(walks().walk("w1"))
            assertEquals(1, queue().length("w1"))

            sql.execSQL("ALTER TABLE discards_away RENAME TO discards")
            assertTrue(TurLinkDatabase.erase(context))
            assertNull(walks().walk("w1"))
            assertEquals(listOf("thrown-away"), walks().pendingDiscards(Owners.account(7)))
        }

    @Test
    fun `the device's routine says the erase did not finish instead of finishing without the discards`() {
        runBlocking { seed("w1", Owners.account(7)) }
        TurLinkDatabase
            .getInstance(context)
            .openHelper.writableDatabase
            .execSQL("ALTER TABLE discards RENAME TO discards_away")

        val failure = runCatching { AndroidLocalData(context).eraseEverything() }.exceptionOrNull()

        assertNotNull("eraseEverything swallowed the failure", failure)
        assertTrue(context.getDatabasePath(TurLinkDatabase.DB_NAME).exists())
        TurLinkDatabase
            .getInstance(context)
            .openHelper.writableDatabase
            .execSQL("ALTER TABLE discards_away RENAME TO discards")
    }

    @Test
    fun `remove everything stops the recording in progress first, whoever's it is, and a late fix does not make the walk again`() =
        runBlocking {
            val graph = graph()
            val feed = FakeFeed()
            val scope = CoroutineScope(Dispatchers.Default + Job())
            try {
                // A guest's walk: no account's removal would touch it, "Remove everything" must.
                login = null
                val recorder = graph.newRecorder(feed, scope)
                recorder.start()
                feed.deliver(fixAt(0))
                recorder.idle()
                assertNotNull(walks().allWalks().singleOrNull())

                AndroidLocalData(context).eraseEverything()

                assertEquals(Phase.IDLE, recorder.state.value.phase)
                assertFalse("the feed went on reading the position", feed.running)
                feed.deliver(fixAt(10, metresNorth = 100.0))
                assertEquals(emptyList<Walk>(), walks().allWalks())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `remove everything and a deleted account stop the follow service and take the bar down, so no erased route is followed`() {
        graph()
        for (erase in listOf<() -> Unit>(
            { AndroidLocalData(context).eraseEverything() },
            { AndroidLocalData(context).eraseAccountData(7) },
        )) {
            FollowHost.set(FollowState("t1", "Tur", emptyList(), OneWay(100.0)))
            val app = shadowOf(context as android.app.Application)
            while (app.nextStoppedService != null) Unit
            erase()
            val stopped = generateSequence { app.nextStoppedService }.map { it.component?.className }.toList()
            assertTrue(stopped.toString(), FollowService::class.java.name in stopped)
            assertNull("the bar of an erased route is gone", FollowHost.state.value)
            graph()
        }
    }

    /** Account 7 is found deleted after account 8 signed in on the same phone, and 8 is out following a route. */
    @Test
    fun `erasing an account that was left leaves the route the signed-in account follows alone`() {
        login = Login("tok-8", Owners.account(8))
        graph()
        val following = FollowState("t8", "Tur", emptyList(), OneWay(100.0))
        FollowHost.set(following)
        val app = shadowOf(context as android.app.Application)
        while (app.nextStoppedService != null) Unit

        AndroidLocalData(context).eraseAccountData(7)

        val stopped = generateSequence { app.nextStoppedService }.map { it.component?.className }.toList()
        assertFalse(stopped.toString(), FollowService::class.java.name in stopped)
        assertEquals(following, FollowHost.state.value)
        FollowHost.clear()
    }

    @Test
    fun `R46 remove everything leaves of the weather only that something was asked, and a deleted account leaves it as it was`() {
        graph()
        val memory = WeatherMemory.of(context)
        memory.holds(listOf(Zone(1, 61.7, 8.28, 200.0, null, 90.0, 0.4)), "6162,828")
        memory.told("6162,828")
        // The starts of two previewed outings: one seen while the zones were as the map saw them, one after a change.
        memory.holdsStart(listOf(Zone(1, 61.7, 8.28, 200.0, null, 90.0, 0.4)), "6180,828")
        memory.holdsStart(emptyList(), "6190,828")

        AndroidLocalData(context).eraseAccountData(7)
        assertEquals("6162,828", weatherPreferences().getString("told", null))
        assertEquals("6180,828", weatherPreferences().getString("outing", null))
        assertEquals("6190,828", weatherPreferences().getString("starts", null))

        AndroidLocalData(context).eraseEverything()
        assertEquals(mapOf("wiped" to true), weatherPreferences().all)
        assertFalse(memory.erasingNow)

        // The same object, as the map's client holds it, asks for nothing before the map has moved.
        assertTrue(memory.holds(emptyList(), "6162,828"))
    }

    private fun weatherPreferences() = context.getSharedPreferences(PreferencesWeatherStore.PREFS_NAME, Context.MODE_PRIVATE)

    @Test
    fun `an erase that did not finish asks for the upload's rounds again, because it stopped them first`() =
        runBlocking {
            graph()
            walks().putWalk(Walk("theirs", Owners.account(8), 1_000, running = false, endedAtMs = 2_000, nextN = 1))
            queue().append("theirs", QueueEntry(0, Fix(t = 1_000, lat = 60.0, lon = 10.0)))
            // A read of the discards that fails once, as a full disk or a busy file does: the routine has already stopped the rounds.
            val failing = AndroidLocalData(context, eraseDatabase = { throw IllegalStateException("the discards could not be read") })

            val failure = runCatching { failing.eraseEverything() }.exceptionOrNull()

            assertNotNull("the failure was swallowed", failure)
            // What the device still owes the server is not left without a round to send it: the safety net and a round now are asked for.
            assertEquals(1, infos("turlink-upload-periodic").count { it.state == WorkInfo.State.ENQUEUED })
            assertTrue(infos("turlink-upload-any").any { it.state == WorkInfo.State.ENQUEUED })
            // And nothing was deleted.
            assertNotNull(walks().walk("theirs"))
        }

    @Test
    fun `deleting an account stops the recording of that account, and a late fix does not make the walk again`() =
        runBlocking {
            val graph = graph()
            val feed = FakeFeed()
            val scope = CoroutineScope(Dispatchers.Default + Job())
            try {
                val recorder = graph.newRecorder(feed, scope)
                recorder.start()
                feed.deliver(fixAt(0))
                recorder.idle()
                val uuid =
                    recorder.state.value.walk!!
                        .uuid
                assertNotNull(walks().walk(uuid))

                AndroidLocalData(context).eraseAccountData(7)

                assertEquals(Phase.IDLE, recorder.state.value.phase)
                assertFalse(feed.running)
                // A callback in flight: the recorder is not taking fixes any more.
                feed.deliver(fixAt(10, metresNorth = 100.0))
                assertEquals(emptyList<Walk>(), walks().allWalks())
                assertEquals(0, queue().length(uuid))
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `an account that is deleted on a full storage is not said to be gone, and goes when there is room`() =
        runBlocking {
            for (unreadable in listOf(false, true)) {
                val stores = MemoryStores()
                val graph = memoryGraph(stores)
                stores.walks.putWalk(Walk("mine", Owners.account(7), 1_000, running = false, nextN = 1))
                graph.trackChoices.choose(Owners.account(7), "mine", false)
                stores.failing = true
                stores.closed = unreadable

                assertFalse(AndroidLocalData(context).eraseAccountData(7))

                assertTrue(
                    "what is outside the database went",
                    graph.trackChoices.choices.value
                        .isEmpty(),
                )
                assertNotNull(stores.held("mine"))
                assertTrue(
                    "a round is asked for, which tries again",
                    infos("turlink-upload-any").any { it.state == WorkInfo.State.ENQUEUED },
                )
                login = null
                stores.failing = false
                stores.closed = false
                TestListenableWorkerBuilder<UploadWorker>(context).build().doWork()

                assertNull(stores.held("mine"))
                login = Login("tok-7", Owners.account(7))
            }
        }

    @Test
    fun `deleting an account cancels the rounds it asked for, and asks again only for another account that has something to send`() =
        runBlocking {
            val graph = graph()
            UploadScheduler.kick(context, UploadNetwork.ANY)
            UploadScheduler.keepDraining(context, UploadNetwork.ANY)

            AndroidLocalData(context).eraseAccountData(7)

            // Nothing is left to send: the round that was asked for is cancelled and none is asked for again. The standing safety net
            // is the person's upload mode (live), asked for once, not the deleted account's.
            assertTrue(infos("turlink-upload-any").all { it.state == WorkInfo.State.CANCELLED })
            assertEquals(1, infos("turlink-upload-periodic").count { it.state == WorkInfo.State.ENQUEUED })

            // With uploading off, and nothing to tell the server, nothing is scheduled at all.
            graph.settings.update { it.copy(upload = UploadMode.NEVER) }
            AndroidLocalData(context).eraseAccountData(7)
            assertTrue(infos("turlink-upload-any").all { it.state == WorkInfo.State.CANCELLED })
            assertTrue(infos("turlink-upload-periodic").all { it.state == WorkInfo.State.CANCELLED })
            graph.settings.update { it.copy(upload = UploadMode.LIVE) }

            // Another account has a finished walk the server has not got: its round is asked for.
            walks().putWalk(Walk("theirs", Owners.account(8), 1_000, running = false, endedAtMs = 2_000, nextN = 1))
            queue().append("theirs", QueueEntry(0, Fix(t = 1_000, lat = 60.0, lon = 10.0)))
            login = Login("tok-8", Owners.account(8))
            AndroidLocalData(context).eraseAccountData(7)
            assertTrue(infos("turlink-upload-any").any { it.state == WorkInfo.State.ENQUEUED })
            assertNotNull(walks().walk("theirs"))
        }

    /** A graph on the real database file, signed in as account 7 (the one that is deleted), installed where the routine finds it. */
    private fun graph(): RecordingGraph =
        RecordingGraph(
            walks = walks(),
            queue = queue(),
            originals = originals(),
            settings = MemorySettingsStore(),
            login = { login },
            api = FakeServer(),
            clock = TestClock(),
            io = Dispatchers.Unconfined,
        ).also { RecordingGraph.install(it) }

    /** Who the installed graph says is signed in: the account that is about to be deleted. */
    private var login: Login? = Login("tok-7", Owners.account(7))

    private fun infos(name: String): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    @Test
    fun `remove everything with nothing to keep leaves no database behind`() =
        runBlocking {
            seed("w1", Owners.GUEST)
            assertTrue(context.getDatabasePath(TurLinkDatabase.DB_NAME).exists())

            assertFalse(TurLinkDatabase.erase(context))

            assertFalse(context.getDatabasePath(TurLinkDatabase.DB_NAME).exists())
        }

    @Test
    fun `remove everything through the device's own routine keeps the discards and sweeps the rest`() =
        runBlocking {
            seed("w1", Owners.account(7))
            walks().queueDiscard(Owners.account(7), "thrown-away")

            AndroidLocalData(context).eraseEverything()

            assertEquals(listOf("thrown-away"), walks().pendingDiscards(Owners.account(7)))
            assertNull(walks().walk("w1"))
        }

    @Test
    fun `remove everything takes a guest's favourite routes, and the next graph finds none`() {
        fun store() =
            PreferencesGuestFavourites { context.getSharedPreferences(PreferencesGuestFavourites.PREFS_NAME, Context.MODE_PRIVATE) }
        val held = store()
        held.write("""[{"id":"a","saved_at":"2026-12-24T10:15:00Z","gone":true}]""")

        AndroidLocalData(context).eraseEverything()

        assertNull(store().read())
        // Nor does a store that was held from before: the file is asked for at every use.
        assertNull(held.read())
    }
}
