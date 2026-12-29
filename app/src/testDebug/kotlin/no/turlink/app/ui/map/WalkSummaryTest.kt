package no.turlink.app.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import no.turlink.app.stats.Values
import no.turlink.app.trips.WalkStats
import no.turlink.app.trips.WalkStatsPanel
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R41 and R45. The owner's controls and the distinction between unknown, measured zero, and device totals. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h640dp")
class WalkSummaryTest {
    @get:Rule
    val compose = createComposeRule()

    private val values = Values(5000, 3600, null, 0)

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    @Test
    fun `the private statistics dialog offers a retry, a weight link and the current calendar switch`() {
        var panel by mutableStateOf(WalkStatsPanel(failed = true))
        var profile = false
        var closed = false
        compose.setContent {
            TurLinkForestTheme {
                WalkStatsDialog(
                    panel,
                    onRetry = { panel = WalkStatsPanel(WalkStats(true, values)) },
                    onChange = { panel = WalkStatsPanel(WalkStats(it, values)) },
                    onProfile = { profile = true },
                    onClose = { closed = true },
                )
            }
        }
        node("trip-stats").assertDoesNotExist()
        node("trip-stats-retry").performClick()
        node("trip-walk-summary").assertExists()
        compose.onNodeWithText("Not measured", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("0 m", useUnmergedTree = true).assertExists()
        node("trip-stats").performScrollTo().assertIsOn().performClick()
        node("trip-stats").assertIsOff()
        node("trip-stats-weight").performScrollTo().performClick()
        node("trip-stats-close").assertIsDisplayed().performClick()
        assertTrue(profile && closed)
    }

    @Test
    fun `a local save has no server controls, and server totals replace the device figures after upload`() {
        var note by mutableStateOf(SavedNote("w", null, false, null, LocalRecording(6200.0, 4000)))
        var opened = false
        compose.setContent {
            TurLinkForestTheme { SavedWalkNote(note, "en", onOpen = { opened = true }, onClose = {}) }
        }
        node("map-saved-local").assertIsDisplayed()
        node("map-saved-summary").assertDoesNotExist()
        node("map-saved-stats").assertDoesNotExist()
        compose.runOnIdle { note = SavedNote("w", null, true, values.copy(calories = 196), null) }
        node("map-saved-summary").assertIsDisplayed()
        node("map-saved-local").assertDoesNotExist()
        compose.onNodeWithText("≈ 196 kcal", useUnmergedTree = true).assertExists()
        node("map-saved-stats").performClick()
        assertTrue(opened)
    }
}
