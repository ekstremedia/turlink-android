package no.turlink.app.ui.map

import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.map.details
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A tap outside the forecast (R46) and the layers panel (R35) closes them, and does its own work too. A drag and a pinch do not. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class TapOutsideTest : MapPaneHarness() {
    private fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun forecast() {
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        screen()
        change { model.cameraRested(Rest(LatLon(61.62, 8.28), 12.0, Box(8.2, 61.57, 8.36, 61.67))) }
        repeat(100) {
            if (model.weather.shown.value == null) {
                idle(100)
                Thread.sleep(5)
            }
        }
        idle(1000)
        press("map-weather")
        idle(1000)
        here("map-weather-box")
    }

    private fun layers() {
        screen()
        change { model.setLayers(true) }
        idle(1000)
        here("map-layers-menu")
    }

    private val forecastOpen get() = model.ui.value.weather
    private val layersOpen get() = model.ui.value.layers

    /** A place on the map that no pane lies on, at the left under the header. */
    private fun ground() = with(compose.density) { Offset(40.dp.toPx(), 110.dp.toPx()) }

    /** The map beside the layers panel, which leaves a phone no more of it than what is under the tools. */
    private fun besidePanel() = with(compose.density) { Offset(335.dp.toPx(), 420.dp.toPx()) }

    // ---- The forecast

    @Test
    fun `R46 a tap on the map closes the forecast`() {
        forecast()

        compose.onRoot().performTouchInput { click(ground()) }
        idle(1000)

        assertEquals("the map had its tap too", 1, mapPresses)
        gone("map-weather-box")
        here("map-weather")
    }

    @Test
    fun `R46 a tap on a tool closes the forecast and does the tool's own work`() {
        forecast()
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)

        press("map-layers")
        idle(500)

        assertFalse(forecastOpen)
        assertTrue(layersOpen)
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    private fun moved() = runBlocking { withTimeoutOrNull(100) { model.commands.first() } }

    @Test
    fun `R46 a zoom button closes the forecast and zooms, and stands clear of the sheet`() {
        forecast()
        val zoom = bounds("map-zoom-out")
        assertTrue("$zoom lies on ${bounds("map-weather-box")}", zoom.bottom <= bounds("map-weather-box").top)

        press("map-zoom-out")

        assertFalse(forecastOpen)
        assertEquals(MapCommand.ZoomOut, moved())
    }

    @Test
    fun `R35 a zoom button closes the layers panel and zooms`() {
        layers()

        press("map-zoom-in")

        assertFalse(layersOpen)
        assertEquals(MapCommand.ZoomIn, moved())
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w800dp-h360dp")
    fun `R35 on a phone on its side the zoom buttons are in the layers panel, and leave it open`() {
        layers()
        gone("map-zoom-in", "map-zoom-out")

        compose.onNodeWithTag("map-layers-zoom-out").performScrollTo().performClick()
        idle(500)

        assertTrue(layersOpen)
        assertEquals(MapCommand.ZoomOut, moved())
    }

    @Test
    fun `R46 a tap in the header closes the forecast and opens the menu`() {
        forecast()

        press("map-menu")

        assertFalse(forecastOpen)
        assertTrue(model.ui.value.menu)
    }

    @Test
    fun `R46 a tap on the bar closes the forecast, also while a walk is recorded`() {
        change { state = recording() }
        forecast()

        touch("map-controller")

        assertFalse(forecastOpen)
    }

    @Test
    fun `R35 one tap toggles the panel and only a base map choice switches style`() {
        screen()
        repeat(2) {
            press("map-layers")
            idle(500)
            here("map-layers-menu")
            assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)

            press("map-layers")
            idle(500)
            gone("map-layers-menu")
            assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
        }
        press("map-layers")
        idle(500)
        press("map-layer-satellite")
        idle(500)
        gone("map-layers-menu")
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)

        press("map-layers")
        idle(500)
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
        press("map-layer-outdoor")
        idle(500)
        gone("map-layers-menu")
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `R46 a drag and a pinch outside leave the forecast open`() {
        forecast()

        compose.onRoot().performTouchInput { swipe(ground(), ground() + Offset(200f, 60f)) }
        assertTrue("a drag on the map closed it", forecastOpen)
        compose.onRoot().performTouchInput {
            pinch(ground(), ground() + Offset(-30f, 0f), ground() + Offset(90f, 0f), ground() + Offset(150f, 0f))
        }
        assertTrue("a pinch closed it", forecastOpen)
        val tool = bounds("map-tools")
        compose.onRoot().performTouchInput {
            val from = Offset(((tool.left + tool.right) / 2).toPx(), ((tool.top + tool.bottom) / 2).toPx())
            swipe(from, from - Offset(300f, 0f))
        }
        assertTrue("a drag from a tool closed it", forecastOpen)
    }

    @Test
    fun `R46 a tap and a scroll in the forecast leave it open`() {
        forecast()

        compose.onNodeWithTag("map-weather-box").performTouchInput { click(center) }
        compose.onNodeWithTag("map-weather-box").performTouchInput { swipe(center, center - Offset(0f, 200f)) }
        idle(500)

        here("map-weather-box")
        assertTrue(forecastOpen)
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w1280dp-h800dp-land")
    fun `R46 on a wide screen it is the same`() {
        forecast()

        compose.onNodeWithTag("map-weather-box").performTouchInput { click(center) }
        assertTrue(forecastOpen)
        press("map-layers")
        assertFalse(forecastOpen)
    }

    @Test
    fun `R46 what a screen reader presses closes nothing by itself`() {
        forecast()

        compose.onNodeWithTag("map-layers").performSemanticsAction(SemanticsActions.OnClick)
        idle(500)

        assertTrue(forecastOpen)
    }

    // ---- The layers panel

    @Test
    fun `R35 a tap on the map closes the layers panel`() {
        layers()

        compose.onRoot().performTouchInput { click(besidePanel()) }
        idle(1000)

        gone("map-layers-menu")
    }

    @Test
    fun `R35 a tap in the header closes the layers panel and opens the menu`() {
        layers()

        press("map-menu")

        assertFalse(layersOpen)
        assertTrue(model.ui.value.menu)
    }

    @Test
    fun `R35 a press on its own button closes the layers panel and leaves the base map`() {
        layers()

        press("map-layers")
        idle(500)

        assertFalse(layersOpen)
        assertEquals(MapLayer.OUTDOOR, model.settings.value.layer)
    }

    @Test
    fun `R35 a switch in the layers panel, and a drag on the map, leave it open`() {
        layers()

        compose.onNodeWithTag("map-layer-huts").performScrollTo()
        press("map-layer-huts")
        idle(500)
        assertFalse(model.settings.value.details.huts)
        assertTrue(layersOpen)
        compose.onRoot().performTouchInput { swipe(besidePanel(), besidePanel() + Offset(0f, 200f)) }
        assertTrue(layersOpen)
    }

    // ---- What is under the finger

    @Test
    fun `a tap on the map says whether it closed something, for the warned areas under it`() {
        forecast()

        change { assertTrue(model.mapTapped()) }
        assertFalse(forecastOpen)
        change { assertFalse(model.mapTapped()) }

        change { model.setLayers(true) }
        change { assertTrue(model.mapTapped()) }
        assertFalse(layersOpen)
    }

    // ---- What covers the foot of the map

    @Test
    fun `the forecast covers the foot of the map only while it is open`() {
        assertEquals(700, footCovered(finder = null, forecast = 700, forecastOpen = true, trimmer = null))
        // Its sheet is still sliding out: a route that is framed now has the whole map.
        assertEquals(0, footCovered(finder = null, forecast = 700, forecastOpen = false, trimmer = null))
        assertEquals(500, footCovered(finder = 500, forecast = 700, forecastOpen = true, trimmer = null))
        assertEquals(300, footCovered(finder = null, forecast = 0, forecastOpen = false, trimmer = 300))
        assertEquals(300, footCovered(finder = null, forecast = 700, forecastOpen = false, trimmer = 300))
    }
}
