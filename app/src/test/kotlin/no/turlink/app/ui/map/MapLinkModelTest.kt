package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.BuildConfig
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.OneWay
import no.turlink.app.links.AppLinks
import no.turlink.app.links.LinkedView
import no.turlink.app.links.SiteLink
import no.turlink.app.links.ViewLink
import no.turlink.app.map.Locate
import no.turlink.app.map.LocateMode
import no.turlink.app.map.MapDetails
import no.turlink.app.map.details
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.ThemeChoice
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RouteStory
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.walkerPreviewBody
import no.turlink.app.serverAnswer
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.Wire
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.loginOf
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.sharedTripBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What a view link does on the map's model and what Share this view hands out (`docs/map-screen.md`, "As built (the map's view in a
 * short address)"), on made-up places.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class MapLinkModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val settings = MemorySettingsStore()
    private val api = FakeRoutesApi()
    private val walks = GatedWalks(stores.walks)
    private val browse = FakeBrowseApi()
    private val kept = MemoryTripsCache()

    /** Every route that was written as the one being followed. */
    private val written = mutableListOf<CachedRoute>()
    private val cache =
        object : TripsCache by kept {
            override suspend fun follow(
                owner: Owner,
                route: CachedRoute,
            ) {
                written += route
                kept.follow(owner, route)
            }
        }
    private val other = "ExampleCode0000000000y"
    private val feed = FakeFeed()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val member = AccountUiState.SignedIn(MARI)
    private val line = listOf(listOf(LonLatPoint(8.28, 61.62), LonLatPoint(8.34, 61.65)))
    private val models = mutableListOf<MapScreenModel>()

    /** The walks of the device; a test can make the next look for a running one wait. */
    private class GatedWalks(
        private val kept: WalkStore,
    ) : WalkStore by kept {
        @Volatile var gate: CompletableDeferred<Unit>? = null

        /** Whether the model's own read at its start, for deletes left undone, is over: it is not to take the gate from the link. */
        @Volatile var started = false

        override suspend fun allWalks(): List<Walk> = kept.allWalks().also { started = true }

        override suspend fun walks(owner: Owner): List<Walk> {
            val wait = gate
            gate = null
            wait?.await()
            return kept.walks(owner)
        }
    }

    private lateinit var model: MapScreenModel

    /** The account whose login ended by itself. */
    private var ended: Owner? = null

    private val route = "550e8400-e29b-41d4-a716-446655440000"
    private val code = "ExampleCode0000000000x"
    private val place = LinkedView(13.0, 61.62, 8.28, 40.0)
    private val moved = MapCommand.Link(LinkPlace(LatLon(61.62, 8.28), 13.0, 40.0))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks = walks,
                browse = browse,
                tripsCache = cache,
                queue = stores.queue,
                originals = stores.originals,
                settings = settings,
                login = loginOf({ null }, { ended }),
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                routes = api,
            ),
        )
        model = MapScreenModel(app).also { models += it }
    }

    @After
    fun tearDown() {
        runBlocking { models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        FollowHost.clear()
        RecordingGraph.current()?.recorder?.let(RecordingHost::detach)
        scope.cancel()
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

    /** The command that waits for the map; only the latest is kept. */
    private fun last(of: MapScreenModel = model): MapCommand? = runBlocking { withTimeoutOrNull(100) { of.commands.first() } }

    /** Holds the link's read of the walks until the answer is completed. */
    private fun holdWalks(): CompletableDeferred<Unit> {
        eventually { walks.started.takeIf { it } }
        idle()
        return CompletableDeferred<Unit>().also { walks.gate = it }
    }

    private fun open(link: ViewLink) {
        model.openLink(link)
        idle()
    }

    private fun walkKept() = runBlocking { stores.walks.putWalk(Walk("running", Owners.GUEST, startedAtMs = 7_000, running = true)) }

    @Test
    fun `with nobody signed in, a walk whose login ended elsewhere holds a link back, since it is taken up again (R23)`() {
        runBlocking { stores.walks.putWalk(Walk("theirs", Owners.account(8), startedAtMs = 7_000, running = true)) }
        ended = Owners.account(8)

        open(ViewLink(find = true))
        assertFalse(model.ui.value.finder)

        // One that somebody who logged out has left is nobody's to take up.
        ended = null
        open(ViewLink(find = true))
        assertTrue(model.ui.value.finder)
    }

    @Test
    fun `another account's unfinished walk does not hold a signed-in account's link, and the account's own does (R23)`() {
        runBlocking { stores.walks.putWalk(Walk("theirs", Owners.account(MARI.id + 1), startedAtMs = 7_000, running = true)) }
        val signedIn = signedIn("{}", CountDownLatch(0), CopyOnWriteArrayList())
        signedIn.openLink(ViewLink(find = true))
        eventually { signedIn.ui.value.takeIf { it.finder } }

        signedIn.setFinder(false)
        runBlocking { stores.walks.putWalk(Walk("own", Owners.account(MARI.id), startedAtMs = 8_000, running = true)) }
        signedIn.openLink(ViewLink(find = true))
        idle()
        assertFalse(signedIn.ui.value.finder)
    }

    @Test
    fun `the guest's unfinished walk holds a signed-in account's link too, since it goes on after signing in (R10a)`() {
        walkKept()
        val signedIn = signedIn("{}", CountDownLatch(0), CopyOnWriteArrayList())
        signedIn.openLink(ViewLink(find = true))
        idle()
        assertFalse(signedIn.ui.value.finder)
    }

    @Test
    fun `a link takes the camera there and shows its layers without storing any of them`() {
        settings.update { it.copy(paths = false, huts = false) }
        open(ViewLink(place.copy(satellite = true, details = MapDetails(paths = true, peaks = false))))

        assertEquals(moved, last())
        val shown = model.settings.value
        assertEquals(MapLayer.SATELLITE, shown.layer)
        assertEquals("the format's defaults too, whatever is chosen", MapDetails(paths = true, peaks = false), shown.details)
        assertEquals(MapLayer.OUTDOOR, settings.settings.value.layer)
        assertEquals(MapDetails(huts = false), settings.settings.value.details)
    }

    /**
     * The map of a signed-in person whose account has [choices]; `GET me` waits for [answer], and what is sent to the account is
     * added to [sent].
     */
    private fun signedIn(
        choices: String,
        answer: CountDownLatch,
        sent: MutableList<Map<String, Any>>,
    ): MapScreenModel {
        val owner = Owners.account(MARI.id)
        val social =
            FakeSocialApi().apply {
                meReply = {
                    answer.await(5, TimeUnit.SECONDS)
                    Reply(200, Wire.me().apply { getJSONObject("settings").put("map", JSONObject(choices)) })
                }
            }
        RecordingGraph.install(
            RecordingGraph(
                walks = walks,
                browse = browse,
                tripsCache = cache,
                queue = stores.queue,
                originals = stores.originals,
                settings = settings,
                login = { Login("synthetic-token", owner) },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                routes = api,
                social = social,
                saveMapChoices = { _, chosen ->
                    sent += chosen
                    Reply(200)
                },
            ),
        )
        val made = MapScreenModel(app).also { models += it }
        made.setOwner(owner)
        return made
    }

    @Test
    fun `lines a link showed and the person pressed off stay off, though the device had them off (R25a)`() {
        val sent = CopyOnWriteArrayList<Map<String, Any>>()
        val answer = CountDownLatch(1)
        // The account has the lines on, from another device, and has not answered yet at the press.
        val signedIn = signedIn("""{"contours":true,"peaks":false}""", answer, sent)
        signedIn.openLink(ViewLink(place))
        idle()
        assertTrue("shown by the link", signedIn.settings.value.contours)
        assertFalse("not the device's own", settings.settings.value.contours)

        signedIn.setDetails(
            signedIn.settings.value.details
                .copy(contours = false),
        )
        idle()

        assertEquals(listOf(mapOf<String, Any>("contours" to false)), sent.toList())
        answer.countDown()
        eventually { settings.settings.value.takeIf { !it.peaks } }
        assertFalse("the account's older choice does not turn them on again", settings.settings.value.contours)
        assertFalse(signedIn.settings.value.contours)
    }

    @Test
    fun `a signed-in person's switch over a link sends that switch alone`() {
        val sent = CopyOnWriteArrayList<Map<String, Any>>()
        val signedIn = signedIn("{}", CountDownLatch(0), sent)
        settings.update { it.copy(contours = true, huts = false) }
        signedIn.openLink(ViewLink(place.copy(satellite = true, details = MapDetails(paths = true, contours = true, peaks = false))))
        idle()

        signedIn.setDetails(
            signedIn.settings.value.details
                .copy(contours = false),
        )
        idle()

        assertFalse(settings.settings.value.contours)
        assertEquals(listOf(mapOf<String, Any>("contours" to false)), sent.toList())
    }

    @Test
    fun `a switch pressed saves that switch alone and takes it out of the link's layers`() {
        settings.update { it.copy(huts = false, contours = true) }
        open(ViewLink(place.copy(satellite = true, details = MapDetails(paths = true, contours = true, peaks = false))))

        model.setDetails(
            model.settings.value.details
                .copy(contours = false),
        )

        assertFalse(settings.settings.value.contours)
        assertFalse("a link's paths are not saved by another switch", settings.settings.value.paths)
        assertTrue(settings.settings.value.peaks)
        assertFalse("nor the link's huts over the person's own", settings.settings.value.huts)
        assertEquals(MapDetails(paths = true, contours = false, peaks = false), model.settings.value.details)

        model.setDetails(
            model.settings.value.details
                .copy(paths = false),
        )
        assertFalse(model.settings.value.paths)

        // Opening the panel leaves the linked base map alone. Only an explicit choice changes it.
        model.toggleLayers()
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
        assertEquals(MapLayer.OUTDOOR, settings.settings.value.layer)
        model.setLayer(MapLayer.OUTDOOR)
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
        assertEquals(MapLayer.OUTDOOR, settings.settings.value.layer)
        model.setLayer(MapLayer.SATELLITE)
        assertEquals(MapLayer.SATELLITE, settings.settings.value.layer)
    }

    @Test
    fun `following is released and the first position does not take the map from the link`() {
        model.locate()
        assertEquals(LocateMode.FOLLOW, model.ui.value.locate)
        last()

        open(ViewLink(place))
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))

        assertEquals(LocateMode.RELEASED, model.ui.value.locate)
        assertEquals(moved, last())
    }

    @Test
    fun `a link with no view leaves the camera and the layers as they are`() {
        settings.update { it.copy(layer = MapLayer.SATELLITE) }
        open(ViewLink())
        assertNull(last())
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
        assertFalse(model.ui.value.finder)
    }

    @Test
    fun `while a hidden zone is being placed a link does nothing`() {
        model.startPlacing()
        last()
        open(ViewLink(place.copy(satellite = true), walk = code, find = true))

        assertNull(last())
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
        assertFalse(model.ui.value.finder)
        assertNull(model.ui.value.linkAsk)
        assertEquals(emptyList<String>(), browse.sharedCodesAsked)
    }

    @Test
    fun `remove everything ends what a link showed, and a link during it does nothing`() {
        open(ViewLink(place.copy(satellite = true)))
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)

        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
        open(ViewLink(place.copy(satellite = true), find = true))
        assertNull(last())
        assertFalse(model.ui.value.finder)

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        idle()
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `a link's walk is not followed before the person has said so, also with the location allowed`() {
        walkable()
        open(ViewLink(walk = code))

        // What the screen did by itself with the permission given.
        model.followShared()
        idle()
        idle()

        assertEquals(emptyList<CachedRoute>(), written)
        assertFalse("and no permission is asked for before the answer", model.ui.value.walkAsk)
    }

    @Test
    fun `About opens only the followed part and Close returns to guidance without searching`() {
        val sections =
            """[{"section":0,"shape":"line","length_m":400,"follow":true,"lines":[[[10.11,60.11],[10.12,60.12]]]},
                {"section":1,"shape":"line","length_m":300,"follow":true,"lines":[[[10.15,60.15],[10.16,60.16]]]}]"""
        val body = previewBody(routeBody(route) { put("shape", "sections").put("sections", 2) }, sections = sections)
        val story = RouteStory(checkNotNull(RoutesJson.preview(body)))
        val marked = MarkedRoute(route, part = 1, story = story)
        val active = FollowState(marked.key, "Rute", line, OneWay(100.0), marked = marked)
        FollowHost.set(active)
        api.previewReply = { Reply(200, body) }

        model.aboutFollowed()
        eventually {
            model.routes.state.value.open
                ?.preview
        }
        assertEquals(
            1,
            model.routes.state.value.open
                ?.part,
        )
        val view = model.ui.value.routesView
        assertEquals(RouteView.Step.OPEN, view.step)
        assertTrue(view.full)
        assertFalse(view.fromList)
        model.dismissFinder()
        idle()
        assertEquals(RouteView.Map, model.ui.value.routesView)
        assertEquals(active, model.following.value)
        assertTrue(api.searches.isEmpty())

        // A new edition can use the same index for a different part.
        api.previewReply = { Reply(200, body.put("revision", "8")) }
        model.aboutFollowed()
        eventually {
            model.routes.state.value.open
                ?.preview
        }
        assertNull(
            model.routes.state.value.open
                ?.part,
        )
    }

    @Test
    fun `a link's route is previewed where the link looks, with no framing`() {
        model.setFullscreen(true)
        open(ViewLink(place.copy(route = route)))

        eventually {
            model.routes.state.value.open
                ?.preview
        }
        idle()
        assertEquals(route, api.previews.single().first)
        assertTrue(model.ui.value.finder)
        assertEquals(FinderTab.PUBLIC, model.ui.value.finderTab)
        assertFalse(model.ui.value.fullscreen)
        assertEquals("the link's camera and nothing after it", moved, last())

        // Back closes the preview, and the map stays where the link took it.
        model.routes.finder.back()
        idle()
        assertNull(last())
    }

    /** What the button in the mail "Your route is live" gives the app: the route's id in the query, and no view. */
    private fun mailed(): ViewLink =
        AppLinks.forBuild("https://turlink.no/api", debug = false).viewOf("https://turlink.no/nn/map?r=${route.uppercase()}")!!

    private val framed = listOf(LatLon(60.1, 10.1), LatLon(60.2, 10.2))

    private fun shownRoute() =
        model.routes.state.value.open
            ?.preview

    @Test
    fun `the route a mail names is opened and framed, and Back goes to where the map was`() {
        api.previewReply = { Reply(200, walkerPreviewBody(it)) }
        camera()
        model.setFullscreen(true)

        open(mailed())

        assertEquals("the walker's route", route, eventually { shownRoute() }.summary.id)
        idle()
        assertEquals(listOf<Triple<String, String?, Int?>>(Triple(route, null, null)), api.previews.toList())
        assertTrue(model.ui.value.finder)
        assertEquals(FinderTab.PUBLIC, model.ui.value.finderTab)
        assertFalse(model.ui.value.fullscreen)
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)

        model.routes.finder.back()
        idle()
        assertEquals(LatLon(61.62, 8.28), (last() as? MapCommand.Show)?.view?.centre)
    }

    @Test
    fun `recreating the viewport frames the opened route and keeps the original return camera`() {
        camera()
        open(mailed())
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
        model.viewSettled(
            no.turlink.app.trips
                .SettledView(
                    no.turlink.app.trips
                        .Box(10.0, 60.0, 10.3, 60.3),
                    11.0,
                ),
        )
        model.mapOpened()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
        model.routes.finder.back()
        idle()
        assertEquals(LatLon(61.62, 8.28), (last() as? MapCommand.Show)?.view?.centre)
    }

    @Test
    fun `coming back to the map keeps the view beside an opened route, and a new window fits it again`() {
        val upright = IntSize(1080, 2400)
        model.mapOpened(upright)
        camera()
        open(mailed())
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)

        // The fit is done. The person moves the map, looks at Settings and comes back.
        model.viewSettled(
            no.turlink.app.trips
                .SettledView(
                    no.turlink.app.trips
                        .Box(10.0, 60.0, 10.3, 60.3),
                    11.0,
                ),
        )
        camera()
        model.mapOpened(upright)
        assertNull(last())

        model.mapOpened(IntSize(2400, 1080))
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
    }

    @Test
    fun `the first position does not take the map from the route a mail names, whichever comes first`() {
        val gate = holdWalks()
        open(mailed())
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))
        assertNull("the route is on its way", last())

        gate.complete(Unit)
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))
        assertNull(last())
    }

    @Test
    fun `while a walk is kept a mail's route is not opened, which is said, and the first position has the map`() {
        walkKept()
        open(mailed())

        assertFalse(model.ui.value.finder)
        assertTrue(api.previews.isEmpty())
        assertEquals(
            "map-note-link-route",
            model.ui.value.note
                ?.tag,
        )
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))
        assertEquals(LatLon(60.0, 10.0), (last() as? MapCommand.Follow)?.at)
    }

    @Test
    fun `a mail's route whose answer is lost says so in its place, and another try frames it`() {
        api.previewReply = { Reply(0) }
        open(mailed())
        eventually {
            model.routes.state.value.open
                ?.problem
                ?.takeIf { it == RouteProblem.NO_NETWORK }
        }
        assertTrue(model.ui.value.finder)
        assertNull(last())

        api.previewReply = { Reply(200, walkerPreviewBody(it)) }
        model.routes.finder.retry()
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
    }

    private val here = Position(LatLon(60.0, 10.0), 5.0, null)

    private fun lost() {
        api.previewReply = { Reply(0) }
        open(mailed())
        eventually {
            model.routes.state.value.open
                ?.problem
        }
        idle()
    }

    @Test
    fun `a mail's route whose answer is lost gives the first position the map, and another try takes it back`() {
        lost()
        model.onPosition(here)
        assertEquals("nothing else has the map", here.at, (last() as? MapCommand.Follow)?.at)

        api.previewReply = { Reply(200, walkerPreviewBody(it)) }
        model.routes.finder.retry()
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
        model.onPosition(here)
        assertNull(last())
    }

    @Test
    fun `a mail's route that comes at another try, before any position, keeps the map`() {
        lost()
        api.previewReply = { Reply(200, walkerPreviewBody(it)) }
        model.routes.finder.retry()
        eventually { shownRoute() }
        idle()
        assertEquals(framed, (last() as? MapCommand.Fit)?.target?.points)
        model.onPosition(here)
        assertNull(last())
    }

    @Test
    fun `a mail's route holds the first position back while it is on its way, and lets it go when it is closed`() {
        api.previewHold = CompletableDeferred()
        open(mailed())
        assertEquals(1, api.previews.size)
        model.onPosition(here)
        assertNull("the route may be here any moment", last())

        model.routes.finder.back()
        idle()
        assertNull(model.routes.state.value.open)
        model.onPosition(here)
        assertEquals(here.at, (last() as? MapCommand.Follow)?.at)
    }

    /** A cold start by the mail: nobody chose the whole of Norway, which Back returns to. */
    @Test
    fun `Back from a mail's route gives the first position the map it would have had`() {
        camera()
        open(mailed())
        eventually { shownRoute() }
        idle()
        model.onPosition(here)
        assertEquals("the route has the map", framed, (last() as? MapCommand.Fit)?.target?.points)

        model.routes.finder.back()
        idle()
        assertTrue(last() is MapCommand.Show)
        model.onPosition(here)
        assertEquals(here.at, (last() as? MapCommand.Follow)?.at)
        model.onPosition(here)
        assertNull("once", last())
    }

    @Test
    fun `Back from a mail's route leaves a map alone that the person has moved, or that a position had before`() {
        camera()
        open(mailed())
        eventually { shownRoute() }
        idle()
        last()
        model.gesture()
        model.routes.finder.back()
        idle()
        model.onPosition(here)
        assertNull("moved by hand", last())

        open(mailed())
        eventually { shownRoute() }
        idle()
        last()
        model.routes.finder.back()
        idle()
        assertTrue("back to where the person was", last() is MapCommand.Show)
        model.onPosition(here)
        assertNull(last())
    }

    /** A link without a view or a route opens beside the mail's route, which goes on loading. */
    @Test
    fun `a link that names neither a view nor a route leaves the map to the mail's route`() {
        listOf(ViewLink(), ViewLink(find = true)).forEach { newer ->
            val fresh = MapScreenModel(app).also { models += it }
            val held = CompletableDeferred<Unit>()
            api.previewHold = held
            fresh.openLink(mailed())
            idle()
            fresh.openLink(newer)
            idle()
            held.complete(Unit)
            eventually {
                fresh.routes.state.value.open
                    ?.preview
            }
            idle()
            assertEquals(framed, (last(fresh) as? MapCommand.Fit)?.target?.points)
            fresh.onPosition(here)
            assertNull("$newer", last(fresh))
        }
    }

    @Test
    fun `a mail's route that does not come leaves the map with the person who has it already`() {
        val ways =
            mapOf<String, (MapScreenModel) -> Unit>(
                "My position" to MapScreenModel::locate,
                "a pan" to MapScreenModel::gesture,
                "zoom" to { it.zoom(inwards = true) },
            )
        ways.forEach { (way, take) ->
            val fresh = MapScreenModel(app).also { models += it }
            val held = CompletableDeferred<Unit>()
            api.previewHold = held
            api.previewReply = { Reply(0) }
            fresh.openLink(mailed())
            idle()
            fresh.onPosition(here)
            take(fresh)
            fresh.gesture()
            last(fresh)
            held.complete(Unit)
            eventually {
                fresh.routes.state.value.open
                    ?.problem
            }
            idle()
            fresh.onPosition(here)
            assertNull(way, last(fresh))
        }
    }

    @Test
    fun `what a mail opened goes with the account that opened it, and stays for a guest who signs in`() {
        open(mailed())
        eventually { shownRoute() }
        model.sessionNow(member, mapCovered = false)
        model.setOwner(Owners.account(MARI.id))
        idle()
        assertEquals("signing in is no other person", route, shownRoute()?.summary?.id)

        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        model.setOwner(Owners.GUEST)
        idle()
        assertNull(model.routes.state.value.open)
    }

    @Test
    fun `a view link takes the place of a mail's route that is on its way`() {
        val gate = holdWalks()
        open(mailed())
        open(ViewLink(place))
        gate.complete(Unit)
        idle()
        assertEquals(moved, last())
        assertTrue(api.previews.isEmpty())
        assertFalse(model.ui.value.finder)
    }

    @Test
    fun `a link that opens the finder closes the review first, as a review closes the finder`() {
        runBlocking { stores.walks.putWalk(Walk("done", Owners.GUEST, startedAtMs = 5_000, running = false, endedAtMs = 6_000)) }
        model.openReview("done")
        eventually {
            model.browse.state.value.review
        }

        open(ViewLink(find = true))

        assertTrue(model.ui.value.finder)
        assertNull(model.browse.state.value.review)
    }

    @Test
    fun `the find word opens the finder`() {
        open(ViewLink(find = true))
        assertTrue(model.ui.value.finder)
        assertNull(last())
    }

    @Test
    fun `while a walk is kept the view opens and no finder does`() {
        walkKept()
        open(ViewLink(place.copy(route = route), find = true))

        assertEquals(moved, last())
        assertFalse(model.ui.value.finder)
        assertNull(model.routes.state.value.open)
        assertTrue(api.previews.isEmpty())
    }

    @Test
    fun `closing a preview immediately omits it from the shared view`() {
        camera()
        open(ViewLink(place.copy(route = route)))
        eventually {
            model.routes.state.value.open
                ?.preview
        }
        model.dismissFinder()
        idle()
        assertFalse(model.ui.value.finder)
        assertNull(ViewLink.read(model.viewLink(null)!!.substringAfter('#')).view?.route)
        open(ViewLink(place))
        assertFalse(model.ui.value.finder)
        assertNull(model.routes.state.value.open)
        assertEquals(moved, last())
    }

    @Test
    fun `a view without a route closes the preview that was open, and the map is not taken back`() {
        open(ViewLink(place.copy(route = route)))
        eventually {
            model.routes.state.value.open
                ?.preview
        }
        last()

        open(ViewLink(place))

        assertNull(model.routes.state.value.open)
        assertFalse(model.ui.value.finder)
        assertEquals(moved, last())
    }

    @Test
    fun `a link's walk is asked about by its name, and opens no finder for it`() {
        walkable()

        open(ViewLink(place.copy(route = route), walk = code, find = true))

        assertEquals(LinkWalkAsk("Tur x", "Ola Nordmann"), model.ui.value.linkAsk)
        assertFalse(model.ui.value.finder)
        assertTrue(api.previews.isEmpty())
        assertFalse("the code is in no state that is printed", "${model.ui.value}".contains(code))
        assertEquals(emptyList<CachedRoute>(), written)
    }

    @Test
    fun `Follow on the question goes on as Walk the same trip does`() {
        walkable()
        open(ViewLink(walk = code))

        model.followLinkWalk()

        assertNull(model.ui.value.linkAsk)
        assertTrue(model.ui.value.walkAsk)
        assertTrue("the box said what the location is for", model.ui.value.walkExplained)
        model.followShared()
        eventually { written.firstOrNull() }
        assertEquals(listOf("Tur x"), written.map { it.name })
        assertFalse(model.ui.value.walkExplained)
    }

    @Test
    fun `Not now forgets the walk, asks for no permission and says nothing`() {
        model.setOwner(Owners.GUEST)
        browse.sharedReply = { Reply(200, sharedTripBody("u1", access = "link")) }
        open(ViewLink(walk = code))

        model.dropLinkWalk()
        model.followLinkWalk()
        model.followShared()
        idle()

        assertEquals("only the read for the name", listOf(code), browse.sharedCodesAsked)
        assertNull(model.ui.value.permission)
        nothingFollowed()
    }

    @Test
    fun `a second link takes the question's place, also while its own name is being read`() {
        walkable()
        open(ViewLink(walk = code))
        val held = heldRead()

        open(ViewLink(walk = other))
        assertNull("the first question is gone at once", model.ui.value.linkAsk)
        model.followLinkWalk()
        assertFalse(model.ui.value.walkAsk)

        browse.holdSharedRead = null
        answer(held)
        assertEquals(
            "Tur y",
            model.ui.value.linkAsk
                ?.name,
        )
        model.followLinkWalk()
        model.followShared()
        eventually { written.firstOrNull() }
        idle()
        assertEquals(listOf("Tur y"), written.map { it.name })
    }

    @Test
    fun `a newer view link takes the question away`() {
        walkable()
        open(ViewLink(walk = code))

        open(ViewLink(place))

        assertNull(model.ui.value.linkAsk)
        nothingFollowed()
    }

    @Test
    fun `the person's own newer choice takes away the question and a name still being read`() {
        val choices =
            listOf<Pair<String, () -> Unit>>(
                "Stop" to { model.stopFollow() },
                "Stop in the notification" to { FollowHost.stoppedByPerson() },
                "Locate" to { model.locate() },
                "a hidden zone" to { model.startPlacing() },
                "another account" to {
                    model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
                    model.sessionNow(member, mapCovered = false)
                },
                "Remove everything" to {
                    model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = false)
                },
            )
        walkable()
        choices.forEach { (what, choose) ->
            model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
            model.cancelPlacing()
            idle()

            open(ViewLink(walk = code))
            assertEquals(
                what,
                "Tur x",
                model.ui.value.linkAsk
                    ?.name,
            )
            choose()
            idle()
            assertNull("$what: the question", model.ui.value.linkAsk)

            model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
            model.cancelPlacing()
            idle()
            val held = heldRead()
            open(ViewLink(walk = code))
            choose()
            idle()
            browse.holdSharedRead = null
            answer(held)
            assertNull("$what: the name still being read", model.ui.value.linkAsk)
        }
        assertEquals(emptyList<CachedRoute>(), written)
    }

    @Test
    fun `a walk that starts to be recorded takes the question away`() {
        walkable()
        open(ViewLink(walk = code))

        recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        idle()

        assertNull(model.ui.value.linkAsk)
    }

    @Test
    fun `a link to the walk that is followed already asks nothing`() {
        walkable()
        FollowHost.set(FollowState(model.browse.routeIdOf(code), "Tur x", line, OneWay(100.0)))
        eventually { model.following.value }

        open(ViewLink(walk = code))

        assertEquals("the server is not asked either", emptyList<String>(), browse.sharedCodesAsked)
        nothingFollowed()
    }

    @Test
    fun `a code that reads no trip to walk says so and asks nothing`() {
        model.setOwner(Owners.GUEST)
        listOf(Reply(404), Reply(0), Reply(200, serverAnswer("shared-link-empty"))).forEach { reply ->
            browse.sharedReply = { reply }

            open(ViewLink(walk = code))

            assertNull(model.ui.value.linkAsk)
            assertFalse(model.ui.value.walkAsk)
            assertEquals(
                "map-note-follow-failed",
                model.ui.value.note
                    ?.tag,
            )
        }
    }

    @Test
    fun `a link to a shared trip drops the walk an earlier link still waits to follow`() {
        walkable()
        val newer = SiteLink.Trip(other)

        // While the question is open, and after Follow with the permission still to come.
        for (answered in listOf(false, true)) {
            open(ViewLink(walk = code))
            if (answered) model.followLinkWalk()

            model.takeSiteLink(newer)
            model.followShared()
            idle()

            nothingFollowed()
        }

        // While the name is still being read.
        val held = heldRead()
        open(ViewLink(walk = code))
        model.takeSiteLink(newer)
        answer(held)

        nothingFollowed()
    }

    @Test
    fun `what a share says of itself is one short line that turns no writing around it`() {
        assertEquals("Tur til Galdhøpiggen", askedText("  Tur\ntil\u0009\u2028 Gald\u202Ehøpiggen\u2066 "))
        assertEquals("a".repeat(80) + "…", askedText("a".repeat(500)))
        // Cut between characters, never inside one that takes two.
        assertEquals("\uD83C\uDF32".repeat(80) + "…", askedText("\uD83C\uDF32".repeat(81)))
        assertNull(askedText("\u202E \n"))
        assertNull(askedText(null))
    }

    @Test
    fun `what a share says of itself is nothing when nothing of it can be seen, and stacks no marks`() {
        // Word joiner, soft hyphen, joiners, the Hangul fillers, the blank Braille cell, a variation selector, marks alone.
        val unseen = listOf("\u2060\u2060", "\u00AD", "\u200D \u200C", "\u3164", "\u115F\u1160\uFFA0", "\u2800", "\uFE0F", "\u0301\u034F")
        for (name in unseen) assertNull(name.map { Integer.toHexString(it.code) }.toString(), askedText(name))
        // Nor when what can be seen comes after all that is kept of a long one.
        assertNull(askedText("\u3164".repeat(100) + "x"))

        assertEquals("e" + "\u0301".repeat(4) + "x", askedText("e" + "\u0301".repeat(60) + "x"))
        // Something unseen between them does not start the run over.
        assertEquals(4, askedText("e" + "\u0301\u200D".repeat(20))!!.count { it == '\u0301' })
        // A keycap, and a family held together by joiners, stay whole.
        val emoji = "1\uFE0F\u20E3 \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(emoji, askedText(emoji))
    }

    /** A walk that the recorder itself records, as the service has it. */
    private fun recording() =
        runBlocking {
            val made = RecordingGraph.current()!!.newRecorder(feed, scope)
            RecordingHost.attach(made)
            made.start()
            feed.deliver(fixAt(0))
            made.idle()
            made
        }

    @Test
    fun `walk= is ignored while a walk is recorded or paused, and the view still opens`() {
        val walking = recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }

        open(ViewLink(place, walk = code))

        assertNull(model.ui.value.linkAsk)
        assertEquals(moved, last())

        runBlocking {
            walking.pause()
            walking.idle()
        }
        eventually { model.recorder.value.takeIf { it.phase == Phase.PAUSED } }
        open(ViewLink(walk = code))
        assertNull(model.ui.value.linkAsk)
        assertEquals(emptyList<String>(), browse.sharedCodesAsked)
    }

    @Test
    fun `the settings' map row saves what is pressed and takes it out of the link's layers`() {
        open(ViewLink(place.copy(satellite = true)))

        // What the row writes (`AppearanceRows`, through `update`): the map that is stored already, and then the link's.
        model.update { it.copy(layer = MapLayer.OUTDOOR) }
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)

        open(ViewLink(place.copy(satellite = true)))
        model.update { it.copy(theme = ThemeChoice.DARK) }
        assertEquals("another row leaves the link's map", MapLayer.SATELLITE, model.settings.value.layer)

        model.update { it.copy(layer = MapLayer.SATELLITE) }
        assertEquals(MapLayer.SATELLITE, settings.settings.value.layer)
        settings.update { it.copy(layer = MapLayer.OUTDOOR) }
        idle()
        assertEquals("nothing of the link lies over it any more", MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `a link is still the last move when the map opens while a route is followed`() {
        FollowHost.set(FollowState("f1", "Rute", line, OneWay(100.0)))
        val again = MapScreenModel(app).also { models += it }
        eventually { again.following.value }

        again.openLink(ViewLink(place))
        idle()
        again.mapOpened()

        // A cold Room open may outlast idle(). Wait for a command, but fail on the first wrong move.
        assertEquals(moved, eventually { last(again) })
        // The map was made anew before the move was done: it is told again, and nothing frames the route instead.
        again.mapOpened()
        assertEquals(moved, last(again))

        again.openLink(ViewLink(place.copy(route = route)))
        idle()
        again.mapOpened()
        eventually {
            again.routes.state.value.open
                ?.preview
        }
        idle()
        assertEquals(moved, last(again))
        assertNull(last(again))
    }

    /** What a follow needs before the service may start. */
    private fun locationAllowed() = shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

    /** The map in front with the location allowed, and a code that reads a trip named by the code itself. */
    private fun walkable() {
        locationAllowed()
        browse.sharedReply = { asked ->
            Reply(200, sharedTripBody("u1", access = "link").also { it.getJSONObject("trip").put("name", "Tur ${asked.last()}") })
        }
        model.setOwner(Owners.GUEST)
        idle()
    }

    /** The next read by code waits, as on a slow network, until this is completed. */
    private fun heldRead() = CompletableDeferred<Unit>().also { browse.holdSharedRead = it }

    private fun answer(held: CompletableDeferred<Unit>) {
        held.complete(Unit)
        idle()
        idle()
    }

    /** A link's walk the person says Follow to, as the screen then goes on with it where the permission is given. */
    private fun walking(link: ViewLink) {
        open(link)
        model.followLinkWalk()
        model.followShared()
        idle()
    }

    /** As [walking], with the read that the follow makes waiting. */
    private fun walkingHeld(link: ViewLink): CompletableDeferred<Unit> {
        open(link)
        model.followLinkWalk()
        val held = heldRead()
        model.followShared()
        idle()
        return held
    }

    private fun nothingFollowed() {
        assertEquals(emptyList<CachedRoute>(), written)
        assertNull("nothing is said of a walk that was dropped", model.ui.value.note)
        assertFalse(model.ui.value.walkAsk)
        assertNull(model.ui.value.linkAsk)
    }

    @Test
    fun `a walk recorded by the time a link's walk would start is not followed, and the server is not asked`() {
        walkable()
        open(ViewLink(walk = code))
        model.followLinkWalk()
        assertTrue(model.ui.value.walkAsk)

        recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        model.followShared()
        idle()

        assertEquals("only the read for the name", listOf(code), browse.sharedCodesAsked)
        nothingFollowed()
    }

    @Test
    fun `a link's walk that waits does not outlast a recording, and nothing is followed after it`() {
        walkable()
        open(ViewLink(walk = code))
        model.followLinkWalk()

        val walking = recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        runBlocking {
            walking.stop()
            walking.idle()
        }
        eventually { model.recorder.value.takeIf { it.phase == Phase.IDLE } }
        model.followShared()
        idle()

        assertEquals("only the read for the name", listOf(code), browse.sharedCodesAsked)
        nothingFollowed()
    }

    @Test
    fun `Record pressed while a link's code is read keeps the follow from being written`() {
        walkable()
        val held = walkingHeld(ViewLink(walk = code))

        recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }
        answer(held)

        nothingFollowed()
    }

    @Test
    fun `a newer link's walk is the one followed, however late the older code answers`() {
        walkable()
        val held = walkingHeld(ViewLink(walk = code))
        browse.holdSharedRead = null
        walking(ViewLink(walk = other))
        eventually { written.firstOrNull() }

        answer(held)

        assertEquals(listOf("Tur y"), written.map { it.name })
    }

    @Test
    fun `a newer link of a view drops a walk that is being read, and keeps the map`() {
        walkable()
        val held = walkingHeld(ViewLink(walk = code))

        open(ViewLink(place))
        answer(held)

        nothingFollowed()
        assertFalse(Locate.following(model.ui.value.locate))
    }

    @Test
    fun `a newer link drops a walk that waits for the permission`() {
        walkable()
        open(ViewLink(walk = code))
        model.followLinkWalk()

        open(ViewLink(place))
        assertFalse(model.ui.value.walkAsk)
        model.followShared()
        idle()

        assertEquals("only the read for the name", listOf(code), browse.sharedCodesAsked)
    }

    @Test
    fun `Remove everything and another account drop a link's walk`() {
        walkable()
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        open(ViewLink(walk = code))
        model.sessionNow(member, mapCovered = false)
        assertNull("another account", model.ui.value.linkAsk)

        model.setOwner(Owners.account(MARI.id))
        val held = walkingHeld(ViewLink(walk = code))
        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = false)
        answer(held)
        nothingFollowed()
    }

    @Test
    fun `a link's walk at a cold start waits for the account and is then followed`() {
        walkable()
        val again = MapScreenModel(app).also { models += it }
        again.openLink(ViewLink(walk = code))
        idle()
        assertEquals(
            "the question needs no account",
            "Tur x",
            again.ui.value.linkAsk
                ?.name,
        )
        val held = heldRead()
        again.followLinkWalk()
        again.followShared()
        idle()
        assertEquals("not followed before the account is known", listOf(code), browse.sharedCodesAsked)

        again.sessionNow(member, mapCovered = false)
        again.setOwner(Owners.account(MARI.id))
        idle()
        answer(held)

        eventually { written.firstOrNull() }
        idle()
        assertNull(again.ui.value.note)
    }

    @Test
    fun `Stop drops a link's walk that is being read, in the follow bar and in the notification`() {
        listOf<() -> Unit>({ model.stopFollow() }, { FollowHost.stoppedByPerson() }).forEach { stop ->
            walkable()
            browse.holdSharedRead = null
            val held = walkingHeld(ViewLink(walk = code))

            stop()
            idle()
            answer(held)

            nothingFollowed()
        }
    }

    @Test
    fun `Locate with the permission given drops a link's walk that is being read`() {
        walkable()
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))
        val held = walkingHeld(ViewLink(walk = code))

        // The screen asks no permission question for this one: it goes to the model at once.
        model.locate()
        answer(held)

        nothingFollowed()
    }

    @Test
    fun `a walk the device holds as running keeps a link's walk from being asked for`() {
        walkable()
        open(ViewLink(walk = code))
        model.followLinkWalk()
        // Kept in storage with no recorder to say so, as between a kill and the walk being taken up again.
        walkKept()

        model.followShared()
        idle()

        assertEquals("only the read for the name", listOf(code), browse.sharedCodesAsked)
        nothingFollowed()
    }

    @Test
    fun `a walk the device holds as running once the code is read keeps the follow from being written`() {
        walkable()
        val held = walkingHeld(ViewLink(walk = code))
        assertEquals("for the name, and to follow", listOf(code, code), browse.sharedCodesAsked)

        walkKept()
        answer(held)

        nothingFollowed()
    }

    @Test
    fun `the person's own Walk the same trip takes the place of a link's walk that is being read`() {
        walkable()
        val held = walkingHeld(ViewLink(walk = code))

        browse.holdSharedRead = null
        model.askWalkShared(other)
        model.followShared()
        eventually { written.firstOrNull() }
        answer(held)

        assertEquals(listOf("Tur y"), written.map { it.name })
    }

    @Test
    fun `Stop leaves the person's own Walk the same trip as it was`() {
        walkable()
        model.askWalkShared(code)

        model.stopFollow()
        FollowHost.stoppedByPerson()
        idle()

        assertTrue(model.ui.value.walkAsk)
    }

    @Test
    fun `the person's own Walk the same trip is not dropped by a link or by a walk that is recorded`() {
        walkable()
        model.askWalkShared(code)
        recording()
        eventually { model.recorder.value.takeIf { it.phase == Phase.RECORDING } }

        open(ViewLink(place))
        assertTrue(model.ui.value.walkAsk)
        model.followShared()

        eventually { written.firstOrNull() }
    }

    @Test
    fun `after Remove everything, being told the session again ends nothing of a newer link`() {
        model.sessionNow(member, mapCovered = false)
        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = false)
        idle()

        open(ViewLink(place.copy(satellite = true)))
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        idle()

        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
    }

    @Test
    fun `a link still waiting when Remove everything starts and ends is not applied after it`() {
        val release = holdWalks()
        model.openLink(ViewLink(place.copy(satellite = true, route = route)))
        idle()

        model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = false)
        idle()
        release.complete(Unit)
        idle()

        assertNull(last())
        assertFalse(model.ui.value.finder)
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `a link replaced before its view was shown gives the first position back`() {
        val release = holdWalks()
        model.openLink(ViewLink(place.copy(route = route)))
        idle()
        model.openLink(ViewLink(find = true))
        idle()
        release.complete(Unit)
        idle()

        val here = LatLon(60.0, 10.0)
        model.onPosition(Position(here, 5.0, null))

        assertEquals(here, (last() as? MapCommand.Follow)?.at)
    }

    @Test
    fun `a walk followed from a link that names a view does not take the map from it`() {
        walkable()
        open(ViewLink(place, walk = code))
        assertEquals(moved, last())

        model.followLinkWalk()
        model.followShared()
        eventually { written.firstOrNull() }
        idle()
        model.onPosition(Position(LatLon(60.0, 10.0), 5.0, null))

        assertNull("the walk is followed", model.ui.value.note)
        assertFalse(Locate.following(model.ui.value.locate))
        assertNull(last())
    }

    @Test
    fun `a walk followed from a link with no view follows the position, as Walk the same trip does`() {
        walkable()
        open(ViewLink(walk = code))

        model.followLinkWalk()
        model.followShared()

        eventually { model.ui.value.takeIf { Locate.following(it.locate) } }
    }

    @Test
    fun `a sign-in and a log out end a link's layers, also with the map in front`() {
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        open(ViewLink(place.copy(satellite = true)))

        model.sessionNow(member, mapCovered = false)
        idle()
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)

        // The map's screen tells of the owner too, and can be first.
        open(ViewLink(place.copy(satellite = true)))
        model.setOwner(Owners.GUEST)
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        idle()
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `the session becoming known at the start ends nothing of the link that started the app`() {
        open(ViewLink(place.copy(satellite = true)))

        model.sessionNow(member, mapCovered = false)
        idle()

        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
    }

    @Test
    fun `a new link drops one that is still waiting, which then never applies`() {
        val release = holdWalks()
        model.openLink(ViewLink(place.copy(route = route)))
        idle()

        model.openLink(ViewLink(LinkedView(11.0, 60.0, 10.0)))
        idle()
        release.complete(Unit)
        idle()

        assertEquals(MapCommand.Link(LinkPlace(LatLon(60.0, 10.0), 11.0, 0.0)), last())
        assertFalse(model.ui.value.finder)
        assertTrue(api.previews.isEmpty())
    }

    private fun camera() = model.cameraMoved(CameraInfo(LatLon(61.62, 8.28), 12.0, 10.0, bearing = 30.0, tilt = 40.0))

    @Test
    fun `Share this view names the place, the zoom, the bearing and the layers, flat, and nothing else`() {
        assertNull("no map yet", model.viewLink(null))
        camera()
        // The app's contour lines are off at first, and a link says so: the format's default shows them.
        val site = BuildConfig.API_BASE_URL.trimEnd('/').removeSuffix("/api")
        assertEquals("$site/kart#12/61.62/8.28/30&-contours", model.viewLink(null))

        settings.update { it.copy(layer = MapLayer.SATELLITE, paths = true, contours = true, peaks = false) }
        idle()
        assertTrue(model.viewLink(null)!!.endsWith("/kart#12/61.62/8.28/30&satellite&paths&-peaks"))
    }

    @Test
    fun `the place shared under a pane is the middle the map itself gives, also when it is tilted`() {
        camera()
        val shared = ViewLink.read(model.viewLink(LatLon(61.67, 8.31))!!.substringAfter('#')).view!!
        assertEquals(61.67, shared.lat, 1e-4)
        assertEquals(8.31, shared.lon, 1e-4)
    }

    @Test
    fun `the previewed route and then the followed route of the catalogue is in the link, and no trip ever`() {
        camera()

        fun link() = ViewLink.read(model.viewLink(null)!!.substringAfter('#'))

        FollowHost.set(FollowState("link-0123456789abcdef", "Delt tur", line, OneWay(100.0)))
        assertNull("a shared trip is followed by a code, which is never in a link", link().view?.route)
        assertNull(link().walk)

        val followed = "7d444840-9dc0-11d1-b245-5ffdce74fad2"
        FollowHost.set(FollowState("route-$followed#1", "Rute", line, OneWay(100.0), marked = MarkedRoute(followed, 1)))
        assertEquals(followed, link().view?.route)

        open(ViewLink(find = true))
        model.routes.preview(route)
        idle()
        assertEquals("what is previewed comes before what is followed", route, link().view?.route)
        model.setFinder(false)
        idle()
        assertEquals(followed, link().view?.route)
    }
}
