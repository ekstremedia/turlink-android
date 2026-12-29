package no.turlink.app.ui.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.Lifecycle
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Reply
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.WarningsApi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The danger warnings a person can see and open (R52): the chip's sign, the panel's rows and the dialog they open. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class WarningPanesTest : WarningPanesHarness() {
    /** What is asked for the sign, whatever the map looks at: the list, then each source's shapes once. */
    private val asked = listOf("list", "shapes aaa", "shapes f10d", "shapes 511de", "shapes e7")

    private val weatherSaid = "Været her: 3° 0,4 mm. Lette regnbyger"

    private fun name(): String =
        compose
            .onNodeWithTag("map-weather")
            .fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription]
            .single()

    private fun looking(at: LatLon = west) {
        screen()
        rest(at)
        idle(1000)
    }

    private fun openPanel() {
        press("map-weather")
        settle()
        idle(1000)
    }

    private fun rows() =
        compose
            .onAllNodesWithTag("map-weather-warning")
            .fetchSemanticsNodes()
            .map { node -> node.config[SemanticsProperties.Text].joinToString(" | ") { it.text } }

    @Test
    fun `R52 the chip has the sign beside the weather, and says the warnings before it`() {
        warningsServed()
        weatherServed()
        looking()

        val said = name()
        assertTrue(said, said.startsWith("Snøskredfare 3: Betydelig, Nordenskiöld Land. Flomfare 2: Gult nivå, deler av Sør-Norge. "))
        assertTrue(said, "Skogbrannfare 2: Gult nivå, Deler av Østlandet" in said)
        assertTrue(said, said.endsWith(". $weatherSaid"))
        assertEquals(44.dp, bounds("map-weather").height)

        openPanel()

        // With weather beside it a press opens the panel, not a warning.
        here("map-weather-box", "map-weather-warnings")
        gone("map-warning")
        val rows = rows()
        assertEquals(rows.toString(), 3, rows.size)
        assertEquals("Snøskredfare 3: Betydelig | Nordenskiöld Land", rows[0])
        assertEquals("Flomfare 2: Gult nivå | deler av Sør-Norge", rows[1])
        assertTrue(rows[2], rows[2].startsWith("Skogbrannfare 2: Gult nivå | Deler av Østlandet · til "))
        // Over the weather, and from edge to edge.
        val part = bounds("map-weather-warnings")
        assertTrue("$part", part.bottom <= bounds("map-weather-place").top)
        assertEquals(bounds("map-weather-box").width, part.width)
        drawn("map-weather-warning-foot").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("At det ikke finnes noe varsel, betyr ikke at det er trygt.")).assertExists()
        compose.onNode(hasText("Varsel: Varsom.no")).assertHasClickAction()
        compose.onNode(hasText("Værvarsler: MET Norway")).assertHasClickAction()
    }

    @Test
    fun `R52 a saved zone shows the warnings alongside the forecast`() {
        warningsServed()
        weatherServed()
        hide(west)
        looking()

        assertTrue(name(), name().endsWith(". $weatherSaid"))
        assertEquals(1, forecasts.size)
        openPanel()
        here("map-weather-box", "map-weather-warnings")
        assertEquals(3, rows().size)
    }

    @Test
    fun `R52 with unreadable zones the sign stands alone and opens the list of warnings here`() {
        warningsServed()
        weatherServed()
        zonesUnreadable = true
        looking()

        assertTrue("weather was asked without the zones: $forecasts", forecasts.isEmpty())
        assertTrue(name(), "Været" !in name())
        val at = bounds("map-weather")
        assertEquals(44.dp, at.width)
        assertEquals(44.dp, at.height)
        val finger = compose.onNodeWithTag("map-weather").fetchSemanticsNode().touchBoundsInRoot
        val least = with(compose.density) { 48.dp.toPx() }
        assertTrue("$finger is too small", finger.width >= least && finger.height >= least)
        assertEquals(asked, requests)

        press("map-weather")
        settle()

        gone("map-weather-box")
        assertEquals(
            SheetView.Here::class,
            model.warnings.sheet.view!!::class,
        )
        compose.onNodeWithTag("map-warning-here-avalanche-3003").assertExists()
        compose.onNodeWithTag("map-warning-here-flood-525535").assertExists()
        compose.onNodeWithTag("map-warning-here-weather-a").assertExists()

        // Looking elsewhere, closer and further off, asks nothing more.
        change { model.warnings.close() }
        requests.clear()
        for (place in listOf(east, LatLon(65.0, 15.0), west)) rest(place)
        rest(west, zoom = 5.0)
        rest(west)
        assertEquals(emptyList<String>(), requests)
    }

    @Test
    fun `R52 the requests are the same for a map that looks somewhere else`() {
        warningsServed()
        weatherServed()
        looking(LatLon(69.6, 18.9))

        assertEquals(asked, requests)
    }

    @Test
    fun `R52 where only one warning counts the sign alone opens it, and avalanche 2 is a row without a sign`() {
        warningsServed()
        looking(east)

        val said = name()
        assertEquals("Jordskredfare 4: Rødt nivå, Deler av Trøndelag og Nordland", said)
        press("map-weather")
        settle()

        compose.onNodeWithTag("map-warning-level").assertTextContains("Jordskredfare 4", substring = true)
        assertEquals("525520", (model.warnings.sheet.view as SheetView.One).item.id)
    }

    @Test
    fun `R52 avalanche 2 has its row in the panel and no sign`() {
        made.landslide = emptyList()
        warningsServed()
        weatherServed()
        looking(east)

        assertEquals(weatherSaid, name())
        openPanel()
        assertEquals(listOf("Snøskredfare 2: Moderat | Jotunheimen"), rows())
    }

    @Test
    fun `R52 a warning without a shape counts outside Norway, where the weather is silent`() {
        made.change = { list -> list.getJSONArray("weather").getJSONObject(0).put("id", "nowhere") }
        warningsServed()
        weatherServed()
        looking(LatLon(55.0, 10.0))

        assertTrue(forecasts.isEmpty())
        val said = name()
        assertTrue(said, said.startsWith("Skogbrannfare 2: Gult nivå, "))
        assertTrue(said, said.endsWith("ukjent hvor det gjelder"))
    }

    @Test
    fun `R52 below zoom 8 there is no sign, and nothing is asked before the map has come that close`() {
        warningsServed()
        screen()
        rest(zoom = 7.9)
        idle(1000)
        assertEquals(emptyList<String>(), requests)
        gone("map-weather")

        rest(zoom = 8.0)
        idle(1000)
        assertEquals(asked, requests)
        here("map-weather")

        rest(zoom = 7.0)
        idle(1000)
        gone("map-weather")
    }

    @Test
    fun `R52 nothing of the warnings is fetched with the app out of sight, also while a walk is recorded`() {
        warningsServed()
        screen()
        change { state = recording() }
        rest()
        assertEquals(1, requests.count { it == "list" })

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitForIdle()
        clock.ms += 20 * 60_000L
        idle(20 * 60_000L)
        assertEquals(1, requests.count { it == "list" })

        // The control: back in sight, the list is read again.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        settle()
        assertEquals(2, requests.count { it == "list" })
    }

    @Test
    fun `R52 the sign goes with the chip in full screen and while a zone is placed, on its way out as a pane`() {
        warningsServed()
        looking()

        compose.mainClock.autoAdvance = false
        now { model.setFullscreen(true) }
        compose.mainClock.advanceTimeBy(100)
        // Half out: still drawn, and not for a screen reader.
        leaving("map-weather")
        compose.mainClock.autoAdvance = true
        idle(1000)
        gone("map-weather")

        change { model.setFullscreen(false) }
        idle(1000)
        here("map-weather")

        change { model.startPlacing() }
        idle(1000)
        gone("map-weather")
    }

    @Test
    fun `R52 a row opens its warning for today, and the day row goes there with it`() {
        warningsServed()
        weatherServed()
        looking()
        openPanel()
        change { model.warnings.sheet.day = 2 }

        compose.onAllNodesWithTag("map-weather-warning")[0].performScrollTo().performClick()
        settle()

        compose.onNodeWithTag("map-warning").assertIsDisplayed()
        assertEquals("3003", (model.warnings.sheet.view as SheetView.One).item.id)
        assertEquals(0, model.warnings.sheet.day)
        here("map-weather-box")
    }

    @Test
    fun `R52 a list that cannot be had is said in the panel, with no sign and nothing said of MET's`() {
        warningsServed(
            object : WarningsApi by OfflineWarningsApi {
                override suspend fun list(etag: String?) = Reply(503)
            },
        )
        weatherServed()
        looking()

        assertEquals(weatherSaid, name())
        openPanel()

        here("map-weather-warnings")
        assertTrue(rows().isEmpty())
        for (what in listOf("Snøskredvarslene", "Flomvarslene", "Jordskredvarslene")) {
            compose.onNode(hasText("$what er ikke tilgjengelige nå.", substring = true)).assertExists()
        }
        compose.onNode(hasText("Farevarsler", substring = true)).assertDoesNotExist()
        gone("map-weather-warning-foot")

        // Each note has its own way to its source, as high as a finger needs.
        val ways = compose.onAllNodesWithText("Varsom.no")
        ways.assertCountEquals(3)
        ways.onFirst().assertHeightIsAtLeast(48.dp).performClick()
        val opened = shadowOf(compose.activity).nextStartedActivity
        assertEquals("https://www.varsom.no/snoskred/varsling/", opened?.dataString)
    }

    @Test
    fun `R52 a source that cannot be told and an old one are said over the rows of the others`() {
        made.change = { list ->
            list.getJSONObject("sources").put("flood", JSONObject().put("state", "unavailable"))
            list.getJSONObject("sources").getJSONObject("landslide").put("state", "old")
        }
        warningsServed()
        weatherServed()
        looking(east)

        val said = name()
        assertTrue(said, "Jordskredvarsel hentet tor. 24. des., 13:00. Nyere kunne ikke hentes." in said)
        openPanel()
        compose.onNode(hasText("Flomvarslene er ikke tilgjengelige nå.", substring = true)).assertExists()
        compose.onNode(hasText("Jordskredvarsel hentet", substring = true)).assertExists()
        assertEquals(2, rows().size)
    }

    @Test
    fun `R52 where the site has the warnings off nothing of them is on the chip or in the panel`() {
        weatherServed()
        looking()

        assertEquals(weatherSaid, name())
        openPanel()
        gone("map-weather-warnings", "map-weather-warning-foot")
    }

    @Test
    fun `R52 the dialog outlives the screen being composed anew, and is not up over another screen`() {
        warningsServed()
        var composed by mutableStateOf(true)
        var front by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalInFront provides front) { if (composed) Panes() }
        }
        rest()
        idle(1000)
        press("map-weather")
        settle()
        compose.onNodeWithTag("map-warning").assertExists()

        // As a rotation makes it anew, over the same model.
        composed = false
        idle(1000)
        compose.onNodeWithTag("map-warning").assertDoesNotExist()
        composed = true
        idle(1000)
        compose.onNodeWithTag("map-warning").assertExists()

        front = false
        idle(1000)
        compose.onNodeWithTag("map-warning").assertDoesNotExist()
    }

    @Test
    fun `R52 another account closes the dialog`() {
        warningsServed()
        change { model.setOwner(Owners.GUEST) }
        looking()
        press("map-weather")
        settle()
        compose.onNodeWithTag("map-warning").assertExists()

        change { model.setOwner(Owners.account(7)) }
        idle(1000)

        compose.onNodeWithTag("map-warning").assertDoesNotExist()
        assertNull(model.warnings.sheet.view)
    }

    @Test
    fun `R52 Remove everything closes the dialog, and the place with its sign is forgotten`() {
        warningsServed()
        looking()
        press("map-weather")
        settle()
        compose.onNodeWithTag("map-warning").assertExists()

        change { model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.DeviceErased), mapCovered = false) }
        settle()
        idle(1000)

        compose.onNodeWithTag("map-warning").assertDoesNotExist()
        assertNull(model.warnings.here.value)
        gone("map-weather")
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w360dp-h640dp")
    fun `R52 at large text the panel with its warnings is scrolled to its foot`() {
        fontScale = 2f
        warningsServed()
        weatherServed()
        looking()
        openPanel()

        val sheet = bounds("map-weather-box")
        assertTrue("$sheet leaves no map", sheet.top >= 158.dp && sheet.bottom <= 640.dp)
        here("map-weather-close")
        drawn("map-weather-yr").performScrollTo().assertIsDisplayed()
        // The last of the foot, whole.
        drawn("map-weather-updated").performScrollTo()
        val last = bounds("map-weather-updated")
        assertTrue("$last is cut by $sheet", last.bottom <= bounds("map-weather-box").bottom)
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w800dp-h360dp-land")
    fun `R52 on its side the panel with its warnings is scrolled to its foot`() {
        warningsServed()
        weatherServed()
        looking()
        openPanel()

        assertTrue(bounds("map-weather-box").bottom <= 360.dp)
        drawn("map-weather-warning-foot").performScrollTo().assertIsDisplayed()
        drawn("map-weather-yr").performScrollTo().assertIsDisplayed()
    }
}
