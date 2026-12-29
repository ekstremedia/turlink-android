package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Large text in the site's face, which is wide (D62): no number is squeezed to a letter a line, and Record breaks between words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "es-w360dp-h800dp", fontScale = 2f)
class LargeTextTest {
    private companion object {
        val DIALOG_CONTENT = 264.dp
        val PHONE = 360.dp
    }

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `with large text every label of the finish dialog stays on one line`() {
        compose.setContent {
            TurLinkForestTheme(darkTheme = false) {
                // As wide as the dialog's content on a 360 dp phone. The dialog itself never settles under Robolectric.
                Box(Modifier.width(DIALOG_CONTENT)) { FinishNumbers(NumbersFormat.Text("00:01:07", "0,66 km", "0 m", "1167 m")) }
            }
        }

        val heights =
            listOf("Tiempo", "Distancia", "Ascenso", "Altitud").map { label ->
                val bounds = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                label to (bounds.bottom - bounds.top).value
            }

        heights.forEach { (label, high) -> assertEquals("$label on one line", heights.first().second, high, 1f) }
    }

    @Test
    fun `with large text the Record button of the bar breaks between its words only`() {
        compose.setContent {
            TurLinkForestTheme(
                darkTheme = false,
            ) { Box(Modifier.width(PHONE)) { Dock(BarForm.of(360, 800), 0, {}, {}, {}) } }
        }

        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText("Grabar ruta", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }

        val layout = layouts.single()
        val words = layout.layoutInput.text.text
        val broken = (0 until layout.lineCount - 1).map { words.substring(0, layout.getLineEnd(it)) }
        assertTrue("broken after $broken", broken.all { it.last().isWhitespace() })
    }
}
