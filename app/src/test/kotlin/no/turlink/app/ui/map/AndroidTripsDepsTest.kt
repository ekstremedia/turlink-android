package no.turlink.app.ui.map

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Fix
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Original
import no.turlink.app.recording.OriginalsStore
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.trips.TripsModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The wiring of D33 on the real [AndroidTripsDeps] and a store of originals (the model's own tests use fakes that never hold a
 * hidden fix): a fix inside a hidden zone is **never drawn** (a line, a footprint, a review), the first footprint of a trip is its
 * first fix outside the zone (as the web's `trackLines`), and a trip that is hidden altogether has neither.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidTripsDepsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

    @Before
    fun setUp() = install(stores.originals)

    private var login: Login? = null

    private fun install(originals: OriginalsStore) {
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = originals,
                settings = MemorySettingsStore(),
                login = { login },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
            ),
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingGraph.install(null)
    }

    private val deps get() = AndroidTripsDeps(app, { RecordingGraph.current()!! }, { null }, { false }, { DeviceSettings() }, {})

    private fun original(
        n: Int,
        lon: Double,
        hidden: Boolean,
    ) = Original(n, Fix(t = 1_000L + n, lat = 60.0 + n * 0.001, lon = lon), hidden)

    private suspend fun walkWith(
        uuid: String,
        vararg originals: Original,
    ) {
        stores.walks.putWalk(Walk(uuid = uuid, owner = Owners.GUEST, startedAtMs = 5_000, running = false, endedAtMs = 6_000))
        originals.forEach { stores.originals.append(uuid, it) }
    }

    @Test
    fun `a fix inside a hidden zone is not a place of the device's trip`() =
        runBlocking {
            walkWith("w", original(0, 10.0, true), original(1, 10.001, false), original(2, 10.002, true), original(3, 10.003, false))
            val points = deps.devicePoints(Owners.GUEST, "w")
            assertEquals(listOf(10.001, 10.003), points.map { it.lon })
            assertTrue("the stretch that was skipped is a break, not a straight line across the zone", points.last().newSegment)
        }

    @Test
    fun `the footprint of a trip that began inside a zone is at its first fix outside, and the hidden fixes are not in any line`() =
        runBlocking {
            walkWith(
                "w",
                original(0, 10.0, true),
                original(1, 10.001, false),
                original(2, 10.002, false),
                original(3, 10.003, false),
            )
            val view = TripsModel(deps, scope, Dispatchers.Unconfined).tracksView()
            assertEquals(listOf(10.001), view.markers.map { it.lon })
            assertEquals(listOf(10.001, 10.002, 10.003), view.lines.single().map { it.lon })
        }

    @Test
    fun `R41 cancelling a map read must not cache a saved walk as an empty line (web 584)`() =
        runBlocking {
            walkWith("w", original(0, 10.0, false), original(1, 10.001, false))
            val release = CompletableDeferred<Unit>()
            var reading = false
            install(
                object : OriginalsStore by stores.originals {
                    override suspend fun originals(
                        owner: Owner,
                        uuid: String,
                    ): List<Original> {
                        reading = true
                        release.await()
                        return stores.originals.originals(owner, uuid)
                    }
                },
            )
            val model = TripsModel(deps, scope, Dispatchers.Unconfined)
            val first = launch(Dispatchers.Unconfined) { model.tracksView() }
            assertTrue(reading)
            first.cancelAndJoin()
            release.complete(Unit)

            val retried = model.tracksView()
            assertEquals(listOf("w"), retried.markers.map { it.uuid })
            assertEquals(listOf(10.0, 10.001), retried.lines.single().map { it.lon })
        }

    @Test
    fun `a trip hidden altogether has no line and no footprint, and a stretch of one fix is dropped`() =
        runBlocking {
            walkWith("hidden", original(0, 10.0, true), original(1, 10.001, true))
            stores.walks.putWalk(Walk(uuid = "single", owner = Owners.GUEST, startedAtMs = 4_000, running = false, endedAtMs = 4_500))
            stores.originals.append("single", original(0, 10.5, false))
            stores.originals.append("single", original(1, 10.6, true))
            val view = TripsModel(deps, scope, Dispatchers.Unconfined).tracksView()
            assertTrue(view.lines.isEmpty())
            assertTrue(view.markers.isEmpty())
            assertFalse(view.owners.contains("hidden"))
        }

    /** Runs [check] while a delete of [uuid] waits for the upload, as it does for a request on a dead connection. */
    private fun whileDeleting(
        uuid: String,
        check: suspend () -> Unit,
    ) = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        login = Login("synthetic-token", "a1")
        val release = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        launch(Dispatchers.IO) {
            RecordingGraph.current()!!.uploader.exclusive {
                held.complete(Unit)
                release.await()
            }
        }
        held.await()
        val deleting = launch(Dispatchers.IO) { deps.deleteSaved(uuid) }
        try {
            check()
        } finally {
            release.complete(Unit)
        }
        deleting.join()
    }

    private suspend fun soon(condition: suspend () -> Boolean) = withTimeoutOrNull(2_000) { while (!condition()) delay(10) } != null

    private fun rounds() =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork("turlink-upload-any")
            .get()
            .size

    @Test
    fun `a trip that only the account holds is written down as deleted before the wait, and a round is asked for`() {
        whileDeleting("elsewhere") {
            assertTrue("on the disk, should the process end now", soon { stores.walks.pendingDiscards("a1") == listOf("elsewhere") })
            assertTrue("the system finishes it", soon { rounds() == 1 })
        }
        assertEquals(listOf("elsewhere"), runBlocking { stores.walks.pendingDiscards("a1") })
    }

    @Test
    fun `a trip that is on the device too is told to the server once, when the upload lets it go`() {
        runBlocking {
            stores.walks.putWalk(Walk(uuid = "w", owner = "a1", startedAtMs = 5_000, running = false, endedAtMs = 6_000, putSent = true))
        }
        whileDeleting("w") {
            assertTrue(soon { stores.walks.walk("w")?.failed == UploadFailure.DISCARDED })
            assertEquals("not before the round that may be sending it is over", emptyList<String>(), stores.walks.pendingDiscards("a1"))
        }
        runBlocking {
            assertNull(stores.walks.walk("w"))
            assertEquals(listOf("w"), stores.walks.pendingDiscards("a1"))
        }
    }

    @Test
    fun `a guest's delete of a trip that is not here is nobody's to tell the server`() =
        runBlocking {
            WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
            deps.deleteSaved("elsewhere")
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards(Owners.GUEST))
        }
}
