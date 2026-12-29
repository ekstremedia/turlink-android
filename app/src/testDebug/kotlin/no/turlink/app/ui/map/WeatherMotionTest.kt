package no.turlink.app.ui.map

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.sync.Reply
import no.turlink.app.ui.theme.ForestSchemes
import no.turlink.app.ui.theme.Motion
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The weather chip and its forecast panel as one thing that opens and closes (R43, R46): the chip's ground grows into the
 * panel's and back, the forecast comes in behind the edge in waves, the chosen day is drawn from left to right, and all of it
 * can turn round, be pressed on the way in and not on the way out.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class WeatherMotionTest : WeatherMotionHarness() {
    private fun there(): Rect = requireNotNull(grow.ground()) { "no panel" }

    private fun chipRect(): Rect = requireNotNull(grow.chip)

    private fun moving() = requireNotNull(grow.arrival).moving

    /** The panel's degrees as they are drawn now. */
    private fun degrees(): Rect =
        compose
            // The first is the panel's own; while it moves, the chip's words are drawn over it with their own.
            .onAllNodes(hasText("3°") and hasAnyAncestor(hasTestTag("map-weather-box")), useUnmergedTree = true)[0]
            .fetchSemanticsNode()
            .boundsInRoot

    /** How far the ground is, told from its height. */
    private fun share(
        ground: Rect,
        chip: Rect,
        panel: Rect,
    ) = (ground.height - chip.height) / (panel.height - chip.height)

    private fun near(
        expected: Float,
        actual: Float,
        what: String,
        within: Float = 1.5f,
    ) = assertEquals(what, expected, actual, within)

    private fun near(
        expected: Rect,
        actual: Rect,
        what: String,
    ) {
        near(expected.left, actual.left, "$what: left of $actual, not $expected")
        near(expected.top, actual.top, "$what: top of $actual, not $expected")
        near(expected.width, actual.width, "$what: width of $actual, not $expected")
        near(expected.height, actual.height, "$what: height of $actual, not $expected")
    }

    @Test
    fun `R43 the ground grows from the chip's rectangle to the panel's, and the degrees with it`() {
        chip()
        val chip = chipRect()
        val chipDegrees = requireNotNull(grow.part(Travels.DEGREES))

        open()
        val panel = grow.panel
        near(chip, there(), "at the start")
        val start = degrees()
        near(chipDegrees.left, start.left, "the degrees set out from the chip's left edge")
        near(chipDegrees.width, start.width, "the degrees set out at the chip's size")
        near(chipDegrees.center.y, start.center.y, "the degrees set out at the chip's middle")
        // The panel has its full size from the first frame: nothing grows in the layout.
        assertTrue("$panel is not the sheet", panel.height > chip.height * 4)

        frame()
        pass(Motion.SCREEN_MS / 2L)
        val half = there()
        val morph = share(half, chip, grow.panel)
        near(Motion.Ease.transform(0.5f), morph, "half the time is half the curve", 0.08f)
        near(chip.left + (grow.panel.left - chip.left) * morph, half.left, "the left edge")
        near(chip.top + (grow.panel.top - chip.top) * morph, half.top, "the top edge")
        near(chip.width + (grow.panel.width - chip.width) * morph, half.width, "the width")
        assertEquals("the panel is not measured anew on the way", panel.size, grow.panel.size)
        val between = degrees()
        assertTrue("$between is not larger than $start", between.width > start.width)
        assertTrue("$between has not come down", between.center.y > start.center.y)

        pass(Motion.SCREEN_MS.toLong())
        frame()
        near(grow.panel, there(), "at the end")
        assertFalse("still drawn as if on its way", moving())
        assertEquals(panel.size, grow.panel.size)
        val end = degrees()
        assertTrue("$between outgrew $end", between.width < end.width && between.center.y < end.center.y)
    }

    @Test
    fun `R43 closing is the same way back, and the chip is there to press from the first frame`() {
        chip()
        val chip = chipRect()
        open()
        settle()
        val panel = grow.panel

        close()
        near(panel, there(), "it sets out from where it stood")
        compose.onNodeWithTag("map-weather").assertHasClickAction()

        frame()
        pass(Motion.SCREEN_MS / 2L)
        val morph = share(there(), chip, grow.panel)
        near(1 - Motion.Ease.transform(0.5f), morph, "half the way back", 0.08f)

        pass(Motion.SCREEN_MS.toLong())
        frame()
        assertNull("the panel is still there", grow.arrival)
        gone("map-weather-box")
        near(chip, chipRect(), "the chip is where it was")
    }

    @Test
    fun `R43 on its way out the panel keeps what it showed and is nothing to a finger or TalkBack`() {
        chip()
        open()
        settle()

        close()
        pass(64)

        leaving("map-weather-box", "map-weather-days", "map-weather-close")
        here("map-weather-box", "map-weather-days")
        val pressed = mapPresses
        touch("map-weather-close")
        frame()
        assertFalse(model.ui.value.weather)
        assertEquals("the press went through to the map", pressed, mapPresses)
    }

    @Test
    fun `R43 interrupted, the movement turns round from where it is`() {
        chip()
        val chip = chipRect()
        open()
        frame()
        pass(96)
        val turned = there()
        val full = grow.panel.height - chip.height

        close()
        var last = there().height
        near(turned.height, last, "the turn does not jump", full / 3)
        // Let it turn, and then it only goes back.
        repeat(3) { frame() }
        last = there().height
        repeat(4) {
            frame()
            val now = there().height
            assertTrue("$now grows again after $last", now <= last + 1f)
            assertTrue("$last to $now is a jump", last - now <= full / 4)
            last = now
        }
        assertTrue("$last is not on its way back", last < turned.height)

        // And round again, before it is home.
        setOut { model.openWeather(alone = true) }
        assertTrue("the panel was let go of", grow.arrival != null)
        repeat(4) { frame() }
        val again = there().height
        pass(96)
        assertTrue("$again does not grow again to ${there().height}", there().height > again)
        settle()
        near(grow.panel, there(), "open again")
        here("map-weather-box", "map-weather-days")
        gone("map-weather")
    }

    @Test
    fun `R43 the chip can be pressed where the closing panel reaches it, and turns it round`() {
        chip()
        open()
        settle()

        close()
        // Late enough for the sheet to be over the chip's place.
        pass(240)
        val ground = there()
        assertTrue("$ground does not reach the chip at ${chipRect()}", ground.contains(chipRect().center))
        touch("map-weather")
        frame()

        assertTrue("the press did not reach the chip", model.ui.value.weather)
        settle()
        here("map-weather-box")
    }

    @Test
    fun `R43 coming in, the panel can be pressed`() {
        chip()
        open()
        frame()
        pass(Motion.SCREEN_MS / 2L)
        assertTrue(moving())
        val tabs = compose.onNodeWithTag("map-weather-days", useUnmergedTree = true).fetchSemanticsNode().children

        // The second day, which the growing ground already has.
        val at = tabs[1].boundsInRoot.center
        assertTrue("$at is not in ${there()}", there().contains(at))
        touchAt(at)
        frame()
        frame()

        val title = drawn("map-weather-title").fetchSemanticsNode().config.toString()
        assertFalse("the press was lost: $title", title.contains("I dag"))
    }

    /** A finger down and up at [at] of the root. */
    private fun touchAt(at: Offset) = compose.onRoot().performTouchInput { click(at) }

    @Test
    fun `R43 the forecast comes in behind the edge in four waves, and goes all at once`() {
        chip()
        open()
        val waves = requireNotNull(grow.arrival).waves

        fun seen() = waves.map { it.value }
        assertEquals(List(WAVES) { 0f }, seen())
        assertEquals(listOf(45, 90, 135, 180), List(WAVES, ::waveDelay))

        frame()
        pass(96)
        val early = seen()
        assertTrue("$early: the first is on its way", early.first() > 0.1f)
        assertEquals("$early: the day is not yet", 0f, early.last())
        // All four have set out, and none has landed.
        pass(96)
        val later = seen()
        assertTrue("$later is not one after the other", later.zipWithNext().all { (first, next) -> first > next })
        assertTrue("$later", later.all { it > 0f && it < 1f })

        settle()
        open()
        assertEquals(List(WAVES) { 1f }, requireNotNull(grow.arrival).waves.map { it.value })

        close()
        frame()
        pass(80)
        val leaving = requireNotNull(grow.arrival).waves.map { it.value }
        assertTrue("$leaving do not fade together", leaving.all { abs(it - leaving.first()) < 0.01f })
        assertTrue("$leaving are not fading", leaving.first() in 0.05f..0.95f)
        assertTrue("they do not rise again on the way out", requireNotNull(grow.arrival).rises.all { it.value == 0f })
    }

    @Test
    fun `R43 the chip's words fade as the panel opens and come back as it lands`() {
        chip()
        open()
        val words = { requireNotNull(grow.arrival).words.value }
        assertEquals(1f, words())
        frame()
        pass(Motion.SMALL_MS + 32L)
        assertEquals(0f, words())

        settle()
        close()
        frame()
        pass(Motion.SCREEN_MS - Motion.SMALL_MS - 16L)
        assertEquals("they are back before the ground is near the chip", 0f, words())
        pass(Motion.SMALL_MS.toLong() - 16)
        assertTrue(words() > 0.8f)
    }

    @Test
    fun `R43 the chip's rain sentence stands where it did while it fades in the panel`() {
        rainSteps = List(4) { 0.0 } + List(19) { 1.0 }
        chip()

        fun sentences() = compose.onAllNodes(hasText("Regn om", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        val stood = sentences().single().boundsInRoot
        assertTrue("$stood", stood.width > 40f)

        open()

        // The panel's copy comes after the chip, which is there for this one frame. Given only the chip's own width, the copy's
        // sentence was wrapped out of the row and not drawn at all.
        val copy = sentences().last()
        assertTrue("the sentence is not laid out", copy.layoutInfo.isPlaced)
        near(stood, copy.boundsInRoot, "the chip's sentence in the panel")
        frame()
        frame()
        assertEquals("the chip is still there beside its copy", 1, sentences().size)
    }

    @Test
    fun `R43 a panel that was open when the screen was made still closes into the chip`() {
        chip()
        open()
        settle()
        // Where an ordinary closing has the panel half way, with the bar back under it.
        close()
        frame()
        pass(Motion.SCREEN_MS / 2L - 16)
        val usual = grow.panel
        settle()
        open()
        settle()

        madeAnew()
        here("map-weather-box")
        gone("map-weather")
        assertFalse("a panel that was there is drawn as if on its way", moving())
        val stood = drawn("map-weather-box").fetchSemanticsNode().boundsInRoot
        val glass = { corner().let { picture("map-weather-box").getPixel(it, it) } }
        val standing = glass()

        fun morph() = requireNotNull(grow.arrival).morph.value

        close()
        near(1f, morph(), "it sets out whole", 0.01f)
        assertEquals("the sheet has no glass as it sets out", standing, glass())
        frame()
        near(1f, morph(), "the first frame of the way", 0.05f)
        near(stood.width, grow.panel.width, "the width")
        near(stood.height, grow.panel.height, "the height")

        pass(Motion.SCREEN_MS / 2L - 16)
        assertTrue(moving())
        near(1 - Motion.Ease.transform(0.5f), morph(), "half the way back", 0.08f)
        near(1 - Motion.Ease.transform(0.5f), share(there(), chipRect(), grow.panel), "half the ground", 0.08f)
        assertEquals("the sheet slides away as a pane does", usual, grow.panel)

        pass(Motion.SCREEN_MS.toLong())
        frame()
        gone("map-weather-box")
        here("map-weather")
    }

    /** A pixel inside the sheet's rounded corner where nothing is written. */
    private fun corner() = 12

    /** The panel closes into the chip, and on its way [away] takes the chip: it goes on to where it was headed. */
    private fun goesOn(away: () -> Unit) {
        chip()
        open()
        settle()
        close()
        frame()
        pass(160)
        var share = requireNotNull(grow.arrival).morph.value
        assertTrue("$share is not on the way", share > 0.05f && share < 0.6f)

        val aimed = chipRect()
        setOut(away)
        var frames = 0
        while (true) {
            assertEquals("it aims elsewhere", aimed, chipRect())
            val arrival = grow.arrival ?: break
            assertTrue("it turns back whole: ${arrival.morph.value} after $share", arrival.morph.value <= share + 0.001f)
            assertTrue("it is no longer on its way to the chip", arrival.moving)
            share = arrival.morph.value
            frame()
            assertTrue("it never lands", ++frames < 40)
        }
        settle()
        gone("map-weather-box", "map-weather")
    }

    @Test
    fun `R43 full screen on the way into the chip lets the panel finish, and takes all of it`() = goesOn { model.setFullscreen(true) }

    @Test
    fun `R43 a review on the way into the chip lets the panel finish, and takes all of it`() = goesOn { browse = reviewing() }

    @Test
    fun `R43 a zone on the way into the chip lets the panel finish, and takes all of it`() = goesOn { model.startPlacing() }

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun `R43 the chip slides without the panes being composed again`() {
        var composed = 0
        var counting = false
        Composer.setTracer(
            tracer(on = true) { info -> if (counting && info.startsWith("no.turlink.app.ui.map.MapPaneLayer (")) composed++ },
        )
        try {
            // The answer is held back, so that the chip can be watched as it slides in with nothing else moving on the map.
            val answer = CompletableDeferred<Unit>()
            weather =
                object : WeatherApi {
                    override suspend fun forecast(cell: WeatherCell): Reply {
                        answer.await()
                        return Reply(200, weatherAnswer())
                    }

                    override suspend fun rain(cell: WeatherCell) = Reply(0)
                }
            screen()
            rest()
            idle(1000)
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { answer.complete(Unit) }
            var frames = 0
            while (grow.chip == null) {
                idle(5)
                Thread.sleep(2)
                frame()
                assertTrue("no chip", ++frames < 200)
            }
            frame()
            val from = chipRect()
            counting = true
            repeat(8) { frame() }
            counting = false
            assertNotEquals("the chip did not move", from, chipRect())
            assertTrue("the panes were composed $composed times in eight frames of the chip's way", composed <= 2)
        } finally {
            Composer.setTracer(tracer(on = false) {})
        }
    }

    @OptIn(InternalComposeTracingApi::class)
    private fun tracer(
        on: Boolean,
        composed: (String) -> Unit,
    ) = object : CompositionTracer {
        override fun isTraceInProgress() = on

        override fun traceEventStart(
            key: Int,
            dirty1: Int,
            dirty2: Int,
            info: String,
        ) = composed(info)

        override fun traceEventEnd() = Unit
    }

    @Test
    fun `R43 the app menu opened over the closing panel takes a tap where the phone chip stood`() {
        chip()
        val at = chipRect().center
        open()
        settle()

        close()
        now { model.setMenu(true) }
        pass(64)
        assertTrue("the panel is not on its way", moving())
        // The phone menu temporarily removes the chip. Press the same spot during the closing motion.
        touchAt(at)
        pass(32)

        assertFalse("the press went to the chip through the menu", model.ui.value.weather)
        assertFalse("the menu did not take the press beside it", model.ui.value.menu)
    }

    /** The layers menu is open, the panel closes under it, and a finger goes to its row [tag] where the panel still reaches. */
    private fun pressLayersRow(tag: String) {
        chip()
        open()
        settle()
        change { model.setLayers(true) }
        settle()

        close()
        pass(48)
        assertTrue("the panel is not on its way", moving())
        val row = drawn(tag).fetchSemanticsNode().boundsInRoot
        val chip = chipRect()
        val at = if (row.overlaps(chip)) chip.center else row.center
        assertTrue("$at is not on $tag at $row", row.contains(at))
        assertTrue("$at is not where the chip or the closing panel is", chip.contains(at) || there().contains(at))
        touchAt(at)
        pass(32)
    }

    @Test
    fun `R43 the layers menu opened over the closing panel is over the chip too`() {
        pressLayersRow("map-layer-outdoor")

        assertFalse("the press went to the chip through the menu", model.ui.value.weather)
        assertFalse("the menu's row did not take it", model.ui.value.layers)
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w800dp-h360dp-land")
    fun `R43 on a wide screen the closing pane stays under the layers menu`() {
        val before = model.settings.value.contours
        pressLayersRow("map-layer-contours")

        assertNotEquals("the row under the closing pane did not take the press", before, model.settings.value.contours)
    }

    @Test
    fun `R46 every opening is on today's summary, also one that turns a closing panel round`() {
        chip()
        open()
        settle()
        val today = title()
        touchAt(drawn("map-weather-hours").fetchSemanticsNode().boundsInRoot.center)
        compose.waitForIdle()
        assertNotEquals("no hour was picked", today, title())

        close()
        pass(96)
        setOut { model.openWeather(alone = true) }
        frame()

        assertEquals("the picked hour stayed", today, title())
    }

    @Test
    fun `R46 a press on the chip while the panel closes starts it on today`() {
        chip()
        open()
        settle()
        val tabs = compose.onNodeWithTag("map-weather-days", useUnmergedTree = true).fetchSemanticsNode().children
        touchAt(tabs[1].boundsInRoot.center)
        compose.waitForIdle()
        assertFalse(title().contains("I dag"))

        close()
        pass(96)
        setOut { model.openWeather(alone = true) }
        frame()

        assertTrue(title(), title().contains("I dag"))
    }

    private fun title() =
        drawn("map-weather-title")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .joinToString { it.text }
            .also { assertTrue("the title says nothing", it.isNotEmpty()) }

    /** How many pixels of the drawing's right third, or its left, are the line's and the arrows' colour. */
    private fun inked(
        third: Int,
        ink: Color,
    ): Int {
        val image = picture("map-weather-hours")
        val wide = image.width / 3
        var count = 0
        for (x in third * wide until (third + 1) * wide) {
            for (y in 0 until image.height) if (image.getPixel(x, y).isNear(ink.toArgb())) count++
        }
        return count
    }

    private fun Int.isNear(other: Int): Boolean = listOf(16, 8, 0).all { abs((this shr it and 0xFF) - (other shr it and 0xFF)) < 40 }

    /** The line's and the arrows' amber of the dark theme, which no words of the panel have. */
    private val ink =
        ForestSchemes.first.secondary

    /** The drawing is in view: its left third has the line's ink, and whether its right third has is returned. */
    private fun rightDrawn(): Boolean {
        assertTrue("no line at all", inked(0, ink) > 20)
        return inked(2, ink) > 20
    }

    @Test
    fun `R43 the chosen day is drawn from left to right as the panel opens`() {
        dark = true
        chip()
        open()
        frame()
        // Past the day's wait and well into its wave, before the marks on the right have begun.
        pass(Motion.SMALL_MS + 112L)
        assertFalse("the right is there with the left", rightDrawn())

        pass(600)
        assertTrue("the day was never drawn to its end", rightDrawn())
    }

    @Test
    fun `R43 another day is drawn when it is chosen, and a newer answer is just there`() {
        dark = true
        chip()
        open()
        settle()
        assertTrue(rightDrawn())

        compose.mainClock.autoAdvance = false
        val tabs = compose.onNodeWithTag("map-weather-days", useUnmergedTree = true).fetchSemanticsNode().children
        touchAt(tabs[1].boundsInRoot.center)
        frame()
        frame()
        pass(96)
        assertFalse("tomorrow is all there at once", rightDrawn())

        // A newer answer, for the next place, while tomorrow is being drawn.
        warmer = 4
        rest(61.64)
        frame()
        frame()
        compose.onNodeWithTag("map-weather-box").assertExists()
        compose
            .onNode(hasText("7°") and hasAnyAncestor(hasTestTag("map-weather-box")), useUnmergedTree = true)
            .assertExists()
        assertTrue("the newer answer is drawn part by part", rightDrawn())
    }

    @Test
    fun `R46 full screen takes the panel away as any pane, with no chip to go back to`() {
        chip()
        open()
        settle()
        val stood = bounds("map-weather-box")

        setOut { model.setFullscreen(true) }
        frame()
        pass(Motion.PANE_MS / 2L)

        assertFalse("it shrinks towards a chip that is not there", moving())
        near(grow.panel, there(), "the ground is the panel's own")
        leaving("map-weather-box")
        assertTrue("it does not slide out", bounds("map-weather-box").top > stood.top + 8.dp)
        gone("map-weather")
        settle()
        gone("map-weather-box", "map-weather")
    }

    @Test
    fun `R46 the finder takes the panel's place while it closes into the chip`() {
        chip()
        open()
        settle()
        val chip = chipRect()

        setOut { model.setFinder(true) }
        frame()
        pass(Motion.SCREEN_MS / 2L)

        assertTrue(moving())
        assertTrue("$chip to ${there()}", there().height < grow.panel.height)
        leaving("map-weather-box")
        settle()
        gone("map-weather-box")
        here("map-finder", "map-weather")
    }

    @Test
    fun `R43 with animations removed everything switches at once`() {
        dark = true
        chip()
        scale.scaleFactor = 0f

        open()
        repeat(3) { frame() }
        near(grow.panel, there(), "open at once")
        assertFalse(moving())
        assertEquals(List(WAVES) { 1f }, requireNotNull(grow.arrival).waves.map { it.value })
        assertTrue("the day is not all there", rightDrawn())
        gone("map-weather")

        close()
        repeat(3) { frame() }
        assertNull(grow.arrival)
        gone("map-weather-box")
        here("map-weather")
        compose.onNodeWithTag("map-weather").assertContentDescriptionContains("3°", substring = true)
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w800dp-h360dp-land")
    fun `R43 on a wide screen the pane grows out of the chip in its corner`() {
        chip()
        val chip = chipRect()

        open()
        near(chip, there(), "at the start")
        near(chip.left, grow.panel.left, "they share the corner")
        near(chip.top, grow.panel.top, "they share the corner")
        frame()
        pass(Motion.SCREEN_MS / 2L)
        val half = there()
        near(chip.left, half.left, "the corner stays")
        near(chip.top, half.top, "the corner stays")
        assertTrue("$half", half.width > chip.width && half.width < grow.panel.width)

        settle()
        close()
        frame()
        pass(Motion.SCREEN_MS / 2L)
        assertTrue(there().width < grow.panel.width)
        pass(Motion.SCREEN_MS.toLong())
        frame()
        gone("map-weather-box")
        here("map-weather")
    }

    @Test
    fun `R46 the radar's bar is uncovered from the left as the panel opens`() {
        rainSteps = List(23) { 1.0 }
        chip()
        open()
        settle()
        val box = picture("map-weather-nowcast")
        val scale = box.height / bounds("map-weather-nowcast").height.value
        // Low in the bar, where the light rain's steps are, above the times under it.
        val y = box.height - (21 * scale).toInt()
        val near = (box.width * 0.05f).toInt()
        val far = (box.width * 0.9f).toInt()
        val rain = box.getPixel(far, y)
        close()
        settle()

        open()
        frame()
        pass(176)
        val opening = picture("map-weather-nowcast")
        assertNotEquals("the far end is there at once", rain, opening.getPixel(far, y))
        assertNotEquals("nothing of the bar", opening.getPixel(near, y), opening.getPixel(far, y))

        pass(400)
        assertEquals("never uncovered", rain, picture("map-weather-nowcast").getPixel(far, y))
    }

    /** The first and last column of [image] that differ from its corner. */
    private fun inkedColumns(image: Bitmap): IntRange {
        val empty = image.getPixel(0, 0)
        val inked = (0 until image.width).filter { x -> (0 until image.height).any { image.getPixel(x, it) != empty } }
        return inked.first()..inked.last()
    }

    private var sym by mutableStateOf("cloudy")

    private fun symbol() {
        compose.setContent {
            Box(Modifier.size(96.dp).background(Color.White).testTag("frame"), Alignment.Center) {
                WeatherSymbol(sym, 32.dp)
            }
        }
    }

    private fun framed() = compose.onNodeWithTag("frame").captureToImage().asAndroidBitmap()

    @Test
    fun `R43 a symbol that becomes another goes out to the left as the new one comes from the right`() {
        symbol()

        fun columns() = inkedColumns(framed())
        val cloud = columns()
        change { sym = "fog" }
        val fog = columns()
        change { sym = "cloudy" }
        compose.mainClock.autoAdvance = false

        now { sym = "fog" }
        frame()
        pass(Motion.PANE_MS / 3L)
        val between = columns()
        assertTrue("$between does not reach left of $cloud", between.first < cloud.first)
        assertTrue("$between does not come from right of $cloud and $fog", between.last > maxOf(cloud.last, fog.last))

        pass(Motion.PANE_MS.toLong())
        frame()
        assertEquals("the new one does not land in its place", fog, columns())
    }

    /** How far apart two pictures of one size are. */
    private fun apart(
        one: Bitmap,
        other: Bitmap,
    ): Long {
        var sum = 0L
        for (x in 0 until one.width) {
            for (y in 0 until one.height) {
                val a = one.getPixel(x, y)
                val b = other.getPixel(x, y)
                sum += listOf(16, 8, 0).sumOf { abs((a shr it and 0xFF) - (b shr it and 0xFF)) }
            }
        }
        return sum
    }

    @Test
    fun `R43 a symbol that changes again on its way goes on from where it is`() {
        symbol()
        change { sym = "fog" }
        val fog = framed()
        change { sym = "cloudy" }
        compose.mainClock.autoAdvance = false
        now { sym = "fog" }
        frame()
        pass(Motion.PANE_MS / 3L)

        // To a third weather, and then back to the one before it, each while the last is on its way.
        for (next in listOf("snow", "fog")) {
            val earlier = framed()
            frame()
            val before = framed()
            val step = apart(earlier, before)
            now { sym = next }
            val jump = apart(before, framed())
            assertTrue("$next: a jump of $jump, where a frame's step is $step", jump <= step * 2)
            frame()
            pass(48)
        }

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("it does not come to rest as the fog", 0L, apart(fog, framed()))
    }
}
