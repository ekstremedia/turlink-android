package no.turlink.app.ui.map

import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.recording.LatLon
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutePress
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The rain of the next two hours on the chip, in the panel and before an outing (R46), among the other panes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class WeatherRainPanesTest : MapPaneHarness() {
    private val rainAsked = mutableListOf<WeatherCell>()

    /** A reviewed outing that begins at a made-up spot. */
    private val outing = routeBody("a") { put("kind", "outing").put("start", JSONArray(listOf(10.1, 60.1))) }

    override fun routesApi() = FakeRoutesApi().apply { previewReply = { Reply(200, previewBody(outing)) } }

    /** Dry, and rain from about 20 minutes on. */
    private val rainLater = List(4) { 0.0 } + List(19) { 1.0 }

    /** Wet for about 20 minutes, and then dry. */
    private val dryLater = List(4) { 1.0 } + List(19) { 0.0 }

    private fun answering(rain: suspend () -> Reply) {
        weather =
            object : WeatherApi {
                override suspend fun forecast(cell: WeatherCell) = Reply(200, weatherAnswer())

                override suspend fun rain(cell: WeatherCell): Reply {
                    rainAsked += cell
                    return rain()
                }
            }
    }

    private fun answering(
        rates: List<Double>,
        radar: String = "ok",
    ) = answering { Reply(200, rainAnswer(rates, radar)) }

    private fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** Time goes by, for the requests' waits and their answers. */
    private fun settle() =
        repeat(20) {
            idle(100)
            Thread.sleep(5)
        }

    private fun rest() {
        change { model.cameraRested(Rest(LatLon(61.62, 8.28), 12.0, Box(8.2, 61.57, 8.36, 61.67))) }
        settle()
    }

    private fun chip() {
        screen()
        rest()
    }

    private fun openPanel() {
        chip()
        press("map-weather")
        idle(1000)
    }

    /** The minute passes in which the words are counted again. */
    private fun minute(later: Long) {
        change { clockAheadMs += later }
        compose.mainClock.advanceTimeBy(61_000)
        idle(1000)
    }

    private fun preview() {
        change {
            model.setFinder(true)
            model.routes.finder.select(RoutePick.Unlisted("a", "Rute a"))
        }
        settle()
    }

    private fun says(words: String) =
        compose.onNodeWithTag("map-weather").assertContentDescriptionEquals("Været her: $words. Lette regnbyger")

    @Test
    fun `R46 the chip says when the rain starts, in the mm's place, and counts it down`() {
        answering(rainLater)
        chip()
        says("3° Regn om ca. 20 min")

        minute(5 * 60_000L)

        // Not by the degrees: five minutes on can be in the next hour, with its own.
        compose.onNodeWithTag("map-weather").assertContentDescriptionContains("Regn om ca. 15 min", substring = true)
        assertEquals(1, rainAsked.size)
    }

    @Test
    fun `R46 where it stays dry the chip says neither, and where the radar does not reach it keeps the mm`() {
        answering(List(23) { 0.0 })
        chip()
        says("3°")
    }

    @Test
    fun `R46 where the radar does not reach, the chip keeps the hour's mm`() {
        answering(emptyList(), radar = "none")
        chip()
        says("3° 0,4 mm")
    }

    /**
     * Whether the bar's ground is drawn: the middle of the bar is another colour than the gap over it. At the phone's own text
     * size the times under the bar are 18 dp and the bar over them as high.
     */
    private fun barDrawn(): Boolean {
        drawn("map-weather-nowcast-words").performScrollTo()
        val high = bounds("map-weather-nowcast").height
        val image = drawn("map-weather-nowcast").captureToImage().asAndroidBitmap()
        val scale = image.height / high.value

        fun at(fromFoot: Float) = image.getPixel(image.width / 2, ((high.value - fromFoot) * scale).toInt())
        return at(27f) != at(37.5f)
    }

    @Test
    fun `R46 the panel's block is as high before the answer as after it, and the bar is for the eye alone`() {
        val reply = CompletableDeferred<Reply>()
        answering { reply.await() }
        openPanel()
        val before = bounds("map-weather-nowcast").height
        assertFalse("a bar with no answer", barDrawn())

        reply.complete(Reply(200, rainAnswer(rainLater)))
        settle()
        idle(1000)

        drawn("map-weather-nowcast-words").performScrollTo().assertTextEquals("Opphold i omtrent 20 minutter, deretter regn")
        assertEquals(before, bounds("map-weather-nowcast").height)
        assertTrue("no bar", barDrawn())
        // A screen reader has the sentence, and nothing of the bar or its times.
        val inBlock = hasAnyAncestor(hasTestTag("map-weather-nowcast"))
        compose.onNode(hasText("Opphold", substring = true) and inBlock).assertExists()
        compose.onNode(hasText("Nå") and inBlock).assertDoesNotExist()
        compose.onNode(hasText(":", substring = true) and inBlock).assertDoesNotExist()

        // Hours later the answer is too old: the sentence changes, the bar goes, the block stays as it was.
        minute(3 * 60 * 60_000L)

        drawn("map-weather-nowcast-words").assertTextEquals("Radarvarselet er ikke tilgjengelig nå")
        assertEquals(before, bounds("map-weather-nowcast").height)
        assertFalse("a bar left behind", barDrawn())
    }

    @Test
    @Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
    fun `R46 large text on a narrow phone has one height for every sentence too`() {
        fontScale = 2f
        answering(List(23) { 0.0 })
        openPanel()
        settle()
        drawn("map-weather-nowcast-words").assertTextEquals("Seco las próximas dos horas")
        val block = bounds("map-weather-nowcast").height
        val words = bounds("map-weather-nowcast-words").height

        // The answer is too old hours later, and what is said of that takes another number of lines.
        minute(3 * 60 * 60_000L)

        drawn("map-weather-nowcast-words").assertTextEquals("El pronóstico por radar no está disponible ahora")
        assertNotEquals(words, bounds("map-weather-nowcast-words").height)
        assertEquals(block, bounds("map-weather-nowcast").height)
    }

    @Test
    fun `R46 an outing's preview says how long to wait, and stops saying it when it is no longer so`() {
        answering(dryLater)
        screen()
        preview()

        assertEquals(listOf(WeatherCell("60.10", "10.10")), rainAsked)
        drawn("route-preview-wait")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Vent ca. 20 minutter, så starter du i oppholdsvær.")

        // Forty minutes on it is dry already: nothing to wait for.
        minute(40 * 60_000L)

        gone("route-preview-wait")
        drawn("route-preview-title").assertExists()
    }

    @Test
    fun `R46 the word on waiting leaves with the app's motion, not at a stroke`() {
        answering(dryLater)
        screen()
        preview()
        drawn("route-preview-wait").performScrollTo()

        fun line() = compose.onAllNodesWithTag("route-preview-wait", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        val heights = mutableListOf<Float>()

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { clockAheadMs += 40 * 60_000L }
        // The words are counted again within a minute of the clock, and then the line folds away.
        var steps = 0
        var node = line()
        while (node != null && steps++ < 2_000) {
            heights += node.boundsInRoot.height
            compose.mainClock.advanceTimeBy(50)
            node = line()
        }
        compose.mainClock.autoAdvance = true

        gone("route-preview-wait")
        assertTrue("never stood on its way out: $heights", heights.any { it > 0f && it < heights.first() })
    }

    @Test
    fun `R46 the word on waiting goes with the preview`() {
        answering(dryLater)
        screen()
        preview()
        drawn("route-preview-wait").assertExists()

        change { model.setFinder(false) }
        settle()

        gone("route-preview-wait")
        assertNull(model.weather.ahead.value)
    }

    @Test
    fun `R46 no start is asked about in full screen, while recording, or with the app out of sight`() {
        answering(dryLater)
        screen()

        change { model.setFullscreen(true) }
        preview()
        assertTrue("asked about $rainAsked in full screen", rainAsked.isEmpty())
        change {
            model.setFinder(false)
            model.setFullscreen(false)
            state = recording()
        }
        preview()
        assertTrue("asked about $rainAsked while recording", rainAsked.isEmpty())
        gone("route-preview-wait")

        change { model.setFinder(false) }
        change {
            state =
                no.turlink.app.recording
                    .RecorderState()
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitForIdle()
        preview()
        assertTrue("asked about $rainAsked behind the screen", rainAsked.isEmpty())

        // The control: back in sight, the same preview asks.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        settle()
        assertEquals(1, rainAsked.size)
    }

    @Test
    fun `R46 only an outing that may be followed, and is not, has a start to ask about`() {
        fun open(
            body: org.json.JSONObject,
            press: RoutePress? = null,
        ) = no.turlink.app.routes.OpenRoute(
            pick = RoutePick.Unlisted("a", "Rute a"),
            preview = RoutesJson.preview(previewBody(body)),
            press = press,
        )
        val start = LonLatPoint(10.1, 60.1)
        val part = open(outing).part

        assertEquals(start, outingStart(open(outing), null))
        assertNull(outingStart(null, null))
        assertNull("a route as the source marks it", outingStart(open(routeBody("a")), null))
        assertNull(
            outingStart(
                open(
                    routeBody("a") {
                        put("kind", "outing").put("follow", false).put("start", JSONArray(listOf(10.1, 60.1)))
                    },
                ),
                null,
            ),
        )
        assertNull(outingStart(open(outing, RoutePress.Failed(RouteProblem.NOT_FOLLOWABLE)), null))
        assertEquals(start, outingStart(open(outing, RoutePress.Failed(RouteProblem.NO_NETWORK)), null))
        assertNull("the one followed", outingStart(open(outing), FollowedRoute("a", part, "Rute a")))
        assertEquals(start, outingStart(open(outing), FollowedRoute("b", part, "Rute b")))
    }
}
