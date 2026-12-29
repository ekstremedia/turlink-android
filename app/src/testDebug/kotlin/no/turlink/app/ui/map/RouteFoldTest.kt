package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.breaksAtHyphens
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The panel's narrowest place with the largest text: the column of a phone on its side. No word is broken in two. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "es-w800dp-h360dp")
class RouteFoldTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun shown(
        wide: Int,
        content: @Composable () -> Unit,
    ) = compose.setContent {
        TurLinkForestTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(wide.dp)) { content() }
            }
        }
    }

    /** [text] as it is laid out, line by line. */
    private fun lines(text: String): List<String> {
        val laid = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(laid)
        return laid.single().run { (0 until lineCount).map { text.substring(getLineStart(it), getLineEnd(it)).trim() } }
    }

    private fun whole(text: String) = assertEquals("${lines(text)}", text.split(' '), lines(text).flatMap { it.split(' ') })

    @Test
    fun `the title of a strip keeps its words whole`() {
        shown(296) { RouteFold(R.drawable.ic_web_triangle_alert, "Skogbrannfare 2: Gult nivå", null, "x", look = FoldLook.WARNING) {} }
        whole("Skogbrannfare 2: Gult nivå")
    }

    @Test
    fun `the word of the way back does too, beside the star and the cross`() {
        val head = PaneHead(2, "Mías y compartidas", "Volver", "route-back") {}
        shown(328) { FinderPane(FinderTab.MINE, 0, 300.dp, {}, {}, star = PaneStar(false) {}, head = head, public = {}, mine = {}) }
        whole("Mías y compartidas")
    }

    /** Android by itself set "Juvvasshytta-Stygg" over "ebrean". */
    @Test
    fun `a route's name goes to the next line after its hyphen`() {
        shown(260) { RouteRowView("Juvvasshytta-Styggebrean", emptyList(), emptyList(), "route-row-a") {} }
        val name = "Juvvasshytta-Styggebrean".breaksAtHyphens()
        assertEquals(listOf("Juvvasshytta-", "Styggebrean"), lines(name).map { it.trim('\u200B') })
        assertEquals("a number is left as it is", "Etappe 3-4", "Etappe 3-4".breaksAtHyphens())
    }
}
