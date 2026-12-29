package no.turlink.app.ui.map

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Phase
import no.turlink.app.recording.service.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * No pane of the map lies on another, on a short screen, on a phone on its side and with large text, and no
 * label of the bar is broken in the middle of a word. The real panes and the real model, without the map under them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapLayoutTest : MapPaneHarness() {
    private fun overlap(
        a: DpRect,
        b: DpRect,
    ) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private fun apart(
        a: String,
        b: String,
    ) = assertFalse("$a at ${bounds(a)} lies on $b at ${bounds(b)}", overlap(bounds(a), bounds(b)))

    private fun climbing(phase: Phase = Phase.RECORDING) =
        recording(phase).copy(heights = Numbers.Heights(3, 48.0, 1168.0, Numbers.Profile.Drawn(listOf(1120.0, 1142.0, 1168.0))))

    /** A screen of 640 dp less its two system bars. */
    @Test
    @Config(qualifiers = "nb-w360dp-h568dp")
    fun `on a short screen the layers button stays clear of the walk's controller`() {
        state = climbing()
        screen()

        apart("map-layers", "map-controller")
    }

    @Test
    fun `the walk's controller stays clear of the scale bar`() {
        state = climbing()
        screen()

        apart("map-scale", "map-controller")
    }

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp")
    fun `on its side the review's foot lies clear of the review's card and its close button`() {
        browse = reviewing()
        screen()

        apart("map-review-controller", "map-review")
        apart("map-review-controller", "map-review-close")
    }

    /** A phone on its side less its system bars: there is no room for the whole foot pane under the card, so it stands beside it. */
    @Test
    @Config(qualifiers = "nb-w850dp-h330dp")
    fun `on a low phone on its side the review's foot stands beside the card with Follow in sight`() {
        browse = reviewing()
        screen()

        apart("map-review-controller", "map-review")
        apart("map-review-controller", "map-tools")
        apart("map-review-controller", "map-credits-button")
        // The whole of the button, without scrolling.
        val follow = bounds("map-review-follow")
        val foot = bounds("map-review-controller")
        assertTrue("Follow at $follow is under the edge of $foot", follow.bottom <= foot.bottom)
    }

    @Test
    @Config(qualifiers = "nb-w360dp-h640dp")
    fun `the own list leaves the layers button free`() {
        fontScale = 1.5f
        screen()
        change { model.setMine(true) }

        apart("map-layers", "map-mine")
    }

    @Test
    @Config(qualifiers = "es-w360dp-h800dp")
    fun `with very large text the bar lies clear of the scale bar`() {
        fontScale = 2f
        screen()

        apart("map-scale", "map-dock")
    }

    /** The words of the dialog scroll and its last answers stand still under them, in view on a phone on its side too. */
    @Test
    @Config(qualifiers = "nb-w800dp-h360dp")
    fun `on its side Discard and Back are in view in the finish dialog, on one line`() {
        compose.setContent {
            FinishDialog(NumbersFormat.Text("00:10:00", "1,20 km", "48 m", "1168 m"), "Tur", 1, true, {}, {}, {}, {})
        }

        drawn("map-finish-discard").assertIsDisplayed()
        drawn("map-finish-back").assertIsDisplayed()
        assertEquals(bounds("map-finish-discard").top, bounds("map-finish-back").top)
    }

    /** The window's insets as a phone on its side gives them with the keyboard up: what is left is less than the header takes. */
    private fun keyboardUp(high: Int) {
        val status = Insets.of(0, 52, 0, 0)
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), status)
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), status)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, high))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
        // Handed to the view the panes are drawn in: the activity's window takes them for itself on the way down.
        change { ViewCompat.dispatchApplyWindowInsets((compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view, insets) }
    }

    /** At this screen's density a pixel is a dp: a keyboard of 252 dp on 410 dp, as the emulator's. */
    @Test
    @Config(qualifiers = "nb-w920dp-h410dp-mdpi")
    fun `with the keyboard up on a phone on its side the own list's search and the layers button are whole`() {
        screen()
        change { model.setMine(true) }

        keyboardUp(252)

        val search = bounds("map-mine-search")
        assertTrue("the search field at $search is under the keyboard", search.bottom <= 158.dp)
        drawn("map-mine-search").assertIsDisplayed()
        drawn("map-mine-close").assertIsDisplayed()
        val layers = bounds("map-layers")
        assertTrue("the layers button is squashed: $layers", layers.height >= 44.dp && layers.bottom <= 158.dp)
        apart("map-layers", "map-mine")
    }

    private fun brokenInAWord(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val words = layout.layoutInput.text.text
        val broken = (0 until layout.lineCount - 1).map { words.substring(0, layout.getLineEnd(it)) }
        assertTrue("$text is broken after $broken", broken.all { it.last().isWhitespace() })
        // Not `hasVisualOverflow`: a label narrower than its room counts as overflowing there.
        val cut =
            (0 until layout.lineCount).any { line ->
                layout.isLineEllipsized(line) || layout.getLineLeft(line) < -1 || layout.getLineRight(line) > layout.size.width + 1
            }
        assertFalse("$text is cut", cut || layout.didOverflowHeight)
    }

    /** Both tabs of the finder say their whole words, the second too where the first leaves it room. */
    private fun wholeTabs(
        public: String,
        mine: String,
    ) {
        screen()
        change { model.setFinder(true) }

        listOf(public, mine).forEach(::brokenInAWord)
    }

    /** With letters half as large again there is room for both on one line, and with the largest a long word still has the whole row. */
    @Test
    @Config(qualifiers = "en-w400dp-h800dp")
    fun `with large text a switch of the layers menu stays beside its words`() {
        fontScale = 1.5f
        screen()
        change { model.setLayers(true) }

        val row = bounds("map-layer-heatmap")
        assertTrue("the switch is under the words: $row", row.height < 56.dp)
        listOf("Heatmap", "Precipitation radar").forEach(::brokenInAWord)
    }

    @Test
    @Config(qualifiers = "nb-w320dp-h800dp")
    fun `with very large text no word of the layers menu is broken for its switch`() {
        fontScale = 2f
        screen()
        change { model.setLayers(true) }

        listOf("Varmekart", "Nedbørradar").forEach(::brokenInAWord)
    }

    @Test
    fun `the finder's tabs are whole`() = wholeTabs("Turruter", "Mine og delte")

    @Test
    @Config(qualifiers = "es-w360dp-h800dp")
    fun `the finder's tabs are whole with very large text`() {
        fontScale = 2f
        wholeTabs("Rutas", "Mías y compartidas")
    }

    /** On its side the finder is a column beside the map. */
    @Test
    @Config(qualifiers = "en-w850dp-h360dp")
    fun `the finder's tabs are whole in the column of a phone on its side`() {
        fontScale = 1.5f
        wholeTabs("Routes", "Mine and shared")
    }

    @Test
    @Config(qualifiers = "es-w360dp-h800dp")
    fun `with very large text the bar of a followed route breaks no word in two`() {
        fontScale = 2f
        following = walking(offRoute = true)
        screen()

        brokenInAWord("85\u00a0m hasta la ruta")
    }

    private fun says(
        tag: String,
        name: String,
    ) {
        drawn(tag).assertContentDescriptionEquals(name)
        compose.onNodeWithText(name, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `the finder, the own list and the review close by a cross that has a name`() {
        screen()
        change { model.setFinder(true) }
        says("map-finder-close", "Lukk")
        change { model.setFinder(false) }
        change { model.setMine(true) }
        says("map-mine-close", "Lukk")
        change { model.setMine(false) }
        browse = reviewing()
        says("map-review-close", "Til kartet")
    }

    @Test
    fun `the review's numbers have their names`() {
        browse = reviewing()
        screen()

        listOf("Distanse", "Stigning", "Tid").forEach { compose.onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }
    }

    @Test
    @Config(qualifiers = "es-w360dp-h800dp", fontScale = 2f)
    fun `with very large text no label of the bar is cut or broken inside a word`() {
        fontScale = 2f
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0))
        screen()

        listOf("Buscar rutas", "Grabar ruta", "Dibujar ruta").forEach(::brokenInAWord)
    }

    /** As on the web: a known position alone says "GPS", and the Maestro flows press the button before they read a number. */
    @Test
    fun `the position button says how exact it is only while the map follows`() {
        screen()
        change { model.onPosition(Position(LatLon(61.6, 8.3), 12.0, null)) }

        drawn("map-accuracy").assertTextEquals("GPS")

        // What a press does once the screen has the permission.
        change { model.locate() }

        drawn("map-accuracy").assertTextEquals("± 12 m")
    }
}
