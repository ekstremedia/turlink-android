package no.turlink.app.ui.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.ui.theme.LocalStatusGround
import no.turlink.app.ui.theme.StatusGround
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Map overlays share horizontal margins. Bottom sheets span the full width and meet the bottom edge (D92).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapEdgesTest : MapPaneHarness() {
    private val status = StatusGround()

    @Before
    fun still() {
        scale.scaleFactor = 0f
    }

    private val window get() = compose.onRoot().getUnclippedBoundsInRoot()

    private fun near(
        what: String,
        expected: Dp,
        actual: Dp,
    ) = assertTrue("$what: $actual and not $expected", (expected - actual).value in -0.6f..0.6f)

    private fun sheet(tag: String) {
        here(tag)
        val at = bounds(tag)
        near("$tag at the left", 0.dp, at.left)
        near("$tag at the right", window.right, at.right)
        near("$tag at the foot", window.bottom, at.bottom)
    }

    @Test
    fun `a phone's finder, own list and forecast go from edge to edge and to the foot of the screen`() {
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        screen()
        change { model.setFinder(true) }
        sheet("map-finder")
        change { model.setFinder(false) }
        change { model.setMine(true) }
        sheet("map-mine")
        change { model.setMine(false) }
        change { model.cameraRested(rest()) }
        weatherCame()
        change { model.openWeather(alone = true) }
        compose.mainClock.advanceTimeBy(1_000)
        sheet("map-weather-box")
    }

    /** The window's own insets, given to the view the panes are drawn in: the activity's window takes them for itself on the way down. */
    private fun insets(
        bar: Int = 0,
        keyboard: Int = 0,
    ) {
        val given = WindowInsetsCompat.Builder()
        val below = Insets.of(0, 0, 0, bar)
        given.setInsets(WindowInsetsCompat.Type.navigationBars(), below)
        given.setInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars(), below)
        given.setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard)).setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0)
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        change { ViewCompat.dispatchApplyWindowInsets(view, given.build()) }
    }

    /** At this screen's density a pixel is a dp. */
    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-mdpi")
    fun `a sheet's ground goes on under the phone's own bar, and what is in it ends over that`() {
        screen()
        insets(bar = 48)
        change { model.setMine(true) }
        sheet("map-mine")
        change { model.setMine(false) }
        change { model.setFinder(true) }
        sheet("map-finder")
    }

    /** With the keyboard up the list has all that is left of the map, and the tools would lie on it. */
    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-mdpi")
    fun `the tools are away while a phone's list has the keyboard`() {
        screen()
        change { model.setMine(true) }
        here("map-tools")
        insets(keyboard = 300)
        gone("map-tools")
        assertTrue(bounds("map-credits-button").bottom <= bounds("map-mine").top)
        insets()
        here("map-tools")
    }

    /** The sheet keeps the height it opened with: its own, and not that of the one before. */
    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-mdpi")
    fun `the forecast opens with a height of its own each time`() {
        scale.scaleFactor = 1f
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        screen()
        insets(bar = 48)
        change { model.cameraRested(rest()) }
        weatherCame()
        change { model.openWeather(alone = true) }
        compose.mainClock.advanceTimeBy(1_000)
        val first = bounds("map-weather-box").height
        change { model.closeWeather() }
        compose.mainClock.advanceTimeBy(1_000)
        change { model.setLayers(false) }
        change { model.openWeather(alone = true) }
        compose.mainClock.advanceTimeBy(1_000)
        near("the second time", first, bounds("map-weather-box").height)
    }

    @Test
    fun `under the finder's tools the credits have the map's own right edge`() {
        screen()
        change { model.setFinder(true) }
        val tools = bounds("map-tools")
        val credits = bounds("map-credits-button")
        assertTrue("the credits at $credits are under the tools at $tools", credits.top >= tools.bottom)
        near("the credits", tools.right, credits.right)
    }

    @Test
    fun `the layers panel begins at the chip's edge and ends over the scale`() {
        screen()
        change { model.setLayers(true) }
        val panel = bounds("map-layers-menu")
        near("the panel at the left", PaneInset, panel.left)
        near("the panel's top", bounds("map-tools").top, panel.top)
        assertTrue("$panel lies on the scale at ${bounds("map-scale")}", panel.bottom < bounds("map-scale").top)
        assertTrue(panel.right < bounds("map-tools").left)
    }

    @Test
    @Config(qualifiers = "nb-w700dp-h360dp")
    fun `on a low screen the compass and tools stand beside the route column`() {
        screen()
        change { model.cameraMoved(CameraInfo(LatLon(61.62, 8.28), 14.0, 5.0, bearing = 90.0)) }
        assertTrue(bounds("map-compass").top >= bounds("map-tools").bottom)
        here("map-view-share")

        change { model.setFinder(true) }
        val compass = bounds("map-compass")
        near("the compass beside the tools", bounds("map-tools").top, compass.top)
        assertTrue(compass.right <= bounds("map-tools").left)
        gone("map-view-share")
        val list = bounds("map-finder")
        assertTrue(list.right <= compass.left)
        assertTrue(list.right <= bounds("map-tools").left)
        assertTrue(list.right - list.left <= 320.dp)
    }

    @Test
    @Config(qualifiers = "nb-w700dp-h360dp")
    fun `on a phone on its side the layers panel ends over the credits, Esri's among them`() {
        screen()
        change { model.setLayer(MapLayer.SATELLITE) }
        change { model.setLayers(true) }
        val panel = bounds("map-layers-menu")
        assertTrue("$panel lies on ${bounds("map-credits-button")}", panel.bottom <= bounds("map-credits-button").top)
        assertTrue("$panel", panel.height >= FOOT_LEAST)
    }

    @Test
    fun `the phone's own symbols go by the map while the header is away`() {
        compose.setContent { CompositionLocalProvider(LocalStatusGround provides status) { Panes() } }
        compose.waitForIdle()
        assertNull("the header is the app's own ground", status.dark)
        change { following = walking() }
        assertEquals(false, status.dark)
        change { model.setLayer(MapLayer.SATELLITE) }
        assertEquals(true, status.dark)
        change { following = null }
        assertNull(status.dark)
    }

    private fun weatherCame() {
        compose.mainClock.advanceTimeBy(1_000)
        repeat(100) {
            if (model.weather.shown.value == null) {
                Thread.sleep(5)
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                compose.waitForIdle()
            }
        }
    }

    private fun rest() = Rest(LatLon(61.62, 8.28), 8.0, Box(8.0, 61.3, 8.6, 61.9))
}
