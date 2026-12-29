package no.turlink.app.ui.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import no.turlink.app.i18n.AppLocale
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The menu (R43): the web's small pane, grown out of its button without dimming the map, and out of the way the moment it is closed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapMenuTest {
    private val scale =
        object : MotionDurationScale {
            override var scaleFactor = 1f
        }

    @get:Rule
    val compose = createComposeRule(effectContext = scale)

    private var menu by mutableStateOf<MenuState?>(null)
    private var under = 0
    private var closes = 0
    private var opens = 0
    private var themes = 0
    private var gpx = 0
    private val languages = mutableListOf<AppLocale>()

    private val signedIn = MenuState(signedIn = true, language = AppLocale.NB, dark = false)

    private fun screen() =
        compose.setContent {
            TurLinkForestTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    // A button of the map, out from under the menu: at the left.
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .size(48.dp)
                            .clickable { under++ }
                            .testTag("under"),
                    )
                    MapMenu(
                        state = menu,
                        onClose = {
                            closes++
                            menu = null
                        },
                        actions =
                            MenuActions(
                                onProfile = { opens++ },
                                onLogin = {},
                                onSettings = {},
                                onGpx = { gpx++ },
                                onAbout = {},
                                onLogout = {},
                                onLanguage = languages::add,
                                onTheme = { themes++ },
                            ),
                        top = 52.dp,
                    )
                }
            }
        }

    private fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun bounds(tag: String): DpRect = drawn(tag).getUnclippedBoundsInRoot()

    private fun now(change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun halfWay() = compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)

    private fun touch(tag: String) {
        val at =
            drawn(tag)
                .fetchSemanticsNode()
                .boundsInRoot.center
        compose.onRoot().performTouchInput { click(Offset(at.x, at.y)) }
        compose.mainClock.advanceTimeByFrame()
    }

    /** How light the ground is where nothing else is drawn: 1 on the bare white of the test. */
    private fun ground(): Float {
        val image = compose.onRoot().captureToImage()
        return image.toPixelMap()[8, 8].red
    }

    private fun size() = drawn("map-menu-dialog").fetchSemanticsNode().boundsInRoot

    @Test
    fun `signed in it has Profile, GPX tool, Settings, About and Log out in that order, the four languages and the theme`() {
        screen()
        menu = signedIn
        compose.waitForIdle()
        val rows = listOf("map-menu-profile", "map-menu-gpx", "map-menu-settings", "map-menu-about", "map-menu-logout")
        rows.forEach { drawn(it).assertExists() }
        assertEquals("the web's order", rows, rows.sortedBy { bounds(it).top.value })
        listOf("map-menu-login", "map-menu-find", "map-menu-friends", "map-menu-register")
            .forEach { drawn(it).assertDoesNotExist() }
        compose.onNodeWithTag("map-menu-gpx").performClick()
        assertEquals(1, gpx)

        AppLocale.entries.forEach { compose.onNodeWithTag("map-language-${it.tag}").performClick() }
        assertEquals(AppLocale.entries.toList(), languages)
        val nb = compose.onNodeWithTag("map-language-nb").fetchSemanticsNode().config
        assertTrue(nb[SemanticsProperties.Selected])
        val theme = compose.onNodeWithTag("map-theme").fetchSemanticsNode().config
        assertEquals("Bruk mørkt tema", theme[SemanticsProperties.ContentDescription].single())
        compose.onNodeWithTag("map-theme").performClick()
        assertEquals(1, themes)
    }

    @Test
    fun `signed out it has Log in, GPX tool, Settings and About`() {
        screen()
        menu = signedIn.copy(signedIn = false, dark = true)
        compose.waitForIdle()
        listOf("map-menu-login", "map-menu-gpx", "map-menu-settings", "map-menu-about").forEach { drawn(it).assertExists() }
        listOf("map-menu-profile", "map-menu-logout").forEach { drawn(it).assertDoesNotExist() }
        val theme = compose.onNodeWithTag("map-theme").fetchSemanticsNode().config
        assertEquals("Bruk lyst tema", theme[SemanticsProperties.ContentDescription].single())
    }

    @Test
    fun `it grows out of its button at the top right, and the map is not dimmed`() {
        screen()
        drawn("map-menu-dialog").assertDoesNotExist()
        val bare = ground()
        compose.mainClock.autoAdvance = false
        now { menu = signedIn }
        halfWay()
        val half = size()

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val whole = bounds("map-menu-dialog")

        assertEquals("its room to the side", 348.dp, whole.right)
        assertEquals("the same under the header", 64.dp, whole.top)
        assertEquals(244.dp, whole.right - whole.left)
        assertTrue("$half ${size()}", half.width < size().width && half.height < size().height)
        assertEquals(bare, ground(), 0.01f)
    }

    @Test
    fun `closing, it keeps its rows and is out of reach, and the map takes a press at once`() {
        screen()
        menu = signedIn
        compose.waitForIdle()
        touch("under")
        assertEquals("A press outside closes it and does no more", 0 to 1, under to closes)

        menu = signedIn
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        now { menu = null }
        halfWay()

        drawn("map-menu-profile").assertExists()
        compose.onNodeWithTag("map-menu-profile").assertDoesNotExist()
        // Where its row still is, a finger gets nothing.
        touch("map-menu-profile")
        assertEquals(0, opens)
        touch("under")
        assertEquals(1, under)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        drawn("map-menu-dialog").assertDoesNotExist()
    }

    @Test
    fun `asked for again half-way it turns round, and its rows take a press at once`() {
        screen()
        menu = signedIn
        compose.waitForIdle()
        val whole = bounds("map-menu-dialog")
        val drawnWhole = size()
        compose.mainClock.autoAdvance = false
        now { menu = null }
        halfWay()

        now { menu = signedIn }
        assertTrue("$drawnWhole ${size()}", size().width < drawnWhole.width)
        touch("map-menu-profile")
        assertEquals(1, opens)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(whole, bounds("map-menu-dialog"))
    }

    @Test
    fun `with animations removed it is there, and gone, at once`() {
        scale.scaleFactor = 0f
        screen()
        compose.mainClock.autoAdvance = false

        now { menu = signedIn }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(244f, size().width / compose.density.density, 1f)

        now { menu = null }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        drawn("map-menu-dialog").assertDoesNotExist()
    }
}
