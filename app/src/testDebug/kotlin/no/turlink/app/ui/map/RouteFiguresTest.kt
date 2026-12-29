package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The figures of a previewed route: one row with even room, or whole under one another where there is none for that. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w400dp-h800dp")
class RouteFiguresTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var wide by mutableStateOf(368.dp)
    private var scale by mutableStateOf(1f)
    private val three =
        listOf(
            RouteFigure("a", "Samlet lengde", "123,5\u00a0km"),
            RouteFigure("b", "Strekninger", "87"),
            RouteFigure("c", "Langs vei", "1,8\u00a0km"),
        )

    private fun shown(figures: List<RouteFigure> = three) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(wide)) { RouteFigures(figures) }
            }
        }
    }

    private fun box(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun label(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    fun `they stand in one row, the first at the edge, each measure over its own word`() {
        shown()
        assertEquals(1, three.map { box(it.tag).top }.distinct().size)
        assertEquals(0.dp, box("a").left)
        for (figure in three) {
            assertEquals(figure.label, box(figure.tag).left, label(figure.label).left)
            assertTrue(box(figure.tag).bottom <= label(figure.label).top + 1.dp)
        }
        val lefts = three.map { box(it.tag).left }
        assertTrue("$lefts", lefts == lefts.sorted() && lefts.distinct().size == 3)
    }

    @Test
    fun `where there is no room for a row they go on under one another, and none is cut or outside`() {
        shown()
        for ((room, text) in listOf(328.dp to 1f, 280.dp to 1.3f, 328.dp to 2f, 240.dp to 2f)) {
            wide = room
            scale = text
            compose.waitForIdle()
            for (figure in three) {
                val measure = box(figure.tag)
                assertTrue("$figure at $measure in $room, text $text", measure.left >= 0.dp && measure.right <= room + 1.dp)
                assertTrue("$figure is $measure", measure.width > 0.dp)
            }
        }
        // At the last of them the row is broken, and what begins a line stands at the edge.
        assertTrue(box("c").top > box("a").top)
        assertEquals(
            1,
            three
                .map { box(it.tag) }
                .groupBy { it.top }
                .values
                .map { row -> row.minOf { it.left } }
                .distinct()
                .size,
        )
    }

    @Test
    fun `one alone stands at the edge`() {
        shown(three.take(1))
        assertEquals(0.dp, box("a").left)
    }
}
