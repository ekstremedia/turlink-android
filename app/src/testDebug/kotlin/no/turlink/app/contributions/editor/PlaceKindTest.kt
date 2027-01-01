package no.turlink.app.contributions.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The type grid can scroll without leaving fifteen controls in the form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w320dp-h568dp")
class PlaceKindTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun choiceClosesTheSheetAndReopeningShowsTheNewSelection() {
        var kind by mutableStateOf("parking")
        compose.setContent {
            TurLinkForestTheme(darkTheme = true) {
                PlaceKindRow(kind, true) { kind = it }
            }
        }
        val row = compose.onNodeWithTag("walk-place-kind")
        val hut = compose.onNodeWithTag("walk-place-kind-hut")
        hut.assertDoesNotExist()
        row.assertTextContains("Parkering").performClick()
        compose.onNodeWithTag("walk-place-kind-parking").assertIsSelected()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("walk-place-kind-hut"))
        hut.assertIsDisplayed().performClick()
        hut.assertDoesNotExist()
        row.assertTextContains("Hytte").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("walk-place-kind-hut"))
        hut.assertIsSelected()
    }
}
