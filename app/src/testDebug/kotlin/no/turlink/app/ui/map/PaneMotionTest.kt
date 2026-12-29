package no.turlink.app.ui.map

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.RecorderState
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TripsState
import no.turlink.app.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The panes' ordinary coming and going (R43): what is shown in each state, which panes take each other's place and how,
 * that one on its way out keeps what it showed and is out of reach, that what is stacked beside them glides, and what a quick second
 * press, Back, full screen and "Remove animations" do half-way.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class PaneMotionTest : MapPaneHarness() {
    private val places =
        arrayOf(
            "map-review",
            "map-dock",
            "map-controller",
            "map-finder",
            "map-mine",
            "map-review-controller",
            "map-zone-controls",
        )

    /** Exactly [tags] of the panes that take turns are there. */
    private fun only(vararg tags: String) {
        here(*tags)
        gone(*(places.toSet() - tags.toSet()).toTypedArray())
    }

    private fun halfWay() = compose.mainClock.advanceTimeBy(Motion.PANE_MS / 2L)

    /** Lets the clock run again, to the end of whatever moves. */
    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun stop() {
        compose.mainClock.autoAdvance = false
    }

    /** [change], then where [tag] is at every frame until it stands still. */
    private fun way(
        tag: String,
        change: () -> Unit,
    ): List<DpRect> {
        stop()
        val seen = mutableListOf(bounds(tag))
        now(change)
        repeat(FRAMES) {
            seen += bounds(tag)
            compose.mainClock.advanceTimeByFrame()
        }
        settle()
        seen += bounds(tag)
        return seen
    }

    /** It moved, one way all the time, and in no frame a large part of the way. */
    private fun glides(
        what: String,
        tops: List<Float>,
    ) {
        val whole = tops.last() - tops.first()
        assertTrue("$what did not move: $tops", abs(whole) > 4f)
        // A frame's step is rounded to whole dp on each side, which on a short way is more than the curve's steepest.
        val most = maxOf(abs(whole) * LARGEST_STEP, 2f)
        tops.zipWithNext().forEach { (from, to) ->
            assertTrue("$what turns back in $tops", (to - from) * whole >= -abs(whole))
            assertTrue("$what jumps from $from to $to of $tops", abs(to - from) <= most)
        }
    }

    private fun DpRect.topValue() = top.value

    // ---- What must not be seen any more

    /** The rows of a list fade when they go. Those of an account that has just left would then be read a quarter of a second longer. */
    @Test
    fun `the trips of an account that logs out leave the open list in the same frame`() {
        change { model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false) }
        screen()
        change { model.setFinder(true) }
        press("route-tab-mine")
        val line = listOf(listOf(LonLatPoint(8.30, 61.63), LonLatPoint(8.31, 61.64)))
        val theirs = FinderRow("theirs", "Topptur", 1_766_052_000_000, 3600, 4_200.0, line, false, true, null, "Ola", false)
        change { groups().value = FinderGroups(emptyList(), emptyList(), listOf(theirs), hasPosition = false) }
        here("map-trip-theirs")

        stop()
        now { model.sessionNow(AccountUiState.SignedOut(), mapCovered = false) }
        compose.mainClock.advanceTimeByFrame()

        compose.onAllNodesWithTag("map-trip-theirs", useUnmergedTree = true).assertCountEquals(0)
        settle()
    }

    /** What the finder lists, as if it had just been read. */
    @Suppress("UNCHECKED_CAST")
    private fun groups() =
        MapScreenModel::class.java
            .getDeclaredField("mutableGroups")
            .apply { isAccessible = true }
            .get(model) as MutableStateFlow<FinderGroups?>

    // ---- What is shown in each state

    @Test
    fun `each state has its own panes, and no other`() {
        screen()
        only("map-dock")

        change { model.setFinder(true) }
        only("map-finder")
        change { model.setMine(true) }
        only("map-mine")
        change { model.setMine(false) }
        only("map-dock")

        change { browse = reviewing() }
        only("map-review", "map-review-controller")
        change { browse = TripsState() }
        only("map-dock")

        change { state = recording() }
        only("map-controller")
        change { state = recording(Phase.PAUSED) }
        only("map-controller")
        change { state = RecorderState() }
        only("map-dock")

        change { model.startPlacing() }
        only("map-zone-controls")
        here("map-brand")
        change { model.cancelPlacing() }
        only("map-dock")
    }

    // ---- Trading places

    @Test
    fun `the dock and the controller trade places over the bottom edge, and Finish takes a press at once`() {
        screen()
        val dock = bounds("map-dock")
        stop()
        now { state = recording() }
        halfWay()

        assertTrue("${bounds("map-dock")}", bounds("map-dock").top > dock.top && bounds("map-dock").left == dock.left)
        val coming = bounds("map-controller")
        leaving("map-dock", "map-record")
        touch("map-finish")
        compose.mainClock.advanceTimeByFrame()
        assertTrue(model.ui.value.finish)

        settle()
        assertTrue("From below: $coming ${bounds("map-controller")}", coming.top > bounds("map-controller").top)
        only("map-controller")
    }

    @Test
    fun `the dock on its way out takes no press, not even where nothing has come yet`() {
        screen()
        stop()
        now { model.setFinder(true) }

        touch("map-record")
        compose.mainClock.advanceTimeByFrame()

        assertEquals(0, records)
        leaving("map-dock", "map-record", "map-find")
    }

    @Test
    fun `the card at the top slides away under the header`() {
        browse = reviewing()
        screen()
        val card = bounds("map-review")
        val brand = bounds("map-brand")
        stop()
        now { browse = TripsState() }
        halfWay()

        assertTrue("${bounds("map-review")}", bounds("map-review").top < card.top && bounds("map-review").left == card.left)
        leaving("map-review", "map-review-title")
        assertEquals(brand, bounds("map-brand"))
        settle()
        gone("map-review")
    }

    @Test
    fun `the bar of a followed route takes the actions' place, and its sheet moves no tool`() {
        screen()
        val low = bounds("map-layers")
        change { following = walking() }
        here("map-pair")
        gone("map-dock")

        val still = way("map-layers") { model.pressPair(PairHalf.ROUTE, alone = true) }
        assertEquals("The tools stand still", 1, still.toSet().size)
        here("map-route-sheet", "map-layers")

        stop()
        now { following = null }
        halfWay()
        leaving("map-pair", "map-pair-route", "map-route-sheet")
        settle()
        gone("map-pair", "map-route-sheet")
        here("map-dock")
        assertEquals(low, bounds("map-layers"))
    }

    // ---- What stands beside them does not jump

    @Test
    fun `the credits' button glides from over the dock to over the finder and back`() {
        screen()
        val low = bounds("map-credits-button")

        val up = way("map-credits-button") { model.setFinder(true) }
        glides("Up", up.map { it.topValue() })
        val down = way("map-credits-button") { model.setFinder(false) }
        glides("Down", down.map { it.topValue() })

        assertEquals(low, down.last())
    }

    @Test
    fun `the credits stand still as the dock and the controller trade places`() {
        screen()
        val at = bounds("map-credits-button")

        (way("map-credits-button") { state = recording() } + way("map-credits-button") { state = RecorderState() })
            .forEach { assertEquals(at, it) }
    }

    @Test
    fun `a note comes and goes where it stands, and the note over another pane makes room smoothly`() {
        screen()
        change { model.notReady() }
        val note = bounds("map-note-not-ready")

        val up = way("map-note-not-ready") { model.setPermission(PermissionNote.EXPLAIN) }
        glides("The note", up.map { it.topValue() })
        assertEquals(note.left, bounds("map-note-not-ready").left)
        val down = way("map-note-not-ready") { model.setPermission(null) }
        glides("The note, back", down.map { it.topValue() })
        assertEquals(note, down.last())
    }

    @Test
    fun `a note that is seen fades where it was, unread meanwhile`() {
        screen()
        change { model.notReady() }
        val note = bounds("map-note-not-ready")
        stop()
        now {
            model.noteSeen(
                model.ui.value.note!!
                    .key,
            )
        }
        halfWay()

        assertEquals(note, bounds("map-note-not-ready"))
        leaving("map-note-not-ready")
        settle()
        gone("map-note-not-ready")
    }

    @Test
    fun `a note that takes another's place fades in while that one fades out, unread`() {
        screen()
        change { model.say(R.string.map_record_saved_local, listOf("Synthetic walk"), "map-note-saved") }
        val saved = bounds("map-note-saved")
        stop()
        now { model.notReady() }
        halfWay()

        leaving("map-note-saved")
        here("map-note-not-ready")
        assertEquals("It fades where it was", saved.bottom.value, bounds("map-note-saved").bottom.value, 1f)

        settle()
        gone("map-note-saved")
        here("map-note-not-ready")
    }

    @Test
    fun `notes on one another's heels leave one in reach, and it has its whole time`() {
        screen()
        stop()
        now { model.say(R.string.map_note_not_ready, tag = "first") }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 4L)
        now { model.say(R.string.map_note_not_ready, tag = "second") }
        compose.mainClock.advanceTimeBy(Motion.PANE_MS / 4L)
        now { model.say(R.string.map_note_not_ready, tag = "third") }
        compose.mainClock.advanceTimeByFrame()

        leaving("first", "second")
        here("third")
        compose.mainClock.advanceTimeBy(4_000)
        here("third")
        gone("first", "second")
        compose.mainClock.advanceTimeBy(2_000)
        settle()
        gone("third")
    }

    @Test
    fun `notes that wait for full screen trade places the same way, also with the welcome that was held`() {
        screen()
        change { model.welcome("Kari") }
        stop()
        now { model.say(R.string.map_follow_back_on_route, tag = "map-note-follow-back") }
        halfWay()
        leaving("map-note-welcome")
        here("map-note-follow-back")
        settle()

        // An error that had the place while full screen held the welcome back gives it to the welcome when it has been seen.
        change { model.setFullscreen(true) }
        change { model.welcome("Kari") }
        change { model.say(R.string.map_error_upload_failed, tag = "map-note-upload-failed") }
        change { model.setFullscreen(false) }
        here("map-note-upload-failed")
        stop()
        now {
            model.noteSeen(
                model.ui.value.note!!
                    .key,
            )
        }
        halfWay()
        leaving("map-note-upload-failed")
        here("map-note-welcome")
    }

    @Test
    fun `the other notes and the walk's error come and go too`() {
        screen()
        change { lateShown = true }
        here("map-note-upload-late")
        // The note about sending keeps to itself (R46): it gives way while another one shows.
        change {
            model.setTilesFailed(true)
            tilesFallback = true
        }
        here("map-tiles-note")
        gone("map-note-upload-late")

        stop()
        now { tilesFallback = false }
        halfWay()
        leaving("map-tiles-note", "map-tiles-retry")
        settle()
        gone("map-tiles-note")
        here("map-note-upload-late")

        stop()
        now { lateShown = false }
        halfWay()
        leaving("map-note-upload-late")
        settle()
        gone("map-note-upload-late")

        change { state = recording().copy(error = RecorderError.STORAGE) }
        here("map-note-storage")
        stop()
        now { state = recording() }
        halfWay()
        leaving("map-note-storage")
        settle()
        gone("map-note-storage")
    }

    // ---- On its way out it keeps what it showed

    @Test
    fun `a closed finder leaves with its search text`() {
        screen()
        change {
            model.setFinder(true)
            model.setFinderTab(FinderTab.MINE)
            model.setQuery("askjem")
        }
        stop()
        now { model.setFinder(false) }
        halfWay()

        assertEquals("", model.ui.value.query)
        val field = drawn("map-finder-search").fetchSemanticsNode().config
        assertEquals("askjem", field[SemanticsProperties.EditableText].text)
        leaving("map-finder", "map-finder-close")
    }

    @Test
    fun `a closed review and an ended walk leave with what they showed`() {
        browse = reviewing()
        screen()
        stop()
        now { browse = TripsState() }
        halfWay()
        leaving("map-review", "map-review-title", "map-review-controller", "map-review-play")

        settle()
        change { state = recording() }
        stop()
        now { state = RecorderState() }
        halfWay()
        leaving("map-time", "map-controller", "map-pause")
    }

    // ---- A quick second press, and Back half-way

    @Test
    fun `a quick second press on what opens or closes a pane does nothing more`() {
        screen()
        val dock = bounds("map-dock")
        stop()
        compose.onNodeWithTag("map-find").performClick()
        compose.mainClock.advanceTimeByFrame()
        // Where Find was: the dock is on its way out there.
        touch("map-find")
        compose.mainClock.advanceTimeByFrame()
        assertTrue(model.ui.value.finder)

        settle()
        stop()
        compose.onNodeWithTag("map-finder-close").performClick()
        compose.mainClock.advanceTimeByFrame()
        touch("map-finder-close")
        compose.mainClock.advanceTimeByFrame()
        assertFalse(model.ui.value.finder)
        assertEquals(0, records)

        settle()
        assertEquals(dock, bounds("map-dock"))
        only("map-dock")
    }

    @Test
    fun `Back half-way turns the finder round, and the dock takes a press at once`() {
        screen()
        val dock = bounds("map-dock")
        stop()
        now { model.setFinder(true) }
        halfWay()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeByFrame()
        assertFalse(model.ui.value.finder)
        leaving("map-finder")
        compose.onNodeWithTag("map-record").performClick()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, records)

        settle()
        assertEquals(dock, bounds("map-dock"))
        only("map-dock")
    }

    // ---- Full screen over a movement

    @Test
    fun `full screen half-way through a trade takes both away, and brings back the one that was coming`() {
        screen()
        change { model.setFinder(true) }
        val finder = bounds("map-finder")
        change { model.setFinder(false) }
        stop()
        now { model.setFinder(true) }
        halfWay()

        now { model.setFullscreen(true) }
        leaving("map-finder")
        settle()
        gone("map-finder", "map-dock")

        change { model.setFullscreen(false) }
        only("map-finder")
        assertEquals(finder, bounds("map-finder"))
    }

    @Test
    fun `a following that ends in full screen does not come back with the panes`() {
        following = walking(offRoute = true, tell = true)
        screen()
        change { model.setFullscreen(true) }
        here("map-pair")

        change { following = null }
        gone("map-pair")

        stop()
        now { model.setFullscreen(false) }
        halfWay()
        drawn("map-pair").assertDoesNotExist()
    }

    // ---- The layers menu

    @Test
    fun `the layers menu grows out of the Layers button, and leaves as it was, out of reach`() {
        screen()
        val button = drawn("map-layers").fetchSemanticsNode().boundsInRoot.center
        stop()
        compose.onNodeWithTag("map-layers").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS / 2L)

        // As it is drawn, growth and all.
        fun menu() = drawn("map-layers-menu").fetchSemanticsNode().boundsInRoot
        val small = menu()
        settle()
        val whole = menu()
        assertTrue("$small $whole", small.width < whole.width && small.height < whole.height)
        assertTrue("$small $whole $button", (small.center - button).getDistance() < (whole.center - button).getDistance() * 0.7f)

        stop()
        compose.onNodeWithTag("map-layer-satellite").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(MapLayer.SATELLITE, model.settings.value.layer)
        leaving("map-layers-menu", "map-layer-outdoor", "map-layer-satellite")
        val outdoor = drawn("map-layer-outdoor").fetchSemanticsNode().config
        assertEquals("På", outdoor[SemanticsProperties.StateDescription])

        settle()
        gone("map-layers-menu")
    }

    /** The one point that stands still while the panel grows, told from two of its sizes, is the middle of the button. */
    private fun growsFromTheButton() {
        screen()
        val button = drawn("map-layers").fetchSemanticsNode().boundsInRoot.center
        stop()
        compose.onNodeWithTag("map-layers").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS / 2L)

        fun menu() = drawn("map-layers-menu").fetchSemanticsNode().boundsInRoot
        val small = menu()
        settle()
        val whole = menu()
        val share = small.width / whole.width
        assertTrue("$small $whole", share > 0f && share < 1f)
        val still = (small.topLeft - whole.topLeft * share) / (1 - share)
        assertTrue("it grows from $still and not from $button", (still - button).getDistance() < 4 * compose.density.density)
    }

    @Test
    fun `the layers menu grows from the middle of its button, also the first time, with the zoom buttons under it`() = growsFromTheButton()

    @Test
    fun `it does so from the top right too, with Fit over it`() {
        browse = reviewing()
        growsFromTheButton()
    }

    @Test
    @Config(sdk = [34], qualifiers = "nb-w700dp-h312dp")
    fun `and on a phone on its side, where the panel has the zoom buttons`() = growsFromTheButton()

    // ---- "Remove animations"

    @Test
    fun `with animations removed the panes switch at once`() {
        scale.scaleFactor = 0f
        screen()
        val credits = bounds("map-credits-button")
        stop()

        fun at(change: () -> Unit) {
            now(change)
            // Far short of the shortest movement. (The credits' button takes a frame to hear where it stands.)
            repeat(4) { compose.mainClock.advanceTimeByFrame() }
        }

        at { model.setFinder(true) }
        only("map-finder")
        val up = bounds("map-credits-button")
        at { model.setFinder(false) }
        only("map-dock")
        assertEquals(credits, bounds("map-credits-button"))
        assertTrue(up.top < credits.top)

        at { state = recording() }
        only("map-controller")

        at { model.setLayers(true) }
        val menu = bounds("map-layers-menu")
        at { model.notReady() }
        here("map-note-not-ready")
        assertEquals(menu, bounds("map-layers-menu"))
        at { model.setLayers(false) }
        gone("map-layers-menu")
    }

    private companion object {
        /** Comfortably longer than a pane's movement. */
        const val FRAMES = 22

        /** Of the whole way: the steepest a frame of the one curve gets is about a sixth. */
        const val LARGEST_STEP = 0.25f
    }
}
