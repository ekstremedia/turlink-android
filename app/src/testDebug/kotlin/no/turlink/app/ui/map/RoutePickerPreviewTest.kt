package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import no.turlink.app.favourites.Favourite
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A transient row never changes the selection or consumes a scroll. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w400dp-h800dp")
class RoutePickerPreviewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val previews = TrailPreviews()
    private val trails = List(14) { Trail.Public(PathHit("way-$it", 0.0, "Trail $it")) }
    private val spot = LonLatPoint(10.0, 60.0)
    private val mine = FinderRow("own", "Tur", 42L, 0, 300.0, null, false, true, null)
    private var opened: Int? = null

    private fun picker(view: RouteView = RouteView.Map.press(trails, spot)) {
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            CompositionLocalProvider(LocalTrailPreviews provides previews) {
                RoutePicker(view, words, { opened = it }, {})
            }
        }
    }

    @Test
    fun stripHoverAndHoldUseTheGeographicOrderAndReleaseRestoresTheCurrentPart() {
        val route = routeBody("a") { put("shape", "sections").put("sections", 2).put("axis", "ns") }
        val parts =
            (0..1).joinToString(",", "[", "]") { i ->
                """{"section":$i,"position":${2 - i},"shape":"line","length_m":900,"follow":true,"lines":[[[10.1$i,60.1],[10.1$i,60.2]]]}"""
            }
        val preview = RoutesJson.preview(previewBody(route, sections = parts))!!
        compose.setContent {
            CompositionLocalProvider(LocalTrailPreviews provides previews) {
                PartStrip(preview, selected = 0, opened = true, onPart = { opened = it })
            }
        }
        val strip = compose.onNodeWithTag("route-part-strip")

        fun highlighted() = (previews.current as? Trail.Public)?.hit?.part
        strip.performMouseInput { enter(percentOffset(0.2f, 0.5f)) }
        compose.runOnIdle { assertEquals(1, highlighted()) }
        strip.performMouseInput { exit() }
        compose.runOnIdle { assertNull(highlighted()) }
        strip.performTouchInput { down(percentOffset(0.2f, 0.5f)) }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(1, highlighted()) }
        strip.performTouchInput { cancel() }
        compose.runOnIdle {
            assertNull(highlighted())
            assertNull(opened)
        }
        strip.performTouchInput { click(percentOffset(0.2f, 0.5f)) }
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun holdThenScrollCancelsTheHighlightWithoutOpening() {
        picker()
        val row = compose.onNodeWithTag("route-choice-2")
        row.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(trails[2], previews.current) }
        row.performTouchInput {
            moveBy(Offset(0f, -90f))
            moveBy(Offset(0f, -90f))
            up()
        }
        compose.runOnIdle {
            assertNull(previews.current)
            assertNull(opened)
        }
    }

    @Test
    fun hoveringAnAlternativeRestoresTheReviewedWalkOnExit() {
        val view = RouteView.Map.press(listOf(Trail.Walk(mine, 0.0), trails[0]), spot).alternatives()
        picker(view)
        compose.onNodeWithTag("route-choice-0").assertIsSelected()
        val row = compose.onNodeWithTag("route-choice-1")
        row.performMouseInput { enter(center) }
        compose.runOnIdle { assertEquals(trails[0], previews.current) }
        row.performMouseInput { exit() }
        compose.runOnIdle {
            assertNull(previews.current)
            assertNull(opened)
        }
        compose.onNodeWithTag("route-choice-0").assertIsSelected()
    }

    @Test
    fun focusMovesFromMineToASavedRouteAndDisposalClearsIt() {
        val summary = RoutesJson.preview(previewBody(routeBody("a")))!!.summary
        var showing by mutableStateOf(true)
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            val saved = favouriteRows(listOf(Favourite("a", 1L, summary)), words, null, "")
            if (showing) {
                CompositionLocalProvider(LocalTrailPreviews provides previews) {
                    Column {
                        TripRowView(mine, "Tur", "", { opened = 1 })
                        LazyColumn {
                            favouritesGroup(FavouritesGroup(saved, false, false, null, { opened = 2 }, {}, {}))
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("map-trip-own").requestFocus()
        compose.runOnIdle { assertEquals(Trail.Walk(mine, 0.0), previews.current) }
        compose.onNodeWithTag("route-kept-a").requestFocus()
        compose.runOnIdle {
            assertEquals(summary.trail(), previews.current)
            showing = false
        }
        compose.runOnIdle {
            assertNull(previews.current)
            assertNull(opened)
        }
    }
}
