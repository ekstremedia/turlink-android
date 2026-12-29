package no.turlink.app.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What comes and goes on a page makes its room and gives it back softly (R43): nothing under it jumps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ComeAndGoTest {
    @get:Rule
    val compose = createComposeRule()

    private fun top(tag: String) =
        compose
            .onNodeWithTag(tag)
            .getUnclippedBoundsInRoot()
            .top.value

    /** Where [tag] is at every frame of what [change] sets going. */
    private fun way(
        tag: String,
        change: () -> Unit,
    ): List<Float> {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread(change)
        val tops = mutableListOf(top(tag))
        repeat(FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            tops += top(tag)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return tops + top(tag)
    }

    /** It gets from its first place to its last in many small steps, and never the other way. */
    private fun softly(
        tops: List<Float>,
        by: Float,
    ) {
        assertEquals("the whole way", by, tops.last() - tops.first(), 0.5f)
        val steps = tops.zipWithNext { a, b -> (b - a) * if (by < 0) -1 else 1 }
        assertTrue("it goes one way: $tops", steps.all { it >= -0.5f })
        assertTrue("no step is the whole way: $tops", steps.max() < kotlin.math.abs(by) / 2)
    }

    @Test
    fun `a line opens and closes with its own room, and what is under it follows softly`() {
        var line by mutableStateOf<String?>(null)
        compose.setContent {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column {
                    Box(Modifier.height(40.dp).fillMaxWidth())
                    Unfolding(line) { Box(Modifier.height(60.dp).fillMaxWidth().testTag("line")) { Text(it) } }
                }
                Box(Modifier.height(40.dp).fillMaxWidth().testTag("under"))
            }
        }
        softly(way("under") { line = "Lagret" }, 60f)
        softly(way("under") { line = null }, -60f)
        compose.onAllNodesWithTag("line").assertCountEquals(0)
    }

    @Test
    fun `a row that goes closes up where it stood, one that comes opens in its place, and the first rows are there at once`() {
        var rows by mutableStateOf(listOf("a", "b", "c"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Column {
                KeptRows(rows, id = { it }) { Box(Modifier.height(50.dp).fillMaxWidth().testTag(it)) }
                Box(Modifier.height(40.dp).fillMaxWidth().testTag("under"))
            }
        }
        assertEquals("nothing opens with the list", 150f, top("under"), 0.5f)
        softly(way("c") { rows = listOf("a", "c") }, -50f)
        compose.onAllNodesWithTag("b").assertCountEquals(0)
        softly(way("a") { rows = listOf("new", "a", "c") }, 50f)
        assertEquals(0f, top("new"), 0.5f)
    }

    @Test
    fun `things that trade places in one place go from the one's height to the other's`() {
        var loaded by mutableStateOf(false)
        compose.setContent {
            Column {
                Trading(loaded) { Box(Modifier.height(if (it) 240.dp else 40.dp).fillMaxWidth()) }
                Box(Modifier.height(40.dp).fillMaxWidth().testTag("under"))
            }
        }
        softly(way("under") { loaded = true }, 200f)
    }

    /** A list that is loaded stays that one thing when a row of it changes: it is drawn anew, and nothing fades. */
    @Test
    fun `what changes within one kind is drawn at once`() {
        var state by mutableStateOf("rows" to 1)
        compose.setContent { Trading(state, kind = { it.first }) { Text("${it.second}", Modifier.testTag("words-${it.second}")) } }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { state = "rows" to 2 }
        compose.waitForIdle()
        // Well before a fade of 250 ms would be over.
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        // What leaves is out of reach, and is not found at all without this.
        compose.onAllNodesWithTag("words-1", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("words-2").assertExists()
    }

    @Test
    fun `a row that is gone keeps its place after the one it stood after`() {
        assertEquals(listOf("a", "b", "c"), keepPlaces(listOf("a", "b", "c"), listOf("a", "c")))
        assertEquals("the first ones", listOf("a", "b", "c"), keepPlaces(listOf("a", "b", "c"), listOf("c")))
        assertEquals("with a new one first", listOf("new", "a", "b", "c"), keepPlaces(listOf("a", "b", "c"), listOf("new", "a", "c")))
        assertEquals("in the new order", listOf("c", "a", "b"), keepPlaces(listOf("a", "b", "c"), listOf("c", "a")))
        assertEquals("all of them", listOf("a", "b"), keepPlaces(listOf("a", "b"), emptyList()))
        assertEquals("none before", listOf("a"), keepPlaces(emptyList(), listOf("a")))
    }

    private companion object {
        /** A little more than a pane's 250 ms. */
        const val FRAMES = 20
    }
}
