package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runBlocking
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.routes.RouteWords
import no.turlink.app.serverAnswer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.FakeTripsDeps
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.FinderStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TripsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Mine spor" and the finder as drawn (D48), on a narrow phone, with trips made up here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class TripListsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun row(
        uuid: String,
        name: String,
        awayM: Double? = null,
        owner: String? = null,
        recording: Boolean = false,
    ) = FinderRow(
        uuid,
        name,
        startedAtMs = 1_766_052_000_000,
        utcOffsetS = 3600,
        distanceM = 4_200.0,
        lines = listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))),
        recording = recording,
        openable = !recording,
        awayM = awayM,
        owner = owner,
        onDevice = owner == null,
    )

    private val near = row("near", "Kveldstur", awayM = 800.0)
    private val far = row("far", "Fjelltur")

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun keyboardOpensTheChosenWalkDirectlyAndGroupedHeatStillPages() {
        val pages = trailsHere(listOf(near, far, near).map { Trail.Walk(it, 0.0) })
        var view by mutableStateOf(RouteView.Map.press(pages, LonLatPoint(10.0, 60.0)).alternatives())
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            val resources = androidx.compose.ui.platform.LocalResources.current
            val words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) }
            if (view.step == RouteView.Step.PICK) {
                RoutePicker(view, words, { view = view.page(it) }, { view = RouteView.Map })
            } else if (view.card) {
                RouteCard(
                    view,
                    null,
                    words,
                    null,
                    null,
                    onOpen = { opened += (view.current as Trail.Walk).row.uuid },
                    onClose = { view = RouteView.Map },
                    onPage = { view = view.page(it) },
                    onPick = { view = view.pick() },
                )
            }
        }
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        node("route-pick").assertIsDisplayed()
        val choice = compose.onNodeWithTag("route-choice-1")
        choice.assertIsDisplayed().assertTextContains("Fjelltur")
        choice.requestFocus().assertIsFocused()
        choice.performKeyInput { pressKey(Key.Enter) }
        node("route-pick").assertDoesNotExist()
        node("route-card").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(RouteView.Step.REVIEW, view.step)
            assertEquals(far, (view.current as Trail.Walk).row)
            assertTrue(view.hasAlternatives)
            assertEquals(2, view.alternatives().pages.size)
            // Swiping between grouped heat visits still offers comparison cards.
            val heat = listOf(near, far).map { Trail.Walk(it, 0.0, fromHeat = true) }
            view = RouteView.Map.press(heat, LonLatPoint(10.0, 60.0)).page(1)
        }
        node("route-card").assertIsDisplayed()
        node("route-favourite").assertDoesNotExist()
        node("route-previous").performClick()
        node("route-card").performClick()
        compose.runOnIdle { assertEquals(listOf("near"), opened) }
        node("map-finder-close").performClick()
        node("route-card").assertDoesNotExist()
    }

    // ---- Mine spor

    private var visibility by mutableStateOf(TrackVisibility(all = false))
    private var query by mutableStateOf("")
    private val opened = mutableListOf<String>()

    private fun mine(
        rows: List<FinderRow>? = listOf(near, far),
        signedIn: Boolean = true,
        complete: Boolean = true,
        status: FinderStatus = FinderStatus.READY,
    ) = compose.setContent {
        Box(Modifier.fillMaxSize()) {
            MyTracks(
                rows = rows,
                visibility = visibility,
                query = query,
                status = status,
                complete = complete,
                signedIn = signedIn,
                languageTag = "nb",
                onQuery = { query = it },
                onClose = {},
                onOpen = { opened += it.uuid },
                onShow = { row, shown -> visibility = visibility.copy(choices = visibility.choices + (row.uuid to shown)) },
                onShowAll = { visibility = TrackVisibility(it) },
                onSignIn = {},
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    @Test
    fun `every own trip is a row with its drawing, the near ones too, also when no track is on the map`() {
        mine()
        listOf("near", "far").forEach {
            node("map-trip-$it").assertIsDisplayed()
            node("map-trip-drawing-$it").assertIsDisplayed()
        }
        node("map-tracks-count").assertTextContains("0 av 2 vises")
    }

    /**
     * On a phone on its side, and with large text, the list has little room. The switch and a guest's note must
     * not take it all, so that no row is out of reach.
     */
    @Test
    fun `in a short pane a guest still reaches every row, and Log in under them`() {
        compose.setContent {
            Box(Modifier.fillMaxWidth().height(230.dp)) {
                MyTracks(listOf(near, far), visibility, "", FinderStatus.READY, false, false, "nb", {}, {}, {}, { _, _ -> }, {}, {})
            }
        }

        listOf("map-trip-near", "map-trip-far", "map-mine-signin").forEach { tag ->
            node("map-mine-list").performScrollToNode(hasTestTag(tag))
            node(tag).assertIsDisplayed()
        }
    }

    @Test
    fun `folding the list to its title and opening it again keeps the place in it`() {
        mine((1..40).map { row("trip-$it", "Tur $it") })
        node("map-mine-list").performScrollToNode(hasTestTag("map-trip-trip-30"))
        node("map-trip-trip-30").assertIsDisplayed()
        node("route-handle").performClick()
        node("map-mine-list").assertDoesNotExist()
        node("route-handle").performClick()
        node("map-trip-trip-30").assertIsDisplayed()
        node("route-handle").assertContentDescriptionEquals("Endre høyden på panelet")
    }

    @Test
    fun `the eye shows one trip and opens nothing, the row opens it and changes nothing`() {
        mine()
        node("map-trip-show-far")
            .assertContentDescriptionEquals("Vis Fjelltur på kartet")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertIsOff()
            .performClick()
            .assertIsOn()
        node("map-trip-show-near").assertIsOff()
        node("map-tracks-count").assertTextContains("1 av 2 vises")
        node("map-tracks").assertIsOff()
        assertEquals(emptyList<String>(), opened)

        val before = visibility
        node("map-trip-near").performClick()
        assertEquals(listOf("near"), opened)
        assertEquals(before, visibility)
    }

    @Test
    fun `show all shows every one and hide all none`() {
        mine()
        node("map-tracks").performClick().assertIsOn()
        node("map-trip-show-near").assertIsOn()
        node("map-tracks").performClick().assertIsOff()
        node("map-trip-show-near").assertIsOff()
    }

    @Test
    fun `the search finds by name and by day, and says when nothing is found`() {
        mine()
        node("map-mine-search").performTextReplacement("fjell")
        node("map-trip-far").assertIsDisplayed()
        node("map-trip-near").assertDoesNotExist()
        node("map-mine-search").performTextReplacement("2025")
        node("map-trip-near").assertIsDisplayed()
        node("map-mine-search").performTextReplacement("finnes ikke")
        node("map-mine-none-found").assertIsDisplayed()
    }

    @Test
    fun `a walk being recorded has no eye`() {
        mine(rows = listOf(row("now", "Nå", recording = true), far))
        node("map-trip-now").assertIsDisplayed()
        node("map-trip-show-now").assertDoesNotExist()
        node("map-tracks-count").assertTextContains("0 av 1 vises")
    }

    @Test
    fun `an open trip on another device is recorded, and once quiet not finished and last heard from then`() {
        val walking = row("walking", "Kveldstur", recording = true).copy(name = null, onDevice = false)
        mine(listOf(walking, walking.copy(uuid = "quiet", heardAtMs = 1_766_055_600_000)))
        val words = { id: Int -> RuntimeEnvironment.getApplication().getString(id) }

        // The row is one thing to press: its texts are read together, the line under the name last.
        val detail = { uuid: String ->
            compose
                .onNodeWithTag("map-trip-$uuid")
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text][1]
                .text
        }
        assertEquals(words(R.string.map_trips_recording_elsewhere), detail("walking"))
        assertTrue(detail("quiet"), detail("quiet").startsWith(words(R.string.map_trips_unfinished) + " · "))
        assertTrue(detail("quiet"), "2025" in detail("quiet"))
        node("map-trip-quiet").assertIsNotEnabled()
        val state = { uuid: String -> node("map-trip-$uuid").fetchSemanticsNode().config[SemanticsProperties.StateDescription] }
        assertEquals("a quiet trip is not read out as one being recorded", words(R.string.map_trips_unfinished), state("quiet"))
        assertEquals(words(R.string.map_status_recording), state("walking"))
    }

    @Test
    fun `an empty list is called empty only when the account's list was read`() {
        mine(rows = emptyList(), complete = false)
        node("map-mine-failed").assertIsDisplayed()
        node("map-mine-empty").assertDoesNotExist()
    }

    @Test
    fun `a guest with no trips is told so, and what an account gives`() {
        mine(rows = emptyList(), signedIn = false, complete = false)
        node("map-mine-empty").assertIsDisplayed()
        node("map-mine-failed").assertDoesNotExist()
        node("map-mine-signin").assertIsDisplayed()
    }

    // ---- The finder

    private fun finder(
        groups: FinderGroups,
        signedIn: Boolean = true,
        sharedKnown: Boolean = true,
        status: FinderStatus = FinderStatus.READY,
    ) = compose.setContent {
        Box(Modifier.fillMaxSize()) {
            MineAndShared(
                groups = groups,
                query = query,
                status = status,
                sharedKnown = sharedKnown,
                signedIn = signedIn,
                languageTag = "nb",
                onQuery = { query = it },
                onOpen = { opened += it.uuid },
                onMine = { opened += "mine" },
                onSignIn = {},
                onAdd = {},
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    @Test
    fun `the finder has what friends shared and the own trips nearby, said to be own, and not the rest of them`() {
        val shared = row("theirs", "Topptur", owner = "Ola")
        finder(FinderGroups(listOf(near), listOf(near, far), listOf(shared), hasPosition = true))
        node("map-finder-shared").assertIsDisplayed()
        node("map-trip-theirs").assertIsDisplayed()
        node("map-finder-nearby").assertTextContains("Egne turer i nærheten · 10 km")
        node("map-trip-far").assertDoesNotExist()
        node("map-finder-to-mine").performClick()
        node("map-finder-add").assertIsDisplayed()
        assertEquals(listOf("mine"), opened)
    }

    @Test
    fun `a named nearby walk shows its local recording date and both distances and is searchable by year`() {
        val startedAtMs = 1_797_636_600_000
        val saved = near.copy(startedAtMs = startedAtMs, utcOffsetS = 3600)
        finder(FinderGroups(listOf(saved), listOf(saved), emptyList(), hasPosition = true))
        val details =
            compose
                .onNodeWithTag(
                    "map-trip-near",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString(" ") { it.text }
        val day = FinderDates.format(startedAtMs, saved.utcOffsetS, "nb")
        assertTrue(details, day in details && "19" in day && "2026" in day)
        val spaced = details.replace('\u00a0', ' ')
        assertTrue(details, "800 m fra deg" in spaced && "4,2 km" in spaced)
        node("map-finder-search").performTextReplacement("2026")
        node("map-trip-near").assertIsDisplayed()
        node("map-finder-search").performTextReplacement("2025")
        node("map-trip-near").assertDoesNotExist()
    }

    @Test
    fun `a shared trip that is too short to show says that it is not available, opens nothing and is not counted as new again`() {
        val deps = FakeTripsDeps(FakeBrowseApi().apply { sharedTripsReply = { Reply(200, serverAnswer("shared-list-empty")) } })
        val model = TripsModel(deps, MainScope(), Dispatchers.Unconfined)
        val short =
            runBlocking {
                model.loadFinder()
                model.finderRows().shared.single()
            }
        assertEquals("its badge goes", 1, deps.sharedSeenCount)
        val unnamed = short.copy(uuid = "unnamed", name = null)
        finder(FinderGroups(emptyList(), emptyList(), listOf(short, unnamed), hasPosition = false))
        val texts = { uuid: String ->
            compose
                .onNodeWithTag("map-trip-$uuid")
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .map { it.text }
        }
        assertEquals(listOf("18. des.", "Delt av MARI Eksempel · Ruten er ikke tilgjengelig"), texts(short.uuid))
        val calledBySharer = listOf("MARI Eksempel", "Ruten er ikke tilgjengelig")
        assertEquals("without a name or a day it is called by its sharer", calledBySharer, texts("unnamed"))
        node("map-trip-${short.uuid}").assertIsNotEnabled()
        node("map-finder-search").performImeAction()
        assertEquals(emptyList<String>(), opened)
    }

    private val nothing = FinderGroups(emptyList(), listOf(far), emptyList(), hasPosition = true)

    @Test
    fun `nearby is not called empty while saved trips are still loading`() {
        finder(nothing, status = FinderStatus.LOADING)
        node("map-finder-none-nearby").assertDoesNotExist()
    }

    @Test
    fun `with nothing to find the finder says what there is none of`() {
        finder(nothing)
        node("map-finder-none-shared").assertIsDisplayed()
        node("map-finder-none-nearby").assertIsDisplayed()
        node("map-finder-shared").assertDoesNotExist()
        node("map-finder-search").performTextReplacement("fjell")
        node("map-finder-empty").assertIsDisplayed()
        node("map-finder-none-shared").assertDoesNotExist()
    }

    @Test
    fun `a list of shares that could not be read is not called empty`() {
        finder(nothing, sharedKnown = false)
        node("map-finder-shared-failed").assertIsDisplayed()
        node("map-finder-none-shared").assertDoesNotExist()
    }

    @Test
    fun `a guest is told how to see what friends share`() {
        finder(nothing, signedIn = false, sharedKnown = false)
        node("map-finder-signin").assertIsDisplayed()
        node("map-finder-shared-failed").assertDoesNotExist()
    }
}
