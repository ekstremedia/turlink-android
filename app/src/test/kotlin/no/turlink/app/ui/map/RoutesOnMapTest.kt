package no.turlink.app.ui.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.map.ScaleSteps
import no.turlink.app.map.ScreenPlace
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.HERE
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RouteAreas
import no.turlink.app.routes.RouteClient
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.THERE
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.searchBody
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

/** The camera for a route that is looked at, and what the finder is told of the map. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutesOnMapTest {
    private val api = FakeRoutesApi()
    private val moves = mutableListOf<MapCommand>()
    private var camera = CameraInfo(LatLon(60.1, 10.15), 11.0, 20.0)
    private val started get() = camera

    private fun test(block: suspend TestScope.(RoutesOnMap) -> Unit) =
        runTest {
            val routes =
                RoutesOnMap(
                    scope = backgroundScope,
                    client = RouteClient({ api }, "https://turlink.no") { false },
                    position = { null },
                    follow = { },
                    followed = { false },
                    words = { RouteWords(NumbersFormat.style("nb")) { id, _ -> "text $id" } },
                    camera = { camera },
                    move = { moves += it },
                    clock = { testScheduler.currentTime },
                )
            routes.opening()
            routes.finder.show(listing = true)
            runCurrent()
            block(routes)
        }

    private fun cards(routes: RoutesOnMap) =
        RouteCards(
            MutableStateFlow(MapUi()),
            routes,
            { RouteWords(NumbersFormat.style("nb")) { id, _ -> "text $id" } },
            review = { error("Unexpected review") },
            camera = { camera },
            restore = { moves += it },
        )

    @Test
    fun `the first card stays put and paging fits only the chosen section or local walk`() =
        test { routes ->
            val cards = cards(routes)
            val start = LonLatPoint(10.11, 60.11)
            val line = listOf(start, LonLatPoint(10.17, 60.17))
            val walk = FinderRow("local", "Walk", 0, 0, null, listOf(line), false, true, null)
            val sections = """[{"section":0,"shape":"line","length_m":400,"follow":true,"lines":[[[10.11,60.11],[10.12,60.12]]]},
                {"section":1,"shape":"line","length_m":300,"follow":true,"lines":[[[10.15,60.15],[10.16,60.16]]]}]"""
            api.previewReply =
                { Reply(200, previewBody(routeBody(it) { put("shape", "sections").put("sections", 2) }, sections = sections)) }
            cards.press(listOf(Trail.Walk(walk, 0.0, fromHeat = true), Trail.Public(PathHit("a", 0.0, part = 1))), start)
            runCurrent()
            assertTrue(moves.isEmpty())
            routes.movedElsewhere()
            cards.page(1)
            runCurrent()
            assertEquals(listOf(LatLon(60.15, 10.15), LatLon(60.16, 10.16)), (moves.single() as MapCommand.Fit).target.points)
            cards.page(0)
            runCurrent()
            assertEquals(line.map { LatLon(it.lat, it.lon) }, (moves.last() as MapCommand.Fit).target.points)
            cards.page(1)
            runCurrent()
            assertEquals(3, moves.size)
            assertTrue(moves.all { it is MapCommand.Fit && it.onlyIfOutside })
            assertEquals(1, api.previews.size)
        }

    @Test
    fun `a late page cannot move a map the person panned while the preview loaded`() =
        test { routes ->
            val cards = cards(routes)
            cards.press(listOf("a", "b").map { Trail.Public(PathHit(it, 0.0)) }, LonLatPoint(10.1, 60.1))
            runCurrent()
            val pending = CompletableDeferred<Unit>()
            api.previewHold = pending
            cards.page(1)
            runCurrent()
            routes.movedElsewhere()
            pending.complete(Unit)
            runCurrent()
            assertTrue(moves.isEmpty())
            cards.page(0)
            runCurrent()
            assertTrue(moves.single() is MapCommand.Fit)
        }

    private fun TestScope.look(routes: RoutesOnMap) {
        routes.finder.select(
            RoutePick.Listed(
                routes.state.value.rows!!
                    .single(),
            ),
        )
        runCurrent()
    }

    @Test
    fun `a place is centred above the panel without losing a closer zoom or heading`() =
        test { routes ->
            val place = LonLatPoint(10.0, 60.0)
            routes.locate(place)
            assertEquals(MapCommand.Link(LinkPlace(LatLon(60.0, 10.0), 16.0, 0.0)), moves.last())
            camera = camera.copy(zoom = 17.0, bearing = 80.0)
            routes.locate(place)
            assertEquals(MapCommand.Link(LinkPlace(LatLon(60.0, 10.0), 17.0, 80.0)), moves.last())
        }

    @Test
    fun `the finder waits for the ground over its panel before it asks`() =
        test { routes ->
            assertEquals(0, api.searches.size)
            routes.groundSeen(HERE)
            runCurrent()
            assertEquals(listOf(HERE), api.searches.map { it.box })
        }

    @Test
    fun `a route is framed once, and Back goes to where the map was without another search`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            val before = started
            look(routes)
            val fit = moves.single() as MapCommand.Fit
            assertEquals(listOf(LatLon(60.1, 10.1), LatLon(60.2, 10.2)), fit.target.points)
            // The map came to rest at the route.
            camera = camera.copy(zoom = 13.0)
            routes.groundSeen(THERE)
            advanceTimeBy(5_000)
            assertTrue(routes.finder.back())
            runCurrent()
            assertEquals(MapCommand.Show(before), moves.last())
            advanceTimeBy(5_000)
            assertEquals("the way back is not another area", 1, api.searches.size)
        }

    @Test
    fun `a map the person moved meanwhile stays where they put it`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            look(routes)
            routes.movedElsewhere()
            routes.finder.back()
            runCurrent()
            assertEquals(1, moves.size)
            // The next route begins anew.
            look(routes)
            routes.finder.back()
            runCurrent()
            assertTrue(moves.last() is MapCommand.Show)
        }

    @Test
    fun `closing the finder also restores the camera`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            look(routes)
            routes.finder.show(listing = false)
            runCurrent()
            assertEquals(MapCommand.Show(started), moves.last())
        }

    @Test
    fun `a pressed path that is no row is looked at by the name its tile has`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            routes.press(listOf(PathHit("x", 2.0, name = "Den_gamle_veien")))
            val pick =
                routes.state.value.open
                    ?.pick as RoutePick.Unlisted
            assertEquals("Den gamle veien", pick.title)
        }

    private val close = Box(10.14, 60.09, 10.16, 60.11)
    private val wider = Box(10.13, 60.08, 10.17, 60.12)
    private val widerStill = Box(10.11, 60.06, 10.19, 60.14)

    private fun TestScope.emptyArea(routes: RoutesOnMap) {
        api.searchReply = { Reply(200, searchBody(emptyList())) }
        routes.groundSeen(close)
        runCurrent()
        routes.finder.widen()
        camera = camera.copy(zoom = camera.zoom - 1)
        routes.groundSeen(wider)
    }

    @Test
    fun `one press keeps widening one level after each empty answer and stops at the first routes`() =
        test { routes ->
            emptyArea(routes)
            routes.finder.widen()
            advanceTimeBy(999)
            assertEquals(1, moves.size)
            assertEquals(1, api.searches.size)
            advanceTimeBy(2_000)
            assertEquals(listOf(10.0, 9.0), moves.map { (it as MapCommand.ZoomTo).zoom })
            assertEquals(listOf(close, wider), api.searches.map { it.box })
            api.searchReply = { Reply(200, searchBody(listOf(routeBody("a")))) }
            camera = camera.copy(zoom = 9.0)
            routes.groundSeen(widerStill)
            advanceTimeBy(5_000)
            assertEquals(listOf(close, wider, widerStill), api.searches.map { it.box })
            assertEquals(
                1,
                api.searches
                    .map { it.activities }
                    .distinct()
                    .size,
            )
            assertEquals(
                "a",
                routes.state.value.rows!!
                    .single()
                    .id,
            )
            assertEquals(2, moves.size)
        }

    @Test
    fun `a gesture before an empty answer stops widening`() =
        test { routes ->
            emptyArea(routes)
            routes.movedElsewhere()
            advanceTimeBy(5_000)
            assertEquals(1, moves.size)
        }

    @Test
    fun `changing the search between two widening steps stops the next one`() =
        test { routes ->
            emptyArea(routes)
            routes.finder.type("sti")
            advanceTimeBy(5_000)
            assertEquals("sti", api.searches.last().text)
            assertEquals(1, moves.size)
        }

    @Test
    fun `an error and even its successful empty retry end a widening search`() =
        test { routes ->
            emptyArea(routes)
            api.searchReply = { Reply(503) }
            advanceTimeBy(5_000)
            api.searchReply = { Reply(200, searchBody(emptyList())) }
            routes.finder.retry()
            advanceTimeBy(5_000)
            assertTrue(routes.state.value.canWiden)
            assertEquals(1, moves.size)
        }

    @Test
    fun `widening ends at the last allowed area or if the camera did not move`() =
        test { routes ->
            api.searchReply = { Reply(200, searchBody(emptyList())) }
            routes.groundSeen(HERE)
            runCurrent()
            routes.finder.widen()
            assertTrue(routes.state.value.widening)
            routes.groundSeen(HERE)
            advanceTimeBy(5_000)
            assertFalse(routes.state.value.widening)
            assertEquals(1, api.searches.size)
            routes.finder.widen()
            routes.groundSeen(Box(9.55, 59.7, 10.75, 60.5))
            advanceTimeBy(5_000)
            assertFalse(routes.state.value.widening)
            assertFalse(routes.state.value.canWiden)
            assertEquals(2, moves.size)
        }

    @Test
    fun `closing or leaving the list, a new activity and a path press cancel widening`() =
        test { routes ->
            emptyArea(routes)
            routes.finder.show(listing = false, retained = true)
            assertFalse(routes.state.value.widening)
            routes.finder.show(listing = true)
            advanceTimeBy(5_000)
            routes.finder.widen()
            assertTrue(routes.state.value.widening)
            routes.finder.toggle(RouteActivity.CYCLING)
            assertFalse(routes.state.value.widening)
            advanceTimeBy(5_000)
            routes.finder.widen()
            assertTrue(routes.state.value.widening)
            routes.press(listOf(PathHit("x", 1.0)))
            assertFalse(routes.state.value.widening)
            routes.finder.show(listing = false)
            assertFalse(routes.state.value.widening)
        }

    @Test
    fun `widen is only offered for local empty results whose doubled side fits within 150 km`() =
        test { routes ->
            api.searchReply = { Reply(200, searchBody(emptyList())) }
            routes.groundSeen(Box(10.0, 60.0, 10.3, 60.675))
            runCurrent()
            assertFalse(routes.state.value.canWiden)
            routes.finder.widen()
            assertTrue(moves.isEmpty())
            routes.groundSeen(HERE)
            advanceTimeBy(5_000)
            assertTrue(routes.state.value.canWiden)
            // A pan can make an old empty answer's button stale before the next answer comes.
            routes.groundSeen(Box(10.0, 60.0, 10.3, 60.8))
            routes.finder.widen()
            assertTrue(moves.isEmpty())
        }

    @Test
    fun `zooming out keeps the place above the sheet or beside the column in the same spot`() {
        val turned = camera.copy(bearing = 43.0)
        for (free in listOf(FreeMiddle(0.0, -200.0), FreeMiddle(180.0, 30.0))) {
            val at = ScreenPlace.at(turned.centre, turned.zoom, turned.bearing, free.dx, free.dy)
            val zoom = turned.zoom - 1
            val after = ScreenPlace.at(turned.zoomCentre(at, zoom), zoom, turned.bearing, free.dx, free.dy)
            assertEquals(at.lat, after.lat, 1e-9)
            assertEquals(at.lon, after.lon, 1e-9)
        }
    }

    @Test
    fun `zooming in goes to where the paths show, and never to where there are no tiles`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            camera = at(6.5)
            assertFalse(RoutesOnMap.near(camera))
            routes.zoomIn()
            val zoom = (moves.last() as MapCommand.ZoomTo).zoom
            assertTrue("$zoom", zoom in 7.0..8.0 && RoutesOnMap.near(camera.copy(zoom = zoom)))
        }

    @Test
    fun `zooming in to walkers' lines needs no tiles`() {
        api.mapReply = { Reply(404) }
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            assertEquals(null, routes.state.value.tiles)
            camera = at(6.5)
            routes.zoomIn()
            assertTrue(RoutesOnMap.near(camera.copy(zoom = (moves.last() as MapCommand.ZoomTo).zoom)))
        }
    }

    @Test
    fun `a route a link names without a view is framed, though it is the one another link's view has just looked at`() =
        test { routes ->
            val before = started
            routes.preview("a")
            runCurrent()
            assertTrue("a view's own camera stays", moves.isEmpty())
            routes.finder.back()
            routes.previewFramed("a")
            runCurrent()
            assertEquals(listOf(LatLon(60.1, 10.1), LatLon(60.2, 10.2)), (moves.single() as MapCommand.Fit).target.points)
            routes.finder.back()
            runCurrent()
            assertEquals(MapCommand.Show(before), moves.last())
        }

    @Test
    fun `the paths stay until the scale bar says 20 km`() {
        val far = RouteAreas.farZoom(60.0)
        for ((zoom, metres) in listOf(far + 0.01 to 10_000, far - 0.01 to 20_000)) {
            val camera = at(zoom)
            assertEquals(metres, ScaleSteps.choose(camera.metresPerPixel, 92f)?.metres)
            assertEquals("$metres m on the bar", metres < 20_000, RoutesOnMap.near(camera))
        }
    }

    @Test
    fun `a route the far tiles leave out has a dot from the search's markers`() =
        test { routes ->
            routes.groundSeen(HERE)
            runCurrent()
            val camera = at(8.0)
            // Three pixels of a tile of zoom 8 each way: under the four that the tiles of zoom 6 to 8 leave out.
            val side = 3 * camera.metresPerPixel / Geodesy.METRES_PER_DEGREE
            val found = routes.state.value
            val row =
                found.rows!!.single().let {
                    it.copy(summary = it.summary.copy(bounds = Box(10.0, 60.0, 10.0 + side, 60.0 + side), outing = false))
                }
            val paths = RoutePaths.of(found.copy(rows = listOf(row)), RoutesOnMap.near(camera), camera.metresPerPixel)
            assertEquals(listOf(row.id), paths.dots.map { it.id })
        }

    /** A camera at 60 degrees north, with the metres one dp of a map of 512 px tiles covers there. */
    private fun at(zoom: Double) = CameraInfo(LatLon(60.0, 10.0), zoom, EQUATOR_M * cos(Math.toRadians(60.0)) / (512 * 2.0.pow(zoom)))

    private companion object {
        const val EQUATOR_M = 2 * PI * 6_371_008.8
    }
}
