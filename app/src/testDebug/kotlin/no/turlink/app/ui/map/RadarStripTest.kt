package no.turlink.app.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import no.turlink.app.radar.Sky
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.sync.Reply
import no.turlink.app.trips.TripsState
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.WarningsApi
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

/** The radar's strip, its two switches and its credit (map-screen R54), with the real panes and model and a made-up radar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class RadarStripTest : RadarPaneHarness() {
    private fun forecast() {
        until { model.weather.shown.value != null }
        press("map-weather")
        settle(1_000)
        here("map-weather-box")
    }

    private fun overlap(
        a: DpRect,
        b: DpRect,
    ) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private fun clear(vararg tags: String) =
        tags.forEach {
            assertFalse(
                "the strip at ${bounds("map-radar")} lies on $it at ${bounds(it)}",
                overlap(bounds("map-radar"), bounds(it)),
            )
        }

    private fun state(tag: String) = drawn(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun `the layers panel has the switch in a group of its own just above the warnings`() {
        calm()
        sees()
        warnings =
            object : WarningsApi by OfflineWarningsApi {}
        screen()
        looks()
        change { model.setLayers(true) }
        settle()
        drawn("map-layer-radar").performScrollTo().assertIsDisplayed()
        assertTrue(bounds("map-layer-radar").bottom <= bounds("map-layer-avalanche").top)
        assertTrue(bounds("map-layer-radar").top >= bounds("map-layer-heatmap").bottom)
        assertEquals("Av", state("map-layer-radar"))
        press("map-layer-radar")
        assertTrue(model.radar.on)
        settle()
        gone("map-layers-menu")
        here("map-radar", "map-radar-toggle")
        change { model.setLayers(true) }
        settle()
        assertEquals("På", state("map-layer-radar"))
        gone("map-radar", "map-radar-toggle")
    }

    @Test
    fun `the strip has the time, the hour, the key and its way off, and the credit is owed while it is there`() {
        calm()
        sees()
        on()
        here("map-radar", "map-radar-play", "map-radar-at", "map-radar-time", "map-radar-off", "map-radar-key")
        gone("map-radar-zoom")
        drawn("map-radar-time").assertTextContains("5 min siden", substring = true)
        change { model.setCredits(true) }
        settle()
        here("map-credits-radar")
        press("map-radar-off")
        settle()
        gone("map-radar", "map-credits-radar")
        assertFalse(model.radar.on)
    }

    /** R54: only an explicit power-off removes the cloud. Both ways of hiding remove the layer and its credit. */
    @Test
    fun `the eye leaves the cloud and the cloud brings back the latest frame paused`() {
        calm()
        sees()
        on()
        here("map-radar-toggle", "map-radar-hide", "map-radar-yr")
        press("map-radar-yr")
        assertEquals("https://www.yr.no/nb/kart/radar", shadowOf(compose.activity).nextStartedActivity?.dataString)
        assertEquals("På", state("map-radar-toggle"))
        assertTrue(bounds("map-radar-toggle").top >= bounds("map-layers").bottom)
        press("map-radar-hide")
        settle()
        gone("map-radar")
        assertFalse(model.radar.showing)
        assertEquals("Av", state("map-radar-toggle"))
        change { model.setCredits(true) }
        settle()
        gone("map-credits-radar")
        change { model.setCredits(false) }
        settle()
        press("map-radar-toggle")
        until { model.radar.strip?.time != null }
        settle()
        assertEquals(
            false,
            model.radar.strip
                ?.hour
                ?.playing,
        )
        assertEquals(5, model.radar.strip?.minutesAgo)
        press("map-radar-toggle")
        settle()
        gone("map-radar")
        press("map-radar-toggle")
        settle()
        press("map-radar-off")
        settle()
        gone("map-radar", "map-radar-toggle")
    }

    /** R46, R54: the forecast stays open while using either the strip or the cloud where both fit. */
    @Test
    @Config(qualifiers = "nb-w1280dp-h800dp-land")
    fun `a cloud press on a wide screen leaves the forecast open`() {
        calm()
        sees()
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        forecast()
        here("map-weather-yr", "map-radar-yr")
        press("map-radar-yr")
        assertEquals("https://www.yr.no/nb/kart/radar/61.62,8.28", shadowOf(compose.activity).nextStartedActivity?.dataString)
        assertTrue(bounds("map-weather-yr").right <= bounds("map-weather-close").left)
        assertEquals(bounds("map-weather-yr").top, bounds("map-weather-close").top)
        press("map-radar-hide")
        settle()
        here("map-weather-box", "map-radar-toggle")
        assertEquals("Av", state("map-weather-radar"))
        press("map-radar-toggle")
        settle()
        here("map-weather-box", "map-radar")
        assertEquals("På", state("map-weather-radar"))
        press("map-radar-off")
        settle()
        here("map-weather-box")
        gone("map-radar-toggle")
    }

    @Test
    fun `the handle has a step for every five minutes and is heard as the time`() {
        calm()
        sees()
        on()
        val range = drawn("map-radar-at").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(12f, range.current)
        assertEquals(0f..12f, range.range)
        val newest = state("map-radar-at")
        compose.onNodeWithTag("map-radar-at").performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        until { state("map-radar-at") != newest && model.radar.strip!!.minutesAgo == 50 }
        drawn("map-radar-time").assertTextContains("50 min siden", substring = true)
        // A finger at its left end.
        compose.onNodeWithTag("map-radar-at").performTouchInput { click(Offset(2f, centerY)) }
        until { model.radar.strip!!.minutesAgo == 65 }
    }

    /** Radar cards and separators align with the map's margins (D92). */
    @Test
    fun `what stands on the map shares its edges, and nothing lies on anything else`() {
        calm()
        sees()
        // Before the screen is there: a forecast that could not be had is not asked for again at once.
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        until { model.weather.shown.value != null }
        settle()
        val (left, right) = 12.dp to 348.dp
        assertEquals("the chip and the tools begin at one height", bounds("map-weather").top, bounds("map-tools").top)
        listOf("map-weather", "map-radar", "map-scale").forEach { assertEquals(it, left, bounds(it).left) }
        listOf("map-tools", "map-radar", "map-credits-button").forEach { assertEquals(it, right, bounds(it).right) }
        assertEquals("the strip has the same inset over the dock", left, bounds("map-dock").top - bounds("map-radar").bottom)
        assertEquals("the credits sit above the strip", left, bounds("map-radar").top - bounds("map-credits-button").bottom)
        assertEquals("the scale and the credits stand on one line", bounds("map-scale").bottom, bounds("map-credits-button").bottom)
        val all = listOf("map-weather", "map-tools", "map-radar", "map-scale", "map-credits-button")
        all.forEach { one -> all.filter { it > one }.forEach { assertFalse("$one lies on $it", overlap(bounds(one), bounds(it))) } }
    }

    /** It went on three lines, a word on each, beside what the colours mean (the walk of 2026-12-27). */
    @Test
    @Config(qualifiers = "en-w320dp-h800dp")
    fun `whose pictures they are is said on one line where the strip is narrow`() {
        calm()
        sees()
        on()
        val lines = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText("Radar: MET Norway", useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(lines)
        assertEquals(1, lines.single().lineCount)
    }

    @Test
    fun `one picture alone has neither Play nor handle`() {
        calm()
        sees(count = 1)
        on()
        here("map-radar-time", "map-radar-off")
        gone("map-radar-play", "map-radar-at")
    }

    @Test
    fun `too close it offers to zoom out, beside what there is to say or in the one row`() {
        calm()
        sees()
        on(zoom = 13.0)
        assertEquals(
            "Zoom ut for å se mer",
            drawn("map-radar-zoom").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
        )
        assertTrue(bounds("map-radar-zoom").bottom <= bounds("map-radar-play").top)
        assertTrue(bounds("map-radar-zoom").right <= bounds("map-radar-off").left)
        change { state = recording() }
        settle()
        gone("map-radar-key")
        assertTrue(overlap(bounds("map-radar"), bounds("map-radar-zoom")))
        assertEquals(bounds("map-radar-off").top, bounds("map-radar-zoom").top)
    }

    @Test
    fun `what there is to say is said over the row`() {
        calm()
        sees(Sky.DRY)
        on()
        until {
            model.radar.strip!!
                .notes
                .isNotEmpty()
        }
        settle()
        compose.onNodeWithText("Ingen nedbør på radaren her").assertIsDisplayed()
        drawn("map-radar-notes").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun `a site without the radar offers it nowhere, and takes it off with one word`() {
        calm()
        screen()
        looks()
        change {
            model.radar.attach(surface)
            model.setLayers(true)
        }
        settle()
        press("map-layer-radar")
        settle()
        gone("map-radar")
        // The panel would lie over the words.
        gone("map-layers-menu")
        compose.onNode(hasText("Radaren er ikke tilgjengelig nå")).assertIsDisplayed()
        change { model.setLayers(true) }
        settle()
        gone("map-layer-radar")
        here("map-layer-heatmap")
    }

    @Test
    fun `the forecast has a switch where there is something to see, and nothing moves when it comes`() {
        calm()
        sees(Sky.DRY)
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        screen()
        looks()
        forecast()
        settle(1_000)
        gone("map-weather-radar")
        val block = bounds("map-weather-nowcast")
        val sheet = bounds("map-weather-box")
        change { model.closeWeather() }
        settle(1_000)
        clock.advance(6 * 60_000L)
        sees(Sky.LIGHT)
        press("map-weather")
        until { model.radar.offered }
        settle(1_000)
        here("map-weather-radar")
        assertEquals(block.height, bounds("map-weather-nowcast").height)
        assertEquals(sheet, bounds("map-weather-box"))
        assertEquals("Av", state("map-weather-radar"))
        change { model.radar.attach(surface) }
        press("map-weather-radar")
        until { model.radar.strip?.time != null }
        settle()
        assertTrue(model.radar.showing)
        gone("map-weather-box", "map-weather-radar")
        here("map-radar", "map-radar-key")
        clear("map-weather", "map-tools", "map-credits-button")
        // What is pressed on it closes no forecast and opens none.
        press("map-radar-play")
        press("map-radar-at")
        press("map-radar-off")
        assertFalse(model.ui.value.weather)
        settle()
        gone("map-radar")
    }

    @Test
    @Config(qualifiers = "nb-w1280dp-h800dp-land")
    fun `a press on the strip closes the layers panel, as any other press outside it`() {
        calm()
        sees()
        on()
        change { model.setLayers(true) }
        settle()
        clear("map-layers-menu")
        press("map-radar-play")
        assertFalse(model.ui.value.layers)
    }

    // ---- It lies on nothing else

    private fun everywhere(large: Float = 1f) {
        calm()
        fontScale = large
        sees()
        // Before the screen is there: a forecast that could not be had is not asked for again at once.
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        clear("map-tools", "map-credits-button")
        change { state = recording(Phase.PAUSED) }
        settle()
        clear("map-tools", "map-credits-button")
        gone("map-radar-key")
        change { state = RecorderState() }
        change { following = walking() }
        settle()
        clear("map-tools", "map-credits-button", "map-pair")
        gone("map-radar-key")
        change { following = null }
        change { model.setFullscreen(true) }
        settle()
        clear("map-tools", "map-credits-button")
        gone("map-radar-key")
        change { model.setFullscreen(false) }
        change { model.setFinder(true) }
        settle()
        // A phone's finder leaves a strip of map: the radar stays on it, without its card. A column beside the map takes nothing of it.
        if (shows("map-radar")) clear("map-tools", "map-finder") else assertTrue(model.radar.showing)
        change { model.setFinder(false) }
        settle()
        here("map-radar")
    }

    private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `on a small phone it lies on no other pane`() = everywhere()

    @Test
    @Config(qualifiers = "es-w360dp-h640dp")
    fun `with large text it lies on no other pane`() = everywhere(1.5f)

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp")
    fun `on its side it lies on no other pane, and is away while the forecast has the window`() {
        everywhere()
        assertFalse(shows("map-radar-key"))
        forecast()
        gone("map-radar")
        assertTrue(model.radar.showing)
        change { model.closeWeather() }
        settle()
        here("map-radar")
    }

    @Test
    @Config(qualifiers = "nb-w700dp-h312dp")
    fun `on its side the weather's chip stands beside it, and gives way to a note alone`() {
        calm()
        sees()
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        until { model.weather.shown.value != null }
        settle()
        here("map-radar", "map-weather")
        change {
            tilesFallback = true
            model.setTilesFailed(true)
        }
        settle()
        here("map-radar", "map-tiles-note")
        gone("map-weather")
        change { model.setTilesFailed(false) }
        settle()
        here("map-radar", "map-weather")
    }

    @Test
    @Config(qualifiers = "nb-w1280dp-h800dp-land")
    fun `on a tablet the forecast's pane is shorter by the strip`() {
        everywhere()
        forecast()
        here("map-radar", "map-radar-key")
        clear("map-weather-box", "map-tools", "map-credits-button")
    }

    @Test
    fun `a phone's sheet has the map over it to itself, and the radar and its credit stay on`() {
        calm()
        sees()
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        val opened: List<Pair<() -> Unit, () -> Unit>> =
            listOf(
                { model.setFinder(true) } to { model.setFinder(false) },
                { model.setMine(true) } to { model.setMine(false) },
                { model.openWeather(alone = true) } to { model.closeWeather() },
            )
        opened.forEach { (open, close) ->
            until { model.weather.shown.value != null }
            change(open)
            settle()
            gone("map-radar", "map-radar-toggle")
            assertTrue(model.radar.showing)
            credited(byStrip = false)
            change(close)
            settle()
            credited(byStrip = true)
        }
        // The panel lies over the strip and the name in it, so the name is among the credits' words as well.
        change { model.setLayers(true) }
        settle()
        assertEquals(1, named("map-credits-button"))
    }

    /** MET Norway is named once wherever its pictures are: in the whole strip's key, and else among the credits' words (the licence). */
    private fun credited(byStrip: Boolean) {
        assertEquals("named in the strip's key", if (byStrip) 1 else 0, named("map-radar-key"))
        assertEquals("named in the credits", if (byStrip) 0 else 1, named("map-credits-button"))
    }

    private fun named(place: String) =
        compose
            .onAllNodes(hasText("Radar: MET Norway") and hasAnyAncestor(hasTestTag(place)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .size

    @Test
    fun `where the strip is one row its credit is among the map's`() {
        calm()
        sees()
        on()
        credited(byStrip = true)
        change { state = recording() }
        settle()
        credited(byStrip = false)
        change { state = RecorderState() }
        change { following = walking() }
        settle()
        credited(byStrip = false)
        change { following = null }
        change { model.setFullscreen(true) }
        settle()
        credited(byStrip = false)
    }

    /** What a list leaves of the map in full screen is all of it. */
    @Test
    fun `in full screen the strip is there also when a list waits outside`() {
        calm()
        sees()
        on()
        change { model.setFinder(true) }
        settle()
        gone("map-radar")
        change { model.setFullscreen(true) }
        settle()
        here("map-radar")
    }

    /** The time is what the one row is for: with large text the way out is a sign beside it, and no word. */
    @Test
    @Config(qualifiers = "es-w360dp-h800dp")
    fun `with large text the one row has room for the time`() {
        calm()
        fontScale = 1.5f
        sees()
        on(zoom = 13.0)
        change { state = recording() }
        settle()
        assertEquals(48f, bounds("map-radar-zoom").width.value, 0.5f)
        val layout = mutableListOf<TextLayoutResult>()
        drawn("map-radar-time").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertFalse("the time is cut", layout.single().isLineEllipsized(0))
    }

    @Test
    fun `a review takes it away, and it is there again afterwards`() {
        calm()
        sees()
        on()
        change { browse = reviewing() }
        settle()
        gone("map-radar")
        change { browse = TripsState() }
        until { model.radar.strip?.time != null }
        settle()
        here("map-radar")
        assertTrue(bounds("map-radar").width <= 360.dp)
    }

    @Test
    fun `while a zone is placed it is away, and it is there again afterwards`() {
        calm()
        sees()
        on()
        change { model.startPlacing() }
        settle()
        here("map-zone-controls")
        gone("map-radar")
        assertFalse(model.radar.showing)
        change { model.cancelPlacing() }
        until { model.radar.strip?.time != null }
        settle()
        here("map-radar")
    }
}
