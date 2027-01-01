package no.turlink.app.ui.map

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.RecorderState
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.weather.WeatherApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Nothing lies on anything else (D92), looked for and not thought of: every state of the map that a person can bring about by a press or two,
 * on phones of each shape and a tablet, with the radar on, the forecast there and the map turned. What stands on the map is measured, two and two.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapOverlapTest : RadarPaneHarness() {
    /** All that stands on the map by itself. What is in one of these is not looked at. */
    private val standing =
        listOf(
            "map-menu",
            "map-weather",
            "map-tools",
            "map-compass",
            "map-fullscreen",
            "map-fullscreen-dot",
            "map-tiles-note",
            "map-radar",
            "map-scale",
            "map-credits-button",
            "map-credits-box",
            "map-finder",
            "map-mine",
            "map-weather-box",
            "map-route-sheet",
            "map-walk-sheet",
            "map-pair",
            "map-dock",
            "map-review",
            "map-review-controller",
            "route-zoom-in",
        )

    /** The layers panel lies on what is beside the tools, and never on these. */
    private val underLayers =
        listOf("map-tools", "map-compass", "map-menu", "map-scale", "map-credits-button", "map-credits-box", "map-pair", "map-dock")

    override fun routesApi() = FakeRoutesApi()

    private class State(
        val name: String,
        val into: MapOverlapTest.() -> Unit,
        val out: MapOverlapTest.() -> Unit,
    )

    private val opened =
        listOf(
            State("nothing open", {}, {}),
            State("the finder", { change { model.setFinder(true) } }, { change { model.setFinder(false) } }),
            State("the own list", { change { model.setMine(true) } }, { change { model.setMine(false) } }),
            State("the forecast", { change { model.openWeather(alone = true) } }, { change { model.closeWeather() } }),
            State("the layers panel", { change { model.setLayers(true) } }, { change { model.setLayers(false) } }),
            State("full screen", { change { model.setFullscreen(true) } }, { change { model.setFullscreen(false) } }),
            State("the credits' box", { change { model.setCredits(true) } }, { change { model.setCredits(false) } }),
        )

    private fun at(tag: String): DpRect? =
        compose
            .onAllNodesWithTag(tag, useUnmergedTree = true)
            .let { all ->
                all.fetchSemanticsNodes().indices.map { all[it].getUnclippedBoundsInRoot() }
            }.firstOrNull { it.right > it.left && it.bottom > it.top }

    /** Which of what stands there lies on which, by more than half a dp. */
    private fun faults(name: String): List<String> {
        val there = standing.mapNotNull { tag -> at(tag)?.let { tag to it } }
        val panel = at("map-layers-menu")
        return buildList {
            there.forEachIndexed { i, (one, a) ->
                there.drop(i + 1).forEach { (other, b) -> if (panel == null && lies(a, b)) add("$name: $one $a and $other $b") }
                if (panel != null && one in underLayers && lies(a, panel)) add("$name: $one $a and the layers panel $panel")
            }
        }
    }

    private fun lies(
        a: DpRect,
        b: DpRect,
    ) = minOf(a.right, b.right) - maxOf(a.left, b.left) > 0.5.dp && minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > 0.5.dp

    private fun sweep(large: Float = 1f) {
        calm()
        fontScale = large
        sees()
        weather = WeatherApi { Reply(200, weatherAnswer()) }
        on()
        until { model.weather.shown.value != null }
        val found = mutableListOf<String>()

        fun all(of: String) =
            opened.forEach {
                it.into(this)
                settle()
                found += faults("$of, ${it.name}")
                it.out(this)
                settle()
            }
        // This harness omits MapLibre. Signal its first drawing explicitly, just as RouteDiscovery does.
        change { model.routes.finder.showTiles(true) }
        until { model.routes.state.value.hasPaths }
        all("as it opens")
        change { model.cameraMoved(CameraInfo(LatLon(61.62, 8.28), 14.0, 5.0, bearing = 90.0)) }
        all("the map turned")
        change { model.cameraMoved(CameraInfo(LatLon(61.62, 8.28), 5.0, 2_000.0, bearing = 90.0)) }
        change { model.setFinder(true) }
        // The map tells the finder what is over its panel, and there is none here. It searched close in, and was then zoomed out.
        change { model.routes.groundSeen(Box(8.0, 61.3, 8.6, 61.9)) }
        until { at("route-zoom-in") != null }
        found += faults("turned and far out, the finder")
        change { model.setFinder(false) }
        change { model.cameraMoved(CameraInfo(LatLon(61.62, 8.28), 14.0, 5.0, bearing = 90.0)) }
        change {
            tilesFallback = true
            model.setTilesFailed(true)
        }
        all("turned, with a note")
        change { model.setTilesFailed(false) }
        change { state = recording() }
        all("turned, a walk recorded")
        change { following = walking() }
        all("turned, a walk recorded and a route followed")
        for (half in listOf("route", "walk")) {
            press("map-pair-$half")
            settle()
            found += faults("turned, the $half's sheet")
            press("map-pair-$half")
        }
        change { state = RecorderState() }
        all("turned, a route followed")
        change { model.setLayer(MapLayer.SATELLITE) }
        all("turned, a route followed over photographs")
        change { following = null }
        all("turned, over photographs")
        change { browse = reviewing() }
        settle()
        found += faults("a walk looked at, over photographs with the credits' box")
        change { model.setLayer(MapLayer.OUTDOOR) }
        settle()
        found += faults("a walk looked at")
        assertEquals("", found.joinToString("\n"))
    }

    @Test
    fun `on a phone`() = sweep()

    @Test
    @Config(qualifiers = "es-w360dp-h800dp")
    fun `on a phone with large text`() = sweep(1.5f)

    @Test
    @Config(qualifiers = "nb-w411dp-h914dp")
    fun `on a large phone`() = sweep()

    @Test
    @Config(qualifiers = "nb-w360dp-h640dp")
    fun `on a small phone`() = sweep()

    @Test
    @Config(qualifiers = "nb-w320dp-h568dp")
    fun `on the smallest phone`() = sweep()

    @Test
    @Config(qualifiers = "es-w411dp-h914dp")
    fun `on a large phone with the largest text`() = sweep(2f)

    @Test
    @Config(qualifiers = "nb-w600dp-h960dp")
    fun `on a small tablet`() = sweep()

    @Test
    @Config(qualifiers = "es-w800dp-h1280dp")
    fun `on a tablet upright with large text`() = sweep(1.5f)

    @Test
    @Config(qualifiers = "es-w780dp-h360dp")
    fun `on a phone on its side with large text`() = sweep(1.5f)

    @Test
    @Config(qualifiers = "nb-w700dp-h312dp")
    fun `on a small phone on its side`() = sweep()

    @Test
    @Config(qualifiers = "nb-w720dp-h360dp")
    fun `on a phone on its side`() = sweep()

    @Test
    @Config(qualifiers = "nb-w914dp-h411dp")
    fun `on a large phone on its side`() = sweep()

    @Test
    @Config(qualifiers = "nb-w1280dp-h800dp-land")
    fun `on a tablet`() = sweep()
}
