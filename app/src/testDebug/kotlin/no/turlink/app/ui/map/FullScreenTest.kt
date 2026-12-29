package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.RecorderState
import no.turlink.app.trips.TripsState
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Full screen (R38): what stays on the map and what slides out in each state, that what is out cannot be reached, how it
 * turns round half-way, what comes in by itself and the walk's circle. And the tools on a low screen: that no pane
 * lies on one. The real panes and the real model, without the map under them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class FullScreenTest : MapPaneHarness() {
    /** In, as the layers menu's row does it; out, by the button full screen puts among the tools. */
    private fun full() = if (isFull) press("map-fullscreen") else change { model.setFullscreen(true) }

    private val isFull get() = model.ui.value.fullscreen

    // ---- What stays and what goes, state by state

    @Test
    fun `idle, only the tools, the compass and the credits are left, and everything comes back`() {
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0, bearing = 90.0))
        lateShown = true
        screen()
        val parts = arrayOf("map-header", "map-brand", "map-menu", "map-scale", "map-dock", "map-note-upload-late")
        here(*parts)
        gone("map-fullscreen")
        val layers = bounds("map-layers")

        full()

        assertTrue(isFull)
        gone(*parts)
        here("map-layers", "map-compass", "map-credits-button", "map-fullscreen", "map-locate")
        assertTrue("The tools go up into the header's room", bounds("map-layers").top < layers.top)

        full()
        assertFalse(isFull)
        here(*parts)
        gone("map-fullscreen")
        assertEquals(layers, bounds("map-layers"))
    }

    @Test
    fun `the layers menu's row is the way into full screen, and closes the menu`() {
        screen()
        compose.onNodeWithTag("map-layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("map-fullscreen").performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue(isFull)
        gone("map-layers-menu")
    }

    @Test
    fun `the credits glide down into the bar's room, and keep to the right`() {
        screen()
        val above = bounds("map-credits-button")

        full()
        val corner = bounds("map-credits-button")

        assertTrue("$above $corner", corner.top > above.top)
        assertEquals(above.right, corner.right)
    }

    @Test
    fun `on Satellite a box that waits for its OK shrinks to the button, and is open again afterwards`() {
        model.setLayer(MapLayer.SATELLITE)
        screen()
        here("map-credits-box")

        full()
        gone("map-credits-box")
        here("map-credits-button")
        assertFalse("It was no OK", model.settings.value.creditsRead)

        full()
        here("map-credits-box")
    }

    @Test
    fun `a box opened by hand is shut by full screen and stays shut, and the button still opens it there`() {
        screen()
        press("map-credits-button")
        here("map-credits-box")

        full()
        gone("map-credits-box")
        full()
        gone("map-credits-box")

        full()
        press("map-credits-button")
        here("map-credits-box")
    }

    @Test
    fun `while a walk is recorded the numbers and the controller go, and the walk's error stays`() {
        state = recording().copy(error = RecorderError.STORAGE)
        screen()
        here("map-numbers", "map-controller", "map-note-storage")

        full()
        gone("map-numbers", "map-controller", "map-brand")
        here("map-note-storage", "map-tools", "map-credits-button")
        // It glides into the room the header left, under the walk's circle.
        assertEquals(bounds("map-fullscreen-dot").bottom.value + 8f, bounds("map-note-storage").top.value, 1f)

        full()
        here("map-numbers", "map-controller", "map-brand", "map-note-storage")
    }

    @Test
    fun `paused, the same`() {
        state = recording(Phase.PAUSED)
        screen()
        full()
        gone("map-numbers", "map-controller")
        full()
        here("map-numbers", "map-controller")
    }

    @Test
    fun `a review's card and controller go and come back`() {
        browse = reviewing()
        screen()
        here("map-review", "map-review-controller")

        full()
        gone("map-review", "map-review-controller")

        back()
        assertFalse(isFull)
        here("map-review", "map-review-controller")
    }

    @Test
    fun `the bar of a followed route goes, and comes in off the route only for whoever asked to be told`() {
        following = walking()
        screen()
        here("map-pair")

        full()
        gone("map-pair", "map-menu")

        change { following = walking(offRoute = true) }
        gone("map-pair")

        change { following = walking(offRoute = true, tell = true) }
        here("map-pair", "map-follow-state")
        assertTrue("At the foot", bounds("map-pair").bottom.value > 700f)
        gone("map-brand", "map-menu")
        assertTrue(isFull)

        change { following = walking(tell = true) }
        gone("map-pair")

        change { following = walking(tell = true).copy(lost = true) }
        here("map-pair")
    }

    @Test
    fun `a press on the bar that came in ends full screen and opens the sheet`() {
        following = walking(offRoute = true, tell = true)
        screen()
        full()
        press("map-pair-route")
        assertFalse(isFull)
        here("map-route-sheet", "map-menu")
    }

    @Test
    fun `back on the route the bar leaves as a bar, and not at once`() {
        following = walking(offRoute = true, tell = true)
        screen()
        full()
        here("map-pair")

        compose.mainClock.autoAdvance = false
        now { following = walking(tell = true) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)

        leaving("map-pair")
    }

    @Test
    fun `an open finder goes, Back ends full screen before it closes it, and it comes back with its search`() {
        screen()
        change {
            model.setFinder(true)
            model.setQuery("askjem")
            model.setFullscreen(true)
        }
        gone("map-finder")

        back()
        assertFalse(isFull)
        here("map-finder")
        assertEquals("askjem", model.ui.value.query)

        back()
        assertFalse(model.ui.value.finder)
    }

    @Test
    fun `the own list likewise`() {
        screen()
        compose.onNodeWithTag("map-layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("map-mine-open").performClick()
        compose.waitForIdle()
        here("map-mine")

        change { model.setFullscreen(true) }
        gone("map-mine", "map-tracks")

        back()
        assertFalse(isFull)
        assertTrue(model.ui.value.mine)
        here("map-mine")
    }

    @Test
    fun `the layers menu opens on a tap, and Back closes it before full screen`() {
        screen()
        full()

        compose.onNodeWithTag("map-layers").performClick()
        compose.waitForIdle()
        here("map-layers-menu")

        back()
        gone("map-layers-menu")
        assertTrue(isFull)
        back()
        assertFalse(isFull)
    }

    @Test
    fun `placing a zone keeps its controls`() {
        screen()
        full()

        change { model.startPlacing() }

        here("map-zone-controls")
        gone("map-brand")
        back()
        assertNull(model.ui.value.placing)
        assertTrue("One thing at a time", isFull)
        back()
        assertFalse(isFull)
    }

    // ---- The tools on a low screen: a phone on its side, between its bars

    /** Everything that is drawn near the tools. */
    private val panes =
        listOf(
            "map-header",
            "map-numbers",
            "map-pair",
            "map-review",
            "map-note-storage",
            "map-note-upload-late",
            "map-credits-box",
            "map-credits-button",
            "map-scale",
            "map-dock",
            "map-controller",
            "map-review-controller",
            "map-finder",
            "map-mine",
            "map-fullscreen-dot",
        )

    private fun placed(tag: String) =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    private fun overlap(
        a: DpRect,
        b: DpRect,
    ) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /** No tool, nor the compass, lies on or under a pane or leaves the screen, and Layers takes a finger where it is drawn. */
    private fun toolsClear(where: String) {
        compose.waitForIdle()
        val window = compose.onRoot().getUnclippedBoundsInRoot()
        // Outside full screen My position is the header's.
        val inFull = listOf("map-fullscreen", "map-locate").filter { isFull && placed(it) }
        val own = listOf("map-zoom-in", "map-zoom-out", "map-view-share", "map-compass", "map-fit")
        val tools = listOf("map-layers") + inFull + own.filter(::placed)
        val others = panes.filter(::placed)
        tools.forEach { tool ->
            val at = bounds(tool)
            assertTrue("$where: $tool at $at leaves $window", at.top >= window.top && at.bottom <= window.bottom)
            others.forEach { assertFalse("$where: $tool at $at and $it at ${bounds(it)}", overlap(at, bounds(it))) }
        }

        val layer = model.settings.value.layer
        touch("map-layers")
        compose.waitForIdle()
        assertTrue("$where: Layers opens the panel", model.ui.value.layers)
        assertEquals(layer, model.settings.value.layer)
        touch("map-layers")
        compose.waitForIdle()
        assertFalse("$where: Layers closes the panel", model.ui.value.layers)
        assertEquals(layer, model.settings.value.layer)
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `low and idle, with the compass, a note and the own list or the finder`() {
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0, bearing = 90.0))
        lateShown = true
        screen()
        toolsClear("idle")
        assertTrue("${bounds("map-compass")}", bounds("map-compass").top >= bounds("map-layers").bottom)

        change { model.setFinder(true) }
        here("map-finder")
        toolsClear("the finder")

        change {
            model.setFinder(false)
            model.setMine(true)
        }
        here("map-mine")
        toolsClear("the own list")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `low and walking, recording, paused and off the route, with large text too`() {
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0, bearing = 90.0))
        state = recording().copy(error = RecorderError.STORAGE)
        screen()
        here("map-numbers", "map-controller")
        toolsClear("recording")

        change { state = recording(Phase.PAUSED) }
        toolsClear("paused")

        change { following = walking(offRoute = true, tell = true) }
        here("map-pair")
        toolsClear("off the route")

        change { model.setFullscreen(true) }
        here("map-pair", "map-fullscreen-dot")
        toolsClear("full screen, off the route")

        change {
            model.setFullscreen(false)
            fontScale = 2f
        }
        toolsClear("large text")
    }

    /** Everything that takes of the tools' room at once, the compass and Satellite's open credits among it, and then less of it. */
    private fun clearOnAPhone(vararg zoom: String = arrayOf("map-zoom-in", "map-zoom-out")) {
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0, bearing = 90.0))
        model.setLayer(MapLayer.SATELLITE)
        screen()
        here("map-credits-box", "map-compass", *zoom)
        toolsClear("idle")

        change { state = recording() }
        toolsClear("recording")
        change { following = walking(offRoute = true, tell = true) }
        here("map-pair", "map-credits-box", "map-locate", "map-compass", *zoom)
        toolsClear("recording and off the route")
        change { model.setFullscreen(true) }
        here("map-fullscreen", "map-locate", "map-compass", *zoom)
        toolsClear("full screen, off the route")
        change {
            model.setFullscreen(false)
            state = RecorderState()
            following = null
            browse = reviewing()
        }
        here("map-review", "map-review-controller", "map-fit", "map-compass", *zoom)
        toolsClear("the review")

        change { browse = TripsState() }
        change { model.setFinder(true) }
        here("map-finder")
        toolsClear("the finder")
        change {
            model.setFinder(false)
            model.setMine(true)
        }
        here("map-mine")
        toolsClear("the own list")
    }

    /** The lowest screen that has the zoom buttons among the tools ([zoomAmongTools]). */
    @Test
    @Config(sdk = [34], qualifiers = "nb-w360dp-h633dp")
    fun `the four tools, Fit and the compass stay clear of every pane on the lowest screen that has them`() = clearOnAPhone()

    @Test
    fun `and on a common phone`() = clearOnAPhone()

    @Test
    @Config(sdk = [34], qualifiers = "nb-w411dp-h860dp", fontScale = 1.5f)
    fun `and there with large text`() = clearOnAPhone()

    /** A screen of 640 dp less its two system bars. */
    @Test
    @Config(sdk = [34], qualifiers = "nb-w360dp-h568dp")
    fun `on a shorter phone the zoom buttons are in the layers panel, and the tools are clear of every pane`() {
        clearOnAPhone(zoom = emptyArray())
        gone("map-zoom-in", "map-zoom-out")
    }

    /** The largest display size leaves about this much of a phone on its side. */
    @Test
    @Config(sdk = [34], qualifiers = "nb-w640dp-h240dp")
    fun `very low, the tools stay between the header and the bar`() {
        state = recording()
        screen()
        toolsClear("very low")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `low and reviewing`() {
        browse = reviewing()
        screen()
        here("map-review", "map-review-controller", "map-fit")
        toolsClear("review")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `low on Satellite, the tools stay clear of the credits, box and words`() {
        model.setLayer(MapLayer.SATELLITE)
        state = recording()
        screen()
        here("map-credits-box")
        // Opening the panel leaves Satellite and its credit in place.
        toolsClear("the credits' box")

        press("map-credits-ok")
        here("map-credits-button")
        toolsClear("the credits' words")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `the layers menu opens beside the tools, between the header and the bar, and every row of it takes a finger`() {
        state = recording()
        screen()

        compose.onNodeWithTag("map-layers").performClick()
        compose.waitForIdle()
        val menu = bounds("map-layers-menu")
        assertTrue("$menu", menu.right <= bounds("map-layers").left)
        assertTrue("$menu", menu.top >= bounds("map-header").bottom && menu.bottom <= bounds("map-controller").top)

        compose.onNodeWithTag("map-layer-peaks").performScrollTo()
        compose.waitForIdle()
        touch("map-layer-peaks")
        compose.waitForIdle()
        assertEquals(false, model.settings.value.peaks)

        compose.onNodeWithTag("map-layer-heatmap").performScrollTo()
        compose.waitForIdle()
        touch("map-layer-heatmap")
        compose.waitForIdle()
        here("map-heat-signin-note")
    }

    // ---- What comes in, and what waits

    @Test
    fun `a note that answers a press comes in over full screen`() {
        screen()
        full()

        change { model.notReady() }

        here("map-note-not-ready")
        assertTrue(isFull)
    }

    @Test
    fun `a note that can wait is held back, and its time does not run out unseen`() {
        screen()
        change { model.welcome("Kari") }
        here("map-note-welcome")

        compose.mainClock.autoAdvance = false
        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(20_000)
        gone("map-note-welcome")

        now { model.notReady() }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS.toLong())
        here("map-note-not-ready")
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitForIdle()
        gone("map-note-not-ready", "map-note-welcome")

        now { model.setFullscreen(false) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS.toLong())
        here("map-note-welcome")
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitForIdle()
        gone("map-note-welcome")
    }

    @Test
    fun `a note that can wait and comes during full screen is shown after it`() {
        screen()
        full()
        change {
            model.say(R.string.map_error_storage, tag = "map-note-storage")
            model.welcome("Kari")
        }
        here("map-note-storage")
        gone("map-note-welcome")

        full()
        here("map-note-storage")
        change {
            model.noteSeen(
                model.ui.value.note!!
                    .key,
            )
        }
        here("map-note-welcome")
    }

    @Test
    fun `opening a trip and a link both end full screen`() {
        screen()
        full()
        change { model.openReview("t1") }
        assertFalse(isFull)

        full()
        change { model.endFullscreen() }
        assertFalse(isFull)
    }

    // ---- In the middle of a movement

    @Test
    fun `half-way the panes are on their way over their own edges, unread and untouchable`() {
        screen()
        val brand = bounds("map-brand")
        val dock = bounds("map-dock")
        val scale = bounds("map-scale")
        val credits = bounds("map-credits-button")
        val layers = bounds("map-layers")
        compose.mainClock.autoAdvance = false
        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)

        assertTrue("${bounds("map-brand")}", bounds("map-brand").top < brand.top && bounds("map-brand").left == brand.left)
        assertTrue("${bounds("map-dock")}", bounds("map-dock").top > dock.top && bounds("map-dock").left == dock.left)
        assertTrue("${bounds("map-scale")}", bounds("map-scale").top > scale.top)
        assertTrue("${bounds("map-credits-button")}", bounds("map-credits-button").top > credits.top)
        assertTrue("The credits stay above the bar", bounds("map-credits-button").bottom <= bounds("map-dock").top)
        assertTrue("${bounds("map-layers")}", bounds("map-layers").top < layers.top)
        listOf("map-brand", "map-record", "map-menu").forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        touch("map-record")
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, records)
    }

    @Test
    fun `a part that stays is drawn over one that passes it, on the way back too`() {
        var out by mutableStateOf(true)
        var passing = 0
        var staying = 0
        compose.setContent {
            EdgeStack(Motion.Edge.BOTTOM, WindowInsets(0), Modifier.fillMaxSize()) {
                StackPart(out) { Box(Modifier.size(80.dp).clickable { passing++ }.testTag("passing")) }
                StackPart(out = false) { Box(Modifier.size(80.dp).clickable { staying++ }.testTag("staying")) }
                StackPart(out) { Box(Modifier.size(200.dp).testTag("edge")) }
            }
        }
        compose.mainClock.autoAdvance = false
        now { out = false }

        fun at(tag: String) = drawn(tag).fetchSemanticsNode().boundsInRoot
        var frames = 0
        while (!at("passing").contains(at("staying").center) && frames++ < 30) compose.mainClock.advanceTimeByFrame()
        assertTrue("The one that comes never passed the one that stays", at("passing").contains(at("staying").center))
        touch("staying")
        compose.mainClock.advanceTimeByFrame()

        assertEquals(1 to 0, staying to passing)
    }

    /** From the credits to the bar under them: the same all the way, out and back, or the one would cross the other. */
    private fun apart() = bounds("map-dock").top.value - bounds("map-credits-button").bottom.value

    @Test
    fun `what stands on the bar moves with it, out and back`() {
        screen()
        val before = apart()
        compose.mainClock.autoAdvance = false

        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        assertEquals("on the way out", before, apart(), 2f)

        compose.mainClock.advanceTimeBy(Motion.PANE_MS * 2L)
        now { model.setFullscreen(false) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        assertEquals("on the way back", before, apart(), 2f)
    }

    @Test
    fun `a second press half-way turns it round, and everything is as it was`() {
        screen()
        val before = listOf(bounds("map-brand"), bounds("map-dock"), bounds("map-scale"), bounds("map-credits-button"))
        compose.mainClock.autoAdvance = false

        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        compose.onNodeWithTag("map-fullscreen").performClick()
        compose.mainClock.advanceTimeByFrame()
        assertFalse(isFull)
        // Pressable from the first frame of the way back (R43).
        press(records = 1)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(before, listOf(bounds("map-brand"), bounds("map-dock"), bounds("map-scale"), bounds("map-credits-button")))
        here("map-brand", "map-dock", "map-scale", "map-layers")
    }

    private fun press(records: Int) {
        compose.onNodeWithTag("map-record").performClick()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(records, this.records)
    }

    @Test
    fun `Back half-way ends full screen`() {
        screen()
        val dock = bounds("map-dock")
        compose.mainClock.autoAdvance = false
        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertFalse(isFull)
        assertEquals(dock, bounds("map-dock"))
    }

    @Test
    fun `with animations removed everything switches at once`() {
        scale.scaleFactor = 0f
        screen()
        val dock = bounds("map-dock")
        compose.mainClock.autoAdvance = false

        now { model.setFullscreen(true) }
        // Far short of the movement.
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        gone("map-brand", "map-dock", "map-scale")

        now { model.setFullscreen(false) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(dock, bounds("map-dock"))
        here("map-brand", "map-dock", "map-scale")
    }

    @Test
    fun `full screen is off when the app starts`() {
        assertFalse(isFull)
    }

    // ---- The walk's circle

    private fun said(tag: String) =
        drawn(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription]
            .single()

    @Test
    fun `in full screen a circle stands top left while a walk is there, and says how it stands`() {
        state = recording()
        screen()
        gone("map-fullscreen-dot")

        full()
        val at = bounds("map-fullscreen-dot")
        assertEquals(12f, at.left.value, 1f)
        assertEquals(12f, at.top.value, 1f)
        assertEquals(16f, (at.right - at.left).value, 1f)
        assertEquals(16f, (at.bottom - at.top).value, 1f)
        compose.onNodeWithTag("map-fullscreen-dot").assertContentDescriptionEquals("Tar opp")

        change { state = recording(fixes = 0) }
        assertEquals("Venter på GPS", said("map-fullscreen-dot"))
        change { state = recording(Phase.PAUSED) }
        assertEquals("På pause", said("map-fullscreen-dot"))

        full()
        gone("map-fullscreen-dot")
    }

    @Test
    fun `no walk, no circle`() {
        screen()
        full()
        gone("map-fullscreen-dot")

        change { state = recording() }
        here("map-fullscreen-dot")
        change { state = RecorderState() }
        gone("map-fullscreen-dot")
    }

    @Test
    fun `the circle is a sign, a press on it goes to the map under it`() {
        state = recording()
        screen()
        full()
        assertFalse(SemanticsActions.OnClick in drawn("map-fullscreen-dot").fetchSemanticsNode().config)

        touch("map-fullscreen-dot")
        compose.waitForIdle()

        assertEquals(1, mapPresses)
        assertTrue(isFull)
        assertEquals(Phase.RECORDING, state.phase)
    }

    @Test
    fun `the circle comes and goes with a movement, and is not read on its way out`() {
        state = recording()
        screen()
        full()
        compose.mainClock.autoAdvance = false

        now { model.setFullscreen(false) }
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS / 2L)
        leaving("map-fullscreen-dot")

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        gone("map-fullscreen-dot")
    }

    /** The bar of a followed route comes into full screen at the foot and a note at the top: they stand clear of the circle. */
    private fun circleClearOfTheTop() {
        state = recording().copy(error = RecorderError.STORAGE)
        following = walking(offRoute = true, tell = true)
        screen()
        full()

        here("map-fullscreen-dot", "map-pair", "map-note-storage")
        listOf("map-pair", "map-note-storage").forEach {
            assertFalse("$it at ${bounds(it)}", overlap(bounds("map-fullscreen-dot"), bounds(it)))
        }
        change { following = walking() }
        assertFalse("${bounds("map-note-storage")}", overlap(bounds("map-fullscreen-dot"), bounds("map-note-storage")))
    }

    @Test
    fun `what comes in at the top stands clear of the circle`() = circleClearOfTheTop()

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `on a low screen too`() = circleClearOfTheTop()

    @Test
    fun `red while recording, amber while paused, an empty ring while waiting, all with a white edge`() {
        var status by mutableStateOf(WalkStatus.RECORDING)
        val ground = Color.Magenta
        compose.setContent {
            TurLinkForestTheme(darkTheme = false) {
                Box(Modifier.background(ground).padding(8.dp)) { WalkCircle(status) }
            }
        }

        // A pixel of the middle row, so many sixteenths of the circle's width from its left.
        fun at(sixteenths: Int): Color {
            val image = drawn("map-fullscreen-dot").captureToImage()
            return image.toPixelMap()[image.width * sixteenths / 16, image.height / 2]
        }

        assertEquals(Color.White, at(1))
        // The web's `--record` (D51), not the route's colour.
        assertEquals(Color(0xFFC4271C), at(8))

        change { status = WalkStatus.PAUSED }
        assertEquals(Color.White, at(1))
        assertEquals(Color(0xFFFFC162), at(8))

        change { status = WalkStatus.WAITING }
        assertEquals(Color.White, at(1))
        assertEquals(MapColours.Waiting, at(3))
        assertEquals("Empty", ground, at(8))
    }
}
