package no.turlink.app.ui.map

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The weather's chip and panel among the other panes (R46): where they stand, what they say and what takes them away. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class WeatherPanesTest : MapPaneHarness() {
    private val asked = mutableListOf<WeatherCell>()

    private fun answering() {
        weather =
            WeatherApi { cell ->
                asked += cell
                Reply(200, weatherAnswer())
            }
    }

    private fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** The map comes to rest on a made-up place, and the answer for it arrives. */
    private fun rest() {
        change { model.cameraRested(Rest(LatLon(61.62, 8.28), 12.0, Box(8.2, 61.57, 8.36, 61.67))) }
        repeat(100) {
            idle(100)
            if (model.weather.shown.value != null) return
            Thread.sleep(5)
        }
    }

    private fun chip() {
        answering()
        screen()
        rest()
        idle(1000)
    }

    private fun open() {
        chip()
        press("map-weather")
        idle(1000)
    }

    @Test
    fun `R46 nothing is asked before the map has come to rest, and then the chip says the weather there`() {
        answering()
        screen()
        idle(2000)
        assertTrue(asked.isEmpty())
        gone("map-weather")

        rest()
        idle(1000)

        assertEquals(listOf(WeatherCell("61.62", "8.28")), asked)
        here("map-weather")
        compose
            .onNodeWithTag("map-weather")
            .assertContentDescriptionEquals("Været her: 3° 0,4 mm. Lette regnbyger")
        val at = bounds("map-weather")
        assertTrue("$at is not top left", at.left < 20.dp && at.width < 200.dp)
        assertTrue("$at is lower than a finger", at.height >= 44.dp)
    }

    @Test
    fun `R46 the phone menu sets the chip aside without discarding the forecast`() {
        chip()
        press("map-menu")
        idle(1000)
        gone("map-weather")

        change { model.setMenu(false) }
        idle(1000)
        here("map-weather")
        assertEquals(1, asked.size)
    }

    @Test
    fun `R46 the chip is one button, named by what it says`() {
        chip()

        compose.onNodeWithTag("map-weather").assertHasClickAction()
        compose
            .onNodeWithTag("map-weather")
            .assertContentDescriptionEquals("Været her: 3° 0,4 mm. Lette regnbyger")
    }

    /** The map rests, and the request for it waits to leave. */
    private fun restWithoutWaiting() {
        change { model.cameraRested(Rest(LatLon(61.62, 8.28), 12.0, Box(8.2, 61.57, 8.36, 61.67))) }
    }

    @Test
    fun `R46 nothing is asked once the app is out of sight`() {
        answering()
        screen()
        restWithoutWaiting()

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // The effects hear of it on the composition's own dispatcher, before any time goes by.
        compose.waitForIdle()
        idle(3000)
        assertTrue("asked about $asked behind the screen", asked.isEmpty())

        // The control: back in sight, the same look is made.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        idle(3000)
        assertEquals(1, asked.size)
    }

    @Test
    fun `R46 nothing is asked once another screen has taken the map's place`() {
        answering()
        var mapShown by mutableStateOf(true)
        compose.setContent { if (mapShown) Panes() }
        restWithoutWaiting()

        mapShown = false
        // The map is gone from the composition before any time goes by.
        compose.waitForIdle()
        idle(3000)

        assertTrue("asked about $asked with the map gone", asked.isEmpty())
    }

    @Test
    fun `R46 a zone edit keeps the Yr button but removes its coordinates`() {
        open()
        here("map-weather-yr")
        press("map-weather-yr")
        assertEquals(
            "https://www.yr.no/nb/v%C3%A6rvarsel/daglig-tabell/61.62,8.28",
            shadowOf(compose.activity).nextStartedActivity?.dataString,
        )

        // Far from the cell looked at.
        runBlocking { stores.walks.putZone(Zone(0, 60.0, 10.0, 200.0, null, 90.0, 0.4)) }
        change { model.weather.zonesChanged() }
        idle(1000)

        here("map-weather-box", "map-weather-yr")
        press("map-weather-yr")
        assertEquals("https://www.yr.no/nb", shadowOf(compose.activity).nextStartedActivity?.dataString)
    }

    @Test
    fun `R46 a saved hidden zone shows the forecast and opens Yr without coordinates`() {
        hide(61.62, 8.28)
        open()

        assertEquals(listOf(WeatherCell("61.62", "8.28")), asked)
        here("map-weather-box", "map-weather-yr")
        press("map-weather-yr")
        assertEquals("https://www.yr.no/nb", shadowOf(compose.activity).nextStartedActivity?.dataString)
    }

    @Test
    fun `R46 nothing is asked while a zone is on its way into the database`() {
        answering()
        screen()
        val written = CompletableDeferred<Unit>()
        beforeZoneSaved = { written.await() }
        change { model.startPlacing() }
        // The controls go at once and the map is in use again, before the zone is stored.
        change { model.confirmPlacing(LatLon(61.62, 8.28)) }
        rest()
        idle(2000)
        assertTrue("asked about $asked before the zone was in", asked.isEmpty())

        written.complete(Unit)
        repeat(20) {
            idle(100)
            Thread.sleep(5)
        }
        assertTrue("saving the zone triggered a request for $asked", asked.isEmpty())
        gone("map-weather")
    }

    @Test
    fun `R46 the chip opens the panel on a phone as a sheet at the foot, and Back closes it`() {
        open()

        here("map-weather-box", "map-weather-close", "map-weather-days", "map-weather-hours")
        gone("map-weather")
        // The sheet's height is what the map has once the bar is out under it, not what was left while the bar was still
        // leaving: it goes up to the four tools, with their margin over and under them, under the 52 dp head. With the rain's
        // block all of it is more than that on a screen of this size, and the foot is scrolled to.
        val sheet = bounds("map-weather-box")
        val card = bounds("map-tools").let { it.bottom - it.top }
        assertTrue("$sheet is lower than the map lets it be: the tools are $card", sheet.top <= 52.dp + card + ToolRim * 2 + 20.dp)
        here("map-weather-yr")
        val yr = bounds("map-weather-yr")
        val close = bounds("map-weather-close")
        assertTrue("$yr should stand beside $close", yr.right <= close.left && yr.bottom > close.top && yr.top < close.bottom)
        drawn("map-weather-updated").performScrollTo().assertIsDisplayed()
        assertTrue("$sheet is not at the foot", sheet.bottom > 770.dp)
        assertTrue("$sheet is not edge to edge", sheet.width >= 340.dp)
        assertTrue("$sheet leaves the tools no room", sheet.top >= 158.dp)
        val tools = bounds("map-tools")
        assertTrue("$tools is under $sheet", tools.bottom <= sheet.top)
        drawn("map-weather-title").assertTextEquals("I dag")

        back()
        idle(1000)
        gone("map-weather-box")
        here("map-weather")
    }

    @Test
    fun `R46 every opening starts on today, and a press on the drawing reads that hour`() {
        open()
        compose.onNodeWithTag("map-weather-hours").performTouchInput { click(center) }
        idle(100)
        drawn("map-weather-title").assertTextContains(" kl. ", substring = true)

        press("map-weather-close")
        idle(1000)
        press("map-weather")
        idle(1000)
        drawn("map-weather-title").assertTextEquals("I dag")
    }

    @Test
    fun `a day's tab shows that day`() {
        open()
        val tabs = compose.onNodeWithTag("map-weather-days", useUnmergedTree = true).fetchSemanticsNode().children
        assertEquals(7, tabs.size)
        compose.runOnUiThread { }
        compose
            .onNodeWithTag("map-weather-days")
            .performTouchInput { click(centerRight.copy(x = width - 10f)) }
        idle(500)
        val title =
            drawn("map-weather-title")
                .fetchSemanticsNode()
                .config
                .toString()
        assertNotEquals("I dag", title)
    }

    @Test
    fun `R46 on a phone the finder and the panel are never both there`() {
        open()
        change { model.setFinder(true) }
        idle(1000)
        here("map-finder")
        gone("map-weather-box")

        here("map-weather")
        press("map-weather")
        idle(1000)
        here("map-weather-box")
        gone("map-finder")
    }

    @Test
    fun `R46 full screen takes the chip and the panel away, and asks nothing`() {
        open()
        change { model.setFullscreen(true) }
        idle(1000)

        gone("map-weather-box", "map-weather")
        rest()
        assertEquals(1, asked.size)
    }

    @Test
    fun `a walk being recorded keeps its bar under the sheet, and its end closes the panel`() {
        answering()
        screen()
        change { state = recording() }
        rest()
        idle(1000)
        press("map-weather")
        idle(1000)
        val bar = bounds("map-controller")
        assertTrue(bounds("map-weather-box").bottom <= bar.top)

        change {
            state =
                no.turlink.app.recording
                    .RecorderState()
        }
        idle(1000)
        gone("map-weather-box")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w360dp-h640dp")
    fun `large text on a small phone keeps the sheet on the screen, with the map above it`() {
        fontScale = 2f
        open()

        val sheet = bounds("map-weather-box")
        assertTrue("$sheet leaves no map", sheet.top >= 158.dp)
        assertTrue("$sheet runs off the screen", sheet.bottom <= 640.dp && sheet.width <= 360.dp)
        here("map-weather-close")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w800dp-h360dp-land")
    fun `R46 on a wide screen the panel is a pane at the top left, clear of the tools`() {
        open()

        val pane = bounds("map-weather-box")
        assertTrue("$pane is not at the left", pane.left < 30.dp)
        assertTrue("$pane covers the tools", pane.right <= bounds("map-tools").left)
        assertTrue("$pane runs off the screen", pane.bottom <= 360.dp)
        gone("map-weather")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w1280dp-h800dp-land")
    fun `on a tablet the finder stands beside the panel`() {
        open()
        change { model.setFinder(true) }
        idle(1000)

        here("map-finder", "map-weather-box")
        val pane = bounds("map-weather-box")
        assertTrue("$pane is over the finder", pane.left >= bounds("map-finder").right)
        assertTrue("$pane is wider than the web's", pane.width <= 420.dp)
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-w360dp-h800dp")
    fun `the chip speaks the language of the screen`() {
        chip()
        compose
            .onNodeWithTag("map-weather")
            .assertContentDescriptionEquals("Weather here: 3° 0.4 mm. Light rain showers")
    }

    @Test
    fun `the panel's days are tabs, today's chosen`() {
        open()
        val tabs = compose.onNodeWithTag("map-weather-days").fetchSemanticsNode().children
        assertEquals(7, tabs.size)
        val today = tabs.first().config
        assertTrue(today.toString().contains("I dag"))
        compose.onNodeWithTag("map-weather-days").assertExists()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasContentDescription("I dag", substring = true) and
                    androidx.compose.ui.test.hasAnyAncestor(
                        androidx.compose.ui.test
                            .hasTestTag("map-weather-days"),
                    ),
            ).assertIsSelected()
    }

    private fun hide(
        lat: Double,
        lon: Double,
    ) = runBlocking { stores.walks.putZone(Zone(0, lat, lon, 200.0, null, 90.0, 0.4)) }
}
