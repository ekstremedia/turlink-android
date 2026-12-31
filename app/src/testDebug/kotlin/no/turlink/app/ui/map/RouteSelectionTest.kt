package no.turlink.app.ui.map

import android.Manifest
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.Owners
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.HERE
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.THERE
import no.turlink.app.routes.linesBody
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.refusal
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.searchBody
import no.turlink.app.routes.walkerBody
import no.turlink.app.routes.walkerPreviewBody
import no.turlink.app.serverAnswer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.MemoryTripsCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Find routes, through the real pane and model with the camera's rests and the catalogue supplied by the test. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class RouteSelectionTest : WarningPanesHarness() {
    private val api = FakeRoutesApi()

    override fun routesApi() = api

    private val cache = MemoryTripsCache()

    override fun tripsCache() = cache

    private fun find() {
        screen()
        press("map-find")
        change { model.routes.groundSeen(HERE) }
        settle()
    }

    private fun move() = runBlocking { withTimeoutOrNull(150) { model.commands.first() } }

    @Test
    fun `widen moves the map one level and searches the newly visible ground once`() {
        val wider = Box(9.85, 59.9, 10.45, 60.3)
        api.searchReply = { query -> Reply(200, searchBody(if (query.box == HERE) emptyList() else listOf(routeBody("a")))) }
        find()
        press("route-widen")
        val zoom = move() as? MapCommand.ZoomTo
        assertEquals(13.0, zoom?.zoom)
        assertTrue(zoom!!.aboutVisible)
        assertEquals(listOf(HERE), api.searches.map { it.box })
        change { model.routes.groundSeen(wider) }
        settle()
        assertEquals(listOf(HERE, wider), api.searches.map { it.box })
        here("route-row-a")
        gone("route-widen")
    }

    @Test
    fun `closing a listed route keeps the line and its name below the weather until cleared`() {
        weatherServed()
        find()
        rest()
        press("route-row-a")
        settle()
        val line =
            model.routes.state.value.open!!
                .lines
        assertTrue(line.isNotEmpty())
        assertTrue(move() is MapCommand.Fit)
        press("map-finder-close")
        gone("map-finder")
        here("route-selected-open", "route-selected-clear", "map-weather")
        val weather = bounds("map-weather")
        val route = bounds("route-selected-open")
        assertEquals(weather.left, route.left)
        assertTrue(route.top >= weather.bottom + 7.dp)
        assertTrue(route.width >= 48.dp)
        assertTrue(bounds("route-selected-clear").width >= 48.dp)
        compose.onNodeWithTag("route-selected-open").assertTextEquals("Rute a")
        compose.onNodeWithTag("route-selected-clear").assertContentDescriptionEquals("Fjern valgt rute")
        change { model.routes.groundSeen(THERE) }
        settle()
        val selected = RoutePaths.of(model.routes.state.value, near = true, metresPerDp = 5.0, selectedOnly = true)
        assertEquals(line, selected.chosen)
        assertTrue(selected.dots.isEmpty() && !selected.near)
        assertNull(selected.tiles)
        press("map-credits-button")
        here("map-credits-routes")
        press("map-credits-ok")
        press("route-selected-open")
        here("route-preview-title")
        gone("route-selected-open")
        assertEquals(1, api.previews.size)
        assertEquals(1, api.searches.size)
        assertNull(move())
        press("map-finder-close")
        press("route-selected-clear")
        gone("route-selected-open", "route-selected-clear", "map-finder")
        assertNull(model.routes.state.value.open)
        assertNull(move())
    }

    private fun says(text: String) =
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `with the national catalogue closed and no walker's route there the list says so and can be asked again`() {
        api.searchReply = { refusal(503, "api.error.catalogue_unavailable") }
        find()
        drawn("route-line-state").assertTextEquals("Rutene er ikke tilgjengelige akkurat nå.")
        press("route-retry")
        settle()
        assertEquals(2, api.searches.size)
    }

    /** The server's own answers. The revision "0" of the search is that of a closed national catalogue, and no word of an outage. */
    @Test
    fun `a walker's route is found and opened in its own version with the national catalogue closed, and names the walker`() {
        val id = "20000000-0000-4000-8000-000000000002"
        api.searchReply = { Reply(200, serverAnswer("walker-search")) }
        api.previewReply = { Reply(200, serverAnswer("walker-preview")) }
        find()
        drawn("route-area").assertTextEquals("1 rute i dette området")
        drawn("route-source-$id").assertTextEquals("Fra turgåere")
        gone("route-line-state", "route-retry", "route-credit")
        assertFalse(says("Turrutebasen"))

        press("route-row-$id")
        settle()
        assertEquals(listOf<Triple<String, String?, Int?>>(Triple(id, "17", null)), api.previews.toList())
        drawn("route-preview-title").assertTextEquals("Granlia")
        drawn("route-author").assertTextEquals("author_api, turgåer")
        assertFalse(says("Turrutebasen"))
        press("map-finder-close")
        press("map-credits-button")
        drawn("map-credits-walker").assertTextEquals("author_api, turgåer (CC BY 4.0)")
        assertFalse(says("Turrutebasen"))
    }

    @Test
    fun `a walker's route that stands alone is credited to the walker, and not to the catalogue its list was of`() {
        api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w"), routeBody("a")))) }
        api.previewReply = { Reply(200, walkerPreviewBody(it)) }
        find()
        press("route-row-w")
        settle()
        press("map-finder-close")
        here("route-selected-open")
        press("map-credits-button")
        here("map-credits-walker")
        gone("map-credits-routes")
    }

    private fun badgeWithWarning(forecast: Boolean) {
        warningsServed()
        if (forecast) weatherServed()
        screen()
        rest()
        idle(1000)
        val before = bounds("map-weather")
        if (!forecast) assertEquals(44.dp, before.width)
        press("map-find")
        change { model.routes.groundSeen(HERE) }
        settle()
        press("route-row-a")
        settle()
        press("map-finder-close")
        settle()

        val chip = bounds("map-weather")
        val name = bounds("route-selected-open")
        assertEquals(before.width, chip.width)
        assertEquals(before.height, chip.height)
        assertEquals(chip.left, name.left)
        assertTrue(name.top >= chip.bottom + 7.dp)
        assertTrue(bounds("route-selected-clear").height >= 48.dp)
        if (forecast) {
            press("map-weather")
            settle()
            idle(1000)
            here("map-weather-box")
            gone("route-selected-open", "route-selected-clear")
        }
    }

    @Test
    fun `a warning sign keeps its size above the name when there is no forecast`() = badgeWithWarning(false)

    @Test
    fun `a forecast with warnings keeps its normal width and opening it hides the selected name`() = badgeWithWarning(true)

    @Test
    fun `the single line badge keeps the unbroken name for accessibility`() {
        api.previewReply = { Reply(200, previewBody(routeBody(it) { put("name", "Juvvasshytta-Styggebrean") })) }
        find()
        press("route-row-a")
        settle()
        press("map-finder-close")
        gone("map-weather")
        compose.onNodeWithTag("route-selected-open").assertTextEquals("Juvvasshytta-Styggebrean")
        assertTrue(bounds("route-selected-clear").height >= 48.dp)
    }

    /** Where each line begins is all that keeps them apart on the device. */
    @Test
    fun `a route that branches is kept to be followed as its lines, without a length`() {
        val lines =
            listOf(
                listOf(LonLatPoint(10.15, 60.15), LonLatPoint(10.12, 60.12), LonLatPoint(10.1, 60.1)),
                listOf(LonLatPoint(10.15, 60.15), LonLatPoint(10.2, 60.2)),
                listOf(LonLatPoint(10.1, 60.2), LonLatPoint(10.15, 60.15)),
            )
        api.previewReply =
            { Reply(200, previewBody(routeBody(it) { put("shape", "network").put("follow", false).put("follow_lines", true) })) }
        api.geometryReply = { Reply(200, linesBody(it, lines)) }
        // Nothing is followed without the position.
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        find()
        press("route-row-a")
        settle()
        compose.onNodeWithTag("route-follow").assertExists()
        change { model.routes.finder.follow() }
        settle()
        val kept = runBlocking { cache.followed(Owners.GUEST) }!!
        assertEquals(lines.flatten(), kept.track.lon.zip(kept.track.lat, ::LonLatPoint))
        assertEquals(listOf(0, 3, 5), kept.track.starts)
        assertTrue(kept.marked!!.ways)
        assertNull(kept.distanceM)
    }

    @Test
    fun `an unavailable preview leaves no selection when dismissed`() {
        api.previewReply = { Reply(404) }
        find()
        press("route-row-a")
        settle()
        here("route-preview-state")
        press("map-finder-close")
        gone("map-finder", "route-selected-open", "route-selected-clear")
        assertNull(model.routes.state.value.open)
    }

    @Test
    fun `a route picked on the map reopens from Find routes and Back still returns to the list`() {
        find()
        change { model.routes.press(listOf(PathHit("b", 1.0, name = "Rute b"))) }
        settle()
        press("map-finder-close")
        compose.onNodeWithTag("route-selected-open").assertTextEquals("Rute b")
        press("map-find")
        compose.onNodeWithTag("route-preview-title").assertTextEquals("Rute b")
        press("route-back")
        here("route-row-a")
        // Sooner than this the finder takes it for the second half of a double press on Back.
        compose.mainClock.advanceTimeBy(400)
        press("map-finder-close")
        gone("map-finder", "route-selected-open")
        assertEquals(1, api.previews.size)
    }
}
