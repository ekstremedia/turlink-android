package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.follow.Along
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.OneWay
import no.turlink.app.follow.Whereabouts
import no.turlink.app.map.Fit
import no.turlink.app.map.FitTarget
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.Cleaned
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Original
import no.turlink.app.recording.OriginalsStore
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.recording.service.RecordingService
import no.turlink.app.recording.zoneAt
import no.turlink.app.social.Badges
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.SocialApi
import no.turlink.app.social.Wire
import no.turlink.app.sync.Connection
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SyncEvent
import no.turlink.app.sync.loginOf
import no.turlink.app.trips.Box
import no.turlink.app.trips.BrowseApi
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.SettledView
import no.turlink.app.trips.TracksView
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.sharedBody
import no.turlink.app.trips.sharedItem
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The map screen's decisions on the real [MapScreenModel] with a recorder of the tests in the service's place: what a dismissal
 * does to a paused walk, how a walk is taken up again, what waits for the document picker and how the camera is told.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapScreenModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val clock = TestClock()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val feed = FakeFeed()
    private val main = UnconfinedTestDispatcher()
    private lateinit var model: MapScreenModel

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { null },
                api = FakeServer(),
                clock = clock,
                io = Dispatchers.Unconfined,
            ),
        )
        model = made(MapScreenModel(app))
    }

    /** Every model the test made: each one's jobs are ended and joined before the main dispatcher is taken away again. */
    private val models = mutableListOf<MapScreenModel>()

    private fun made(model: MapScreenModel): MapScreenModel = model.also { models += it }

    @After
    fun tearDown() {
        // The model's finder job (`collectLatest { withContext(IO) { ... } }`) resumes on Main when it finishes: if it did so after
        // `resetMain` it failed with "Dispatchers.Main is used concurrently with setting it". The jobs end first, and are joined.
        runBlocking { models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        RecordingGraph.current()?.recorder?.let(RecordingHost::detach)
        scope.cancel()
        RecordingGraph.install(null)
        Dispatchers.resetMain()
    }

    /** Waits (the model's database work runs on other threads) until [block] has a value. */
    private fun <T : Any> eventually(block: () -> T?): T {
        val until = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(POLL_MS)
        }
        error("did not happen within $WAIT_MS ms")
    }

    /** A recorder in the service's place with a walk paused for over 30 minutes, the reminder raised. */
    private fun pausedWithReminder() =
        runBlocking {
            val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
            RecordingHost.attach(recorder)
            recorder.start()
            feed.deliver(fixAt(0))
            recorder.idle()
            recorder.pause()
            clock.advance(31 * 60_000L)
            recorder.tick()
            recorder.idle()
            assertTrue(recorder.state.value.reminder)
            recorder
        }

    @Test
    fun `save keeps a name the server would refuse off the walk, whatever the dialog let through`() {
        val recorder =
            runBlocking {
                val made = RecordingGraph.current()!!.newRecorder(feed, scope)
                RecordingHost.attach(made)
                made.start()
                feed.deliver(fixAt(0))
                made.idle()
                feed.deliver(fixAt(1))
                made.idle()
                made
            }
        val walking = recorder.state.value.walk
        val uuid = walking!!.uuid

        model.save("x".repeat(121) + "\n")

        val walk =
            eventually {
                val held = runBlocking { stores.walks.walk(uuid) }
                held?.takeIf { !it.running }
            }
        assertEquals("x".repeat(120), walk.typedName)
    }

    @Test
    @Config(qualifiers = "en")
    fun `the note of a trip saved without a name calls it by its day, as the lists do`() {
        // Saving hands the trip to the upload's worker before the note is said.
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        runBlocking {
            val made = RecordingGraph.current()!!.newRecorder(feed, scope)
            RecordingHost.attach(made)
            made.start()
            feed.deliver(fixAt(0))
            made.idle()
            feed.deliver(fixAt(1))
            made.idle()
        }

        model.save("")

        val note = eventually { model.ui.value.note as? Note.Text }
        assertEquals("map-note-saved", note.tag)
        assertTrue("${note.args}", Regex("""\d{1,2} \p{L}+""").matches(note.args.single().toString()))
    }

    @Test
    fun `a newly saved walk is shown in My trips as soon as the list opens`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        stored = Login("synthetic-token", mariOwner)
        walkOf(mariOwner, "older")
        val release = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val slow =
            object : OriginalsStore by stores.originals {
                override suspend fun originals(
                    owner: Owner,
                    uuid: String,
                ): List<Original> {
                    if (uuid != "older") {
                        reading.complete(Unit)
                        release.await()
                    }
                    return stores.originals.originals(owner, uuid)
                }
            }
        val account = restarted(originals = slow)
        account.sessionNow(member, mapCovered = false)
        account.setOwner(mariOwner)
        account.setMine(true)
        eventually { account.groups.value?.own }
        account.setMine(false)
        val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
        RecordingHost.attach(recorder)
        runBlocking {
            recorder.start()
            feed.deliver(fixAt(0))
            recorder.idle()
            feed.deliver(fixAt(60, metresNorth = 100.0))
            recorder.idle()
        }
        val uuid =
            recorder.state.value.walk!!
                .uuid
        account.save("Synthetic walk")
        eventually { (account.ui.value.note as? Note.Text)?.takeIf { it.tag == "map-note-saved" } }
        account.setMine(true)
        try {
            eventually { reading.isCompleted.takeIf { it } }
            eventually { account.trips.value.firstOrNull { it.walk.uuid == uuid && !it.walk.running } }
            val row =
                eventually {
                    account.groups.value
                        ?.own
                        ?.firstOrNull()
                        ?.takeIf { it.uuid == uuid && it.openable }
                }
            assertEquals("Synthetic walk", row.name)
        } finally {
            release.complete(Unit)
        }
        eventually {
            account.tracks.value.markers
                .firstOrNull { it.uuid == uuid }
        }
    }

    @Test
    fun `back on the pause reminder closes it and the walk stays paused`() {
        val recorder = pausedWithReminder()

        model.reminderDismiss()

        eventually { recorder.state.value.takeIf { !it.reminder } }
        assertEquals("a dismissal must not record", Phase.PAUSED, recorder.state.value.phase)
    }

    @Test
    fun `the notification's Finish opens the finish dialog and closes the reminder, so they are not stacked`() {
        val recorder = pausedWithReminder()

        model.finishFromNotification()

        eventually { model.ui.value.takeIf { it.finish } }
        assertFalse(recorder.state.value.reminder)
        assertEquals(Phase.PAUSED, recorder.state.value.phase)
    }

    @Test
    fun `deleting the walk in review releases the map even without pressing Back`() {
        walkOf(Owners.GUEST, "deleted")
        model.openReview("deleted")
        eventually {
            model.browse.state.value.review
                ?.trip
        }
        assertEquals(RouteView.Step.REVIEW, model.ui.value.routesView.step)

        runBlocking { model.browse.remove("deleted") }
        idle()

        assertNull(model.browse.state.value.review)
        assertEquals(RouteView.Map, model.ui.value.routesView)
    }

    @Test
    fun `Back from a walk still restores its list after the review disappears`() {
        walkOf(Owners.GUEST, "listed")
        model.setFinder(true)
        model.openReview("listed")
        eventually {
            model.browse.state.value.review
                ?.trip
        }

        model.backReview()
        idle()

        assertNull(model.browse.state.value.review)
        assertEquals(RouteView.List, model.ui.value.routesView)
    }

    @Test
    fun `a walk card updates its highlight after a trim even if the same walk remains visible`() {
        val start = LonLatPoint(8.28, 61.62)
        val line = listOf(listOf(start, LonLatPoint(8.34, 61.65)))
        val row = FinderRow("trim", "Earlier", 0, 0, null, line, false, true, null)
        val other = row.copy(uuid = "other")
        model.cards.press(listOf(Trail.Walk(other, 0.0, fromHeat = true), Trail.Walk(row, 0.0)), start)
        model.cards.page(1)
        val trimmed = listOf(listOf(start, LonLatPoint(8.30, 61.63)))
        val renamed = row.copy(name = "Updated")
        model.cards.visible(TracksView(trimmed, listOf(row.uuid), emptyList()), null, true, listOf(renamed))
        val updated = model.ui.value.routesView.current as Trail.Walk
        assertEquals(renamed.name, updated.row.name)
        assertEquals(trimmed, updated.row.lines)
    }

    @Test
    fun `Fit frames only the reviewed walk when other tracks are visible`() {
        walkOf(Owners.GUEST, "first")
        walkOf(Owners.GUEST, "second")
        model.refresh()
        eventually {
            model.tracks.value.lines
                .takeIf { it.size == 2 }
        }
        runBlocking { model.browse.openReview("second") }
        val line =
            model.browse.state.value.review!!
                .trip!!
                .segments
                .flatten()
                .map { LatLon(it.lat, it.lon) }
        model.fit()
        val fit = runBlocking { withTimeoutOrNull(500) { model.commands.first() } } as? MapCommand.Fit
        assertEquals(line, fit?.target?.points)
    }

    @Test
    fun `the camera obeys the latest command, not a queue of stale ones`() =
        runBlocking {
            model.zoom(true)
            model.zoom(false)

            assertEquals(MapCommand.ZoomOut, model.commands.first())
            assertNull(withTimeoutOrNull(100) { model.commands.first() })
        }

    private val seen = CameraInfo(LatLon(61.63, 8.3), 13.4, 9.0)
    private val settled = SettledView(Box(8.2, 61.6, 8.4, 61.7), 13.4)

    /** Every other screen takes the map's view away, and the new view starts from what the model holds. */
    @Test
    fun `the map that is made again starts where the person left it, and nothing moves it`() =
        runBlocking {
            assertNull(model.camera.value)
            model.mapOpened()
            model.cameraMoved(seen)
            model.viewSettled(settled)

            model.mapOpened()

            assertEquals(seen, model.camera.value)
            assertNull(withTimeoutOrNull(100) { model.commands.first() })
        }

    @Test
    fun `a move that was cut off by another screen is made again, a finished one is not`() =
        runBlocking {
            val route = listOf(LatLon(61.62, 8.28), LatLon(61.65, 8.34))
            val chosen = MapCommand.Fit(FitTarget(route, Fit.MAX_ZOOM), own = false)
            model.fitTo(route, own = false)
            assertEquals(chosen, model.commands.first())
            model.cameraMoved(seen)

            model.mapOpened()
            // Sent again as it was, and so still the person's (R46).
            assertEquals(chosen, model.commands.first())

            model.viewSettled(settled)
            model.mapOpened()
            assertNull(withTimeoutOrNull(100) { model.commands.first() })
        }

    @Test
    fun `with no view known the route in front of the person is framed`() =
        runBlocking {
            val line = listOf(LonLatPoint(8.28, 61.62), LonLatPoint(8.34, 61.65))
            FollowHost.set(FollowState("t1", "Tur", listOf(line), OneWay(100.0)))
            try {
                model.mapOpened()
                val target = FitTarget(line.map { LatLon(it.lat, it.lon) }, Fit.MAX_ZOOM)
                assertEquals(MapCommand.Fit(target, own = true), model.commands.first())
            } finally {
                FollowHost.clear()
            }
        }

    // ---- The turned map (D49)

    private val here = LatLon(61.62, 8.28)

    /** Every phone of these tests has a compass, unless it is about one that has none. */
    private fun withCompass() =
        shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR))

    private fun last(): MapCommand? = runBlocking { withTimeoutOrNull(100) { model.commands.first() } }

    private fun at(place: LatLon) = model.onPosition(Position(place, 5.0, null))

    @Test
    fun `the second press on locate turns the map with the person, and the third puts north up again`() {
        withCompass()
        at(here)
        model.locate()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        assertEquals("the first press leaves a turned map as it is", MapCommand.Follow(here, own = false, closer = true), last())
        model.viewSettled(settled)

        model.locate()
        assertEquals(LocateMode.FACING, model.ui.value.locate)
        last()
        model.onHeading(120.0)
        assertEquals(MapCommand.Follow(here, bearing = 120.0, own = false), last())
        val on = LatLon(61.63, 8.29)
        at(on)
        assertEquals("a new place keeps the way", MapCommand.Follow(on, bearing = 120.0, own = false), last())

        model.locate()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        assertEquals(MapCommand.Follow(on, level = true, own = false), last())
    }

    @Test
    fun `without a compass a second press goes on following`() {
        at(here)
        model.locate()
        model.locate()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
    }

    @Test
    fun `fingers on the map end the turning, and the compass is not obeyed after it`() {
        withCompass()
        at(here)
        model.locate()
        model.locate()
        last()

        model.gesture()
        model.onHeading(200.0)

        assertEquals(LocateMode.RELEASED, model.ui.value.locate)
        assertNull(last())
    }

    @Test
    fun `the compass button puts north up and goes on following, also when a new place comes in the middle of it`() {
        withCompass()
        at(here)
        model.locate()
        model.locate()
        last()

        model.north()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        assertEquals(MapCommand.North, last())
        at(here)
        assertEquals("the move to north is not cut off", MapCommand.Follow(here, level = true, own = false), last())

        model.viewSettled(settled)
        at(here)
        assertEquals("once there, the map is the person's again", MapCommand.Follow(here, own = false), last())
    }

    // ---- The zoom of a map that follows (D87)

    private val further = LatLon(61.63, 8.29)

    /** What the map is told as it follows a new position, and whether that may bring it closer. */
    private fun followed(place: LatLon): MapCommand.Follow {
        at(place)
        return last() as MapCommand.Follow
    }

    /** The map is at the person and follows, with the way there behind it. */
    private fun followingFromHere() {
        at(here)
        model.locate()
        last()
        model.viewSettled(settled)
    }

    @Test
    fun `a map that follows keeps the zoom the person chose, at every new position`() {
        followingFromHere()

        model.zoom(false)
        assertEquals(MapCommand.ZoomOut, last())
        assertEquals("a zoom button does not let go", LocateMode.FOLLOW, model.ui.value.locate)
        assertEquals("in the middle of the zoom", MapCommand.Follow(further, own = false), followed(further))
        model.viewSettled(settled)
        assertEquals("and after it", MapCommand.Follow(here, own = false), followed(here))
    }

    @Test
    fun `a map that turns with the person keeps the zoom too, at each turn and position`() {
        withCompass()
        followingFromHere()
        model.zoom(false)
        last()
        model.viewSettled(settled)

        model.locate()
        assertEquals("following goes on, it does not start", MapCommand.Follow(here, own = false), last())
        model.onHeading(40.0)
        assertEquals(MapCommand.Follow(here, bearing = 40.0, own = false), last())
        assertEquals(MapCommand.Follow(further, bearing = 40.0, own = false), followed(further))
        model.locate()
        assertEquals(MapCommand.Follow(further, level = true, own = false), last())
    }

    @Test
    fun `the press that starts following brings a map that is far out closer, from off and from released`() {
        at(here)
        last()
        model.viewSettled(settled)
        model.locate()
        assertTrue((last() as MapCommand.Follow).closer)
        model.viewSettled(settled)

        model.gesture()
        model.locate()
        assertTrue((last() as MapCommand.Follow).closer)
    }

    @Test
    fun `a press with no position yet leaves it to the first one that comes, and only to that`() {
        model.locate()
        assertNull(last())
        assertTrue(followed(here).closer)
        model.viewSettled(settled)
        assertFalse(followed(further).closer)
    }

    @Test
    fun `a position that comes before the map has set off does not take the way closer from it`() {
        at(here)
        model.locate()
        // The map is not drawn yet and takes no command; one that comes to rest meanwhile has not made this move.
        model.viewSettled(settled)
        assertTrue(followed(further).closer)
        model.viewSettled(settled)
        assertFalse("the way there is done", followed(here).closer)
    }

    @Test
    fun `a map that went away on the way closer is told so again, at the newest place`() {
        at(here)
        model.locate()
        last()
        at(further)
        last()
        model.mapOpened()
        assertEquals(MapCommand.Follow(further, own = false, closer = true), last())
    }

    @Test
    fun `the first position of the session brings the map closer, and the next ones nothing`() {
        assertEquals(MapCommand.Follow(here, own = true, closer = true), followed(here))
        model.viewSettled(settled)
        at(further)
        assertNull(last())
    }

    @Test
    fun `a walk that starts following brings the map closer with its first position, one on a map that follows does not`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        at(here)
        last()
        model.viewSettled(settled)
        // The last step of Record, past its questions.
        model.zoneOfferSkip()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        assertTrue(followed(further).closer)
        model.viewSettled(settled)
        assertFalse(followed(here).closer)

        model.zoneOfferSkip()
        assertFalse(followed(further).closer)
    }

    /** A walk that is stopped from its notification while the map asks how to end it leaves the question open: it is not the next one's. */
    @Test
    fun `a walk that starts is not asked how to end`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        model.setFinish(true)
        model.askDiscard(true)

        model.zoneOfferSkip()

        assertFalse(model.ui.value.finish)
        assertFalse(model.ui.value.discardAsk)
    }

    @Test
    fun `the compass button does not start following`() {
        model.north()
        assertEquals(LocateMode.OFF, model.ui.value.locate)
        assertEquals(MapCommand.North, last())
    }

    /** R20: the circle on the screen is the zone only for a map seen straight from above. */
    @Test
    fun `a zone cleaned out of past trips tells how far it is, and never that it is done when it stopped`() {
        val server = FakeServer()
        server.listed = listOf("t1", "t2")
        listOf("t1", "t2").forEach { server.tracks[it] = Triple(listOf(0), listOf(60.0), listOf(10.0)) }
        server.trips["t1"] = FakeServer.Trip("t1", 0)
        server.trips["t2"] = FakeServer.Trip("t2", 0)
        val zone = zoneAt(0.0)
        runBlocking { stores.walks.putZone(zone) }
        stored = Login("synthetic-token", mariOwner)
        val mari = restarted(server = server)
        val seen = CopyOnWriteArrayList<CleaningZone?>()
        server.onCall = { if (it.op in setOf("list", "seqTrack", "deletePoints")) seen += mari.ui.value.cleaning }

        server.fail("deletePoints", Reply(500))
        mari.cleanZone(zone)
        val stopped = eventually { mari.ui.value.note as? Note.CleaningStopped }
        assertEquals(Cleaned(0, 0, Cleaned.Stopped.FAILED, total = 2), stopped.done)
        assertEquals(R.string.map_error_server, stopped.why)
        assertNull("it can be pressed again", mari.ui.value.cleaning)

        seen.clear()
        mari.cleanZone(zone)
        eventually { (mari.ui.value.note as? Note.Plural)?.takeIf { it.tag == "map-note-zone-cleaned" && it.count == 2 } }
        // The list, then each trip and its delete.
        val at = listOf(CleaningZone(1), CleaningZone(1, 0, 2), CleaningZone(1, 0, 2), CleaningZone(1, 1, 2), CleaningZone(1, 1, 2))
        assertEquals(at, seen.toList())
    }

    @Test
    fun `placing a hidden zone lays the map flat, with a position and without one`() {
        withCompass()
        model.startPlacing()
        assertEquals(MapCommand.North, last())
        at(here)
        // The app takes the map there itself, and nobody chose it (R46).
        assertEquals(MapCommand.Follow(here, level = true, own = true, closer = true), last())
        model.cancelPlacing()
        model.viewSettled(settled)

        model.locate()
        model.locate()
        model.startPlacing()
        assertEquals(MapCommand.Follow(here, level = true, own = true, closer = true), last())
        model.onHeading(90.0)
        assertNull("the map does not turn under the circle", last())
    }

    @Test
    fun `the map that is made again is turned and tilted as it was`() {
        val turned = seen.copy(bearing = 130.0, tilt = 40.0)
        model.cameraMoved(turned)
        assertEquals(turned, model.camera.value)
        assertTrue(turned.turned)
        assertFalse(seen.turned)
    }

    @Test
    fun `R35 the Layers button toggles the panel without changing the map or camera`() {
        model.setHeat(true)
        model.cameraMoved(seen)

        for (layer in listOf(MapLayer.OUTDOOR, MapLayer.SATELLITE)) {
            model.setLayer(layer)
            eventually { true.takeIf { model.settings.value.layer == layer } }
            model.toggleLayers()
            assertTrue(model.ui.value.layers)
            assertEquals(layer, model.settings.value.layer)
            model.toggleLayers()
            assertFalse(model.ui.value.layers)
            assertEquals(layer, model.settings.value.layer)
            assertTrue(model.settings.value.heat)
            assertEquals(seen, model.camera.value)
        }
    }

    /** Acknowledging map credits is specific to the Satellite layer (R42). */
    @Test
    fun `OK on the credits is kept for Satellite only, and a box that was asked for stays over a change of layer`() {
        fun read() = model.settings.value.creditsRead
        model.setCredits(true)
        assertTrue(model.ui.value.credits)
        model.setCredits(false)
        assertFalse(model.ui.value.credits)
        assertFalse(read())

        model.setCredits(true)
        model.setLayer(MapLayer.SATELLITE)
        eventually { true.takeIf { model.settings.value.layer == MapLayer.SATELLITE } }
        assertTrue(model.ui.value.credits)
        model.setCredits(false)
        eventually { true.takeIf { read() } }
        assertFalse(model.ui.value.credits)
    }

    private fun runningWalk() = Walk("stranded", Owners.GUEST, TestClock.START, running = true, nextN = 1)

    @Test
    fun `a walk waiting after a kill asks for the location permission first, and starts no service without it`() {
        runBlocking { stores.walks.putWalk(runningWalk()) }

        model.restoreIfRunning()

        eventually { model.ui.value.takeIf { it.restoreAfterPermission } }
        assertEquals(PermissionNote.EXPLAIN, model.ui.value.permission)
        assertNull("a service that cannot be a location service must not be started", shadowOf(app).nextStartedService)
    }

    @Test
    fun `a walk waiting after a kill is taken up once, however many times the screen looks`() {
        runBlocking { stores.walks.putWalk(runningWalk()) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        // The cold start from the Resume notification: the activity's intent and the screen's first look.
        model.restoreIfRunning()
        model.restoreIfRunning()
        val first = eventually { shadowOf(app).nextStartedService }
        Thread.sleep(300)

        assertEquals(RecordingService.ACTION_RESTORE, first.action)
        assertNull("a second restore was started", shadowOf(app).nextStartedService)
    }

    /** Keep the map in front while sign-out drains the upload queue for up to ten seconds (R23). */
    @Test
    fun `Record starts nothing while a sign-out is under way, not even after the zone question, and works again after it`() {
        fun started() = shadowOf(app).nextStartedService?.component?.className
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        model.requestRecord()
        eventually {
            model.ui.value.zoneOffer
                .takeIf { it }
        }

        model.setLeaving(true)
        model.zoneOfferSkip()
        model.requestRecord()
        Thread.sleep(POLL_MS * 5)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(started())

        model.setLeaving(false)
        model.requestRecord()
        assertEquals(RecordingService::class.java.name, eventually { started() })
    }

    @Test
    fun `Follow starts nothing while a sign-out is under way, and works again after it`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        stored = Login("synthetic-token", mariOwner)
        walkOf(mariOwner)
        val cache = MemoryTripsCache()
        val again = restarted(trips = cache)
        again.setLeaving(true)

        again.startFollow("w-$mariOwner")

        eventually {
            again.ui.value.note
                ?.takeIf { it.tag == "map-note-follow-failed" }
        }
        assertNull(shadowOf(app).nextStartedService)
        assertNull("nothing for a restart to find", runBlocking { cache.followed(mariOwner) })

        again.setLeaving(false)
        again.startFollow("w-$mariOwner")
        assertEquals(FollowService.ACTION_FOLLOW, eventually { shadowOf(app).nextStartedService }.action)
    }

    @Test
    fun `the walk of a login that ended by itself is taken up when the app opens, one that a log out left is not`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        runBlocking { stores.walks.putWalk(runningWalk().copy(owner = mariOwner)) }

        restarted().restoreIfRunning()
        Thread.sleep(300)
        idle()
        assertNull(shadowOf(app).nextStartedService)

        endedOwner = mariOwner
        restarted().restoreIfRunning()
        assertEquals(RecordingService.ACTION_RESTORE, eventually { shadowOf(app).nextStartedService }.action)
    }

    @Test
    fun `a delete that an ended process wrote down for the server is asked for again when the app opens`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())

        fun rounds() =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork("turlink-upload-any")
                .get()
                .size
        stored = Login("synthetic-token", mariOwner)
        restarted()
        idle()
        assertEquals("nothing to tell", 0, rounds())

        runBlocking { stores.walks.queueDiscard(mariOwner, "elsewhere") }
        restarted()

        eventually { true.takeIf { rounds() == 1 } }
    }

    @Test
    fun `nothing is taken up when no walk is running`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        model.restoreIfRunning()
        Thread.sleep(300)

        assertNull(shadowOf(app).nextStartedService)
        assertFalse(model.ui.value.restoreAfterPermission)
    }

    @Test
    fun `an export waits for the picker in the model and is taken once, so a recreated screen does not lose it`() {
        val walk = Walk("done", Owners.GUEST, TestClock.START, endedAtMs = TestClock.START + 1_000, running = false, nextN = 0)
        runBlocking { stores.walks.putWalk(walk) }

        model.exportTrip(walk)

        val request = eventually { model.takeExport() }
        assertNotNull(request)
        assertTrue(request.fileName.endsWith(".gpx"))
        assertNull("the same file was offered twice", model.takeExport())
    }

    @Test
    fun `a following that failed in the service is told to the person with the toast of the route that could not be followed`() {
        no.turlink.app.follow.FollowHost
            .clear()
        no.turlink.app.follow.FollowHost
            .emit(no.turlink.app.follow.FollowEvent.FAILED)
        try {
            val note = eventually { model.ui.value.note }
            assertEquals("map-note-follow-failed", note.tag)
        } finally {
            no.turlink.app.follow.FollowHost
                .clear()
        }
    }

    /** Full screen holds "back on the route" (R38), which may be untrue by the time it ends. */
    @Test
    fun `a back on the route that full screen holds back is dropped when the walker is off again`() {
        val there = Whereabouts(4.0, LonLatPoint(8.28, 61.62), off = false, Along(0.0, toStartM = 0.0, toEndM = 100.0))
        val on = FollowState("t1", "Tur", emptyList(), OneWay(100.0), seen = there, aim = FollowAim(tell = true))
        FollowHost.set(on)
        try {
            model.setFullscreen(true)
            FollowHost.set(on.copy(returns = 1))
            val note = eventually { model.ui.value.note }
            assertEquals("map-note-follow-back", note.tag)
            assertTrue(note.waits)

            FollowHost.set(on.copy(returns = 1, strays = 1, seen = there.copy(awayM = 80.0, off = true)))

            // What is so now has the place at once, and the other is not kept for later.
            eventually {
                Unit.takeIf {
                    model.ui.value.note
                        ?.tag == "map-follow-off"
                }
            }
            eventually { Unit.takeIf { model.ui.value.held == null } }
        } finally {
            FollowHost.clear()
        }
    }

    // ---- The bar of a followed route (R27)

    @Test
    fun `R27 one press opens a half's sheet, another takes its place, and the same press closes it`() {
        model.pressPair(PairHalf.ROUTE, alone = true)
        assertEquals(PairHalf.ROUTE, model.ui.value.pair)
        model.pressPair(PairHalf.WALK, alone = true)
        assertEquals(PairHalf.WALK, model.ui.value.pair)
        model.pressPair(PairHalf.WALK, alone = true)
        assertNull(model.ui.value.pair)
    }

    @Test
    fun `R27 a sheet is never together with the forecast, the layers panel, full screen or, on a phone, a list`() {
        val others =
            mapOf(
                "the forecast" to { model.openWeather(alone = true) },
                "the layers" to { model.setLayers(true) },
                "full screen" to { model.setFullscreen(true) },
                "the finder" to { model.setFinder(true) },
                "the own list" to { model.setMine(true) },
            )
        for ((what, open) in others) {
            model.pressPair(PairHalf.ROUTE, alone = true)
            assertEquals(what, PairHalf.ROUTE, model.ui.value.pair)
            open()
            assertNull(what, model.ui.value.pair)
            model.pressPair(PairHalf.WALK, alone = true)
            val ui = model.ui.value
            assertFalse(what, ui.weather || ui.layers || ui.fullscreen || ui.finder || ui.mine)
            model.closePair()
        }
    }

    @Test
    fun `R27 the whole route is framed, and the sheet gives the map its room back`() =
        runBlocking {
            val line = listOf(LonLatPoint(8.28, 61.62), LonLatPoint(8.34, 61.65))
            FollowHost.set(FollowState("t1", "Tur", listOf(line), OneWay(100.0)))
            try {
                model.pressPair(PairHalf.ROUTE, alone = true)
                model.showWholeRoute()
                assertNull(model.ui.value.pair)
                val framed = model.commands.first() as MapCommand.Fit
                assertEquals(line.map { LatLon(it.lat, it.lon) }, framed.target.points)
            } finally {
                FollowHost.clear()
            }
        }

    @Test
    fun `the welcome after a sign-in is the note map-note-welcome with the first name as its only argument`() {
        model.welcome("Kari")

        val note = model.ui.value.note as Note.Text
        assertEquals("map-note-welcome", note.tag)
        assertEquals(R.string.map_note_welcome, note.res)
        assertEquals(listOf<Any>("Kari"), note.args)
    }

    @Test
    fun `the welcome never replaces the note of a recording stopped because the account changed`() {
        model.say(R.string.map_note_account_changed, tag = "map-note-account-changed")

        model.welcome("Kari")

        assertEquals(
            "map-note-account-changed",
            model.ui.value.note
                ?.tag,
        )
    }

    @Test
    fun `a note of the account change that comes after the welcome replaces it`() {
        model.welcome("Kari")

        model.say(R.string.map_note_account_changed, tag = "map-note-account-changed")

        assertEquals(
            "map-note-account-changed",
            model.ui.value.note
                ?.tag,
        )
    }

    @Test
    fun `a welcome replaces an ordinary note and is gone when it is seen`() {
        model.notReady()

        model.welcome("Kari")
        val welcome = model.ui.value.note
        assertEquals("map-note-welcome", welcome?.tag)

        model.noteSeen(welcome!!.key)
        assertNull(model.ui.value.note)
    }

    @Test
    fun `a trip a friend shared appears in the finder when only the shared list changed`() {
        // The finder's groups are made again when what they are made of changes: the shared list is one of those parts (an e2e run found
        // the group missing because only the ghosts, the list, the pictures and the away distances were watched).
        val api = FakeBrowseApi()
        api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("shared-1", owner = "Ola Nordmann", isNew = false))) }
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { Login("tok-a1", "a1") },
                api = FakeServer(),
                clock = clock,
                io = Dispatchers.Unconfined,
                browse = api,
            ),
        )
        val signedIn = made(MapScreenModel(app))
        signedIn.setFinder(true)
        signedIn.setFinderTab(FinderTab.MINE)
        val shared =
            eventually {
                val rows = signedIn.groups.value?.shared
                if (rows.isNullOrEmpty()) null else rows
            }
        assertEquals("Ola Nordmann", shared.single().owner)
    }

    @Test
    fun `one track is hidden or shown alone, and show all or hide all forgets the single choices`() {
        val choices = RecordingGraph.current()!!.trackChoices
        choices.choose("a2", "theirs", false)
        assertTrue(model.visibility.value.shows("w1"))

        model.showTrack("w1", false)
        assertFalse(eventually { model.visibility.value.takeIf { !it.shows("w1") } }.shows("w1"))
        assertTrue(model.visibility.value.shows("w2"))
        assertTrue("the others are as they were", model.settings.value.tracks)

        model.setTracks(false)
        model.showTrack("w2", true)
        val one = eventually { model.visibility.value.takeIf { it.shows("w2") } }
        assertEquals(TrackVisibility(all = false, choices = mapOf("w2" to true)), one)

        model.setTracks(true)
        assertEquals(TrackVisibility(all = true), eventually { model.visibility.value.takeIf { it.all } })
        assertEquals("another account's choices are not touched", mapOf("a2" to mapOf("theirs" to false)), choices.choices.value)
    }

    @Test
    fun `the own list and the finder are never open together, and a trip opened from the list leaves the map's tracks as they are`() {
        model.setTracks(false)
        model.setFinder(true)
        model.setQuery("fjell")
        model.setMine(true)
        assertEquals(listOf(true, false, ""), model.ui.value.let { listOf(it.mine, it.finder, it.query) })

        model.openReview("w1")
        assertFalse(model.ui.value.mine)
        assertFalse(model.visibility.value.any)
    }

    /** A map that has looked somewhere, knows where the person is, and holds a zone. */
    private fun heldByTheMap() {
        runBlocking { stores.walks.putZone(Zone(0, 61.62, 8.28, 200.0, shiftBearing = 10.0, shiftFraction = 0.4)) }
        model.cameraMoved(CameraInfo(here, 14.0, 5.0))
        at(here)
        model.refresh()
        eventually { model.zones.value.takeIf { it.isNotEmpty() } }
    }

    private val member = AccountUiState.SignedIn(MARI)

    @Test
    fun `R54 a new map reads this device's radar mode and remove everything drops its shortcut`() {
        model.radar.switch()
        val open = made(MapScreenModel(app))
        assertTrue(open.radar.on)
        open.radar.toggleVisibility()
        val hidden = made(MapScreenModel(app))
        assertFalse(hidden.radar.on)
        assertTrue(hidden.radar.shortcut)
        hidden.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        assertFalse(hidden.radar.shortcut)
    }

    @Test
    fun `remove everything empties what a kept map holds at once, and reads anew when the erase is over`() {
        heldByTheMap()
        val before = model.emptied.value

        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)

        assertEquals(before + 1, model.emptied.value)
        assertNull(model.camera.value)
        assertNull(model.position.value)
        assertTrue(model.zones.value.isEmpty())

        // The line is taken off the screen while the erase goes on: it is still an erase.
        model.sessionNow(AccountUiState.SignedOut(busy = true), mapCovered = true)
        assertEquals(before + 1, model.emptied.value)
        runBlocking { stores.walks.zones().forEach { stores.walks.deleteZone(it.id) } }

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)

        assertTrue(model.zones.value.isEmpty())
        assertNull(model.camera.value)
    }

    @Test
    fun `logging out empties the map of the account once, and signing in empties nothing`() {
        model.sessionNow(AccountUiState.Starting, mapCovered = true)
        model.sessionNow(member, mapCovered = false)
        assertEquals("a guest's map is kept when the guest signs in", 0, model.emptied.value)
        model.setOwner(Owners.account(MARI.id))
        model.cameraMoved(CameraInfo(here, 14.0, 5.0))
        at(here)

        model.sessionNow(member.copy(busy = true, leaving = true), mapCovered = true)
        assertEquals(0, model.emptied.value)

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), mapCovered = true)

        assertEquals(1, model.emptied.value)
        assertNull("where the account's map looked", model.camera.value)
        assertNull("where its person was", model.position.value)
        assertTrue(
            model.tracks.value.lines
                .isEmpty(),
        )
        // Emptied, or by now read again for the guest, who has none: the read is on another thread.
        val groups = model.groups.value
        assertTrue("$groups", groups == null || groups == FinderGroups(emptyList(), emptyList(), emptyList(), hasPosition = false))
    }

    @Test
    fun `a log out with the map in front leaves it where it looks`() {
        model.sessionNow(member, mapCovered = false)
        model.setOwner(Owners.account(MARI.id))
        model.cameraMoved(CameraInfo(here, 14.0, 5.0))
        model.askRename(TripAsk("w1", "Kveldstur"))
        model.askDelete(TripAsk("w1", "Kveldstur"))

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)

        assertEquals(here, model.camera.value?.centre)
        assertEquals(1, model.emptied.value)
        // They have the name of a trip of the account that left.
        assertNull(model.ui.value.renameAsk)
        assertNull(model.ui.value.deleteAsk)
    }

    /** The login on the device, for the tests of a process that starts with one. */
    private var stored: Login? = null

    /** The account whose login ended by itself, as the device remembers it. */
    private var endedOwner: Owner? = null

    private val mariOwner = Owners.account(MARI.id)

    /** A model made as after a restart of the process: the login is on the device, and the map has not been in front. */
    private fun restarted(
        walks: WalkStore = stores.walks,
        originals: OriginalsStore = stores.originals,
        social: SocialApi = FakeSocialApi(),
        browse: BrowseApi = FakeBrowseApi(),
        saveChoices: suspend (String, Map<String, Any>) -> Reply = { _, _ -> Reply(200) },
        server: FakeServer = FakeServer(),
        trips: TripsCache = MemoryTripsCache(),
        connection: Flow<Connection> = flowOf(Connection.NONE),
    ): MapScreenModel {
        RecordingGraph.install(
            RecordingGraph(
                walks = walks,
                queue = stores.queue,
                originals = originals,
                settings = MemorySettingsStore(),
                login = loginOf({ stored }, { endedOwner }),
                api = server,
                clock = clock,
                io = Dispatchers.Unconfined,
                social = social,
                browse = browse,
                saveMapChoices = saveChoices,
                tripsCache = trips,
                connection = connection,
            ),
        )
        return made(MapScreenModel(app))
    }

    /** A finished walk of Mari's that the server has nothing of. */
    private fun unsent(uuid: String = "w1") =
        runBlocking {
            WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
            stored = Login("synthetic-token", mariOwner)
            stores.walks.putWalk(
                Walk(uuid, mariOwner, TestClock.START, running = false, endedAtMs = TestClock.START + 10_000, nextN = 2),
            )
            repeat(2) { stores.queue.append(uuid, QueueEntry(it, fixAt(it * 10L, metresNorth = it * 100.0))) }
        }

    private fun sent(uuid: String = "w1") = eventually { runBlocking { stores.walks.walk(uuid) }?.takeIf { it.endSent } }

    /** The time a pause of the upload takes, on both clocks. */
    private fun pass(ms: Long) {
        clock.advance(ms)
        main.scheduler.advanceTimeBy(ms + 1)
        idle()
    }

    @Test
    fun `what could not be sent goes when the map is seen, and again each time the pause after a failure is over`() {
        unsent()
        val server = FakeServer().apply { fail("put", Reply(0), times = 3) }
        val again = restarted(server = server)

        fun tries() = server.callsOf("put").size
        idle()
        assertEquals("nothing before it is seen", 0, tries())

        again.setInView(true)
        eventually { (tries() == 1).takeIf { it } }
        pass(14_000)
        assertEquals(1, tries())
        pass(1_000)
        assertEquals(2, tries())

        // Put away, the app leaves it to the system's own rounds.
        again.setInView(false)
        pass(60_000)
        assertEquals(2, tries())
        again.setInView(true)
        eventually { (tries() == 3).takeIf { it } }
        idle()
        pass(60_000)
        sent()
    }

    @Test
    fun `a network that comes back sends what waits at once, whatever the pause after the failures`() {
        unsent()
        val server = FakeServer().apply { fail("put", Reply(0)) }
        val connection = MutableStateFlow(Connection.NONE)
        restarted(server = server, connection = connection)
        runBlocking { RecordingGraph.current()!!.uploader.tick() }
        assertEquals(1, server.callsOf("put").size)

        connection.value = Connection(online = true, metered = true)

        sent()
    }

    @Test
    fun `a sign-in sends what the account's ended login left behind at once`() {
        unsent()
        val server = FakeServer().apply { fail("put", Reply(0)) }
        val again = restarted(server = server)
        runBlocking { RecordingGraph.current()!!.uploader.tick() }

        again.mariSignsIn()

        sent()
    }

    /** A finished walk of [owner] with two places, synthetic. */
    private fun walkOf(
        owner: Owner,
        uuid: String = "w-$owner",
    ) = runBlocking {
        stores.walks.putWalk(Walk(uuid = uuid, owner = owner, startedAtMs = 5_000, running = false, endedAtMs = 6_000))
        stores.originals.append(uuid, Original(0, fixAt(0), hidden = false))
        stores.originals.append(uuid, Original(1, fixAt(60, metresNorth = 100.0), hidden = false))
    }

    private fun idle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MS)
        }
    }

    private fun MapScreenModel.assertNothingOfTheAccount() {
        idle()
        assertTrue(
            "lines of the account",
            tracks.value.lines
                .isEmpty(),
        )
        assertTrue(
            "rows of the account",
            groups.value
                ?.own
                .orEmpty()
                .isEmpty(),
        )
    }

    /** The account's lines are on a model that was never told whose they are by the map. */
    private fun restartedWithTheAccountsLines(): MapScreenModel {
        stored = Login("synthetic-token", mariOwner)
        walkOf(mariOwner)
        val again = restarted()
        eventually {
            again.tracks.value.lines
                .takeIf { it.isNotEmpty() }
        }
        return again
    }

    @Test
    fun `an account read from the stored login is emptied on log out, though the map was never in front`() {
        val again = restartedWithTheAccountsLines()

        stored = null
        again.sessionNow(AccountUiState.SignedOut(), mapCovered = true)

        assertEquals(1, again.emptied.value)
        again.assertNothingOfTheAccount()
    }

    @Test
    fun `a login still on its way off the disk at log out is not read for again`() {
        val again = restartedWithTheAccountsLines()

        again.sessionNow(member, mapCovered = true)
        again.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        // A change that has the lines worked out once more, while the store still holds the login.
        again.showTrack("another", shown = false)

        again.assertNothingOfTheAccount()
    }

    @Test
    fun `a deleted account and another account signing in empty it too, with the map never in front`() {
        val deleted = restartedWithTheAccountsLines()
        deleted.sessionNow(member, mapCovered = true)
        stored = null
        deleted.sessionNow(AccountUiState.SignedOut(message = AccountMessage.AccountDeleted), mapCovered = true)

        assertEquals(1, deleted.emptied.value)
        deleted.assertNothingOfTheAccount()

        val other = restartedWithTheAccountsLines()
        other.sessionNow(member, mapCovered = true)
        stored = Login("synthetic-token-2", Owners.account(OTHER.id))
        other.sessionNow(AccountUiState.SignedIn(OTHER), mapCovered = true)

        assertEquals(1, other.emptied.value)
        other.assertNothingOfTheAccount()
    }

    @Test
    fun `logging out leaves the device's hidden zones in the list`() {
        heldByTheMap()
        model.sessionNow(member, mapCovered = true)
        model.setOwner(mariOwner)

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)

        idle()
        assertEquals("zones belong to the device (R23)", 1, model.zones.value.size)
    }

    @Test
    fun `after an emptying the same account gets its trips again, though the map never saw it leave`() {
        walkOf(mariOwner)
        model.sessionNow(member, mapCovered = false)
        model.setOwner(mariOwner)
        eventually { model.trips.value.takeIf { it.isNotEmpty() } }

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        assertTrue(model.trips.value.isEmpty())
        model.sessionNow(member, mapCovered = true)
        model.setOwner(mariOwner)

        eventually { model.trips.value.takeIf { it.isNotEmpty() } }
    }

    /** The follow service goes on with a route of [owner] after the activity is gone; its stop is noted by what it clears. */
    private fun followedBy(owner: Owner) {
        val line = listOf(listOf(LonLatPoint(8.30, 61.63), LonLatPoint(8.31, 61.64)))
        FollowHost.set(FollowState("t1", "Tur", line, OneWay(100.0)))
        FollowHost.owner = owner
    }

    @Test
    fun `a route that is followed goes on when the app is opened again and the stored login becomes known`() {
        stored = Login("synthetic-token", mariOwner)
        followedBy(mariOwner)
        val again = restarted()
        try {
            // The session is told first, by the app, and then the map, when it is in front.
            again.sessionNow(member, mapCovered = false)
            again.setOwner(mariOwner)
            idle()

            assertEquals("t1", FollowHost.state.value?.uuid)

            // The new model knows what is followed: a delete of that trip ends it.
            again.deleteTrip(TripAsk("t1", "Tur"))
            eventually { true.takeIf { FollowHost.state.value == null } }
        } finally {
            FollowHost.clear()
        }
    }

    @Test
    fun `a route of a guest or of another account ends when an account is there`() {
        stored = Login("synthetic-token", mariOwner)
        for (other in listOf(Owners.GUEST, Owners.account(OTHER.id))) {
            followedBy(other)
            val again = restarted()
            again.sessionNow(member, mapCovered = false)
            again.setOwner(mariOwner)
            idle()

            assertNull("a route of $other", FollowHost.state.value)
        }
    }

    /** Mari records and follows a route, with the map in front. */
    private fun mariWalks(): Pair<MapScreenModel, Recorder> {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        stored = Login("synthetic-token", mariOwner)
        val again = restarted()
        val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
        RecordingHost.attach(recorder)
        runBlocking {
            recorder.start()
            feed.deliver(fixAt(0))
            recorder.idle()
            feed.deliver(fixAt(10, metresNorth = 20.0))
            recorder.idle()
        }
        again.sessionNow(member, mapCovered = false)
        again.setOwner(mariOwner)
        followedBy(mariOwner)
        eventually { again.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        return again to recorder
    }

    /** The login ended elsewhere: the `401` took it off the device, and the map is told that nobody is signed in. */
    private fun MapScreenModel.loginEnds() {
        stored = null
        endedOwner = mariOwner
        sessionNow(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), mapCovered = false)
        setOwner(Owners.GUEST)
        idle()
    }

    @Test
    fun `a login that ends elsewhere stops neither the walk nor the route, and the same account goes on with both`() {
        val (again, recorder) = mariWalks()
        try {
            again.loginEnds()

            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertEquals("t1", FollowHost.state.value?.uuid)
            assertNull("nothing changed hands", again.ui.value.note)
            runBlocking {
                feed.deliver(fixAt(20, metresNorth = 40.0))
                recorder.idle()
            }
            assertEquals(
                3,
                recorder.state.value.walk!!
                    .nextN,
            )

            stored = Login("synthetic-token-2", mariOwner)
            again.sessionNow(member, mapCovered = false)
            again.setOwner(mariOwner)
            idle()

            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertEquals("t1", FollowHost.state.value?.uuid)
        } finally {
            FollowHost.clear()
        }
    }

    @Test
    fun `another account that signs in after it still ends the walk and the route`() {
        val (again, recorder) = mariWalks()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        try {
            again.loginEnds()

            stored = Login("synthetic-token-2", Owners.account(OTHER.id))
            again.sessionNow(AccountUiState.SignedIn(OTHER), mapCovered = false)
            again.setOwner(Owners.account(OTHER.id))

            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-account-changed" }
            }
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertNull(FollowHost.state.value)
            val kept = runBlocking { stores.walks.walk(uuid) }!!
            assertEquals("kept for its owner (R23)", mariOwner to false, kept.owner to kept.running)
        } finally {
            FollowHost.clear()
        }
    }

    @Test
    fun `a walk saved after its login ended says that a new login sends it`() {
        val (again, recorder) = mariWalks()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        try {
            again.loginEnds()

            again.save("Fjelltur")

            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-sign-in-again" }
            }
            assertEquals(mariOwner, runBlocking { stores.walks.walk(uuid) }!!.owner)
        } finally {
            FollowHost.clear()
        }
    }

    /** A guest records, and Mari signs in during the walk, as she does to share it live. */
    private fun guestWalkMariSignsIn(): Pair<MapScreenModel, Recorder> {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        stored = null
        val again = restarted()
        again.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        again.setOwner(Owners.GUEST)
        val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
        RecordingHost.attach(recorder)
        runBlocking {
            recorder.start()
            feed.deliver(fixAt(0))
            recorder.idle()
            feed.deliver(fixAt(10, metresNorth = 20.0))
            recorder.idle()
        }
        eventually { again.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        again.mariSignsIn()
        return again to recorder
    }

    private fun MapScreenModel.mariSignsIn() {
        stored = Login("synthetic-token", mariOwner)
        sessionNow(member, mapCovered = false)
        setOwner(mariOwner)
        idle()
    }

    @Test
    fun `a guest's walk that ends after somebody signed in during it is asked about, and a yes moves it`() {
        walkOf(Owners.GUEST, "older")
        val (again, recorder) = guestWalkMariSignsIn()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        // The finished trip is asked about at the sign-in, and the walk that goes on is not.
        assertEquals(listOf("older"), eventually { again.ui.value.adopt }.walks)
        again.adopt(true)
        eventually { runBlocking { stores.walks.walk("older") }?.takeIf { it.owner == mariOwner } }
        assertEquals(Phase.RECORDING, recorder.state.value.phase)

        again.save("")

        assertEquals(listOf(uuid), eventually { again.ui.value.adopt }.walks)
        again.adopt(true)
        eventually { runBlocking { stores.walks.walk(uuid) }?.takeIf { it.owner == mariOwner } }
        eventually {
            again.trips.value
                .firstOrNull { it.walk.uuid == uuid }
        }
    }

    @Test
    fun `an account that answered before is asked about what a guest recorded since, and a no is remembered`() {
        walkOf(Owners.GUEST, "first")
        val again = restarted()
        again.mariSignsIn()
        assertEquals(listOf("first"), eventually { again.ui.value.adopt }.walks)
        again.adopt(false)
        idle()
        again.loginEnds()
        again.mariSignsIn()
        assertNull("a no is remembered", again.ui.value.adopt)

        again.loginEnds()
        walkOf(Owners.GUEST, "second")
        again.mariSignsIn()

        assertEquals(listOf("second"), eventually { again.ui.value.adopt }.walks)
        again.adopt(true)
        eventually { runBlocking { stores.walks.walk("second") }?.takeIf { it.owner == mariOwner } }
        assertEquals(Owners.GUEST, runBlocking { stores.walks.walk("first") }!!.owner)
    }

    @Test
    fun `a guest's walk left by a kill is taken up again though somebody has signed in since`() {
        runBlocking { stores.walks.putWalk(runningWalk()) }
        stored = Login("synthetic-token", mariOwner)
        val again = restarted()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        again.restoreIfRunning()

        assertEquals(RecordingService.ACTION_RESTORE, eventually { shadowOf(app).nextStartedService }.action)
    }

    /** Holds the upload's lock until the test lets go of it, as a request on a dead connection does. */
    private fun heldUpload(): CompletableDeferred<Unit> {
        val release = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        scope.launch {
            RecordingGraph.current()!!.uploader.exclusive {
                held.complete(Unit)
                release.await()
            }
        }
        runBlocking { held.await() }
        return release
    }

    @Test
    fun `a walk discarded on a dead network is gone though the app is closed while it waits`() {
        val (again, recorder) = mariWalks()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        val release = heldUpload()
        try {
            again.discard()
            eventually { true.takeIf { !feed.running } }

            // The app is swiped away: the screen's own work is cancelled, the recording's service lives.
            again.viewModelScope.cancel()
            release.complete(Unit)

            eventually { true.takeIf { recorder.state.value.phase == Phase.IDLE } }
            assertNull(runBlocking { stores.walks.walk(uuid) })
        } finally {
            release.complete(Unit)
            FollowHost.clear()
        }
    }

    @Test
    fun `a walk saved while its Discard waits is saved, and nothing says that it was discarded`() {
        val (again, recorder) = mariWalks()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        val release = heldUpload()
        try {
            again.discard()
            eventually { true.takeIf { !feed.running } }
            again.save("Fjelltur")
            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-saved" }
            }

            release.complete(Unit)
            idle()

            assertEquals(
                "map-note-saved",
                again.ui.value.note
                    ?.tag,
            )
            assertEquals("Fjelltur", runBlocking { stores.walks.walk(uuid) }?.typedName)
        } finally {
            release.complete(Unit)
            FollowHost.clear()
        }
    }

    /** Mari's walk after half an hour within 50 m: "Still recording?" is open. */
    private fun mariRests(): Pair<MapScreenModel, Recorder> {
        val (again, recorder) = mariWalks()
        runBlocking {
            for (minute in 1..32) {
                feed.deliver(fixAt(10 + minute * 60L, metresNorth = 20.0))
                recorder.idle()
            }
        }
        eventually { again.recorder.value.takeIf { it.still } }
        return again to recorder
    }

    @Test
    fun `Stop in Still recording closes the question at once, and the walk ends when the upload lets go`() {
        val (again, recorder) = mariRests()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        val release = heldUpload()
        try {
            again.stillStop()

            eventually { true.takeIf { !again.recorder.value.still } }
            assertEquals("the upload is waited for", Phase.RECORDING, recorder.state.value.phase)

            release.complete(Unit)

            eventually { true.takeIf { recorder.state.value.phase == Phase.IDLE } }
            assertFalse(runBlocking { stores.walks.walk(uuid) }!!.running)
            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-saved" }
            }
        } finally {
            release.complete(Unit)
            FollowHost.clear()
        }
    }

    @Test
    fun `Stop in Still recording that cannot be written brings the question back`() {
        val (again, recorder) = mariRests()
        stores.failing = true
        try {
            again.stillStop()

            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-storage" }
            }
            assertTrue(recorder.state.value.still)
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
        } finally {
            stores.failing = false
            FollowHost.clear()
        }
    }

    // ---- The storage is full: the app says so and stays up

    private fun saysNoRoom(of: MapScreenModel = model) =
        eventually {
            of.ui.value.note
                ?.takeIf { it.tag == "map-note-storage" }
        }

    /** A recorder in the service's place with a walk of two fixes, and then a disk that takes no more. */
    private fun recordingOnAFullDisk() =
        runBlocking {
            val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
            RecordingHost.attach(recorder)
            recorder.start()
            feed.deliver(fixAt(0))
            feed.deliver(fixAt(10, metresNorth = 20.0))
            recorder.idle()
            stores.failing = true
            recorder
        }

    @Test
    fun `a Discard with no room keeps the dialog open with the reason, and never says that the walk is gone`() {
        val recorder = recordingOnAFullDisk()
        model.setFinish(true)
        model.askDiscard(true)

        model.discard()

        eventually { model.ui.value.takeIf { it.finishError } }
        assertTrue(model.ui.value.finish)
        assertFalse(model.ui.value.discardAsk)
        assertNull(model.ui.value.note)
        assertEquals(Phase.PAUSED, recorder.state.value.phase)

        stores.failing = false
        model.discard()
        eventually {
            model.ui.value.note
                ?.takeIf { it.tag == "map-note-discarded" }
        }
        assertFalse(model.ui.value.finish)
        assertEquals(Phase.IDLE, recorder.state.value.phase)
    }

    @Test
    fun `Continue with no room says so, and the walk stays paused`() {
        val recorder = recordingOnAFullDisk()
        model.pause()
        eventually { recorder.state.value.takeIf { it.phase == Phase.PAUSED } }

        model.continueRecording()

        saysNoRoom()
        assertEquals(Phase.PAUSED, recorder.state.value.phase)
    }

    @Test
    fun `the pause reminder is answered with no room`() {
        val recorder = pausedWithReminder()
        stores.failing = true

        model.reminderContinue()

        saysNoRoom()
        assertFalse("the question stands over the map for ever", recorder.state.value.reminder)
        assertEquals(Phase.PAUSED, recorder.state.value.phase)
        model.finishFromNotification()
        eventually { model.ui.value.takeIf { it.finish } }
    }

    @Test
    fun `the question after a long gap is asked again when its answer cannot be written`() {
        walkOf(Owners.GUEST)
        runBlocking {
            stores.walks.allWalks().forEach { walk ->
                stores.walks.updateWalk(walk.uuid) { it.copy(running = true, endedAtMs = null) }
            }
        }
        clock.advance(2 * 60 * 60_000L)
        val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
        RecordingHost.attach(recorder)
        runBlocking { recorder.recover() }
        assertEquals(Phase.RESUME, recorder.state.value.phase)
        stores.failing = true

        model.resumeContinue()
        saysNoRoom()
        model.noteSeen(
            model.ui.value.note!!
                .key,
        )
        model.resumeStop()
        saysNoRoom()

        assertEquals(Phase.RESUME, recorder.state.value.phase)
    }

    @Test
    fun `the first Record with no room says so and starts nothing`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        stores.failing = true

        model.requestRecord()

        saysNoRoom()
        assertFalse(model.ui.value.zoneOffer)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `a service that found no room is told on the map`() {
        RecordingHost.tellNoRoom()

        saysNoRoom()
    }

    @Test
    fun `a hidden zone that cannot be written is told, and the walk that waited for it does not start`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        model.zoneOfferAdd()
        stores.failing = true

        model.confirmPlacing(here)

        saysNoRoom()
        assertNull("recorded without the zone that was asked for", shadowOf(app).nextStartedService)
        assertTrue(runBlocking { stores.walks.zones() }.isEmpty())
    }

    @Test
    fun `a walk discarded after its login ended is deleted on the server at the next login`() {
        val (again, recorder) = mariWalks()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        runBlocking {
            stores.walks.updateWalk(uuid) { it.copy(putSent = true, created = true) }
            // The recorder hears of what the upload did at its next fix.
            feed.deliver(fixAt(20, metresNorth = 40.0))
            recorder.idle()
        }
        try {
            again.loginEnds()

            again.discard()

            eventually {
                again.ui.value.note
                    ?.takeIf { it.tag == "map-note-discard-waiting" }
            }
            assertNull(runBlocking { stores.walks.walk(uuid) })
            assertEquals(listOf(uuid), runBlocking { stores.walks.pendingDiscards(mariOwner) })
        } finally {
            FollowHost.clear()
        }
    }

    /** The device's walks, with every read of them and of the zones counted. */
    private class CountingWalks(
        private val kept: WalkStore,
    ) : WalkStore by kept {
        @Volatile
        var reads = 0

        override suspend fun walks(owner: Owner) = kept.walks(owner).also { reads++ }

        override suspend fun walk(uuid: String) = kept.walk(uuid).also { reads++ }

        override suspend fun zones() = kept.zones().also { reads++ }
    }

    @Test
    fun `Remove everything drops the trips and the review at once, and reads nothing while it erases`() {
        walkOf(Owners.GUEST)
        val walks = CountingWalks(stores.walks)
        val again = restarted(walks)
        again.refresh()
        eventually { again.trips.value.takeIf { it.isNotEmpty() } }
        runBlocking { again.browse.openReview("w-${Owners.GUEST}") }
        assertNotNull(again.browse.state.value.review)
        eventually {
            again.tracks.value.lines
                .takeIf { it.isNotEmpty() }
        }
        idle()
        val before = walks.reads

        again.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        again.refresh()
        idle()

        assertNull(again.browse.state.value.review)
        assertTrue(again.trips.value.isEmpty())
        assertTrue(
            again.tracks.value.lines
                .isEmpty(),
        )
        assertEquals("the storage is being erased", before, walks.reads)
    }

    @Test
    fun `nothing the map can ask for opens the storage anew while Remove everything erases it`() {
        val asks =
            listOf<Pair<String, MapScreenModel.() -> Unit>>(
                "the owner of the map coming in front" to { setOwner(Owners.GUEST) },
                "taking up a walk" to { restoreIfRunning() },
                "the menu's counts" to { refreshBadges() },
                "the lists" to { refresh() },
                "Record" to { requestRecord() },
                "the finder" to { setFinder(true) },
                "the own list" to { setMine(true) },
                "its switch" to { setTracks(true) },
                "the layers panel" to { toggleLayers() },
                "the base map choice" to { setLayer(MapLayer.SATELLITE) },
                "the radar switch" to { radar.switch() },
            )
        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        idle()
        // As the erase does: what is left of the storage's wiring goes, and whoever asks for it from here on makes it anew.
        RecordingGraph.install(null)

        for ((what, ask) in asks) {
            model.ask()
            idle()
            assertNull("$what opened the storage anew", RecordingGraph.current())
        }
    }

    @Test
    fun `the recording Remove everything drops does not open the storage anew as it goes idle`() {
        val recorder =
            runBlocking {
                val made = RecordingGraph.current()!!.newRecorder(feed, scope)
                RecordingHost.attach(made)
                made.start()
                feed.deliver(fixAt(0))
                made.idle()
                made
            }
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        idle()

        // As the erase does: the wiring goes, and the recorder that was taken from it goes idle.
        RecordingGraph.install(null)
        try {
            runBlocking { recorder.dropAny() }
            eventually { model.recorder.value.takeIf { it.phase == Phase.IDLE } }
            idle()

            assertNull(RecordingGraph.current())
        } finally {
            RecordingHost.detach(recorder)
        }
    }

    @Test
    fun `after Remove everything the sharing is followed from the new storage, also with no walk recorded`() {
        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        idle()
        // The new graph holds what tells it from the old one: a walk that can be shared.
        val fresh = MemoryStores()
        runBlocking { fresh.walks.putWalk(Walk("w-new", mariOwner, startedAtMs = 5_000, running = true)) }
        RecordingGraph.install(
            RecordingGraph(
                walks = fresh.walks,
                queue = fresh.queue,
                originals = fresh.originals,
                settings = MemorySettingsStore(),
                login = { Login("synthetic-token", mariOwner) },
                api = FakeServer(),
                clock = clock,
                io = Dispatchers.Unconfined,
            ),
        )

        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = true)

        eventually { model.sharing.value.takeIf { it.uuid == "w-new" } }
    }

    @Test
    fun `after Remove everything a walk the old storage settles has nothing read anew`() {
        stored = Login("synthetic-token", mariOwner)
        val again = restarted()
        val old = RecordingGraph.current()!!
        again.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        idle()
        val fresh = MemoryStores()
        RecordingGraph.install(
            RecordingGraph(
                walks = fresh.walks,
                queue = fresh.queue,
                originals = fresh.originals,
                settings = MemorySettingsStore(),
                login = { null },
                api = FakeServer(),
                clock = clock,
                io = Dispatchers.Unconfined,
            ),
        )
        again.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = true)
        idle()
        // A walk the new storage gets with nobody telling the map: only a follower that reads again by itself would show it.
        runBlocking { fresh.walks.putWalk(Walk("w-new", Owners.GUEST, startedAtMs = 5_000, running = false, endedAtMs = 6_000)) }

        // The upload of the old storage settles a walk, as a round that was still out does.
        runBlocking {
            stores.walks.putWalk(Walk("w-old", mariOwner, startedAtMs = 5_000, running = false, endedAtMs = 6_000, nextN = 1))
            stores.queue.append("w-old", QueueEntry(0, fixAt(0)))
            old.uploader.flush()
        }
        idle()

        assertTrue("the old storage settled nothing", old.uploader.settled.value > 0)
        assertTrue("the map read its trips again", again.trips.value.isEmpty())
    }

    @Test
    fun `the guest's own trips are read at log out, also while the account's login is still on the disk`() {
        walkOf(Owners.GUEST)
        val again = restartedWithTheAccountsLines()
        again.sessionNow(member, mapCovered = false)

        // The login stays where it is: it is taken off the disk after the state has said signed out, and nothing tells of that.
        again.sessionNow(AccountUiState.SignedOut(), mapCovered = false)

        val guests = listOf("w-${Owners.GUEST}")
        eventually {
            again.tracks.value.markers
                .map { it.uuid }
                .takeIf { it == guests }
        }
        eventually {
            again.trips.value
                .map { it.walk.uuid }
                .takeIf { it == guests }
        }
    }

    @Test
    fun `the login of an account that was left is not used to ask for anything`() {
        val social = FakeSocialApi()
        val browse = FakeBrowseApi()
        stored = Login("synthetic-token", mariOwner)
        val again = restarted(social = social, browse = browse)
        again.sessionNow(member, mapCovered = true)
        idle()

        again.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        again.setOwner(Owners.GUEST)
        again.refreshBadges()
        again.setFinder(true)
        idle()

        assertEquals("the counts", emptyList<String>(), social.calls)
        assertEquals("the finder", emptyList<String>(), browse.tokens)
        assertEquals(Badges(), again.badges.value)
    }

    @Test
    fun `a 401 to the menu's counts and to the trimmer's read is heard where every 401 is`() {
        val heard = CopyOnWriteArrayList<SyncEvent>()
        val listening = CoroutineScope(Dispatchers.Unconfined).launch { RecordingGraph.syncEvents.collect { heard += it } }
        val social = FakeSocialApi().apply { meReply = { Reply(401) } }
        val server = FakeServer().apply { fail("trimTrack", Reply(401)) }
        stored = Login("synthetic-token", mariOwner)
        val again = restarted(social = social, server = server)
        val signIn = SyncEvent.SignInNeeded(mariOwner)

        again.refreshBadges()
        idle()
        assertEquals(listOf<SyncEvent>(signIn), heard.toList())

        heard.clear()
        again.trimmer.open("trip-1")
        idle()
        assertEquals(listOf<SyncEvent>(signIn), heard.toList())
        listening.cancel()
    }

    /** `GET me` with the account's map choices (`settings.map`). */
    private fun meWith(map: String): Reply = Reply(200, Wire.me().apply { getJSONObject("settings").put("map", JSONObject(map)) })

    @Test
    fun `at sign-in the map shows what the account has chosen (R25a)`() {
        val social = FakeSocialApi().apply { meReply = { meWith("""{"paths":true,"huts":false,"layer":"satellite"}""") } }
        stored = Login("synthetic-token", mariOwner)
        val again = restarted(social = social)

        again.setOwner(mariOwner)

        val shown = eventually { again.settings.value.takeIf { it.paths } }
        assertEquals(false, shown.huts)
        assertEquals(true, shown.peaks)
        assertEquals(MapLayer.SATELLITE, shown.layer)
    }

    @Test
    fun `a signed-in person's press on a switch goes to the account, and a guest's does not`() {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Map<String, Any>>()
        val again =
            restarted(saveChoices = { _, choices ->
                sent += choices
                Reply(200)
            })

        again.update { it.copy(peaks = false) }
        idle()
        assertEquals(emptyList<Map<String, Any>>(), sent.toList())

        stored = Login("synthetic-token", mariOwner)
        again.setOwner(mariOwner)
        again.update { it.copy(paths = true) }

        eventually { sent.firstOrNull() }
        assertEquals(listOf(mapOf<String, Any>("paths" to true)), sent.toList())
    }

    @Test
    fun `counts asked for before a log out are not shown after it`() {
        val reached = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val social =
            FakeSocialApi().apply {
                meReply = {
                    reached.countDown()
                    answer.await(WAIT_MS, TimeUnit.MILLISECONDS)
                    Reply(200, Wire.me(requests = 2))
                }
            }
        stored = Login("synthetic-token", mariOwner)
        val again = restarted(social = social)
        again.sessionNow(member, mapCovered = true)
        again.refreshBadges()
        assertTrue("the counts were asked for", reached.await(WAIT_MS, TimeUnit.MILLISECONDS))

        stored = null
        again.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        answer.countDown()
        idle()

        assertEquals(Badges(), again.badges.value)
    }

    @Test
    fun `the view the map settled on during Remove everything is asked about when that is over`() {
        val browse = FakeBrowseApi()
        // A login that is still there afterwards, so that there is someone to ask for.
        stored = Login("synthetic-token", mariOwner)
        val again = restarted(browse = browse)
        again.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)

        again.viewSettled(SettledView(Box(10.0, 60.0, 10.2, 60.1), zoom = 12.0))
        idle()
        assertTrue("nothing is asked meanwhile", browse.linesAsked.isEmpty())

        again.sessionNow(AccountUiState.SignedOut(), mapCovered = true)

        eventually { browse.linesAsked.toList().takeIf { it.isNotEmpty() } }
    }

    /** The device's walks, handed over only when the test says so: a read that is under way. */
    private class HeldWalks(
        private val kept: WalkStore,
    ) : WalkStore by kept {
        val release = CompletableDeferred<Unit>()

        val held = AtomicInteger()

        override suspend fun walks(owner: Owner): List<Walk> {
            val found = kept.walks(owner)
            held.incrementAndGet()
            release.await()
            return found
        }
    }

    @Test
    fun `a read of the lists that was under way at Remove everything writes nothing back`() {
        walkOf(Owners.GUEST)
        runBlocking { stores.walks.putZone(Zone(0, 61.62, 8.28, 200.0, shiftBearing = 10.0, shiftFraction = 0.4)) }
        val walks = HeldWalks(stores.walks)
        val again = restarted(walks)
        // The lines ask for the walks as the model is made, at times twice; the lists' own read comes on top of that.
        eventually { walks.held.get().takeIf { it > 0 } }
        idle()
        val lines = walks.held.get()
        again.refresh()
        eventually { walks.held.get().takeIf { it > lines } }

        again.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        walks.release.complete(Unit)
        idle()

        assertTrue("the trips", again.trips.value.isEmpty())
        assertTrue("the zones", again.zones.value.isEmpty())
    }

    private companion object {
        val OTHER = MARI.copy(id = MARI.id + 1)
        const val WAIT_MS = 5_000L
        const val POLL_MS = 20L
    }
}
