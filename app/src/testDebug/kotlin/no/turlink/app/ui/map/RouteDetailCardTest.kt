package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.HeightSample
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteStory
import no.turlink.app.routes.RouteTerrain
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.trips.LonLatPoint
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card facts arrive independently. A local page must never inherit a time from a different route or part. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w400dp-h800dp")
class RouteDetailCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val hit = PathHit("a", 0.0, "Rute a")
    private var card by mutableStateOf<OpenRoute?>(null)
    private var showcase by mutableStateOf<RouteShowcase?>(null)

    private fun show(feature: PathHit) {
        val view = RouteView.Map.press(listOf(Trail.Public(feature)), LonLatPoint(10.1, 60.1))
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            RouteCard(view, card, words, null, showcase, {}, {}, {}, {})
        }
    }

    @Test
    fun legacyTileShowsNameBeforeLengthAndAddsTimeWhenTerrainArrives() {
        show(hit)
        compose.onNodeWithTag("route-preview-title", useUnmergedTree = true).assertTextEquals("Rute a")
        compose.onNodeWithText("4,2", substring = true).assertDoesNotExist()
        val preview = RoutesJson.preview(previewBody(routeBody("a")))!!
        val current = RouteShowcase(RouteStory(preview), locate = {})
        card = OpenRoute(RoutePick.Unlisted("a"), preview)
        showcase = current
        compose.onNodeWithText("4,2", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("ca.", substring = true).assertDoesNotExist()
        val samples = listOf(HeightSample(0.0, 100.0), HeightSample(4210.0, 180.0))
        current.terrain = mapOf(null to RouteTerrain(samples, 80.0, 70))
        compose.onNodeWithText("ca. 1 t 10 min", substring = true, useUnmergedTree = true).assertIsDisplayed()
        card = OpenRoute(RoutePick.Unlisted("b"), RoutesJson.preview(previewBody(routeBody("b"))))
        compose.onNodeWithText("ca.", substring = true).assertDoesNotExist()
    }

    @Test
    fun aV7TileHasItsOwnPartLengthAndOpensAtTheSameDisplayNumber() {
        show(hit.copy(part = 0, parts = 2, position = 2, lengthM = 900.0))
        val compact = "Del 2 · 900 m"
        compose.onNodeWithText(compact, useUnmergedTree = true).assertIsDisplayed()
        val route = routeBody("a") { put("shape", "sections").put("sections", 2).put("axis", "ns") }
        val parts =
            (0..1).joinToString(",", "[", "]") { i ->
                """{"section":$i,"position":${2 - i},"shape":"line","length_m":900,"follow":true,"lines":[[[10.1$i,60.1],[10.1$i,60.2]]]}"""
            }
        val preview = RoutesJson.preview(previewBody(route, sections = parts))!!
        card = OpenRoute(RoutePick.Unlisted("a"), preview, part = 0)
        compose.onNodeWithTag("route-part-strip", useUnmergedTree = true).assertContentDescriptionEquals("Del 2 av 2")
        compose.onNodeWithText(compact, useUnmergedTree = true).assertIsDisplayed()
    }
}
