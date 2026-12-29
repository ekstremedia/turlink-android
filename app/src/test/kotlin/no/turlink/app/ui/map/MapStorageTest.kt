package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import no.turlink.app.UncaughtErrors
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomTripsCache
import no.turlink.app.favourites.FakeFavouritesApi
import no.turlink.app.favourites.Favourite
import no.turlink.app.favourites.FavouritesJson
import no.turlink.app.favourites.MemoryGuestFavourites
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.Library
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.MemoryOwed
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Original
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.TripsCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The map on a phone whose storage takes no more ([MemoryStores.failing]), or is so full that the database cannot even be opened
 * ([MemoryStores.closed]). Whatever is pressed, the app stays up ([UncaughtErrors]), and what was not done never looks done.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapStorageTest {
    @get:Rule
    val errors = UncaughtErrors()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val clock = TestClock()
    private val feed = FakeFeed()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val favourites = FakeFavouritesApi()
    private val guestFavourites = MemoryGuestFavourites()
    private val browse = FakeBrowseApi()
    private val server = FakeServer()
    private val owed = MemoryOwed()
    private val mari = Owners.account(MARI.id)
    private val ola = MARI.copy(id = MARI.id + 1)
    private var stored: Login? = null
    private val models = mutableListOf<MapScreenModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After
    fun tearDown() {
        runBlocking { models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        RecordingGraph.current()?.recorder?.let(RecordingHost::detach)
        scope.cancel()
        RecordingGraph.install(null)
        Dispatchers.resetMain()
    }

    private fun model(cache: TripsCache = MemoryTripsCache()): MapScreenModel {
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { stored },
                api = server,
                clock = clock,
                io = Dispatchers.Unconfined,
                browse = browse,
                tripsCache = cache,
                favourites = favourites,
                guestFavourites = guestFavourites,
                owedStore = owed,
            ),
        )
        return MapScreenModel(app).also { models += it }
    }

    private fun <T : Any> eventually(block: () -> T?): T {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(10)
        }
        errors.none()
        error("did not happen, with ${models.last().ui.value.note}")
    }

    private fun idle() {
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun MapScreenModel.signIn(user: no.turlink.app.account.AccountUser = MARI) {
        stored = Login("made-up-${user.id}", Owners.account(user.id))
        sessionNow(AccountUiState.SignedIn(user), mapCovered = false)
        setOwner(Owners.account(user.id))
    }

    private fun MapScreenModel.says(tag: String) =
        eventually {
            ui.value.note
                ?.takeIf { it.tag == tag }
        }

    private fun MapScreenModel.saysNoRoom() = says("map-note-storage")

    private fun walkOf(
        owner: Owner,
        uuid: String,
    ) = runBlocking {
        stores.walks.putWalk(Walk(uuid = uuid, owner = owner, startedAtMs = 5_000, running = false, endedAtMs = 6_000, nextN = 2))
        stores.originals.append(uuid, Original(0, fixAt(0), hidden = false))
        stores.originals.append(uuid, Original(1, fixAt(60, metresNorth = 100.0), hidden = false))
    }

    /** The kept copies on a real database whose file cannot be opened, as when there is no room for its journal. */
    private fun unopenable(): TripsCache {
        val name = "unopenable.db"
        assertTrue(app.getDatabasePath(name).mkdirs())
        return roomTripsCache(Room.databaseBuilder(app, TurLinkDatabase::class.java, name).build())
    }

    // The database cannot be opened ----------------------------------------------------------------------------------------

    @Test
    fun `the map comes in front for an account though nothing can be read`() {
        val model = model(unopenable())
        stores.closed = true
        var told = 0
        scope.launch(Dispatchers.Unconfined) { model.signedIn.collect { told++ } }

        model.signIn()

        eventually { told.takeIf { it > 0 } }
        idle()
        assertNull(model.ui.value.adopt)
    }

    @Test
    fun `Record says that there is no room, for a guest too, and starts nothing`() {
        val model = model()
        stores.closed = true

        model.requestRecord()

        model.saysNoRoom()
        assertNull(model.ui.value.guestLimit)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `a layer is changed though nobody can tell what waits to be sent`() {
        val model = model()
        stores.closed = true

        model.setLayer(MapLayer.SATELLITE)

        idle()
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
    }

    @Test
    fun `a trip that ends is looked at for its trimming and nothing comes of it`() {
        val model = model()
        stores.closed = true

        runBlocking { model.offerTrimOf("w1").join() }

        assertNull(model.ui.value.trimOffer)
    }

    @Test
    fun `a GPX file that cannot be read is said not to be made`() {
        walkOf(mari, "w1")
        val model = model()
        model.signIn()
        runBlocking { model.browse.openReview("w1") }
        val trip =
            model.browse.state.value.review!!
                .trip!!
        assertTrue(trip.onDevice)
        stores.closed = true

        model.exportReviewed(trip)
        model.noteSeen(model.says("map-error-export").key)
        model.exportAll()

        model.says("map-error-export")
    }

    @Test
    fun `what was put off is done when the app starts, and a walk that was over is not taken up again`() {
        // Log out could not write the end of one, and the other's account was deleted.
        runBlocking {
            stores.walks.putWalk(Walk("over", mari, 5_000, nextN = 2, lastFixMs = 6_000, clockFromMs = 5_000))
            stores.walks.putWalk(Walk("deleted", Owners.account(ola.id), 5_000, running = false, nextN = 2))
        }
        owed.owe("end/over", 7_000)
        owed.owe("account/${Owners.account(ola.id)}", 7_000)

        val model = model()
        model.restoreIfRunning()

        eventually { true.takeIf { owed.all().isEmpty() } }
        idle()
        assertNull(stores.held("deleted"))
        assertEquals(7_000L, stores.held("over")!!.endedAtMs)
        assertNull("nothing is recorded again", shadowOf(app).nextStartedService)
    }

    // The storage is full --------------------------------------------------------------------------------------------------

    @Test
    fun `a trip that cannot be deleted stays, and the press says why`() {
        for (owner in listOf(Owners.GUEST, mari)) {
            walkOf(owner, "w-$owner")
            val model = model()
            if (owner == mari) model.signIn()
            runBlocking { model.browse.openReview("w-$owner") }
            stores.failing = true

            model.deleteTrip(TripAsk("w-$owner", "Kveldstur"))

            model.saysNoRoom()
            assertNull("not half deleted", stores.held("w-$owner")!!.failed)
            assertNotNull(
                "the trip is still there",
                model.browse.state.value.review,
            )

            stores.failing = false
            model.deleteTrip(TripAsk("w-$owner", "Kveldstur"))
            eventually { true.takeIf { stores.held("w-$owner") == null } }
        }
    }

    @Test
    fun `a trip of the account that this device does not hold is not said to be deleted either`() {
        val model = model()
        model.signIn()
        stores.failing = true

        model.deleteTrip(TripAsk("elsewhere", "Kveldstur"))
        model.saysNoRoom()

        stores.failing = false
        model.deleteTrip(TripAsk("elsewhere", "Kveldstur"))
        eventually { true.takeIf { runBlocking { stores.walks.pendingDiscards(mari) } == listOf("elsewhere") } }
    }

    @Test
    fun `a name that cannot be written keeps the dialog open, and the same press works when there is room`() {
        walkOf(mari, "w1")
        runBlocking { stores.walks.updateWalk("w1") { it.copy(putSent = true, created = true, endSent = true) } }
        // A trip that is not in the account's list goes from the device.
        server.listed = listOf("w1")
        val model = model()
        model.signIn()
        val ask = TripAsk("w1", "Kveldstur")
        model.askRename(ask)
        stores.failing = true

        model.renameTrip(ask, "Morgentur")

        model.saysNoRoom()
        assertEquals(ask, model.ui.value.renameAsk)
        assertNull(stores.held("w1")!!.typedName)

        stores.failing = false
        model.renameTrip(ask, "Morgentur")
        eventually { true.takeIf { model.ui.value.renameAsk == null } }
        assertEquals("Morgentur", stores.held("w1")!!.typedName)
        assertEquals("the server has it both times", 2, browse.renamed.size)
    }

    private fun favourite(id: String) = Favourite(id, 10_000L, RoutesJson.preview(previewBody(routeBody(id)))!!.summary)

    @Test
    fun `a yes to trips and favourites that cannot be written is told, and asked for again`() {
        walkOf(Owners.GUEST, "g1")
        guestFavourites.write(FavouritesJson.write(listOf(favourite("a"))))
        val model = model()
        model.signIn()
        eventually { model.ui.value.adopt }
        stores.failing = true

        model.adopt(true)

        eventually { favourites.calls.firstOrNull { it.startsWith("POST") } }
        model.saysNoRoom()
        idle()
        assertEquals(Owners.GUEST, stores.held("g1")!!.owner)

        stores.failing = false
        val library = Library(stores.walks, stores.queue, FakeServer(), { null })
        assertNull("the answer was not kept", runBlocking { library.favouritesAskedUntil(mari) })
        assertEquals("the question comes again", listOf("g1"), runBlocking { library.adoptable(mari) })
    }

    @Test
    fun `another account that signs in ends the walk, and hears of its own`() {
        val model = model()
        model.signIn()
        val recorder = RecordingGraph.current()!!.newRecorder(feed, scope)
        RecordingHost.attach(recorder)
        runBlocking {
            recorder.start()
            feed.deliver(fixAt(0))
            feed.deliver(fixAt(10, metresNorth = 20.0))
            recorder.idle()
        }
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        stored = null
        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.SessionExpired), mapCovered = false)
        model.setOwner(Owners.GUEST)
        idle()
        assertEquals(Phase.RECORDING, recorder.state.value.phase)
        var told = 0
        scope.launch(Dispatchers.Unconfined) { model.signedIn.collect { told++ } }
        stores.failing = true

        model.signIn(ola)

        eventually { told.takeIf { it > 0 } }
        assertEquals(Phase.IDLE, recorder.state.value.phase)
        assertFalse("nothing is recorded for somebody else", feed.running)
        model.says("map-note-account-changed")
    }
}
