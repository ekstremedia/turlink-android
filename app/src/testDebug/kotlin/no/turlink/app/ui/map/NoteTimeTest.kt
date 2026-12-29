package no.turlink.app.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.turlink.app.ui.KeptMap
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A note's time runs only while the note can be seen (R43, D41): the real panes and model on the real map's place under the screens,
 * without the map itself. A sign-in after a log out ends on a map that is built anew, under the sheet it fades in from.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class NoteTimeTest : MapPaneHarness() {
    private var covered by mutableStateOf(true)
    private var emptied by mutableIntStateOf(0)
    private var draw: () -> Unit = {}

    /** The map's place with a screen over it, as after a log out: no map is built yet. */
    private fun behindAScreen() =
        compose.setContent {
            KeptMap(covered = covered, letGo = false, emptied = emptied) { onDrawn ->
                draw = onDrawn
                Panes()
            }
        }

    private fun note() = model.ui.value.note

    @Test
    fun `the welcome's time does not run while a map built anew is still covered`() {
        behindAScreen()
        compose.mainClock.autoAdvance = false
        now {
            covered = false
            model.welcome("Kari")
        }
        compose.mainClock.advanceTimeBy(SLOW_MS)
        assertNotNull("the welcome ran out under the cover", note())

        now { draw() }
        compose.mainClock.advanceTimeBy(NEARLY_SEEN_MS)
        assertNotNull("the welcome had less than its time in view", note())
        here("map-note-welcome")

        compose.mainClock.advanceTimeBy(SLOW_MS - NEARLY_SEEN_MS)
        assertNull("the welcome stayed", note())
    }

    private companion object {
        /** Longer than a note's time (5 s). */
        const val SLOW_MS = 6_000L

        /** Short of it, with room for the cover's fade before the time starts. */
        const val NEARLY_SEEN_MS = 4_500L
    }
}
