package no.turlink.app.ui.map

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import no.turlink.app.follow.FollowAsk
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.OneWay
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.trips.Guide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The bar of a followed route (R27) in the real panes: the route and one's own walk are a half each, one sheet at a time says more of
 * either, and the map has the rest of a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "nb-w400dp-h800dp")
class FollowPairTest : MapPaneHarness() {
    private val asked = mutableListOf<FollowAsk>()
    private val hearing = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun hear() {
        hearing.launch { FollowHost.asks.collect { asked += it } }
    }

    @After
    fun deaf() = hearing.cancel()

    private fun goal(leftM: Double) = Guide.ToGoal(leftM, 1000.0, 61.62, 8.29, forwards = true, reached = false)

    private val expands = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
    private val collapses = SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)

    @Test
    fun `the route's half has its name and how it stands with it, and Record trip is the other half until there is a walk`() {
        following = walking(name = "Kyststien")
        screen()
        here("map-pair", "map-pair-route", "map-record")
        gone("map-pair-walk", "map-dock", "map-controller")
        drawn("map-follow-state").assertTextEquals("På ruten")
        compose.onNodeWithTag("map-pair-route").assertTextContains("Kyststien").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("map-record").assertHeightIsAtLeast(48.dp)
        press("map-record")
        assertEquals(1, records)

        change { following = walking(offRoute = true, name = "Kyststien") }
        drawn("map-follow-state").assertTextEquals("85\u00a0m til ruten")
        change { state = recording() }
        drawn("map-follow-state").assertTextEquals("85\u00a0m fra ruten")
        here("map-pair-walk", "map-pair-numbers")
        gone("map-record", "map-controller")
    }

    @Test
    fun `Record trip has the walk's place, so the route's half stands still when the walk begins`() {
        following = walking(name = "Kyststien")
        screen()

        val bar = bounds("map-pair")
        val record = bounds("map-record")
        val route = bounds("map-pair-route")
        assertEquals("its room to the edge", 16f, (bar.right - record.right).value, 1f)
        assertEquals("the route's half ends where the button's room begins", 8f, (record.left - route.right).value, 1f)

        change { state = recording() }
        assertEquals("the route's half", route, bounds("map-pair-route"))
        assertEquals("the walk's half begins where the route's ends", route.right.value, bounds("map-pair-walk").left.value, 0.5f)
    }

    /** Aligned in the middle, the half with one line would stand lower than the one whose value takes two. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "nb-w320dp-h700dp")
    fun `both halves begin at the same height, also where the value of one takes two lines`() {
        fontScale = 2f
        state = recording()
        following = walking(name = "Kyststien")
        screen()

        val route = bounds("map-follow-state")
        val walk = bounds("map-pair-numbers")
        assertTrue(
            "one of them takes a line more: $route $walk",
            (route.bottom - route.top - (walk.bottom - walk.top)).value.let(::abs) > 8f,
        )
        assertEquals(route.top.value, walk.top.value, 1f)
    }

    @Test
    fun `with a goal the distance to it stands under På ruten, and off the route how far away that is`() {
        following = walking(goal = goal(500.0))
        screen()
        drawn("map-follow-state").assertTextEquals("500\u00a0m til målet")
        compose.onNodeWithTag("map-pair-route").assertTextContains("På ruten")
        change { following = walking(goal = goal(500.0), offRoute = true) }
        drawn("map-follow-state").assertTextEquals("85\u00a0m til ruten")
        compose.onNodeWithTag("map-pair-route").assertTextContains("Rute")
    }

    @Test
    fun `with no position the bar says so and no old distance`() {
        following = walking(offRoute = true).copy(lost = true)
        screen()
        drawn("map-follow-state").assertTextEquals("Ingen posisjon nå")
        change { following = walking().copy(seen = null) }
        drawn("map-follow-state").assertTextEquals("Venter på GPS")
    }

    @Test
    fun `a press opens a half's sheet, the other half's takes its place, and the same press or Back closes it`() {
        state = recording()
        following = walking()
        screen()
        compose.onNodeWithTag("map-pair-route").assert(expands)
        press("map-pair-route")
        here("map-route-sheet", "map-pair")
        gone("map-walk-sheet")
        compose.onNodeWithTag("map-pair-route").assert(collapses)
        press("map-pair-walk")
        here("map-walk-sheet")
        gone("map-route-sheet")
        press("map-pair-walk")
        gone("map-walk-sheet")
        press("map-pair-route")
        back()
        gone("map-route-sheet")
        here("map-pair")
    }

    @Test
    fun `a tap on the handle hides only the sheet and the route keeps its goal and alerts`() {
        state = recording()
        following = walking(goal = goal(500.0), tell = true)
        screen()
        press("map-pair-route")
        compose
            .onNodeWithTag("map-sheet-minimize")
            .assertContentDescriptionEquals("Minimer panelet")
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
        press("map-sheet-minimize")
        gone("map-route-sheet", "map-sheet-minimize")
        here("map-pair-route", "map-pair-walk")
        press("map-pair-route")
        here("map-goal-clear")
        drawn("map-follow-tell").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "På"))
        assertTrue(asked.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `pressing the handle highlights only the line and leaves the surrounding sheet unchanged`() {
        following = walking()
        screen()
        press("map-pair-route")
        val handle = drawn("map-sheet-minimize")
        val before = handle.captureToImage().toPixelMap()
        handle.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(350)
        val held = handle.captureToImage().toPixelMap()
        handle.performTouchInput { up() }

        val x = before.width / 2
        val y = before.height / 2
        assertEquals(before[x / 2, y], held[x / 2, y])
        assertEquals(before[x, y / 2], held[x, y / 2])
        assertNotEquals(before[x, y], held[x, y])
    }

    @Test
    fun `only a downward pull on the handle minimizes an active walk`() {
        state = recording()
        following = walking()
        screen()
        press("map-pair-walk")
        val handle = compose.onNodeWithTag("map-sheet-minimize")
        handle.performTouchInput { swipe(center, center.copy(y = centerY - height)) }
        here("map-walk-sheet")
        handle.performTouchInput { swipe(center, bottomCenter) }
        here("map-walk-sheet")
        handle.performTouchInput { swipe(center, center.copy(y = centerY + height)) }
        gone("map-walk-sheet", "map-sheet-minimize")
        here("map-pair-route", "map-pair-walk")
        press("map-pair-walk")
        here("map-pause", "map-finish")
        drawn("map-status").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Tar opp"))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the sheet stands on the bar, and the tools and the menu's button are over it`() {
        state = recording()
        following = walking()
        screen()
        for (half in listOf("route", "walk")) {
            press("map-pair-$half")
            val sheet = bounds("map-$half-sheet")
            assertEquals("no gap to the bar", bounds("map-pair").top.value, sheet.bottom.value, 1.5f)
            assertEquals("edge to edge", 400f, sheet.right.value - sheet.left.value, 1f)
            assertTrue("$sheet", bounds("map-layers").bottom <= sheet.top)
            assertTrue("$sheet", bounds("map-menu").bottom <= bounds("map-tools").top)
        }
    }

    @Test
    fun `an end is a goal, the same press takes it away, and they can ask to be told`() {
        following = walking()
        screen()
        press("map-pair-route")
        compose.onNodeWithTag("map-goal-start").assertTextContains("500\u00a0m").assertHeightIsAtLeast(48.dp)
        gone("map-goal-clear")
        press("map-goal-end")
        change { following = walking().let { it.copy(aim = it.aim.copy(goal = Guide.Goal.End, tell = true), toGoal = goal(500.0)) } }
        compose.onNodeWithTag("map-goal-end").assertIsSelected()
        press("map-goal-end")
        press("map-goal-clear")
        press("map-follow-tell")
        assertEquals(
            listOf(FollowAsk.Aim(Guide.Goal.End), FollowAsk.Aim(null), FollowAsk.Aim(null), FollowAsk.Tell(false)),
            asked,
        )
    }

    /** Where the words and the button do not fit on one line, it stood at the left of the second one. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "nb-w320dp-h800dp")
    fun `the button that takes the goal away is at the right end, also under the words`() {
        fontScale = 1.5f
        following = walking().let { it.copy(aim = it.aim.copy(goal = Guide.Goal.End), toGoal = goal(500.0)) }
        screen()
        press("map-pair-route")

        assertTrue("on a line of its own", bounds("map-goal-clear").top >= bounds("map-goal-line").bottom)
        assertEquals(bounds("map-follow-stop").right.value, bounds("map-goal-clear").right.value, 16f)
    }

    @Test
    fun `the two ends of a round trip are one place, and both ways are to the start`() {
        following = walking().copy(way = OneWay(1000.0, closed = true))
        screen()
        press("map-pair-route")
        listOf("map-goal-start", "map-goal-end").forEach { compose.onNodeWithTag(it).assertTextContains("Til start") }
    }

    /** Nothing says where such a route begins, ends or goes, and so nothing here does (R27). */
    @Test
    fun `a route that branches has its name, Tell me, the whole route and Stop, and no ends and no goal`() {
        following = walking(tell = true).let { it.copy(way = null, seen = it.seen!!.copy(along = null)) }
        screen()
        press("map-pair-route")
        here("map-follow-name", "map-follow-about", "map-follow-tell", "map-follow-whole", "map-follow-stop")
        gone("map-goal-start", "map-goal-end", "map-goal-line", "map-goal-clear")
        press("map-follow-tell")
        assertEquals(listOf(FollowAsk.Tell(false)), asked)
    }

    @Test
    fun `Show the whole route closes the sheet, and About is there only where there is something to look at`() {
        following = walking()
        screen()
        press("map-pair-route")
        here("map-follow-about", "map-follow-stop")
        press("map-follow-whole")
        gone("map-route-sheet")

        change { following = walking().copy(link = true) }
        press("map-pair-route")
        gone("map-follow-about")
        change {
            following = walking()
            state = recording()
        }
        here("map-route-sheet")
        gone("map-follow-about")
    }

    @Test
    fun `the walk's sheet has its numbers and its buttons, and nothing of the route`() {
        state = recording(Phase.PAUSED)
        following = walking()
        screen()
        press("map-pair-walk")
        here("map-status", "map-time", "map-distance", "map-ascent", "map-height-now", "map-pause", "map-finish")
        gone("map-live-share", "map-live-stop", "map-follow-stop")
        compose
            .onNodeWithTag("map-finish")
            .performScrollTo()
            .assertHasClickAction()
            .performClick()
        compose.waitForIdle()
        assertTrue(model.ui.value.finish)
    }

    @Test
    fun `a sheet goes with what it is of`() {
        state = recording()
        following = walking()
        screen()
        press("map-pair-walk")
        change { state = RecorderState() }
        gone("map-walk-sheet")
        assertNull(model.ui.value.pair)
        press("map-pair-route")
        change { following = null }
        gone("map-route-sheet", "map-pair")
        assertNull(model.ui.value.pair)
        here("map-dock", "map-brand")
    }

    @Test
    fun `on a phone the header is away while a route is followed, and what it had is in the menu and the layers panel`() {
        following = walking()
        screen()
        gone("map-brand", "map-fit", "map-view-share")
        here("map-menu", "map-locate", "map-layers")
        press("map-menu")
        here("map-menu-dialog", "map-find")
        press("map-find")
        assertTrue(model.ui.value.finder)
        change { model.setFinder(false) }
        change { model.setLayers(true) }
        compose.onNodeWithTag("map-view-share").performScrollTo()
        here("map-view-share")
        change { model.setLayers(false) }

        change { state = recording() }
        press("map-menu")
        gone("map-find")
        change { model.setMenu(false) }
        change {
            state = RecorderState()
            following = null
        }
        here("map-brand")
    }

    @Test
    @Config(qualifiers = "nb-w1000dp-h700dp")
    fun `on a wide screen the header stays, the bar is in it, and a sheet is a card under it`() {
        state = recording()
        following = walking()
        screen()
        here("map-brand", "map-pair")
        for (half in listOf("route", "walk")) {
            press("map-pair-$half")
            gone("map-sheet-minimize")
            val card = bounds("map-$half-sheet")
            assertEquals(372f, card.right.value - card.left.value, 1f)
            assertTrue("$card", card.top >= bounds("map-pair").bottom)
            assertTrue("$card", card.bottom <= 700.dp)
        }
    }

    @Test
    @Config(qualifiers = "nb-w850dp-h360dp")
    fun `on its side a phone still shows both halves, and a sheet scrolls in the room there is`() = roomFor()

    @Test
    @Config(qualifiers = "nb-w850dp-h360dp")
    fun `on its side a phone has the sheet at the left, so that the person in the middle of the map is seen`() {
        following = walking()
        screen()
        press("map-pair-route")
        gone("map-sheet-minimize")
        assertTrue("${bounds("map-route-sheet")}", bounds("map-route-sheet").right < 400.dp)
    }

    @Test
    @Config(qualifiers = "es-w360dp-h740dp")
    fun `with very large text everything in the sheets can be reached`() {
        fontScale = 2f
        roomFor()
        here("map-sheet-minimize")
    }

    private fun roomFor() {
        state = recording()
        following = walking(offRoute = true, name = "En rute med et navn som er langt for en liten telefon")
        screen()
        here("map-pair-route", "map-pair-walk", "map-pair-numbers", "map-follow-state")
        press("map-pair-route")
        for (tag in listOf("map-goal-start", "map-follow-tell", "map-follow-whole", "map-follow-stop")) {
            compose.onNodeWithTag(tag).performScrollTo()
            here(tag)
        }
        press("map-pair-walk")
        for (tag in listOf("map-time", "map-pause", "map-finish")) {
            compose.onNodeWithTag(tag).performScrollTo()
            here(tag)
        }
    }
}
