package no.turlink.app.ui.theme

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The one shared motion (R43): its numbers, and what comes and goes with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class MotionTest {
    @get:Rule
    val compose = createComposeRule()

    private var shown by mutableStateOf<String?>("first")
    private var presses by mutableIntStateOf(0)

    /** The screen reader's tree: what is out of reach is not in it. */
    private fun read(tag: String) = compose.onNodeWithTag(tag)

    /** What is drawn, reachable or not. */
    private fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun bounds(tag: String): DpRect = drawn(tag).getUnclippedBoundsInRoot()

    /** A finger on the middle of where [tag] is drawn now: it goes to whatever takes it there. */
    private fun press(tag: String) {
        val at = drawn(tag).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { click(Offset(at.x, at.y)) }
    }

    /** A pane of 100 x 80 dp against [edge], showing [shown]; a press on it counts, and does [onPress]. */
    private fun pane(
        edge: Motion.Edge = Motion.Edge.BOTTOM,
        onPress: () -> Unit = {},
    ) = compose.setContent {
        Box(Modifier.fillMaxSize()) {
            MotionPane(shown, Motion.slideIn(edge), Motion.slideOut(edge), Modifier.align(at(edge))) { value ->
                Box(
                    Modifier
                        .size(100.dp, 80.dp)
                        .clickable {
                            presses++
                            onPress()
                        }.testTag("pane"),
                ) { BasicText(value) }
            }
        }
    }

    private fun at(edge: Motion.Edge): Alignment =
        when (edge) {
            Motion.Edge.TOP -> Alignment.TopCenter
            Motion.Edge.BOTTOM -> Alignment.BottomCenter
            Motion.Edge.LEFT -> Alignment.CenterStart
            Motion.Edge.RIGHT -> Alignment.CenterEnd
        }

    /** Stops the clock, takes the pane away and lets it get half-way. */
    private fun halfGone() {
        compose.mainClock.autoAdvance = false
        now { shown = null }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
    }

    /** A change while the clock stands still, as far as the screen: told to Compose, and drawn. */
    private fun now(change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    @Test
    fun `there is one curve that starts and lands softly, and three lengths (R43)`() {
        val specs = listOf(Motion.small<Float>(), Motion.pane<Float>(), Motion.screen<Float>())
        assertEquals(listOf(180, 250, 320), specs.map { it.durationMillis })
        specs.forEach {
            assertEquals(Motion.Ease, it.easing)
            assertEquals(0, it.delay)
        }
        assertEquals(Motion.SMALL_MS, Motion.small<Float>(delayMillis = Motion.SMALL_MS).delay)
        assertTrue(Motion.Ease.transform(0.1f) < 0.05f)
        assertTrue(Motion.Ease.transform(0.9f) > 0.95f)
    }

    @Test
    fun `it shows what it is given, and nothing when it is given nothing`() {
        shown = null
        pane()
        drawn("pane").assertDoesNotExist()
        shown = "first"
        compose.onNodeWithText("first").assertIsDisplayed()
        shown = "second"
        compose.onNodeWithText("second").assertIsDisplayed()
        shown = null
        compose.waitForIdle()
        drawn("pane").assertDoesNotExist()
    }

    @Test
    fun `on its way out it keeps its last content, and cannot be pressed or read (R43)`() {
        pane()
        read("pane").assertIsDisplayed()
        halfGone()

        compose.onNodeWithText("first", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("first").assertDoesNotExist()
        read("pane").assertDoesNotExist()
        press("pane")
        frame()
        assertEquals(0, presses)

        compose.mainClock.advanceTimeBy(Motion.PANE_MS.toLong())
        drawn("pane").assertDoesNotExist()
    }

    @Test
    fun `it slides out over its own edge, without fading, and takes what stops the fingers with it`() {
        var edge by mutableStateOf(Motion.Edge.BOTTOM)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Motion.Edge.entries.forEach {
                    MotionPane(shown.takeIf { _ -> edge == it }, Motion.slideIn(it), Motion.slideOut(it), Modifier.align(at(it))) {
                        Box(Modifier.size(100.dp, 80.dp).clickable { presses++ }.testTag("pane-${edge.name}"))
                    }
                }
            }
        }
        for (next in Motion.Edge.entries) {
            compose.mainClock.autoAdvance = true
            edge = next
            val tag = "pane-${next.name}"
            compose.waitForIdle()
            val whole = bounds(tag)
            compose.mainClock.autoAdvance = false
            now { shown = null }
            compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
            val half = bounds(tag)
            val moved = (half.left - whole.left) to (half.top - whole.top)
            when (next) {
                Motion.Edge.TOP -> assertTrue("$next $moved", moved.first == 0.dp && moved.second < (-8).dp)
                Motion.Edge.BOTTOM -> assertTrue("$next $moved", moved.first == 0.dp && moved.second > 8.dp)
                Motion.Edge.LEFT -> assertTrue("$next $moved", moved.first < (-8).dp && moved.second == 0.dp)
                Motion.Edge.RIGHT -> assertTrue("$next $moved", moved.first > 8.dp && moved.second == 0.dp)
            }
            // Where it is now, as far as it is still on the screen, a finger gets nothing from it.
            press(tag)
            frame()
            assertEquals(0, presses)
            compose.mainClock.advanceTimeBy(Motion.PANE_MS.toLong())
            drawn(tag).assertDoesNotExist()
            shown = "first"
        }
    }

    @Test
    fun `a quick second press on a button that closes its pane does nothing`() {
        pane(onPress = { shown = null })
        compose.mainClock.autoAdvance = false
        press("pane")
        frame()
        press("pane")
        frame()
        assertEquals(1, presses)
    }

    @Test
    fun `asked back half-way it turns round from where it is, and can be pressed at once (R43)`() {
        pane()
        val whole = bounds("pane")
        halfGone()
        val half = bounds("pane")
        assertTrue("$half", half.top > whole.top)

        now { shown = "back" }
        val turned = bounds("pane")
        // Not jumped: neither home again nor started over from outside the screen.
        assertTrue("$whole $half $turned", turned.top > whole.top && turned.top - half.top < 30.dp)
        press("pane")
        frame()
        assertEquals(1, presses)
        read("pane").assertIsDisplayed()
        compose.onNodeWithText("back").assertIsDisplayed()

        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(whole, bounds("pane"))
    }

    @Test
    fun `coming in it can be pressed before it has arrived`() {
        shown = null
        pane()
        compose.mainClock.autoAdvance = false
        now { shown = "first" }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        press("pane")
        frame()
        assertEquals(1, presses)
    }

    @Test
    fun `of two panes trading places, the one going out is under the one coming in`() {
        var second by mutableStateOf(true)
        var under by mutableIntStateOf(0)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                // Fades leave both where they are, one over the other.
                MotionPane(!second, fadeIn(Motion.pane()), fadeOut(Motion.pane()), leavesUnder = true) {
                    Box(Modifier.size(100.dp, 200.dp).clickable { under++ }.testTag("first"))
                }
                // Written last, so on top, unless going out puts it under.
                MotionPane(second, fadeIn(Motion.pane()), fadeOut(Motion.pane()), leavesUnder = true) {
                    Box(Modifier.size(100.dp, 200.dp).clickable { presses++ }.testTag("second"))
                }
            }
        }
        compose.mainClock.autoAdvance = false
        now { second = false }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        drawn("second").assertExists()
        press("first")
        frame()
        assertEquals(1, under)
        assertEquals(0, presses)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `a keyboard loses what it had on a pane that goes, and cannot get it back`() {
        val focus = FocusRequester()
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            MotionPane(shown != null, Motion.growIn(), Motion.shrinkAway()) {
                Box(
                    Modifier
                        .size(80.dp)
                        .focusRequester(focus)
                        .clickable { presses++ }
                        .testTag("button"),
                )
            }
        }
        compose.runOnIdle {
            input.requestInputMode(InputMode.Keyboard)
            focus.requestFocus()
        }
        drawn("button").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, presses)

        compose.mainClock.autoAdvance = false
        now { shown = null }
        frame()
        drawn("button").assertIsNotFocused()
        compose.runOnIdle { focus.requestFocus() }
        frame()
        drawn("button").assertIsNotFocused().performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, presses)
    }
}
