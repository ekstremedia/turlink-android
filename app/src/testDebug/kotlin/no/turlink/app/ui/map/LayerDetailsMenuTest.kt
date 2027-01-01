package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import no.turlink.app.map.MapDetails
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The layers menu's map details (R35): a switch for each, with the web's id, words and state, in every look of the menu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class LayerDetailsMenuTest {
    @get:Rule
    val compose = createComposeRule()

    private val heatOn = mutableStateOf(false)
    private var routesPressed = false
    private val asked = mutableListOf<MapDetails>()

    private val buttons = ZoomButtons(onIn = {}, onOut = {}, canIn = true, canOut = true)

    private fun show(
        details: MapDetails,
        foot: LayersFoot = LayersFoot(onFullscreen = null, zoom = buttons),
        signedIn: Boolean = false,
    ) = compose.setContent {
        TurLinkForestTheme(darkTheme = false) {
            LayersMenu(
                satellite = false,
                routes = true,
                activity = "Gåtur",
                onRoutes = { routesPressed = true },
                heat = HeatMenu(on = heatOn.value, friends = false, signedIn = signedIn, note = null, askSignIn = false),
                details = details,
                onPick = {},
                onHeat = { heatOn.value = !heatOn.value },
                onHeatFriends = {},
                onSignIn = {},
                onDetails = asked::add,
                foot = foot,
            )
        }
    }

    private fun assertSwitch(
        tag: String,
        state: String,
    ) {
        compose
            .onNodeWithTag(tag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
    }

    @Test
    fun `the details start with paths and contour lines off and the rest on, under their own title`() {
        show(MapDetails())

        compose.onNodeWithText("Kartdetaljer").assertExists()
        compose.onNodeWithText("Stier fra OpenStreetMap").assertExists()
        compose.onNodeWithText("Høydekurver").assertExists()
        compose.onNodeWithText("Hytter").assertExists()
        compose.onNodeWithText("Fjelltopper").assertExists()
        assertSwitch("map-routes", "På")
        compose.onNodeWithText("Turruter · Gåtur").performClick()
        assertEquals(true, routesPressed)
        assertSwitch("map-layer-paths", "Av")
        assertSwitch("map-layer-contours", "Av")
        assertSwitch("map-layer-huts", "På")
        assertSwitch("map-layer-peaks", "På")
    }

    @Test
    fun `Layers explains both ends of the scale only while the heatmap is on`() {
        show(MapDetails(), signedIn = true)
        compose.onNodeWithText("1 tur").assertDoesNotExist()
        compose.onNodeWithTag("map-layer-heatmap").performScrollTo().performClick()
        compose.onNodeWithText("1 tur").assertExists()
        compose.onNodeWithText("12 eller flere").assertExists()
        compose.onNodeWithTag("map-layer-heatmap").performClick()
        compose.onNodeWithText("12 eller flere").assertDoesNotExist()
    }

    @Test
    fun `at double text size the two labels are read together and do not overlap`() {
        compose.setContent {
            TurLinkForestTheme(darkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.width(200.dp)) { HeatScale() }
                }
            }
        }
        compose.onNode(hasText("1 tur") and hasText("12 eller flere")).assertExists()
        val first = compose.onNodeWithText("1 tur", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val last = compose.onNodeWithText("12 eller flere", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(first.right <= last.left)
    }

    @Test
    fun `the foot has the zoom buttons only where the tools have none`() {
        show(MapDetails(), LayersFoot(onFullscreen = {}, zoom = null))
        compose.onNodeWithTag("map-fullscreen").assertExists()
        compose.onNodeWithTag("map-layers-zoom-in").assertDoesNotExist()
        compose.onNodeWithTag("map-layers-zoom-out").assertDoesNotExist()
    }

    @Test
    fun `where the tools have no room for them the zoom buttons stand beside Full screen, dimmed at their end of the range`() {
        var out = 0
        show(MapDetails(), LayersFoot(onFullscreen = {}, zoom = buttons.copy(onOut = { out++ }, canIn = false)))
        compose.onNodeWithTag("map-fullscreen").assertExists()
        compose.onNodeWithTag("map-layers-zoom-in").assertIsNotEnabled()
        compose.onNodeWithTag("map-layers-zoom-out").performScrollTo().performClick()
        assertEquals(1, out)
    }

    @Test
    fun `a press changes that one detail`() {
        show(MapDetails())

        compose.onNodeWithTag("map-layer-paths").performScrollTo().performClick()
        compose.onNodeWithTag("map-layer-contours").performScrollTo().performClick()
        compose.onNodeWithTag("map-layer-huts").performScrollTo().performClick()
        compose.onNodeWithTag("map-layer-peaks").performScrollTo().performClick()

        assertEquals(
            listOf(MapDetails(paths = true), MapDetails(contours = true), MapDetails(huts = false), MapDetails(peaks = false)),
            asked,
        )
    }
}
