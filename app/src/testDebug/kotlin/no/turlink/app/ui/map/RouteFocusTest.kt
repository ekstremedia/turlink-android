package no.turlink.app.ui.map

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The name and the originating row are keyboard targets even when the list has left composition. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w320dp-h800dp")
class RouteFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theNativeMapUsesTheCurrentAppLanguage() {
        val map = View(compose.activity).apply { contentDescription = "Map view" }
        compose.setContent { RouteMapFocus(map, RouteView.Step.MAP, inFront = true) }
        compose.runOnIdle { assertEquals(compose.activity.getString(R.string.map_canvas_description), map.contentDescription) }
    }

    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun escapeFromTheFocusedNameDispatchesJustOneBackStep() {
        var steps = 0
        compose.setContent {
            BackHandler { steps++ }
            Column(Modifier.routeEscape(enabled = true)) {
                RouteCardHead("Sør", onOpen = null, onClose = {})
            }
        }
        compose
            .onNodeWithTag("route-preview-title", useUnmergedTree = true)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.Escape) }
        compose.runOnIdle { assertEquals(1, steps) }
    }

    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun escapeFromDetailsThenTheClickableCardReturnsAllTheWayToTheMap() {
        var step by mutableStateOf(RouteView.Step.OPEN)
        compose.setContent {
            BackHandler(enabled = step != RouteView.Step.MAP) {
                step = if (step == RouteView.Step.OPEN) RouteView.Step.CARD else RouteView.Step.MAP
            }
            Column(Modifier.routeEscape(enabled = step != RouteView.Step.MAP)) {
                when (step) {
                    RouteView.Step.OPEN -> RouteCardHead("Sør", onOpen = null, onClose = {})
                    RouteView.Step.CARD -> RouteCardHead("Sør", onOpen = { step = RouteView.Step.OPEN }, onClose = {})
                    else -> Unit
                }
            }
        }
        for (expected in listOf(RouteView.Step.CARD, RouteView.Step.MAP)) {
            compose
                .onNodeWithTag("route-preview-title", useUnmergedTree = true)
                .assertIsFocused()
                .performKeyInput { pressKey(Key.Escape) }
            compose.runOnIdle { assertEquals(expected, step) }
        }
    }

    @Test
    fun backFromDetailsReturnsToExactlyThePressedRow() {
        var step by mutableStateOf(RouteView.Step.LIST)
        compose.setContent {
            val focus = rememberRouteRowFocus(step)
            CompositionLocalProvider(LocalRouteRowFocus provides focus) {
                if (step == RouteView.Step.LIST) {
                    Column {
                        for (name in listOf("Nord", "Sør")) {
                            RouteRowView(name, emptyList(), emptyList(), "row-$name") { step = RouteView.Step.OPEN }
                        }
                    }
                } else {
                    RouteCardHead("Sør", onOpen = null, onClose = { step = RouteView.Step.LIST })
                }
            }
        }
        compose.onNodeWithTag("row-Sør").performClick()
        compose.onNodeWithTag("route-preview-title", useUnmergedTree = true).assertIsFocused().assertTextEquals("Sør")
        compose.onNodeWithTag("map-finder-close").performClick()
        compose.onNodeWithTag("row-Sør").assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longNamesShareOneActionColumnOnANarrowScreenAtDoubleTypeSize() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                RouteCardHead(
                    "Rondanestien fra sør",
                    onOpen = {},
                    onClose = {},
                    modifier = Modifier.width(270.dp),
                    star = { Star(PaneStar(false) {}) },
                )
            }
        }
        compose.onNodeWithTag("route-preview-title", useUnmergedTree = true).assertWidthIsAtLeast(220.dp)
        for (tag in listOf("route-favourite", "map-finder-close")) {
            compose.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun aLongWalkNameKeepsItsFullSpokenLabelAndLeavesRoomForPageButtons() {
        val title = "Over åsen og langs vannet ".repeat(5).trim()
        val hits = List(2) { Trail.Public(PathHit("public-$it", 0.0)) }
        val view = RouteView.Map.press(hits, LonLatPoint(10.1, 60.1))
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.height(200.dp)) {
                    RouteCardHead(title, onOpen = {}, onClose = {}, star = { Star(PaneStar(false) {}) })
                    CardLine(listOf("900 m")) { RoutePages(view, words, {}, {}) }
                }
            }
        }
        compose.onNodeWithTag("route-preview-title", useUnmergedTree = true).assertTextEquals(title)
        compose.onNodeWithTag("route-next").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun aLongPageCountLeavesBothArrowTargetsIntactAtDoubleTypeSize() {
        val hits = List(120) { Trail.Public(PathHit("public-$it", 0.0)) }
        val view = RouteView.Map.press(hits, LonLatPoint(10.1, 60.1)).page(100)
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                CardLine(listOf("Del 3", "900 m")) { RoutePages(view, words, {}, {}) }
            }
        }
        for (tag in listOf("route-previous", "route-next")) {
            compose.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theSelectedTitleFitsOnOneLineAndKeepsItsFullSpokenName() {
        val title = "Rondanestien gjennom skogen og langs vannet ".repeat(3).trim()
        compose.setContent {
            FinderPane(
                tab = FinderTab.PUBLIC,
                sharedTrips = 0,
                height = 252.dp,
                onTab = {},
                onClose = {},
                star = PaneStar(false) {},
                detail = DetailHead(title, FinderLevel.HALF, {}),
                public = {},
                mine = {},
            )
        }
        val layout = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithTag("route-preview-title", useUnmergedTree = true)
            .assertTextEquals(title)
            .assertHeightIsEqualTo(48.dp)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertEquals(1, layout.single().lineCount)
        assertTrue(layout.single().isLineEllipsized(0))
        for (tag in listOf("route-favourite", "map-finder-close")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun theSheetHandleNamesTheActionAndHasATouchTargetAtDoubleTypeSize() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                DetailHead("Sør", FinderLevel.HALF, {}).Handle()
            }
        }
        compose
            .onNodeWithTag("route-handle")
            .assertContentDescriptionEquals(compose.activity.getString(R.string.routes_expand))
            .assertHeightIsAtLeast(48.dp)
    }
}
