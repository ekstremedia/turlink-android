package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import kotlinx.coroutines.MainScope
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.CC0
import no.turlink.app.routes.FakeReports
import no.turlink.app.routes.HeightSample
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RouteFinderState.Status
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutePress
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RouteReporting
import no.turlink.app.routes.RouteStory
import no.turlink.app.routes.RouteTerrain
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.reportBody
import no.turlink.app.routes.reportsBody
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.searchBody
import no.turlink.app.routes.version
import no.turlink.app.routes.walkerBody
import no.turlink.app.routes.walkerNotice
import no.turlink.app.routes.walkerPreviewBody
import no.turlink.app.sync.Reply
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.warnings.AlongRow
import no.turlink.app.ui.warnings.AlongSaid
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.NoteSaid
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import kotlin.math.abs

/** The finder's public view as it is seen and pressed: the list and what it says, a route, its parts, and the two tabs over it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w400dp-h800dp")
class RoutePaneTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(RouteFinderState())
    private var position by mutableStateOf<LonLatPoint?>(null)
    private var followed by mutableStateOf<FollowedRoute?>(null)
    private var warnings by mutableStateOf<AlongSaid?>(null)
    private val done = mutableListOf<String>()
    private var details: RouteShowcase? = null
    private var signedIn by mutableStateOf(true)
    private val reports = FakeReports()
    private val reporting = RouteReporting(reports, MainScope()).apply { setOwner(reports.mari) }

    /** The panel's height, and how large its text is. */
    private var high = 600.dp
    private var fontScale = 1f

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun pane(
        first: RouteFinderState,
        phone: Boolean = false,
    ) {
        state = first
        compose.setContent {
            val resources = LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            val routes = @Composable {
                RoutePane(
                    state = state,
                    position = position,
                    followed = followed,
                    warnings = warnings,
                    onWarning = { done += "warning ${it.item.id} day ${it.day}" },
                    words = words,
                    report = ReportSlot(reporting, signedIn) { done += "sign in" },
                    actions =
                        RouteActions(
                            phoneSheet = phone,
                            headingShown = phone,
                            compact = phone,
                            onType = { done += "type $it" },
                            onToggle = { done += "toggle ${it.code}" },
                            onEvery = { done += "every" },
                            onSelect = { done += "select ${it.id}" },
                            onPart = { done += "part $it" },
                            onRetry = { done += "retry" },
                            onRest = { done += "rest" },
                            onWiden = { done += "widen" },
                            onSearchEvery = { done += "search every" },
                            onFollow = { done += "follow" },
                            showcase = details,
                            onShowMore = { done += "more" },
                        ),
                )
            }
            val head = routeHead(state, words) { done += "back" }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                FinderPane(FinderTab.PUBLIC, 0, high, { done += "tab $it" }, { done += "close" }, head = head, public = routes, mine = {})
            }
        }
    }

    private val answer = RoutesJson.page(searchBody(listOf(routeBody("a"), routeBody("b"))))!!

    private fun answered(named: Boolean = false) =
        RouteFinderState(
            status = Status.ANSWERED,
            text = if (named) "sti" else "",
            asked = RouteFinderState.Asked(if (named) "sti" else "", listOf(RouteActivity.WALKING)),
            rows = answer.rows,
            total = 2,
            notice = answer.notice,
        )

    @Test
    fun `the list says how many there are, and has the source's credit under it`() {
        pane(answered())
        node("route-area").assertTextEquals("Søk i 2 ruter")
        compose.onNodeWithTag("route-row-b").assertHeightIsAtLeast(62.dp).performClick()
        assertEquals(listOf("select b"), done)
        node("route-credit").assertIsDisplayed()
        compose.onNodeWithText("Turrutebasen © Kartverket, bearbeidet av TurLink.").assertIsDisplayed()
        node("route-licence").assertIsDisplayed()
        // An address that is not the known one is no link.
        node("route-data").assertDoesNotExist()
    }

    @Test
    fun `those elsewhere have a heading of their own`() {
        pane(
            answered(named = true).copy(
                rows =
                    answer.rows.mapIndexed { at, row ->
                        row.copy(
                            awayM =
                                if (at ==
                                    1
                                ) {
                                    42_000.0
                                } else {
                                    null
                                },
                        )
                    },
                inArea = 1,
            ),
        )
        node("route-search").assertTextContains("sti")
        node("route-elsewhere").assertIsDisplayed()
    }

    /** The list of an answer with [rows], of which those in [away] are elsewhere. */
    private fun listed(
        rows: List<org.json.JSONObject>,
        away: Set<String> = emptySet(),
    ): RouteFinderState {
        val page = RoutesJson.page(searchBody(rows, inArea = rows.size - away.size))!!
        return answered(named = true).copy(
            rows = page.rows.map { if (it.id in away) it.copy(awayM = 42_000.0) else it },
            total = rows.size,
            inArea = page.inArea,
            notice = page.notice,
        )
    }

    private fun says(text: String) =
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a route that a walker has made says so in its row, and the catalogue's credit is not over it`() {
        pane(listed(listOf(walkerBody("w"), routeBody("a"))))
        node("route-source-w").assertTextEquals("Fra turgåere")
        node("route-source-a").assertDoesNotExist()
        compose.onNodeWithText("Turrutebasen © Kartverket, bearbeidet av TurLink.").assertIsDisplayed()

        state = listed(listOf(walkerBody("w")))
        compose.waitForIdle()
        assertFalse("nothing in the list is from the catalogue", says("Turrutebasen") || says("Kartverket"))
    }

    @Test
    @Config(qualifiers = "nb-w400dp-h1200dp")
    fun `walkers' routes elsewhere come before the catalogue's in the area, and each has its own heading`() {
        // High enough for all of them: a row out of sight is not there at all.
        high = 1000.dp
        val rows = listOf(walkerBody("w1"), walkerBody("w2", elsewhere = true), routeBody("a"), routeBody("b"))
        pane(listed(rows, away = setOf("w2", "b")))

        val order =
            listOf("route-row-w1", "route-elsewhere", "route-row-w2", "route-inside", "route-row-a", "route-elsewhere", "route-row-b")
        val tops = mutableListOf<Dp>()
        val seen = mutableMapOf<String, Int>()
        for (tag in order) {
            val nth = seen.merge(tag, 1, Int::plus)!! - 1
            tops +=
                compose
                    .onAllNodesWithTag(tag, useUnmergedTree = true)[nth]
                    .getUnclippedBoundsInRoot()
                    .top
        }
        assertEquals("$tops", tops.sorted(), tops)

        // None of a walker's in the area, some of the catalogue's: the line over the list tells of those.
        state = listed(listOf(walkerBody("w", elsewhere = true), routeBody("a")), away = setOf("w"))
        compose.waitForIdle()
        assertTrue(top("route-elsewhere") < top("route-row-w"))
        assertTrue(top("route-row-w") < top("route-inside"))
        // All elsewhere: that line says it alone.
        state = listed(listOf(walkerBody("w", elsewhere = true), routeBody("a")), away = setOf("w", "a"))
        compose.waitForIdle()
        node("route-elsewhere").assertDoesNotExist()
        node("route-inside").assertDoesNotExist()
    }

    private fun walked(body: org.json.JSONObject): RouteFinderState {
        val pick = RoutePick.Unlisted("w", itself = true)
        return RouteFinderState(open = OpenRoute(pick, preview = RoutesJson.preview(body)))
    }

    @Test
    fun `a walker's route names who made it and under which licence, and no other source`() {
        val told: org.json.JSONObject.() -> Unit = {
            put("author", "Kari Eksempel").put("description", "Opp gjennom skogen og ut på berget.").put("access", "Følg grusveien.")
        }
        pane(walked(walkerPreviewBody("w", told = told)))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("route-author"))
        node("route-author").assertTextEquals("Kari Eksempel, turgåer")
        node("route-description").assertTextEquals("Opp gjennom skogen og ut på berget.")
        node("route-access").assertTextEquals("Adkomst Følg grusveien.")
        toFoot()
        node("route-licence").assertIsDisplayed()
        assertTrue(says("CC BY 4.0"))
        assertFalse(says("Turrutebasen") || says("Kartverket"))
        node("route-data").assertDoesNotExist()
    }

    @Test
    fun `a walker who is not named is anonymous, and CC0 is not told as CC BY`() {
        pane(walked(walkerPreviewBody("w", notice = walkerNotice(author = null, licence = CC0))))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("route-author"))
        node("route-author").assertTextEquals("Anonym, turgåer")
        node("route-description").assertDoesNotExist()
        toFoot()
        node("route-licence").assertIsDisplayed()
        assertTrue(says("CC0"))
        assertFalse(says("CC BY") || says("Turrutebasen"))
    }

    @Test
    fun `a licence with no known address is no link, and what the route was made from is named`() {
        val told: org.json.JSONObject.() -> Unit = {
            put("credit", org.json.JSONObject("""{"title":"Eksempelruta","author":"Ola Eksempel","licence":"CC-BY-4.0"}"""))
            put("changes", "Kortet ned i nord.")
        }
        pane(walked(walkerPreviewBody("w", notice = walkerNotice(licence = "https://example.org/x"), told = told)))
        toFoot()
        node("route-licence").assertDoesNotExist()
        node("route-original").assertTextEquals("Basert på «Eksempelruta» · Ola Eksempel, CC BY 4.0")
        node("route-changes").assertTextEquals("Kortet ned i nord.")
    }

    @Test
    fun `typing and choosing activities are told at once`() {
        pane(answered())
        node("route-search").performTextInput("sti")
        assertEquals("type sti", done.last())
        node("route-chips").assertDoesNotExist()
        compose.onNodeWithTag("route-activities").performClick()
        compose.onNodeWithTag("route-activity-walking").assertIsSelected()
        compose.onNodeWithTag("route-all").assertIsNotSelected()
        compose.onNodeWithTag("route-activity-skiing").performClick()
        assertEquals("toggle skiing", done.last())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        node("route-chips").assertDoesNotExist()
    }

    @Test
    fun `without the network the rows stay and one can try again`() {
        pane(answered().copy(status = Status.FAILED, problem = RouteProblem.NO_NETWORK))
        node("route-line-state").assertTextContains("Vi får ikke svar. Sjekk nettforbindelsen.")
        node("route-row-a").assertIsDisplayed()
        compose.onNodeWithTag("route-retry").performClick()
        assertEquals(listOf("retry"), done)
    }

    @Test
    fun `where trying again does not help there is no such button`() {
        pane(RouteFinderState(status = Status.FAILED, problem = RouteProblem.TOO_BROAD))
        node("route-line-state").assertIsDisplayed()
        node("route-retry").assertDoesNotExist()
        state = RouteFinderState(status = Status.FAILED, problem = RouteProblem.THROTTLED, waitS = 7)
        compose.waitForIdle()
        compose.onNodeWithTag("route-retry").assertIsNotEnabled()
    }

    @Test
    fun `a name nothing was found for can be looked for wider and in every activity`() {
        pane(answered(named = true).copy(rows = emptyList(), total = 0, canWiden = true))
        node("route-line-state").assertTextContains("Ingen ruter med det navnet her.")
        compose.onNodeWithTag("route-widen").performClick()
        compose.onNodeWithTag("route-every-activity").performClick()
        assertEquals(listOf("widen", "search every"), done)
    }

    private fun parts(count: Int) =
        (0 until count).joinToString(",", "[", "]") {
            """{"section":$it,"shape":"line","length_m":900,"follow":true,"lines":[[[10.1$it,60.1],[10.1$it,60.2]]]}"""
        }

    @Test
    fun `a route in parts lists the first eight, and the rest with a press`() {
        val body = previewBody(routeBody("a") { put("shape", "sections").put("sections", 9) }, sections = parts(9))
        pane(answered().copy(open = OpenRoute(RoutePick.Listed(answer.rows[0]), RoutesJson.preview(body))))
        node("route-preview-title").assertTextContains("Rute a")
        compose.onNodeWithTag("route-part-1").performClick()
        assertEquals("part 1", done.last())
        val list =
            compose.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasTestTag("route-parts-all"))
        node("route-part-8").assertDoesNotExist()
        compose.onNodeWithTag("route-parts-all").performClick()
        list.performScrollToNode(hasTestTag("route-part-8"))
        compose.onNodeWithTag("route-back").performClick()
        assertEquals("back", done.last())
    }

    @Test
    fun selectedSectionHasFollowBesideItsOwnDistanceAboveTheStrip() {
        val ordered = org.json.JSONArray(parts(2))
        ordered.getJSONObject(0).put("position", 2)
        ordered.getJSONObject(1).put("position", 1)
        val route = routeBody("a") { put("shape", "sections").put("sections", 2).put("axis", "ns") }
        val preview = RoutesJson.preview(previewBody(route, sections = ordered.toString()))!!
        val open = OpenRoute(RoutePick.Listed(answer.rows[0]), preview, part = 0)
        high = 252.dp
        pane(answered().copy(open = open), phone = true)
        val distance = node("route-details-length").assertIsDisplayed().getUnclippedBoundsInRoot()
        val follow = node("route-follow").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(distance.right < follow.left)
        assertTrue(distance.top < follow.bottom && distance.bottom > follow.top)
        assertTrue(follow.bottom <= node("route-part-strip").getUnclippedBoundsInRoot().top)
        node("route-follow").performClick()
        assertEquals(listOf("follow"), done)
    }

    @Test
    fun `the strip follows the geographic order and the entire trail is one press away`() {
        val ordered = org.json.JSONArray(parts(2))
        ordered.getJSONObject(0).put("position", 2)
        ordered.getJSONObject(1).put("position", 1)
        val route = routeBody("a") { put("shape", "sections").put("sections", 2).put("axis", "ns").put("mapped_m", 1800) }
        val preview = RoutesJson.preview(previewBody(route, sections = ordered.toString()))!!
        val open = OpenRoute(RoutePick.Listed(answer.rows[0]), preview, part = 0)
        pane(answered().copy(open = open))
        node("route-part-strip").assertContentDescriptionEquals("Del 2 av 2")
        node("route-part-strip").performTouchInput { click(percentOffset(0.1f, 0.5f)) }
        assertEquals("part 1", done.last())
        node("route-whole").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("part null", done.last())
        state = state.copy(open = open.copy(preview = preview.copy(axis = null)))
        node("route-part-strip").assertDoesNotExist()
        node("route-whole").assertIsDisplayed()
    }

    @Test
    fun `terrain fills in the figures and moving on the profile points to this route`() {
        val open = looked()
        val samples = listOf(HeightSample(0.0, 90.0), HeightSample(4200.0, 170.0))
        val showcase = RouteShowcase(RouteStory(open.preview!!), locate = {})
        details = showcase
        pane(answered().copy(open = open))
        node("route-details-ascent").assertDoesNotExist()
        node("route-profile").assertDoesNotExist()
        compose.runOnIdle { showcase.terrain = mapOf(null to RouteTerrain(samples, ascentM = 80.0, minutes = 70)) }
        node("route-details-ascent").assertTextContains("80 m")
        node("route-details-time").assertTextContains("10", substring = true)
        node("route-profile-handle").assertContentDescriptionEquals("Høydeprofil fra terrengkartet").performTouchInput {
            down(center)
            up()
        }
        node("route-profile-readout").assertIsDisplayed()
        compose.waitUntil(5_000) { showcase.cursor != null }
        node("route-more").performClick()
        assertEquals("more", done.last())
        node("route-credit").assertIsDisplayed()
    }

    @Test
    fun `a profile drag follows only the selected section and its marker leaves with it`() {
        val body = previewBody(routeBody("a") { put("shape", "sections").put("sections", 2) }, sections = parts(2))
        val preview = RoutesJson.preview(body)!!
        val open = OpenRoute(RoutePick.Listed(answer.rows[0]), preview, part = 1)
        val samples = listOf(HeightSample(0.0, 90.0), HeightSample(900.0, 110.0))
        val showcase = RouteShowcase(RouteStory(preview), locate = {})
        showcase.terrain = mapOf(1 to RouteTerrain(samples, ascentM = 20.0, minutes = 20))
        details = showcase
        pane(answered().copy(open = open))
        node("route-details-length").assertTextContains("900 m")
        node("route-details-ascent").assertTextContains("20 m")
        node("route-profile-handle").performTouchInput {
            down(Offset(center.x / 2, center.y))
            moveTo(center)
            up()
        }
        compose.waitUntil(5000) { showcase.cursor != null }
        assertEquals(10.11, showcase.cursor!!.lon, 1E-6)
        assertTrue(showcase.cursor!!.lat in 60.13..60.17)
        state = state.copy(open = open.copy(part = 0))
        node("route-details-ascent").assertDoesNotExist()
        node("route-profile-handle").assertDoesNotExist()
        assertNull(showcase.cursor)
    }

    @Test
    fun `a route that is gone says so and has nothing to try again`() {
        pane(answered().copy(open = OpenRoute(RoutePick.Listed(answer.rows[0]), problem = RouteProblem.NOT_FOUND)))
        node("route-preview-state").assertTextContains("Denne ruten finnes ikke lenger.")
        node("route-preview-retry").assertDoesNotExist()
    }

    @Test
    fun `the two views are tabs, and shared trips are counted on theirs`() {
        var tab by mutableStateOf(FinderTab.PUBLIC)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                FinderPane(tab, 3, 460.dp, { tab = it }, {}, public = { Box(Modifier) }, mine = { Box(Modifier) })
            }
        }
        compose.onNodeWithTag("route-tab-public").assertIsSelected()
        node("route-tab-badge").assertIsDisplayed()
        compose
            .onNodeWithTag("route-tab-mine")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
            .assertIsSelected()
        assertEquals(FinderTab.MINE, tab)
    }

    private fun looked(
        press: RoutePress? = null,
        change: org.json.JSONObject.() -> Unit = {},
    ): OpenRoute {
        val preview = RoutesJson.preview(previewBody(routeBody("a", change)))!!
        return OpenRoute(RoutePick.Listed(answer.rows[0]), preview = preview, press = press)
    }

    @Test
    fun `a network names the source and distinguishes the mapped total, roads and two dates`() {
        val network =
            looked {
                remove("length_m")
                put("shape", "network").put("follow", false).put("follow_reason", "catalogue.follow.network")
                put("added_on", "2024-02-29").put("segment_count", 87).put("mapped_m", 123456).put("road_m", 1820)
                put("crossing", "part").put("crossing_m", 1000)
            }
        pane(answered().copy(open = network))
        node("route-details").assertIsDisplayed()
        compose.onNodeWithText("Samlet lengde").assertIsDisplayed()
        node("route-details-length").assertTextContains("123,5 km uten båt")
        node("route-details-segments").assertDoesNotExist()
        compose.onNodeWithText("Lengden gjelder alle strekningene til sammen.").assertIsDisplayed()
        toFoot()
        node("route-details-road").assertTextContains("1,8 km")
        node("route-details-added").assertTextContains("2024", substring = true)
        node("route-details-updated").assertTextContains("2026", substring = true)
        node("route-details-source").assertTextContains("Turrutebasen © Kartverket", substring = true)
        node("route-follow").assertDoesNotExist()
    }

    @Test
    fun `a part shows only its own length and a boat has none`() {
        val body =
            previewBody(
                routeBody("a") {
                    put("shape", "sections")
                        .put("sections", 2)
                        .put("segment_count", 13)
                        .put("mapped_m", 10000)
                        .put("road_m", 100)
                },
                sections = parts(2),
            )
        val open = OpenRoute(RoutePick.Listed(answer.rows[0]), RoutesJson.preview(body), part = 1)
        pane(answered().copy(open = open))
        node("route-details-length").assertTextContains("900 m")
        node("route-details-segments").assertDoesNotExist()
        node("route-details-road").assertDoesNotExist()
        state = state.copy(open = looked { put("crossing", "all").put("segment_count", 2).put("road_m", 0) })
        node("route-details-length").assertDoesNotExist()
        node("route-details-segments").assertDoesNotExist()
        node("route-details-road").assertDoesNotExist()
    }

    @Test
    fun `an old answer still gives the distance without the boat and never guesses a date`() {
        pane(answered().copy(open = looked { put("crossing", "part").put("crossing_m", 1000) }))
        node("route-details-length").assertTextContains("3,2 km uten båt")
        node("route-details-added").assertDoesNotExist()
        node("route-details-road").assertDoesNotExist()
        node("route-details-segments").assertDoesNotExist()
    }

    @Test
    fun `what may be followed has one button, whichever way it is walked, and says how the press goes`() {
        pane(answered().copy(open = looked()))
        compose.onNodeWithText("Følg ruten").assertIsDisplayed()
        compose.onNodeWithTag("route-follow").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("follow"), done)
        node("route-follow-state").assertDoesNotExist()
        state = state.copy(open = looked(press = RoutePress.Loading))
        compose.onNodeWithTag("route-follow").assertIsNotEnabled()
        node("route-follow-state").assertTextContains("Henter ruten", substring = true)
        state = state.copy(open = looked(press = refused))
        node("route-follow").assertDoesNotExist()
        node("route-follow-state").assertIsDisplayed()
    }

    private val refused = RoutePress.Failed(RouteProblem.NOT_FOLLOWABLE, "catalogue.follow.part_closed")

    /** The catalogue was published anew between the look and the press: nothing is followed yet, and that has to be said. */
    @Test
    fun `a route that was updated meanwhile asks for another press`() {
        pane(answered().copy(open = looked(press = RoutePress.Updated)))
        compose.onNodeWithTag("route-follow").assertIsEnabled()
        node("route-follow-state").assertTextContains("Ruten er oppdatert", substring = true)
    }

    /** What [read] gives at each step of [change]'s motion. */
    private fun <T> during(
        change: () -> Unit,
        read: () -> T,
    ): List<T> {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread(change)
        val steps =
            List(20) {
                compose.mainClock.advanceTimeBy(25)
                read()
            }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return steps
    }

    @Test
    fun `the words of Follow stay in the middle of the button while they change`() {
        pane(answered().copy(open = looked(press = RoutePress.Loading)))

        fun off(): Float {
            val button = node("route-follow").getUnclippedBoundsInRoot()
            val words = compose.onNodeWithText("Følg ruten", useUnmergedTree = true).getUnclippedBoundsInRoot()
            return ((words.left + words.right) / 2 - (button.left + button.right) / 2).value
        }
        val steps = during({ state = state.copy(open = looked()) }) { runCatching { off() }.getOrNull() }.filterNotNull()
        assertTrue("$steps", steps.isNotEmpty() && steps.all { abs(it) <= 1f })
    }

    @Test
    fun `where the server refuses, the button goes as its reason comes, and nothing under it jumps`() {
        pane(answered().copy(open = looked()))
        val before = top("route-follow-note")
        val tops = during({ state = state.copy(open = looked(press = refused)) }) { top("route-follow-note") }
        val after = top("route-follow-note")
        assertTrue("$before to $after by $tops", tops.all { it >= minOf(before, after) - 1.dp && it <= maxOf(before, after) + 1.dp })
    }

    @Test
    fun `a reviewed outing says when it was checked`() {
        pane(answered().copy(open = looked { put("kind", "outing").put("reviewed_on", "2026-12-20") }))
        toFoot()
        node("route-follow-note").assertTextContains("Kontrollert 20. des. 2026.", substring = true)
        state = state.copy(open = looked())
        toFoot()
        node("route-follow-note").assertTextEquals("Følg merkingen der den finnes. Vi varsler ikke om stengte stier.")
    }

    /** The contract's "A double press": a phone may count each tap as a first one. */
    @Test
    fun `a double press on Back takes one step, and does not press the tab that comes in its place`() {
        pane(looking())
        compose.onNodeWithTag("route-back").performClick()
        state = answered()
        compose.waitForIdle()
        compose.onNodeWithTag("route-tab-public").performClick()
        compose.onNodeWithTag("map-finder-close").performClick()
        assertEquals(listOf("back"), done)

        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("route-tab-mine").performClick()
        assertEquals(listOf("back", "tab MINE"), done)
    }

    @Test
    fun `the one that is followed has no button, and another has`() {
        followed = FollowedRoute("a", null, "Rute")
        pane(answered().copy(open = looked()))
        node("route-following").assertIsDisplayed()
        node("route-follow").assertDoesNotExist()
        followed = FollowedRoute("a", 1, "Rute")
        node("route-follow").assertExists()
        followed = FollowedRoute(null, null, "En tur")
        node("route-follow").assertExists()
    }

    @Test
    fun `what may not be followed has no button`() {
        pane(answered().copy(open = looked { put("follow", false).put("follow_reason", "catalogue.follow.network") }))
        node("route-preview-reason").assertExists()
        node("route-follow").assertDoesNotExist()
    }

    /** Words along [id]'s line, as they would be said of it: one warning, or with [rows] 0 none. */
    private fun along(
        id: String = "a",
        part: Int? = null,
        rows: Int = 1,
        note: String = "Et notat",
    ) = AlongSaid(
        PreviewedLine.Of(id, part, "7", whole = true),
        List(rows) {
            AlongRow(Item(Source.FLOOD, "$it"), 2, "Flomfare 2: Gult nivå", "Et område", WarningLanguage.NB, "I dag", day = 0, loud = true)
        },
        listOf(NoteSaid(note)),
        emptyList(),
    )

    private val calm = along(rows = 0).copy(notes = emptyList(), none = "Det er ikke noe varsel i dag.")

    /** The preview's list is drawn to its end. */
    private fun toFoot() {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("route-credit"))
    }

    private fun top(tag: String) = node(tag).getUnclippedBoundsInRoot().top

    private fun bottom(tag: String) = node(tag).getUnclippedBoundsInRoot().bottom

    private fun looking(at: Int = 0) =
        answered().copy(open = OpenRoute(RoutePick.Listed(answer.rows[at]), RoutesJson.preview(previewBody(routeBody("a")))))

    @Test
    fun `R52 the warnings are a strip before Follow that opens in place, and a row in it opens its warning`() {
        pane(looking())
        warnings = along(rows = 3)
        compose.waitForIdle()
        assertTrue(bottom("route-warned") <= top("route-follow"))
        // Closed it says the first of them, its days and how many more there are.
        node("route-warning").assertDoesNotExist()
        compose
            .onNodeWithTag("route-warned-toggle")
            .assertHeightIsAtLeast(56.dp)
            .assertTextContains("Flomfare 2: Gult nivå")
            .assertTextContains("I dag · og 2 til")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .performClick()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        compose.onAllNodesWithTag("route-warning")[1].assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("warning 1 day 0"), done)
        compose.onNodeWithTag("route-warned-toggle").performClick()
        node("route-warning").assertDoesNotExist()
    }

    @Test
    fun `R52 none is a row under Follow, never without that it does not mean safe, and there is no strip`() {
        pane(looking())
        warnings = calm
        compose.waitForIdle()
        node("route-warned").assertDoesNotExist()
        assertTrue(top("route-warnings") >= bottom("route-follow"))
        compose
            .onNodeWithTag("route-warnings-toggle")
            .assertHeightIsAtLeast(56.dp)
            .assertTextContains("Ingen varsler langs ruta")
            .assertTextContains("Det betyr ikke at det er trygt")
            .performClick()
        compose.onNodeWithText("Det er ikke noe varsel i dag.").assertExists()
        node("route-warnings-state")
            .assertContentDescriptionEquals("Ingen varsler langs ruta. Det betyr ikke at det er trygt.")
    }

    @Test
    fun `R52 what is on its way opens nothing, and what cannot be told has its own row beside the strip`() {
        pane(looking())
        warnings = along(rows = 0, note = "Henter varslene …").copy(coming = true)
        compose.waitForIdle()
        node("route-warnings").assertExists()
        node("route-warnings-toggle").assertDoesNotExist()
        compose.onNodeWithText("Henter varslene …").assertExists()

        warnings = along(note = "Snøskredvarslene er ikke tilgjengelige nå.")
        compose.waitForIdle()
        node("route-warned").assertExists()
        compose.onNodeWithTag("route-warnings-toggle").assertTextContains("Snøskredvarslene er ikke tilgjengelige nå.")
        compose.onNodeWithText("Ingen varsler langs ruta").assertDoesNotExist()
    }

    @Test
    fun `a row that opens does so with the app's motion, and what is under it glides`() {
        pane(looking())
        warnings = calm
        compose.waitForIdle()
        toFoot()
        val closed = node("route-warnings").getUnclippedBoundsInRoot().height
        val steps = mutableListOf<Dp>()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("route-warnings-toggle").performClick()
        repeat(20) {
            compose.mainClock.advanceTimeBy(25)
            steps += node("route-warnings").getUnclippedBoundsInRoot().height
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val opened = node("route-warnings").getUnclippedBoundsInRoot().height
        assertTrue("$closed to $opened", opened > closed)
        assertTrue("never on its way: $steps", steps.any { it > closed && it < opened })
    }

    @Test
    fun `what one opens under the panel's edge is brought into sight`() {
        pane(looking())
        warnings = along(rows = 6)
        compose.waitForIdle()
        compose.onNodeWithTag("route-warned-toggle").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val pane = node("route-preview").getUnclippedBoundsInRoot()
        val strip = node("route-warned").getUnclippedBoundsInRoot()
        // More than there is room for: from its top, as much as can be seen.
        assertTrue("$strip is not taller than $pane", strip.height > pane.height)
        assertEquals(pane.top, strip.top)
    }

    @Test
    fun `Back stands in the tabs' place with the word for where it goes`() {
        pane(answered())
        node("route-tabs").assertExists()
        node("route-back").assertDoesNotExist()

        state = looking()
        compose.waitForIdle()
        node("route-tabs").assertDoesNotExist()
        compose.onNodeWithTag("route-back").assertHeightIsAtLeast(48.dp).assertTextEquals("2 ruter")

        val picks = answer.rows.map { RoutePick.Listed(it) }
        state = looking().copy(choices = picks)
        compose.waitForIdle()
        compose.onNodeWithTag("route-back").assertTextEquals("2 på samme sted")

        state = answered().copy(choices = picks)
        compose.waitForIdle()
        node("route-back").assertDoesNotExist()
        compose.onNodeWithTag("route-chooser-back").assertTextEquals("Alle ruter")
        node("route-chooser-title").assertTextContains("2 på samme sted")

        val body = previewBody(routeBody("a") { put("shape", "sections").put("sections", 2) }, sections = parts(2))
        state = answered().copy(open = OpenRoute(RoutePick.Listed(answer.rows[0]), RoutesJson.preview(body), part = 1))
        compose.waitForIdle()
        compose.onNodeWithTag("route-back").assertTextEquals("2 ruter").performClick()
        assertEquals(listOf("back"), done)
    }

    @Test
    fun `the name, the figures, Follow and how far it is stand in the order one reads them, in line with one another`() {
        position = LonLatPoint(10.0, 60.0)
        pane(looking())
        warnings = calm
        compose.waitForIdle()
        val order =
            listOf("route-preview-title", "route-details", "route-follow", "route-preview-going", "route-warnings", "route-follow-note")
        for ((over, under) in order.zipWithNext()) assertTrue("$over over $under", bottom(over) <= top(under))
        val lefts = order.map { node(it).getUnclippedBoundsInRoot().left }
        assertEquals("$order at $lefts", 1, lefts.distinct().size)
        val more = node("route-more").getUnclippedBoundsInRoot()
        assertEquals(node("route-details").getUnclippedBoundsInRoot().right, more.right)
        assertTrue(node("route-follow").getUnclippedBoundsInRoot().right + 8.dp <= more.left)
    }

    private fun written(vararg messages: org.json.JSONObject) =
        answered().copy(open = looked().copy(messages = RoutesJson.messages(reportsBody(*messages))))

    @Test
    fun `the messages from walkers are a row that tells of a hazard first, and opens to their own words`() {
        val hazard = reportBody("danger", "Snøskavl over stien.", "2026-12-18")
        pane(written(reportBody("info", "Fin sti.", "2026-12-24"), hazard))
        toFoot()
        compose
            .onNodeWithTag("route-messages-toggle")
            .assertHeightIsAtLeast(56.dp)
            .assertTextContains("Meldinger fra turgåere (2)")
            .assertTextContains("Fare · 18. des. 2026")
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Dette er observasjoner fra turgåere. Forholdene kan ha endret seg.").assertExists()
        compose
            .onNodeWithTag("route-message-0")
            .assertTextContains("Informasjon")
            .assertTextContains("24. des. 2026")
            .assertTextContains("Fin sti.")
        compose.onNodeWithTag("route-message-1").assertTextContains("Fare").assertTextContains("Snøskavl over stien.")
    }

    @Test
    fun `that nobody has written is said only of an answer`() {
        pane(answered().copy(open = looked()))
        toFoot()
        node("route-messages").assertExists()
        compose.onNodeWithText("Meldinger fra turgåere").assertExists()
        compose.onNodeWithText("Ingen meldinger fra turgåere").assertDoesNotExist()

        state = answered().copy(open = looked().copy(messagesLost = true))
        compose.waitForIdle()
        compose.onNodeWithText("Fikk ikke hentet meldinger fra turgåere.").assertExists()
        compose.onNodeWithText("Ingen meldinger fra turgåere").assertDoesNotExist()

        state = written()
        compose.waitForIdle()
        compose.onNodeWithText("Ingen meldinger fra turgåere").assertExists()
        compose.onNodeWithText("Har du sett noe andre bør vite?").assertExists()
    }

    /** The row of a route that nobody has written about, opened, and with [form] the form in it. */
    private fun reported(form: Boolean = true) {
        reporting.look(looked().preview!!.version)
        pane(written())
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("route-messages-toggle"))
        press("route-messages-toggle")
        if (form) press("route-report-open")
    }

    private fun press(tag: String) {
        if (tag in setOf("route-report-submit", "route-report-cancel")) {
            node(tag).assertIsDisplayed().performClick()
        } else {
            node(tag).performScrollTo().performClick()
        }
        compose.waitForIdle()
    }

    @Test
    fun `a guest gets the way to the login, and what is written under a login is not shown without it`() {
        reported()
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        signedIn = false
        compose.waitForIdle()
        node("route-report-message").assertDoesNotExist()
        node("route-report-open").assertDoesNotExist()
        press("route-report-signin")
        assertEquals(listOf("sign in"), done)
    }

    @Test
    fun `a report is written in a dialog, sent and thanked for in the preview`() {
        reported()
        node("route-report-open").assertDoesNotExist()
        node("route-report-submit").assertIsNotEnabled()
        compose.onNodeWithTag("route-report-category-info").assertIsSelected()
        press("route-report-category-danger")
        compose.onNodeWithTag("route-report-category-danger").assertIsSelected().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
        )
        compose.onNodeWithTag("route-report-observed").assertContentDescriptionEquals("Når så du det? 14. jul. 2026")
        node("route-report-message").performScrollTo().performTextInput("Snøbrua har rast.")
        compose.waitForIdle()
        press("route-report-submit")
        val (_, said) = reports.sent.single()
        assertEquals("danger", said.getString("category"))
        assertEquals("Snøbrua har rast.", said.getString("message"))
        assertEquals("2026-07-14", said.getString("observed_on"))
        compose.onNodeWithTag("route-report-sent").assertTextEquals("Takk! Vi har fått meldingen din og skal se på den.")
        node("route-report-message").assertDoesNotExist()
        // There may be more to tell.
        press("route-report-open")
        node("route-report-sent").assertDoesNotExist()
        assertEquals("", inTheField())
    }

    @Test
    fun closingTheReportKeepsTheDraftAndItsAudience() {
        reported()
        node("route-report-dialog").assertExists()
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        press("route-report-audience-turlink")
        press("route-report-cancel")
        press("route-report-open")
        assertEquals("Broa er borte.", inTheField())
        node("route-report-audience-turlink").assertIsSelected()
        node("route-report-photos").assertExists()
        press("route-report-submit")
        assertEquals(
            "turlink",
            reports.sent
                .single()
                .second
                .getString("audience"),
        )
    }

    private fun inTheField() = node("route-report-message").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** The form is many times as tall as what comes in its place. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `what became of a report is before the person when the form has gone, also with large text in a low panel`() {
        high = 300.dp
        fontScale = 2f
        reported()
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        press("route-report-cancel")
        node("route-report-open").assertIsDisplayed()
        press("route-report-open")
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        press("route-report-submit")
        node("route-report-sent").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `Send and Cancel have air between them also where they stand over one another`() {
        fontScale = 2f
        reported()
        node("route-report-cancel").assertIsDisplayed()
        val cancel = node("route-report-cancel").getUnclippedBoundsInRoot()
        val send = node("route-report-submit").getUnclippedBoundsInRoot()
        assertTrue(cancel.left >= send.right + 8.dp || cancel.top >= send.bottom + 8.dp)
    }

    /** As a description the label would be read in place of what is written. */
    @Test
    fun `the field is called what stands over it, and what is written is still read`() {
        reported()
        compose.onNodeWithTag("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        val said = compose.onNodeWithTag("route-report-message").fetchSemanticsNode().config
        assertEquals("Broa er borte.", said[SemanticsProperties.EditableText].text)
        assertEquals(listOf("Hva så du?"), said[SemanticsProperties.Text].map { it.text })
        assertFalse(SemanticsProperties.ContentDescription in said)
    }

    @Test
    fun `why a report did not go is said over the button, and the words are still there`() {
        reported()
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        reports.reply = Reply(0)
        press("route-report-submit")
        node("route-report-error").assertTextEquals("Kunne ikke lagre. Prøv igjen.")
        assertTrue(bottom("route-report-error") <= top("route-report-submit"))
        node("route-report-message").assertTextContains("Broa er borte.")
        reports.reply = Reply(409)
        press("route-report-submit")
        node("route-report-error").assertTextEquals("Ruta er endret eller fjernet. Åpne den på nytt.")
    }

    @Test
    fun `who will see it is said, and of a matter of privacy that nobody else will`() {
        reported()
        compose.onNodeWithText("Vi vurderer meldingen og bildene før vi viser dem", substring = true).assertExists()
        press("route-report-category-privacy")
        compose.onNodeWithText("Bare de som behandler saken, får se meldingen.").assertExists()
        compose.onNodeWithText("Vi vurderer meldingen og bildene før vi viser dem", substring = true).assertDoesNotExist()
    }

    private val picking get() =
        reporting.state.value.draft!!
            .picking

    @Test
    fun `the mark's button waits for a press on the map, and pressing again returns to the dialog`() {
        reported()
        node("route-report-message").performScrollTo().performTextInput("Broa er borte.")
        press("route-report-pin")
        assertTrue(picking)
        compose.onNodeWithText("Trykk på kartet for å plassere merket").assertExists()
        node("route-report-dialog").assertDoesNotExist()
        node("route-report-submit").assertDoesNotExist()
        press("route-report-pin")
        assertFalse("the picker is closed", picking)
        node("route-report-message").assertTextContains("Broa er borte.")

        press("route-report-pin")
        assertTrue(reporting.place(LonLatPoint(10.0, 60.0)))
        compose.waitForIdle()
        compose.onNodeWithText("Fjern merket").assertExists()
        press("route-report-pin")
        assertNull(
            reporting.state.value.draft!!
                .pin,
        )
        compose.onNodeWithText("Merk et sted på kartet").assertExists()
    }

    /** Another page is composed, with its rows closed, and nobody has pressed the row that is gone. */
    @Test
    fun `a step to a part of the route ends the wait for a press on the map`() {
        val body = previewBody(routeBody("a") { put("shape", "sections").put("sections", 2) }, sections = parts(2))
        val open = OpenRoute(RoutePick.Listed(answer.rows[0]), RoutesJson.preview(body))
        reporting.look(open.preview!!.version)
        pane(answered().copy(open = open))
        reporting.write(open.preview!!.version)
        reporting.pick(true)
        state = state.copy(open = open.copy(part = 1))
        compose.waitForIdle()
        assertFalse(picking)
    }

    @Test
    fun `giving a report up brings the button back`() {
        reported()
        press("route-report-cancel")
        node("route-report-open").assertExists()
        node("route-report-message").assertDoesNotExist()
    }

    @Test
    fun `everything in the form begins on one line, and a finger can hit all of it`() {
        reported()
        val fields = listOf("route-report-observed", "route-report-message", "route-report-pin", "route-report-submit")
        val lefts = (fields + "route-report-category").associateWith { node(it).getUnclippedBoundsInRoot().left }
        assertEquals("$lefts", 1, lefts.values.distinct().size)
        for (tag in fields + "route-report-cancel") node(tag).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `the day is chosen in a calendar with no day after today`() {
        reported()
        press("route-report-observed")
        dayInJuly(15).assertIsNotEnabled()
        dayInJuly(12).performClick()
        compose.onNodeWithTag("route-report-observed-ok").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("route-report-observed-ok").assertDoesNotExist()
        compose.onNodeWithTag("route-report-observed").assertContentDescriptionEquals("Når så du det? 12. jul. 2026")
        assertEquals(
            LocalDate.of(2026, 7, 12),
            reporting.state.value.draft!!
                .seenOn,
        )
    }

    private fun dayInJuly(day: Int) = compose.onNode(hasText(" $day. juli 2026", substring = true) and hasClickAction())

    private fun calendar(previous: String) {
        reported()
        press("route-report-observed")
        compose.onNodeWithContentDescription(previous).assertExists()
    }

    @Test
    @Config(qualifiers = "nn-w411dp-h891dp")
    fun `the calendar speaks Nynorsk, which Material does not`() = calendar("Byt til førre månad")

    /** The app speaks Bokmål there, and the calendar with it (D46). */
    @Test
    @Config(qualifiers = "fr-w411dp-h891dp")
    fun `on a phone in a language the app does not speak, the calendar has the language of the words around it`() {
        calendar("Bytt til forrige måned")
        dayInJuly(12).assertExists()
    }

    @Test
    fun `R52 what was said of another route, part or publication is not shown`() {
        pane(looking())
        for (other in listOf(along(id = "b"), along(part = 0), along().let { it.copy(of = it.of.copy(revision = "6")) })) {
            warnings = other
            compose.waitForIdle()
            node("route-warned").assertDoesNotExist()
            node("route-warnings").assertDoesNotExist()
        }
        warnings = along()
        compose.waitForIdle()
        node("route-warned").assertExists()

        // Another route is opened while the words are still the first one's: nothing of them there.
        state = looking(at = 1)
        compose.waitForIdle()
        compose.onNodeWithTag("route-warned").assertDoesNotExist()
        compose.onNodeWithTag("route-warnings").assertDoesNotExist()
    }

    /** A list composes a row when it scrolls into sight, which is while the finger is down. */
    @Test
    fun `R52 what is known is there when a finger draws it into sight`() {
        high = 300.dp
        val body = previewBody(routeBody("a") { put("shape", "sections").put("sections", 8) }, sections = parts(8))
        warnings = calm
        pane(answered().copy(open = OpenRoute(RoutePick.Listed(answer.rows[0]), RoutesJson.preview(body))))
        node("route-warnings").assertDoesNotExist()
        val list = compose.onNode(hasScrollToNodeAction())
        list.performTouchInput { down(bottomCenter - Offset(0f, 2f)) }
        repeat(12) {
            list.performTouchInput { moveBy(Offset(0f, -100f)) }
            compose.waitForIdle()
        }
        node("route-warnings").assertExists()
        list.performTouchInput { up() }
    }

    @Test
    fun `R52 when more of them are known the open strip grows with the app's motion`() {
        pane(looking())
        warnings = along(rows = 1)
        compose.waitForIdle()
        compose.onNodeWithTag("route-warned-toggle").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val one = node("route-warned").getUnclippedBoundsInRoot().height
        val highs = during({ warnings = along(rows = 3) }) { node("route-warned").getUnclippedBoundsInRoot().height }
        val three = node("route-warned").getUnclippedBoundsInRoot().height
        assertTrue("$one to $three", three > one + 48.dp)
        assertTrue("never on its way: $highs", highs.any { it > one + 4.dp && it < three - 4.dp })
    }

    /** A screen reader is given only what nothing else covers, and is told of a change in what it has already met. */
    @Test
    fun `R52 what is said of the warnings is within a screen reader's reach, after the panel's own words`() {
        pane(looking())
        node("route-warnings-state").assertExists()
        warnings = calm
        compose.waitForIdle()
        val said = node("route-warnings-state").fetchSemanticsNode()
        val screen = (said.root as ViewRootForTest).view
        val told = screen.accessibilityNodeProvider.createAccessibilityNodeInfo(said.id)
        assertEquals("Ingen varsler langs ruta. Det betyr ikke at det er trygt.", told?.contentDescription?.toString())
    }

    @Test
    fun `R52 they come with the app's motion, not at a stroke`() {
        pane(looking())
        val above = node("route-follow").getUnclippedBoundsInRoot().top
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { warnings = along() }
        val tops = mutableListOf<Dp>()
        repeat(20) {
            compose.mainClock.advanceTimeBy(25)
            tops += node("route-follow").getUnclippedBoundsInRoot().top
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val landed = node("route-follow").getUnclippedBoundsInRoot().top
        assertTrue("$above to $landed", landed > above)
        assertTrue("never on its way: $tops", tops.any { it > above && it < landed })
    }

    @Test
    fun `R52 nothing moves Follow while a finger is down on it, and the press lands`() {
        pane(looking())
        val follow = compose.onNodeWithTag("route-follow")
        val before = follow.getUnclippedBoundsInRoot().top
        follow.performTouchInput { down(center) }
        warnings = along()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(before, follow.getUnclippedBoundsInRoot().top)
        node("route-warned").assertDoesNotExist()

        follow.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("follow"), done)
        node("route-warned").assertExists()
        assertTrue(follow.getUnclippedBoundsInRoot().top > before)

        // More of them while a finger rests on what is under them: that does not move either.
        val held = follow.getUnclippedBoundsInRoot().top
        follow.performTouchInput { down(center) }
        warnings = along(rows = 3, note = "Et annet notat")
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(held, follow.getUnclippedBoundsInRoot().top)
        follow.performTouchInput { cancel() }
        compose.waitForIdle()
        compose.onNodeWithText("Et annet notat").assertExists()
    }
}
