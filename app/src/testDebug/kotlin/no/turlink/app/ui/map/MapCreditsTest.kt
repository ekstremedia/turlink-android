package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import no.turlink.app.follow.FollowState
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.routes.CC0
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteTiles
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.searchBody
import no.turlink.app.routes.walkerBody
import no.turlink.app.routes.walkerLineBody
import no.turlink.app.routes.walkerNotice
import no.turlink.app.routes.walkerPreviewBody
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The credits on the map (R42): the box, its OK, the button, and where they stand. */
@RunWith(RobolectricTestRunner::class)
// Real text: without it Robolectric measures a letter as one pixel, and no text is ever too long.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class MapCreditsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun bounds(tag: String): DpRect = node(tag).getUnclippedBoundsInRoot()

    private var settings by mutableStateOf(DeviceSettings())
    private var routes by mutableStateOf<CatalogueShown?>(null)
    private var asked by mutableStateOf(false)
    private var scaleShown by mutableStateOf(true)
    private val camera = CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0)

    /** The credits at the foot of the screen, answered as the model answers them. */
    private fun credits(
        fontScale: Float = 1f,
        beside: Dp = 0.dp,
    ) = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            Box(Modifier.fillMaxSize().padding(end = beside)) {
                val satellite = settings.layer == MapLayer.SATELLITE
                MapCredits(
                    satellite = satellite,
                    routes = routes,
                    open = creditsOpen(settings, asked),
                    onOpen = { asked = true },
                    onOk = {
                        asked = false
                        if (satellite) settings = settings.copy(creditsRead = true)
                    },
                    camera = camera,
                    scaleShown = scaleShown,
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            }
        }
    }

    @Test
    fun `on Outdoor their words are the button, which opens the box with the map's sources, and OK shuts it`() {
        credits()
        node("map-credits-box").assertDoesNotExist()
        compose.onNodeWithText("©\u00A0OpenMapTiles ©\u00A0OpenStreetMap", useUnmergedTree = true).assertIsDisplayed()

        node("map-credits-button").performClick()
        node("map-credits-button").assertDoesNotExist()
        node("map-credits-esri").assertDoesNotExist()
        compose
            .onNodeWithText(
                "©\u00A0OpenStreetMap contributors · ©\u00A0OpenMapTiles · " +
                    "Mapterhorn (©\u00A0Kartverket, Norwegian Polar Institute, Copernicus DEM)",
            ).assertIsDisplayed()

        node("map-credits-ok").performClick()
        node("map-credits-box").assertDoesNotExist()
        node("map-credits-button").assertIsDisplayed()
        assertFalse("Satellite's own have not been read", settings.creditsRead)
    }

    /** Stop the clock halfway through the credits panel's transition into a button (R42). */
    @Test
    fun `OK shrinks the box into the words, and does not swap the two`() {
        credits()
        node("map-credits-button").performClick()

        fun width() = node("map-credits-box").fetchSemanticsNode().boundsInRoot.width
        val whole = width()
        compose.mainClock.autoAdvance = false
        node("map-credits-ok").performClick()
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)
        assertTrue("${width()} of $whole", width() < whole)

        compose.mainClock.advanceTimeBy(2L * Motion.PANE_MS)
        node("map-credits-box").assertDoesNotExist()
        node("map-credits-button").assertIsDisplayed()
    }

    @Test
    fun `on Satellite the box is open until OK, and the words name Esri from then on`() {
        settings = DeviceSettings(layer = MapLayer.SATELLITE)
        credits()
        node("map-credits-esri").assertIsDisplayed()
        compose.onNodeWithText("©\u00A0OpenStreetMap contributors · ©\u00A0OpenMapTiles").assertIsDisplayed()

        // To Outdoor and back without an answer: still not read.
        settings = settings.copy(layer = MapLayer.OUTDOOR)
        compose.waitForIdle()
        node("map-credits-box").assertDoesNotExist()
        settings = settings.copy(layer = MapLayer.SATELLITE)
        compose.waitForIdle()

        node("map-credits-ok").performClick()
        node("map-credits-box").assertDoesNotExist()
        assertTrue(settings.creditsRead)
        compose.onNodeWithText("©\u00A0Esri ©\u00A0OpenStreetMap", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `the scale bar and the words are the two ends of one line, and the words stay where they are when the bar goes`() {
        credits()
        val scale = bounds("map-scale")
        val words = bounds("map-credits-button")
        assertEquals("the bar is at the left", 0.dp, scale.left)
        assertEquals("the words end at the right", 360.dp, words.right)
        assertEquals("both stand on the line", scale.bottom, words.bottom)
        assertTrue("$scale $words", words.left >= scale.right)

        scaleShown = false
        compose.waitForIdle()
        node("map-scale").assertDoesNotExist()
        assertEquals(words, bounds("map-credits-button"))
    }

    /** A phone's text at its largest step but one, where the words need two lines: they broke after a "©", and lay over the tools. */
    @Test
    fun `with large text the words break between two names, and still end at the right`() {
        credits(fontScale = 1.6f)
        val words = bounds("map-credits-button")
        assertEquals(360.dp, words.right)
        assertTrue("$words", words.left >= bounds("map-scale").right)
        assertEquals(listOf("©\u00A0OpenMapTiles", "©\u00A0OpenStreetMap"), lines())
    }

    /** Beside the tools over an open finder the last letter of a name stood on a line of its own ("OpenStreetMa", "p"). */
    @Test
    fun `where not even one name has room it is fitted, and never broken`() {
        credits(fontScale = 2f, beside = 80.dp)
        assertEquals(listOf("©\u00A0OpenMapTiles", "©\u00A0OpenStreetMap"), lines())
        val words = bounds("map-credits-button")
        assertEquals(280.dp, words.right)
        assertTrue("$words", words.left >= bounds("map-scale").right)
    }

    /** The short credits, line by line. */
    private fun lines(): List<String> {
        val laid = mutableListOf<TextLayoutResult>()
        val text = compose.onNodeWithText("OpenMapTiles", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(laid)
        return laid.single().run { (0 until lineCount).map { layoutInput.text.substring(getLineStart(it), getLineEnd(it)).trim() } }
    }

    @Test
    fun `a box the person opened stays over a change of layer`() {
        assertTrue(creditsOpen(DeviceSettings(layer = MapLayer.OUTDOOR), asked = true))
        assertTrue(creditsOpen(DeviceSettings(layer = MapLayer.SATELLITE, creditsRead = true), asked = true))
        assertFalse(creditsOpen(DeviceSettings(layer = MapLayer.SATELLITE, creditsRead = true), asked = false))
    }

    @Test
    fun `the words have a name and room for a finger`() {
        credits()
        node("map-credits-button").assertTouchHeightIsEqualTo(48.dp)
        val said = node("map-credits-button").fetchSemanticsNode().config
        assertEquals("Kildene til kartet", said[SemanticsProperties.ContentDescription].single())
    }

    @Test
    fun `the texts have the pane's own colour in the dark theme, whatever is around the pane`() {
        var ink = Color.Unspecified
        compose.setContent {
            TurLinkForestTheme(darkTheme = true) {
                ink = MaterialTheme.colorScheme.onSurface
                MapCredits(true, open = true, onOpen = {}, onOk = {}, camera = null, scaleShown = true)
            }
        }
        for (text in listOf("Esri World Imagery", "OpenMapTiles")) {
            val drawn = mutableListOf<TextLayoutResult>()
            compose
                .onNodeWithText(text, substring = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action!!
                .invoke(drawn)
            assertEquals(
                ink,
                drawn
                    .single()
                    .layoutInput.style.color,
            )
        }
    }

    @Test
    fun `with large text the box is whole`() {
        settings = DeviceSettings(layer = MapLayer.SATELLITE)
        credits(fontScale = 2f)
        val box = bounds("map-credits-box")
        assertTrue("$box", box.left >= 0.dp && box.right <= 360.dp && box.top >= 0.dp)
        val ok = bounds("map-credits-ok")
        assertTrue("$ok in $box", ok.bottom <= box.bottom && ok.right <= box.right)
    }

    /** The credits are measured before the pane under them: what they take, it does not get. */
    @Test
    @Config(sdk = [34], qualifiers = "nb-w320dp-h480dp")
    fun `on a small screen with large text the box leaves the pane under it its room, and OK in view`() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) {
                    MapCredits(true, open = true, onOpen = {}, onOk = {}, camera = null, scaleShown = true)
                    Box(Modifier.fillMaxWidth().height(200.dp).testTag("under"))
                }
            }
        }
        val under = bounds("under")
        assertEquals(200.dp, under.bottom - under.top)
        assertTrue("${bounds("map-credits-box")}", bounds("map-credits-box").top >= 0.dp)
        node("map-credits-ok").assertIsDisplayed()
        assertTrue(bounds("map-credits-ok").bottom <= under.top)
    }

    @Test
    fun `the source of the marked routes and the day of its data are there while they are on the map`() {
        credits()
        node("map-credits-button").performClick()
        node("map-credits-routes").assertDoesNotExist()
        routes = CatalogueShown("2026-12-15")
        node("map-credits-routes").assertTextEquals("©\u00A0Kartverket (Turrutebasen, CC BY 4.0, bearbeidet av TurLink)")
        node("map-credits-day").assertTextEquals("Turrutebasen, 2026-12-15")
        routes = CatalogueShown(null)
        node("map-credits-day").assertDoesNotExist()
    }

    private val kartverket = "©\u00A0Kartverket (Turrutebasen, CC BY 4.0, bearbeidet av TurLink)"

    private fun box(shown: CatalogueShown?) {
        routes = shown
        asked = true
        compose.waitForIdle()
    }

    /** Whether the box says [text]: the map's own sources name Kartverket for the terrain, so its credit for routes is looked for whole. */
    private fun says(text: String) =
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** What the phone keeps of a walker's route that is followed, read back as after the app was killed. */
    private fun followed(notice: org.json.JSONObject = walkerNotice()): MarkedRoute {
        val open = OpenRoute(RoutePick.Unlisted("w", itself = true), preview = RoutesJson.preview(walkerPreviewBody("w", notice = notice)))
        return MarkedRoute.ofJson(open.marked(RoutesJson.line(walkerLineBody("w"), "w", "41")!!).toJson())
    }

    private fun following(marked: MarkedRoute) = FollowState(marked.key, "Turen", emptyList(), null, marked = marked)

    @Test
    fun `a walker's route that is followed is credited to the walker, under their licence`() {
        credits()
        box(catalogueShown(RouteFinderState(), following(followed()), finding = false))
        node("map-credits-walker").assertTextEquals("Kari Eksempel, turgåer (CC BY 4.0)")
        assertFalse(says("Turrutebasen"))

        box(catalogueShown(RouteFinderState(), following(followed(walkerNotice(author = null, licence = CC0))), finding = false))
        node("map-credits-walker").assertTextEquals("Anonym, turgåer (CC0)")
        assertFalse(says("Turrutebasen"))
    }

    @Test
    fun `one that was followed before the app kept whose it is opens, and is not said to be Kartverket's`() {
        val old = MarkedRoute.ofJson("""{"id":"w","finish":"one_way","closed":false,"ways":false}""")
        credits()
        box(catalogueShown(RouteFinderState(), following(old), finding = false))
        node("map-credits-walker").assertTextEquals("Fra turgåere")
        assertFalse(says("Turrutebasen"))

        // Of the catalogue: a marked route has no way it ends, and an outing had the day of its data.
        for (kept in listOf("""{"id":"a","closed":true}""", """{"id":"a","finish":"loop","closed":false,"day":"2026-12-15"}""")) {
            box(catalogueShown(RouteFinderState(), following(MarkedRoute.ofJson(kept)), finding = false))
            node("map-credits-routes").assertTextEquals(kartverket)
            node("map-credits-walker").assertDoesNotExist()
        }
    }

    @Test
    fun `while the finder is open whoever has made what is drawn is named, and nobody else`() {
        fun list(vararg rows: org.json.JSONObject) =
            RoutesJson.page(searchBody(rows.toList()))!!.let { RouteFinderState(rows = it.rows, notice = it.notice) }

        fun RouteFinderState.looking(
            body: org.json.JSONObject,
            favourite: Boolean = false,
        ) = copy(open = OpenRoute(RoutePick.Unlisted("w", itself = true, favourite = favourite), preview = RoutesJson.preview(body)))
        credits()
        val tiles = RouteTiles("https://turlink.no/map", 6, 12)
        box(catalogueShown(RouteFinderState(tiles = tiles), null, finding = false))
        node("map-credits-routes").assertTextEquals(kartverket)
        box(catalogueShown(list(routeBody("a")), null, finding = true))
        node("map-credits-routes").assertTextEquals(kartverket)
        node("map-credits-walker").assertDoesNotExist()

        // The catalogue's paths are on the map with a walker's line.
        box(catalogueShown(list(walkerBody("w"), routeBody("a")), null, finding = true))
        node("map-credits-routes").assertTextEquals(kartverket)
        node("map-credits-walker").assertTextEquals("Fra turgåere")

        // A favourite and a route from a mail stand alone there.
        for (alone in listOf(
            list(routeBody("a")).looking(walkerPreviewBody("w"), favourite = true),
            RouteFinderState().looking(walkerPreviewBody("w")),
        )) {
            box(catalogueShown(alone, null, finding = true))
            node("map-credits-walker").assertTextEquals("Kari Eksempel, turgåer (CC BY 4.0)")
            assertFalse(says("Turrutebasen"))
        }
        // A walker on the small card keeps the same credit while the surrounding rows are off the map.
        val walker = list(routeBody("a")).looking(walkerPreviewBody("w"))
        box(catalogueShown(walker.copy(card = walker.open, open = null), null, finding = true, selectedOnly = true))
        node("map-credits-walker").assertTextEquals("Kari Eksempel, turgåer (CC BY 4.0)")
        assertFalse(says("Turrutebasen"))

        box(catalogueShown(RouteFinderState().looking(previewBody(routeBody("w"))), null, finding = true))
        node("map-credits-routes").assertTextEquals(kartverket)
        node("map-credits-day").assertTextEquals("Turrutebasen, 2026-12-15")

        // Following a walker's route while the catalogue's paths are drawn: both.
        box(catalogueShown(list(routeBody("a")), following(followed()), finding = true))
        node("map-credits-routes").assertTextEquals(kartverket)
        node("map-credits-walker").assertTextEquals("Kari Eksempel, turgåer (CC BY 4.0)")
    }
}
