package no.turlink.app.ui.map

import android.Manifest
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.Owners
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.HERE
import no.turlink.app.routes.PathHit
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
    fun `placing a hidden zone cannot search around the person or reveal a selection under the crosshair`() {
        find()
        val searches = api.searches.size
        change { model.startPlacing() }
        change { model.routes.groundSeen(THERE) }
        settle()
        assertFalse(model.ui.value.finder)
        assertEquals(searches, api.searches.size)
        gone("route-preview", "map-finder", "route-card")
    }

    @Test
    fun `holding the finder handle leaves the background on both sides of the line unchanged`() {
        // Foundation draws its pressed state in Compose. Android's native ripple can be invisible to Robolectric.
        var level = FinderLevel.HALF
        compose.setContent {
            FinderPane(
                tab = FinderTab.PUBLIC,
                sharedTrips = 0,
                height = 320.dp,
                onTab = {},
                onClose = {},
                level = level,
                resize = { level = it },
                public = {},
                mine = {},
            )
        }
        val handle = drawn("route-handle").assertHeightIsAtLeast(48.dp)
        val before = handle.captureToImage().toPixelMap()
        handle.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(350)
        val held = handle.captureToImage().toPixelMap()
        handle.performTouchInput { up() }
        compose.waitForIdle()

        val y = before.height / 2
        for (x in listOf(before.width / 4, 3 * before.width / 4)) {
            assertEquals(before[x, y], held[x, y])
        }
        assertEquals(FinderLevel.FULL, level)
    }

    @Test
    fun `the phone list changes height, keeps a favourite tab and returns from it without sending a search`() {
        find()
        press("route-handle")
        assertEquals(FinderLevel.FULL, model.ui.value.finderLevel)
        press("route-tab-favourites")
        val searches = api.searches.size
        change { model.finderLevel(FinderLevel.SMALL) }
        here("route-handle", "map-finder-close")
        gone("route-tabs")
        change { model.routes.groundSeen(THERE) }
        press("route-handle")
        press("map-finder-close")
        press("map-find")
        settle()
        assertEquals(FinderTab.FAVOURITES, model.ui.value.finderTab)
        assertEquals(FinderLevel.HALF, model.ui.value.finderLevel)
        assertEquals(searches, api.searches.size)
        here("map-finder-search")
        gone("route-search")
    }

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
    fun `closing a listed route clears the choice and returns the map to the original view`() {
        weatherServed()
        find()
        rest()
        press("route-row-a")
        settle()
        assertTrue(move() is MapCommand.Fit)
        press("map-finder-close")
        settle()
        gone("map-finder", "route-preview", "route-card")
        assertNull(model.routes.state.value.open)
        assertTrue(move() is MapCommand.Show)
        change { model.routes.groundSeen(THERE) }
        settle()
        assertEquals(1, api.searches.size)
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
        drawn("route-area").assertTextEquals("Søk i 1 rute")
        drawn("route-source-$id").assertTextEquals("Fra turgåere")
        gone("route-line-state", "route-retry", "route-credit")
        assertFalse(says("Turrutebasen"))

        press("route-row-$id")
        settle()
        assertEquals(listOf<Triple<String, String?, Int?>>(Triple(id, "17", null)), api.previews.toList())
        drawn("route-preview-title").assertTextEquals("Granlia")
        drawn("route-author").assertTextEquals("author_api, turgåer")
        assertFalse(says("Turrutebasen"))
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
        gone("route-preview", "route-card")
        press("map-credits-button")
        gone("map-credits-walker")
    }

    private fun tap(vararg ids: String) {
        change {
            model.cards.press(ids.map { Trail.Public(PathHit(it, 1.0, name = "Rute $it")) }, LonLatPoint(10.0, 60.0))
        }
        settle()
    }

    @Test
    fun `an unanswered card has the tile name and does not move the camera or ask for a list`() {
        weatherServed()
        warningsServed()
        val request = CompletableDeferred<Unit>()
        api.previewHold = request
        screen()
        rest()
        val before = bounds("map-weather")
        tap("a", "b")
        here("route-card")
        assertTrue(says("Rute a"))
        assertTrue(bounds("map-finder-close").height >= 48.dp)
        assertTrue(bounds("route-card").top > before.bottom)
        assertNull(move())
        assertTrue(api.searches.isEmpty())
        press("map-finder-close")
        request.complete(Unit)
        settle()
        gone("route-card", "route-preview")
        assertNull(model.routes.state.value.card)
        assertNull(model.routes.state.value.open)
    }

    @Test
    fun `the first card stays put and arrows fit a page without losing the cached previews`() {
        screen()
        rest()
        tap("a", "b")
        here("route-pages", "route-previous", "route-next")
        assertNull(move())
        press("route-next")
        settle()
        assertTrue(says("Rute b"))
        assertTrue(move() is MapCommand.Fit)
        press("route-pages")
        here("route-pick")
        press("route-choice-0")
        settle()
        assertTrue(says("Rute a"))
        assertNull(move())
        // The centre of a narrow card can be inside the page-count button. Its title is always an open action.
        touch("route-preview-title")
        settle()
        here("route-preview")
        assertTrue(move() is MapCommand.Fit)
        press("route-handle")
        assertTrue(model.ui.value.routesView.full)
        back()
        assertFalse(model.ui.value.routesView.full)
        here("route-preview")
        back()
        settle()
        assertTrue(move() is MapCommand.Show)
        here("route-card")
        back()
        gone("route-card", "map-finder")
        assertEquals(listOf("a", "b"), api.previews.map { it.first })
        assertTrue(api.searches.isEmpty())
    }

    @Test
    fun `one single route opens without a card and the cross clears everything`() {
        screen()
        rest()
        tap("a")
        gone("route-card")
        here("route-preview")
        press("map-finder-close")
        gone("route-card", "route-preview", "map-finder")
        assertNull(model.routes.state.value.open)
        assertNull(model.routes.state.value.card)
    }

    @Test
    fun `a second press opens the same line and empty ground clears it`() {
        screen()
        rest()
        tap("a", "b")
        tap("a")
        here("route-preview")
        tap()
        gone("route-preview", "route-card")
        assertNull(model.routes.state.value.open)
        assertEquals(1, api.previews.size)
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
        gone("map-finder", "route-preview", "route-card")
        assertNull(model.routes.state.value.open)
    }

    @Test
    fun `Find routes always opens the list even from a card`() {
        screen()
        rest()
        tap("a", "b")
        press("map-find")
        change { model.routes.groundSeen(HERE) }
        settle()
        here("route-row-a")
        gone("route-preview", "route-card")
        press("route-row-a")
        settle()
        press("route-back")
        settle()
        here("route-row-a")
        back()
        gone("map-finder", "route-card")
    }
}
