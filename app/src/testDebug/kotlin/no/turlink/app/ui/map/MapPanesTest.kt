package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.Review
import no.turlink.app.trips.ReviewStatus
import no.turlink.app.trips.ReviewTrip
import no.turlink.app.trips.Sample
import no.turlink.app.trips.ServerTrack
import no.turlink.app.ui.AutofillTest
import no.turlink.app.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The map's panes as drawn: what a press does, which rows are there, and how big the buttons are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapPanesTest {
    @get:Rule
    val compose = createComposeRule()

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun bounds(tag: String): DpRect = node(tag).getUnclippedBoundsInRoot()

    // ---- The walk in the bar

    private var status by mutableStateOf(WalkStatus.RECORDING)
    private var pauses = 0
    private var finishes = 0

    private fun walkBar() =
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                WalkBar(
                    form = BarForm.of(360, 800),
                    status = status,
                    numbers = NumbersFormat.Text("00:23:07", "1,50 km", "21 m", "74 m"),
                    onPause = { pauses++ },
                    onFinish = { finishes++ },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

    private fun said(tag: String) = node(tag).fetchSemanticsNode().config

    @Test
    // Real text: without it a line is not as high as it is drawn.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the walk's bar has time, distance and ascent, Pause and Finish, and neither height nor a profile`() {
        walkBar()
        node("map-time").assertTextEquals("00:23:07")
        node("map-distance").assertTextEquals("1,50 km")
        node("map-ascent").assertTextEquals("21 m")
        node("map-height").assertDoesNotExist()
        node("map-profile").assertDoesNotExist()
        assertEquals("Tar opp", said("map-status")[SemanticsProperties.ContentDescription].single())
        assertEquals("Pause", said("map-pause")[SemanticsProperties.ContentDescription].single())
        assertEquals("Avslutt", said("map-finish")[SemanticsProperties.ContentDescription].single())

        node("map-pause").assertTouchHeightIsEqualTo(48.dp).performClick()
        node("map-finish").assertTouchHeightIsEqualTo(48.dp).performClick()
        assertEquals(1 to 1, pauses to finishes)
        val bar = bounds("map-controller")
        assertEquals(64.dp, bar.bottom - bar.top)
    }

    @Test
    fun `paused it says so over the time, and the button continues`() {
        status = WalkStatus.PAUSED
        walkBar()
        compose.onNodeWithText("På pause", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Tid", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("Fortsett", said("map-pause")[SemanticsProperties.ContentDescription].single())
        assertEquals("På pause", said("map-pause")[SemanticsProperties.StateDescription])
    }

    @Test
    fun `waiting for the first fix it says so in place of the numbers`() {
        status = WalkStatus.WAITING
        walkBar()
        node("map-status").assertTextEquals("Venter på GPS")
        node("map-time").assertDoesNotExist()
        node("map-pause").assertIsDisplayed()
    }

    // ---- The height profile is the finish dialog's (R36, R37)

    private fun finish(fixes: Int = 1) =
        compose.setContent {
            FinishDialog(
                NumbersFormat.Text("00:23:07", "1,50 km", "21 m", "74 m"),
                "Tur",
                fixes,
                false,
                {},
                {},
                {},
                {},
                Numbers.Profile.Drawn(listOf(1120.0, 1168.0)),
            )
        }

    /** What nearly everybody is there for lay under the edge of what scrolls. */
    @Test
    @Config(qualifiers = "nb-w800dp-h360dp", shadows = [AutofillTest.DialogWindow::class])
    fun `on its side Save is in view in the finish dialog, on the line of the two others`() {
        finish(fixes = 5)

        node("map-finish-save").assertIsDisplayed()
        val (discard, back, save) = listOf("discard", "back", "save").map { node("map-finish-$it").getUnclippedBoundsInRoot() }
        assertEquals(discard.top, save.top)
        assertTrue("$back $save", back.right <= save.left)
    }

    @Test
    fun `the finish dialog shows the walk's height profile over its numbers`() {
        finish()
        node("map-profile").assertIsDisplayed()
        assertTrue(bounds("map-profile").bottom <= bounds("map-finish-time").top)
        node("map-finish-height").assertTextEquals("74 m")
    }

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp")
    fun `a low screen's finish dialog has no profile, as the web's`() {
        finish()
        node("map-finish-time").assertExists()
        node("map-profile").assertDoesNotExist()
    }

    // ---- The layers button

    private var satellite by mutableStateOf(false)
    private var opened = 0
    private var shared = 0
    private var north = 0
    private var locate by mutableStateOf(LocateMode.OFF)
    private var camera by mutableStateOf<CameraInfo?>(null)

    private var full by mutableStateOf(false)
    private var fit by mutableStateOf(false)
    private val zooms = mutableListOf<String>()
    private var zoom by mutableStateOf<ZoomButtons?>(ZoomButtons({ zooms += "in" }, { zooms += "out" }, canIn = true, canOut = true))

    private fun tools() =
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Tools(
                    locate = locate,
                    camera = camera,
                    onNorth = { north++ },
                    fit = fit,
                    onFit = {},
                    fullscreen = full,
                    onFullscreen = {},
                    onLocate = {},
                    satellite = satellite,
                    onLayers = { opened++ },
                    zoom = zoom,
                    onShare = { shared++ },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }

    @Test
    fun `the tools are the web's, from the top Layers, Zoom in, Zoom out and Share this view, until a state brings more`() {
        tools()
        val order = listOf("map-layers", "map-zoom-in", "map-zoom-out", "map-view-share")
        order.forEach { node(it).assertIsDisplayed() }
        order.zipWithNext { over, under -> assertTrue("$over is over $under", bounds(over).bottom <= bounds(under).top) }
        assertEquals("Zoom inn", said("map-zoom-in")[SemanticsProperties.ContentDescription].single())
        assertEquals("Zoom ut", said("map-zoom-out")[SemanticsProperties.ContentDescription].single())
        order.forEach { assertEquals("$it is 44 dp", 44.dp, bounds(it).bottom - bounds(it).top) }
        assertEquals(
            "what grows out of Layers",
            layersUnderTop(alone = false),
            (bounds("map-layers").top + bounds("map-layers").bottom) / 2,
        )

        node("map-view-share").performClick()
        assertEquals(1, shared)
        node("map-zoom-in").performClick()
        node("map-zoom-out").performClick()
        assertEquals(listOf("in", "out"), zooms)
        listOf("map-locate", "map-fit", "map-fullscreen", "map-compass").forEach { node(it).assertDoesNotExist() }
        val alone = bounds("map-layers")

        fit = true
        full = true
        compose.waitForIdle()
        listOf("map-fit", "map-fullscreen", "map-locate").forEach {
            node(it).assertIsDisplayed()
            assertTrue("$it is under the tools that are always there", bounds(it).top >= bounds("map-view-share").bottom)
        }
        assertEquals("no tool moves", alone, bounds("map-layers"))
    }

    @Test
    fun `a zoom button is dimmed at its end of the range and takes no press there`() {
        zoom = zoom?.copy(canIn = false)
        tools()
        node("map-zoom-in").assertIsNotEnabled().performClick()
        node("map-zoom-out").assertIsEnabled()
        zoom = zoom?.copy(canIn = true, canOut = false)
        compose.waitForIdle()
        node("map-zoom-in").assertIsEnabled()
        node("map-zoom-out").assertIsNotEnabled().performClick()
        assertEquals(emptyList<String>(), zooms)
    }

    @Test
    fun `without the zoom buttons the tools are Layers and Share this view`() {
        zoom = null
        tools()
        node("map-zoom-in").assertDoesNotExist()
        node("map-zoom-out").assertDoesNotExist()
        assertTrue(bounds("map-layers").bottom <= bounds("map-view-share").top)
        assertEquals(layersUnderTop(alone = false), (bounds("map-layers").top + bounds("map-layers").bottom) / 2)
    }

    @Test
    fun `the zoom buttons are tools only where the map holds them with all that a state brings`() {
        listOf(360 to 633, 411 to 860, 320 to 641, 800 to 1200).forEach { (wide, high) ->
            assertTrue("$wide x $high", zoomAmongTools(wide.dp, high.dp))
        }
        listOf(360 to 632, 411 to 568, 359 to 640, 860 to 380, 700 to 312).forEach { (wide, high) ->
            assertFalse("$wide x $high", zoomAmongTools(wide.dp, high.dp))
        }
    }

    @Test
    fun `R35 a press on Layers asks for the panel once`() {
        tools()
        node("map-layers").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `R35 a screen reader hears the base map with one Layers action and no hold shortcut`() {
        tools()
        val first = node("map-layers").fetchSemanticsNode().config
        assertEquals("Kartlag", first[SemanticsProperties.ContentDescription].single())
        assertEquals("Friluft", first[SemanticsProperties.StateDescription])
        assertEquals(null, first[SemanticsActions.OnClick].label)
        assertFalse(first.contains(SemanticsActions.OnLongClick))

        satellite = true
        compose.waitForIdle()
        val then = node("map-layers").fetchSemanticsNode().config
        assertEquals("Satellitt", then[SemanticsProperties.StateDescription])
        assertEquals(null, then[SemanticsActions.OnClick].label)
        assertFalse(then.contains(SemanticsActions.OnLongClick))
    }

    // ---- The compass and Locate (D49)

    @Test
    fun `the compass is there only while the map is turned or tilted, and moves no other tool`() {
        val flat = CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0)
        camera = flat
        tools()
        val before = bounds("map-layers")
        compose.onAllNodesWithTag("map-compass").assertCountEquals(0)

        camera = flat.copy(bearing = 90.0)
        compose.waitForIdle()
        node("map-compass").assertContentDescriptionEquals("Vend kartet mot nord").performClick()
        assertEquals(1, north)
        assertEquals(before, bounds("map-layers"))
        assertTrue(bounds("map-compass").top >= bounds("map-view-share").bottom)

        camera = flat.copy(tilt = 30.0)
        compose.waitForIdle()
        node("map-compass").assertExists()
        camera = flat
        compose.waitForIdle()
        compose.onAllNodesWithTag("map-compass").assertCountEquals(0)
    }

    @Test
    fun `locate says that the map turns with the person, and the way back to north is in view`() {
        locate = LocateMode.FACING
        full = true
        tools()
        assertEquals("kartet snur seg med deg", node("map-locate").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        node("map-compass").assertExists()
    }

    private val flat = CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0)

    /** A change while the clock stands still, as far as the screen. */
    private fun now(change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    /** How big the compass is drawn, growth and all. */
    private fun compassWidth(): Float =
        node("map-compass")
            .fetchSemanticsNode()
            .boundsInRoot.width

    /** A finger on where the compass is drawn, whatever takes it there. */
    private fun pressThere() {
        val at =
            node("map-compass")
                .fetchSemanticsNode()
                .boundsInRoot.center
        compose.onRoot().performTouchInput { click(Offset(at.x, at.y)) }
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun `the compass grows in, and can be pressed before it has arrived, twice over (R43)`() {
        camera = flat
        tools()
        compose.mainClock.autoAdvance = false
        now { camera = flat.copy(bearing = 90.0) }
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS / 2L)
        val growing = compassWidth()

        pressThere()
        pressThere()
        assertEquals(2, north)

        compose.mainClock.advanceTimeBy(Motion.SMALL_MS.toLong())
        assertTrue("$growing ${compassWidth()}", growing < compassWidth())
    }

    @Test
    fun `back at north the compass fades out, cannot be pressed or read, and turns round when the map turns again (R43)`() {
        camera = flat.copy(bearing = 90.0)
        tools()
        val whole = compassWidth()
        val before = bounds("map-layers")
        compose.mainClock.autoAdvance = false
        now { camera = flat }
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS / 2L)

        assertTrue("$whole ${compassWidth()}", compassWidth() < whole)
        compose.onNodeWithTag("map-compass").assertDoesNotExist()
        pressThere()
        assertEquals(0, north)
        assertEquals(before, bounds("map-layers"))

        now { camera = flat.copy(bearing = 20.0) }
        compose.onNodeWithTag("map-compass").assertExists()
        pressThere()
        assertEquals(1, north)

        now { camera = flat }
        compose.mainClock.advanceTimeBy(2L * Motion.SMALL_MS)
        node("map-compass").assertDoesNotExist()
    }

    @Test
    fun `while the map turns with the person the compass does not flicker as the map passes north`() {
        locate = LocateMode.FACING
        camera = flat
        tools()
        val whole = compassWidth()
        compose.mainClock.autoAdvance = false

        listOf(0.6, 0.4, 0.6, 359.6, 0.0).forEach { bearing ->
            now { camera = flat.copy(bearing = bearing) }
            compose.onNodeWithTag("map-compass").assertExists()
            assertEquals(whole, compassWidth())
        }
    }

    // ---- A review's controller

    private fun trip(samples: List<Sample>) =
        ReviewTrip(
            uuid = "t1",
            name = "Tur",
            startedAtMs = 0,
            utcOffsetS = 0,
            distanceM = 120.0,
            ascentM = null,
            durationS = 60.0,
            segments = listOf(samples.map { it.at }),
            samples = samples,
            onDevice = true,
            onServer = false,
            track = ServerTrack(samples.map { it.at.lon }, samples.map { it.at.lat }, samples.map { it.ele }, listOf(0)),
        )

    private fun review(
        heights: Boolean = true,
        fontScale: Float = 1f,
    ) = compose.setContent {
        val samples = List(3) { i -> Sample(LonLatPoint(8.28 + i / 1000.0, 61.62), 1120.0.takeIf { heights }, i * 60.0) }
        val trip = trip(samples)
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            ReviewController(
                Review(trip.uuid, ReviewStatus.READY, trip),
                "nb",
                ReviewActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
            )
        }
    }

    private fun recordIsNoBiggerThanFollow() {
        val record = bounds("map-review-record")
        val follow = bounds("map-review-follow")
        assertTrue("record ${record.width}, follow ${follow.width}", record.width < follow.width)
        // As in the bar, where it has no more of the row than its words need.
        assertTrue("${record.width}", record.width < bounds("map-review-controller").width * 0.45f)
        node("map-review-record").assertHeightIsAtLeast(48.dp)
        assertEquals(record.top, follow.top)
    }

    @Test
    fun `in a review Follow is the big button and Record stays as in the dock`() {
        review()
        recordIsNoBiggerThanFollow()
        node("map-review-profile").assertIsDisplayed()
    }

    /** "Record a trip" went on two lines beside a Follow that had room to spare (the walk of 2026-12-27). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    // The card on a phone of 360 dp, between the map's two edges.
    @Config(qualifiers = "en-w336dp-h640dp")
    fun `Record keeps its words on one line on a narrow phone`() {
        review()
        val lines = mutableListOf<TextLayoutResult>()
        compose
            .onNode(hasText("Record a trip") and hasAnyAncestor(hasTestTag("map-review-record")), useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(lines)
        assertEquals(1, lines.single().lineCount)
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun `the two stand side by side on a narrow phone too, and a trip without heights has no profile row`() {
        review(heights = false)
        recordIsNoBiggerThanFollow()
        node("map-review-profile").assertDoesNotExist()
        node("map-review-handle").assertIsDisplayed()
    }

    @Test
    fun `with very large text they stand under each other`() {
        review(fontScale = 2f)
        assertTrue(bounds("map-review-record").top >= bounds("map-review-follow").bottom)
        node("map-review-record").assertIsDisplayed()
    }
}
