package no.turlink.app.ui.map

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.weather.Rest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val NONE = "Det er ikke noe varsel om snøskred, flom eller jordskred langs ruta i dag, i morgen eller i overmorgen."
private const val NONE_WEATHER =
    "Det er ikke noe varsel om snøskred, flom, jordskred eller vær på land langs ruta i dag, i morgen eller i overmorgen. " +
        "Varsler til sjøs er ikke tatt med."
private const val COMING = "Henter hele rutelinja. Flere varsler kan komme til …"
private const val SAFE = "At det ikke finnes noe varsel, betyr ikke at det er trygt."

/** A route's or an outing's preview with its warnings (map-screen R52, "Along a route"), through the real model and panes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class RouteWarningsPanesTest : RouteWarningsHarness() {
    private fun rows() = compose.onAllNodesWithTag("route-warning")

    /** The preview's own list: what is far down in it is not there before it is scrolled to. */
    private fun list() = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("route-preview")), true)

    /** What each row says, its words one after another. */
    private fun said() =
        rows().fetchSemanticsNodes().map { row ->
            row.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .joinToString(" | ") { it.text }
        }

    private val inTheRow = hasAnyAncestor(hasTestTag("route-warnings"))
    private val inTheStrip = hasAnyAncestor(hasTestTag("route-warned"))

    /** [text] is said in the row under "Follow", alone or among more. */
    private fun words(text: String) = compose.onNode(hasText(text, substring = true) and inTheRow, true)

    /** Nothing of [parts] is said of the warnings, in the row or in the strip. */
    private fun noWords(vararg parts: String) =
        parts.forEach { compose.onNode(hasText(it, substring = true) and (inTheRow or inTheStrip), true).assertDoesNotExist() }

    /** [tag], the strip or the row, is brought to where it can be pressed, and opened. */
    private fun open(tag: String) {
        list().performScrollToNode(hasTestTag("$tag-toggle"))
        compose.onNodeWithTag("$tag-toggle").performClick()
        settle()
        idle(1000)
    }

    private fun opened(): String? {
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        return started?.dataString
    }

    @Test
    fun `R52 a previewed route lists what it runs into before Follow, with no rest of the map and no layer on`() {
        warningsServed()
        screen()
        assertEquals(emptyList<String>(), requests)
        preview("west")
        assertEquals("closed, it lists none of them", emptyList<String>(), said())
        compose
            .onNodeWithTag("route-warned-toggle")
            .assert(hasText("Snøskredfare 3: Betydelig"))
            .assert(hasText("I dag: 3 · I morgen: 2 · lør. 26.: Ukjent · og 2 til"))
        list().performScrollToNode(hasTestTag("route-follow"))
        assertTrue(bounds("route-warned").bottom <= bounds("route-follow").top)
        open("route-warned")

        assertEquals("list", requests.first())
        assertEquals(
            listOf(
                "Snøskredfare 3: Betydelig | Nordenskiöld Land | I dag: 3 · I morgen: 2 · lør. 26.: Ukjent",
                "Flomfare 2: Gult nivå | deler av Sør-Norge | I dag · I morgen til kl. 06:59",
            ),
            said().take(2),
        )
        assertEquals(3, said().size)
        assertTrue(said()[2], said()[2].startsWith("Skogbrannfare 2: Gult nivå | Deler av Østlandet | I dag · til "))
        // The made-up list has no third day: that is said, and never that there is none.
        list().performScrollToNode(hasTestTag("route-warnings"))
        words("Snøskred: Vi vet ikke om ruta krysser et varsel (lør. 26.).").assertExists()
        list().performScrollToNode(hasTestTag("route-warned"))
        compose.onNode(hasText(SAFE) and inTheStrip, true).assertExists()
        noWords("Det er ikke noe varsel", "Ingen varsler", "Henter")

        // The credits are links to the sources, opened only at a press.
        assertEquals(null, opened())
        compose.onNodeWithText("Varsel: Varsom.no").performScrollTo().performClick()
        assertEquals("https://www.varsom.no/", opened())
        compose.onNodeWithText("Værvarsler: MET Norway").performScrollTo().performClick()
        assertEquals("https://www.met.no/", opened())

        // The way to the source is named by what it is for, and as high as a finger needs.
        open("route-warnings")
        compose
            .onNodeWithText("Snøskred: Varsom.no")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
    }

    @Test
    fun `R52 a press opens the whole warning on the first day with the row's level, the layers panel's day too`() {
        made.change = { list ->
            list
                .getJSONArray("avalanche")
                .getJSONObject(1)
                .getJSONObject("levels")
                .put("3003", 4)
        }
        warningsServed()
        screen()
        preview("west")
        open("route-warned")

        rows()[0].performScrollTo().assert(hasText("Snøskredfare 4: Stor")).performClick()
        settle()

        assertEquals(SheetView.One(Item(Source.AVALANCHE, "3003")), model.warnings.sheet.view)
        assertEquals(1, model.warnings.sheet.day)
        assertEquals("the layers panel reads another day", 1, warnedMap!!.sheet.day)
        drawn("map-warning").assertExists()

        change { model.warnings.sheet.close() }
        idle(1000)
        rows()[1].performScrollTo().performClick()
        assertEquals(SheetView.One(Item(Source.FLOOD, "${no.turlink.app.ui.warnings.FLOOD}")), model.warnings.sheet.view)
        assertEquals(0, model.warnings.sheet.day)
    }

    @Test
    fun `R52 which route it is changes nothing that is asked`() {
        warningsServed()
        screen()
        preview("west")
        val asked = requests.toList()
        assertEquals(1, asked.count { it == "list" })
        assertTrue("$asked names a route or a place", asked.none { "west" in it || "10." in it })

        preview("east")
        open("route-warned")
        assertEquals(listOf("Jordskredfare 4: Rødt nivå", "Snøskredfare 2: Moderat"), said().map { it.substringBefore(" |") })
        change { model.routes.finder.back() }
        settle()
        preview("none")

        assertEquals(asked, requests)
    }

    @Test
    fun `R52 where the site has the warnings off the preview says nothing of them`() {
        clock.ms = no.turlink.app.warnings.NOW
        screen()
        preview("west")

        gone("route-warned")
        gone("route-warnings")
        drawn("route-follow").assertExists()
    }

    @Test
    fun `R52 the coarse line gives rows and never none, until the whole one is here`() {
        threeDays()
        warningsServed()
        wholeGate = CompletableDeferred()
        screen()
        preview("none")
        words(COMING).assertExists()
        noWords("Det er ikke noe varsel", "Ingen varsler")
        gone("route-warned")
        // It is on its way: there is nothing to open.
        gone("route-warnings-toggle")

        preview("west")
        // The extra warning strip above Follow can put this row below the fold on a small phone.
        list().performScrollToNode(hasTestTag("route-warnings"))
        words(COMING).assertExists()
        open("route-warned")
        assertEquals(3, said().size)

        preview("none")
        change { wholeGate.complete(Unit) }
        settle()
        idle(1000)

        noWords("Henter")
        words("Ingen varsler langs ruta").assertExists()
        words("Det betyr ikke at det er trygt").assertExists()
        open("route-warnings")
        words(NONE_WEATHER).assertExists()
        gone("route-warned")
        compose.onNodeWithText("Varsel: Varsom.no").assertDoesNotExist()
    }

    @Test
    fun `R52 a whole line that could not be had is said, with rows and never none`() {
        threeDays()
        warningsServed()
        wholeStatus = 503
        screen()
        preview("none")

        words("Hele rutelinja kunne ikke hentes, så vi vet ikke hvilke varsler ruta krysser.").assertExists()
        noWords("Det er ikke noe varsel", "Ingen varsler", "Henter")
    }

    @Test
    fun `R52 a warning with no shape is listed for every route and says so`() {
        threeDays()
        shapeless()
        warningsServed()
        screen()
        preview("none")
        open("route-warned")

        assertEquals(
            listOf("Flomfare 3: Oransje nivå | Hele landet | I dag · I morgen til kl. 06:59 · ikke avgrenset på kartet"),
            said(),
        )
        noWords("Det er ikke noe varsel")
    }

    @Test
    fun `R52 with MET's off nothing is said of weather either way`() {
        threeDays()
        made.met = null
        warningsServed()
        screen()
        preview("none")

        open("route-warnings")
        words(NONE).assertExists()
        noWords("vær", "MET", "sjøs")
    }

    @Test
    fun `R52 an old list and a source that is not to be had are said`() {
        threeDays()
        val three = made.change
        made.change = { list ->
            three(list)
            list.getJSONObject("sources").put("flood", JSONObject().put("state", "unavailable"))
            list.remove("flood")
        }
        var down = false
        warningsServed(
            object : WarningsApi by made {
                override suspend fun list(etag: String?): Reply = if (down) Reply(503) else made.list(etag)
            },
        )
        screen()
        preview("none")
        words("Flomvarslene er ikke tilgjengelige nå.").assertExists()
        noWords("Det er ikke noe varsel")

        down = true
        clock.ms += 6 * 60_000L
        idle(61_000)
        settle()
        idle(1000)

        compose
            .onAllNodes(hasText("hentet", substring = true) and hasAnyAncestor(hasTestTag("route-warnings")), true)
            .fetchSemanticsNodes()
            .let { assertTrue("nothing old is said", it.isNotEmpty()) }
        noWords("Det er ikke noe varsel")
    }

    @Test
    fun `R52 with a part chosen, the warnings of that part alone`() {
        warningsServed()
        screen()
        preview("parts")
        // Over the parts.
        assertTrue(bounds("route-warned").bottom <= bounds("route-parts").top)
        open("route-warned")
        val all = said().map { it.substringBefore(" |") }
        assertTrue("$all", "Snøskredfare 3: Betydelig" in all && "Jordskredfare 4: Rødt nivå" in all)
        list().performScrollToNode(hasTestTag("route-part-1"))
        compose.onNodeWithTag("route-part-1").performClick()
        settle()
        idle(1000)
        open("route-warned")

        assertEquals(listOf("Jordskredfare 4: Rødt nivå", "Snøskredfare 2: Moderat"), said().map { it.substringBefore(" |") })
        noWords(COMING, "Hele rutelinja")
    }

    @Test
    fun `R46 the wait at an outing's start stays over Follow, under the warnings`() {
        warningsServed()
        summary = { put("kind", "outing").put("start", JSONArray(listOf(10.2, 60.2))) }
        weather =
            object : no.turlink.app.weather.WeatherApi {
                override suspend fun forecast(cell: no.turlink.app.weather.WeatherCell) = Reply(200, weatherAnswer())

                override suspend fun rain(cell: no.turlink.app.weather.WeatherCell) =
                    Reply(200, rainAnswer(List(4) { 1.0 } + List(19) { 0.0 }))
            }
        screen()
        change { model.cameraRested(Rest(west, 12.0, Box(10.4, 60.4, 10.6, 60.6))) }
        preview("west")

        drawn("route-preview-wait").performScrollTo().assertExists()
        assertTrue(bounds("route-warned").bottom <= bounds("route-preview-wait").top)
        assertTrue(bounds("route-preview-wait").bottom <= bounds("route-follow").top)
        compose.onNodeWithTag("route-follow").performClick()
    }
}
