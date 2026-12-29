package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import no.turlink.app.sync.Reply
import no.turlink.app.trips.TrimEnds
import no.turlink.app.trips.TrimProblem
import no.turlink.app.trips.TrimSubject
import no.turlink.app.trips.Trimming
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The trimmer's panel (R44): the two handles, the steps, and what it says of each end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp")
class TrimPanelTest {
    @get:Rule
    val compose = createComposeRule()

    /** Eleven fixes, 100 m and a minute apart. Made up. */
    private val subject: TrimSubject =
        (0..10).let { n ->
            fun row(value: (Int) -> Any) = n.joinToString(",", "[", "]") { value(it).toString() }
            val body =
                """{"trip":{"uuid":"u1","access":"owner","started_at_ms":0,"ended_at_ms":600000},
                "track":{"lat":${row { 60 + it * 100.0 / 111_195 }},"lon":${row { 10.0 }},"ele":${row { "null" }},"starts":[0],
                "t":${row { it * 60_000L }},"seq":${row { it }}}}"""
            TrimSubject.of(Reply(200, JSONObject(body)))!!
        }

    private var trimming by mutableStateOf(Trimming("u1", subject).counted())
    private var asked = 0

    private fun Trimming.counted() =
        copy(
            measured =
                ends to subject!!.measures.measure(ends.at(TrimEnds.End.FROM, 10), ends.at(TrimEnds.End.TO, 10))!!,
        )

    private fun panel() =
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                TrimPanel(
                    trimming,
                    "en",
                    scrolls = 500.dp,
                    actions =
                        TrimActions(
                            onMove = { end, index -> trimming = trimming.copy(ends = trimming.ends.moved(end, index, 10)).counted() },
                            onCancel = {},
                            onAsk = { asked++ },
                            onSave = {},
                            onRetry = {},
                        ),
                    Modifier.align(Alignment.BottomCenter),
                )
            }
        }

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    @Test
    fun `nothing is cut at first, and Save waits for a handle to be moved`() {
        panel()
        node("trim-lost-from").assertTextEquals("Nothing is cut")
        node("map-trim-save").assertIsNotEnabled()
        node("trim-from-back").assertIsNotEnabled()
        node("trim-to-on").assertIsNotEnabled()

        node("trim-to-back").performClick()
        assertEquals(TrimEnds(to = 9), trimming.ends)
        node("trim-lost-to").assertTextEquals("Cut: 0.10\u00a0km\u00a0· 00:01:00")
        node("trim-kept-time").assertTextEquals("00:09:00")
        node("map-trim-save").assertIsEnabled().performClick()
        assertEquals(1, asked)

        node("trim-to-on").performClick()
        assertEquals(TrimEnds(), trimming.ends)
        node("map-trim-save").assertIsNotEnabled()
    }

    @Test
    fun `each handle is dragged to the fix under the finger and stops at the other one`() {
        panel()
        val track = node("trim-profile").getUnclippedBoundsInRoot().let { it.right - it.left }
        node("trim-handle-from").performTouchInput {
            down(center)
            moveBy(Offset(viewConfiguration.touchSlop + 1, 0f))
            moveBy(Offset((track * 0.3f).toPx() - viewConfiguration.touchSlop - 1, 0f))
            up()
        }
        assertEquals(TrimEnds(from = 3), trimming.ends)
        node("trim-handle-to").performTouchInput {
            down(center)
            moveBy(Offset(-viewConfiguration.touchSlop - 1, 0f))
            moveBy(Offset(-track.toPx(), 0f))
            up()
        }
        assertEquals(TrimEnds(from = 3, to = 4), trimming.ends)
        // Each lies outside its end, so that the finger finds both when they are as near as they get.
        val from = node("trim-handle-from").getUnclippedBoundsInRoot()
        val to = node("trim-handle-to").getUnclippedBoundsInRoot()
        assertTrue("$from $to", from.right <= to.left)
        assertTrue("$from", from.right - from.left >= 47.5.dp)
    }

    @Test
    fun `a screen reader's step moves a handle at least one fix`() {
        panel()
        node("trim-handle-from").performSemanticsAction(SemanticsActions.SetProgress) { it(0.02f) }
        assertEquals(TrimEnds(from = 1), trimming.ends)
        node("trim-handle-to").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(TrimEnds(from = 1, to = 5), trimming.ends)
    }

    @Test
    fun `no answer offers to look again and not to save, and a refusal offers to save`() {
        panel()
        trimming = trimming.copy(ends = TrimEnds(to = 5), problem = TrimProblem.UNKNOWN).counted()
        node("map-trim-problem").assertIsDisplayed()
        node("map-trim-retry").assertIsEnabled()
        node("map-trim-save").assertDoesNotExist()
        trimming = trimming.copy(problem = TrimProblem.REFUSED)
        node("map-trim-save").assertIsEnabled()
        node("map-trim-retry").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun `everything is in view on a small phone in the longest language`() {
        panel()
        listOf("trim-from-back", "trim-to-on", "trim-lost-to", "map-trim-cancel", "map-trim-save", "trim-kept-ascent").forEach {
            node(it).assertIsDisplayed()
        }
    }
}
