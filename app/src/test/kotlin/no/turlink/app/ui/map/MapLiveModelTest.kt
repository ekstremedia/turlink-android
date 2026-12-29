package no.turlink.app.ui.map

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.links.LinkedView
import no.turlink.app.links.ViewLink
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.social.FakeLiveApi
import no.turlink.app.social.LiveWalk
import no.turlink.app.social.liveList
import no.turlink.app.social.liveSource
import no.turlink.app.social.liveWalk
import no.turlink.app.sync.Connection
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.FakeBrowseApi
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

/**
 * Friends' walks on the map's model (D70): what of the app puts them away, and that going to a friend is the person's own look
 * (R46), on made-up places. The reads themselves are pinned in `LiveFriendsTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class MapLiveModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val api = FakeLiveApi()
    private val account = Owners.account(MARI.id)
    private var login: Login? = Login("tok", account)
    private lateinit var model: MapScreenModel

    private val walks get() = model.live.state.value.walks

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                browse = FakeBrowseApi(),
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { login },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                live = api,
                connection = flowOf(Connection(online = true, metered = false)),
            ),
        )
        model = MapScreenModel(app)
    }

    @After
    fun tearDown() {
        runBlocking { model.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        RecordingGraph.current()?.recorder?.let(RecordingHost::detach)
        RecordingGraph.install(null)
        Dispatchers.resetMain()
    }

    private fun <T : Any> eventually(block: () -> T?): T {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(10)
        }
        error("did not happen")
    }

    private fun idle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** The map is in front for a signed-in person, and a friend's walk with its trail has been read. */
    private fun shown() {
        model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false)
        model.setOwner(account)
        model.live.use(true)
        eventually { model.live.state.value.trail }
    }

    private fun last(): MapCommand? = runBlocking { withTimeoutOrNull(100) { model.commands.first() } }

    private fun show(): Boolean =
        runBlocking {
            var done: Boolean? = null
            model.viewModelScope.launch { done = model.live.show(liveSource(1)) }
            eventually { done }
        }

    @Test
    fun `Show releases following and frames the friend as the person's own look`() {
        model.locate()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        shown()
        assertTrue(show())
        assertEquals(LocateMode.RELEASED, model.ui.value.locate)
        val fit = last() as MapCommand.Fit
        assertEquals("R46: the web's { looks: true }", MoveBy.PERSON, fit.by)
        assertEquals(4, fit.target.points.size)
        assertEquals(16.0, fit.target.maxZoom, 0.0)
    }

    @Test
    fun `the finder, the own list and a zone being placed leave the dots and hold Show back`() {
        shown()
        assertTrue(model.live.state.value.canShow)
        listOf<Pair<() -> Unit, () -> Unit>>(
            { model.setFinder(true) } to { model.setFinder(false) },
            { model.setMine(true) } to { model.setMine(false) },
            { model.startPlacing() } to { model.cancelPlacing() },
        ).forEach { (open, close) ->
            open()
            idle()
            assertFalse(model.live.state.value.canShow)
            assertEquals(1, walks.size)
            assertFalse(show())
            close()
            idle()
            assertTrue(model.live.state.value.canShow)
        }
    }

    @Test
    fun `a finger on the map or a link calls a waiting Show off`() {
        shown()
        listOf<() -> Unit>(
            model::gesture,
            { model.openLink(ViewLink(LinkedView(13.0, 61.62, 8.28, 0.0))) },
        ).forEach { touch ->
            api.listGate = CompletableDeferred()
            runBlocking {
                val waiting = model.viewModelScope.async { model.live.show(liveSource(1)) }
                idle()
                touch()
                assertFalse(waiting.await())
            }
        }
        api.listGate = null
    }

    @Test
    fun `a log out drops everything read, hidden too`() {
        api.list = { liveList(liveWalk(1), liveWalk(2)) }
        shown()
        model.live.hide(liveSource(2))
        model.live.pick(liveSource(1))
        eventually { model.live.state.value.focused }
        assertEquals("something to lose", 1, walks.size)
        assertNotNull(model.live.state.value.trail)
        assertEquals(1, model.live.state.value.hidden.size)
        login = null
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        assertEquals(emptyList<LiveWalk>(), walks)
        assertNull(model.live.state.value.trail)
        assertTrue(
            model.live.state.value.hidden
                .isEmpty(),
        )
        val asked = api.calls.size
        idle()
        assertEquals("nothing for a guest", asked, api.calls.size)
    }

    @Test
    fun `Remove everything drops everything at once and asks nothing`() {
        shown()
        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        assertEquals(emptyList<LiveWalk>(), walks)
        assertNull(model.live.state.value.trail)
        val asked = api.calls.size
        login = null
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        idle()
        assertEquals(asked, api.calls.size)
    }

    @Test
    fun `a walk kept as running on the device is asked about to nobody`() {
        runBlocking { stores.walks.putWalk(Walk("running", account, startedAtMs = 7_000, running = true)) }
        model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false)
        model.setOwner(account)
        model.live.use(true)
        idle()
        assertEquals(emptyList<String>(), api.calls)
    }

    @Test
    fun `another owner's unfinished walk does not put the friends away (R23)`() {
        runBlocking { stores.walks.putWalk(Walk("theirs", Owners.account(MARI.id + 1), startedAtMs = 7_000, running = true)) }
        model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false)
        model.setOwner(account)
        model.live.use(true)

        eventually { api.calls.takeIf { it.isNotEmpty() } }
    }

    @Test
    fun `a 401 removes the friends and goes where every refused login goes`() {
        val heard = mutableListOf<SyncEvent>()
        val listening = model.viewModelScope.launch { RecordingGraph.syncEvents.collect { heard += it } }
        shown()
        assertEquals("something to lose", 1, walks.size)
        api.list = { Reply(401) }
        model.live.retry()
        assertNotNull(eventually { heard.firstOrNull { it is SyncEvent.SignInNeeded } })
        assertEquals(emptyList<LiveWalk>(), walks)
        assertNull(model.live.state.value.trail)
        listening.cancel()
    }

    /** Every camera move that waits for the map. */
    private fun queued(): List<MapCommand> =
        runBlocking { buildList { while (true) add(withTimeoutOrNull(50) { model.commands.first() } ?: break) } }

    @Test
    fun `the first position does not take the map from the friend that Show went to`() {
        shown()
        assertTrue(show())
        model.onPosition(Position(LatLon(61.5, 8.0), 5.0, null))
        assertEquals(listOf("Fit"), queued().map { it.javaClass.simpleName })
        // A map view that is made anew takes up the move that was not finished.
        model.mapOpened()
        assertEquals(listOf("Fit"), queued().map { it.javaClass.simpleName })
    }

    /** Show has framed a friend, the map has not taken the move yet, and then [everythingGoes]. */
    private fun framedThen(everythingGoes: () -> Unit) {
        shown()
        assertTrue(show())
        everythingGoes()
        assertEquals(emptyList<MapCommand>(), queued())
        model.mapOpened()
        assertEquals("nor when a map view is made anew", emptyList<MapCommand>(), queued())
    }

    @Test
    fun `a friend's frame does not wait out going out of sight`() = framedThen { model.live.use(false) }

    @Test
    fun `a friend's frame does not wait out a log out`() =
        framedThen {
            login = null
            model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        }

    @Test
    fun `a friend's frame does not wait out a 401`() =
        framedThen {
            api.list = { Reply(401) }
            model.live.retry()
            eventually { walks.takeIf { it.isEmpty() } }
            assertEquals(emptyList<LiveWalk>(), walks)
        }

    private fun positionArrives() = model.onPosition(Position(LatLon(61.5, 8.0), 5.0, null))

    private fun moves(): List<String> = queued().map { it.javaClass.simpleName }

    @Test
    fun `the first position centres the map after all when the friend's frame was never taken`() {
        shown()
        assertTrue(show())
        model.live.use(false)
        positionArrives()
        assertEquals(listOf("Follow"), moves())
    }

    @Test
    fun `it is so after a second press too`() {
        shown()
        assertTrue(show())
        assertTrue(show())
        model.live.use(false)
        positionArrives()
        assertEquals(listOf("Follow"), moves())
    }

    @Test
    fun `a frame the map has taken stays the session's first centring`() {
        shown()
        assertTrue(show())
        assertEquals(listOf("Fit"), moves())
        model.live.use(false)
        positionArrives()
        assertEquals(emptyList<String>(), moves())
    }

    @Test
    fun `a dropped frame does not move a map that a position had already centred`() {
        shown()
        positionArrives()
        assertEquals(listOf("Follow"), moves())
        assertTrue(show())
        model.live.use(false)
        positionArrives()
        assertEquals(emptyList<String>(), moves())
    }

    @Test
    fun `a move that came after the friend's stays when everything of the friends goes`() {
        shown()
        assertTrue(show())
        model.north()
        model.live.use(false)
        assertEquals(listOf<MapCommand>(MapCommand.North), queued())
        model.mapOpened()
        assertEquals("and is taken up by a map view made anew", listOf<MapCommand>(MapCommand.North), queued())
    }

    @Test
    fun `an ended friendship takes the walk off the map at once`() {
        shown()
        api.list = { liveList() }
        runBlocking { model.forgetFriends() }
        eventually { walks.takeIf { it.isEmpty() } }
    }

    @Test
    fun `the map and the card are given the dot, the trail and nothing for a walk without a position`() {
        api.list = { liveList(liveWalk(1), liveWalk(2, age = null)) }
        shown()
        val drawn = FriendsShown.of(model.live.state.value)
        assertEquals(listOf(liveSource(1)), drawn.dots.map { it.source })
        assertNull(drawn.card)
        assertFalse(drawn.strong)
        model.live.pick(liveSource(1))
        val open = FriendsShown.of(model.live.state.value)
        assertTrue(open.strong)
        assertEquals("Kari Eksempel 1", open.card!!.name)
        assertEquals("", open.toString().filter(Char::isDigit) + open.card.toString().filter(Char::isDigit))
    }
}
