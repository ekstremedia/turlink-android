package no.turlink.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.sync.FakeServer
import no.turlink.app.ui.map.Dialogs
import no.turlink.app.ui.map.MapScreenModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The map and the screens over it (R43): what is there in each state, what a screen on its way out and the map behind one can no longer
 * do, and when the kept map is thrown away. The map and the screens are stand-ins; the walk's dialogs are the real ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class StageTest {
    /** The phone's animator duration scale, as the window's recomposer hands it on: 0 is "Remove animations". */
    private class Scale : MotionDurationScale {
        override var scaleFactor = 1f
    }

    private val scale = Scale()

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effectContext = scale)

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var model: MapScreenModel

    private var shown by mutableStateOf(Shown(Screen.Map, 0))
    private var emptied by mutableIntStateOf(0)
    private var walk by mutableStateOf(RecorderState())
    private var code by mutableStateOf<String?>(null)
    private var codeDrawn: String? = null

    private var mapsBuilt = 0
    private var mapsThrown = 0
    private var mapPresses = 0
    private var mapBacks = 0
    private var mapFocused = false
    private var mapLifecycle: Lifecycle? = null
    private var draw: () -> Unit = {}
    private val mapFocus = FocusRequester()

    /** What the stand-in map has put by, as a pending permission answer or a name being typed. */
    private lateinit var mapSaved: MutableState<String>
    private var screensBuilt = 0
    private var screenPresses = 0
    private var screenBacks = 0

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        val stores = MemoryStores()
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { null },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
            ),
        )
        model = MapScreenModel(app)
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        RecordingGraph.install(null)
        RecordingHost.setVisible(false)
    }

    private fun stage(setContent: (@Composable () -> Unit) -> Unit = compose::setContent) =
        setContent {
            AppStage(
                shown = shown,
                // A link's screen is about its code; every other screen of these tests is about nothing.
                about = About(code = code),
                emptied = emptied,
                map = { onDrawn ->
                    draw = onDrawn
                    val owner = LocalLifecycleOwner.current
                    mapLifecycle = owner.lifecycle
                    mapSaved = rememberSaveable { mutableStateOf("") }
                    DisposableEffect(Unit) {
                        mapsBuilt++
                        onDispose { mapsThrown++ }
                    }
                    DisposableEffect(owner) {
                        val release = RecordingHost.trackLifecycle(owner.lifecycle)
                        onDispose(release)
                    }
                    BackHandler { mapBacks++ }
                    Box(Modifier.fillMaxSize().testTag("fake-map")) {
                        Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .size(100.dp)
                                .focusRequester(mapFocus)
                                .onFocusChanged { mapFocused = it.isFocused }
                                .focusTarget()
                                .clickable {
                                    mapPresses++
                                    open(Screen.Account, 1)
                                }.testTag("map-button"),
                        )
                    }
                    val ui by model.ui.collectAsState()
                    Dialogs(model, ui, walk, 0, "en", Owners.GUEST, onSignIn = {}, onLogout = {})
                },
            ) { here, about ->
                if (here.screen == Screen.SharedLink) codeDrawn = about.code
                DisposableEffect(Unit) {
                    screensBuilt++
                    onDispose {}
                }
                BackHandler {
                    screenBacks++
                    open(Screen.Map, 0)
                }
                Surface(Modifier.fillMaxSize().testTag("screen-${here.screen}")) {
                    Box {
                        Box(
                            Modifier
                                .size(100.dp)
                                .clickable {
                                    screenPresses++
                                    open(Screen.Map, 0)
                                }.testTag("button-${here.screen}"),
                        )
                    }
                }
            }
        }

    private fun open(
        screen: Screen,
        depth: Int,
    ) {
        shown = Shown(screen, depth)
    }

    private fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun left(screen: Screen) = drawn("screen-$screen").getUnclippedBoundsInRoot().left

    private fun settle(change: () -> Unit) {
        compose.runOnUiThread(change)
        compose.waitForIdle()
    }

    /** A change while the clock stands still, and then [millis] of it. */
    private fun after(
        millis: Long,
        change: () -> Unit = {},
    ) {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(millis)
    }

    private fun finish() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun touch(tag: String) {
        val at =
            drawn(tag)
                .fetchSemanticsNode()
                .boundsInRoot.center
        compose.onRoot().performTouchInput { click(Offset(at.x, at.y)) }
    }

    private fun back() = settle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun `a screen is over the map, which is kept and stopped, and is the same map after it`() {
        stage()
        compose.onNodeWithTag("map-button").assertExists()
        assertTrue(RecordingHost.visible.value)

        settle { open(Screen.Account, 1) }

        compose.onNodeWithTag("screen-Account").assertIsDisplayed()
        drawn("fake-map").assertExists()
        assertEquals(Lifecycle.State.CREATED, mapLifecycle?.currentState)
        assertFalse("the walk's questions are notifications behind a screen", RecordingHost.visible.value)
        assertEquals(1 to 0, mapsBuilt to mapsThrown)

        settle { open(Screen.Map, 0) }

        compose.onNodeWithTag("screen-Account").assertDoesNotExist()
        drawn("screen-Account").assertDoesNotExist()
        assertEquals(Lifecycle.State.RESUMED, mapLifecycle?.currentState)
        assertTrue(RecordingHost.visible.value)
        assertEquals(1 to 0, mapsBuilt to mapsThrown)
    }

    @Test
    fun `a screen slides in from the right over a map that stands still and out to the right on Back`() {
        stage()

        after(100) { open(Screen.Account, 1) }

        val coming = left(Screen.Account)
        assertTrue("$coming", coming > 0.dp && coming < 360.dp)
        assertEquals(0.dp, drawn("fake-map").getUnclippedBoundsInRoot().left)
        finish()
        assertEquals(0.dp, left(Screen.Account))

        after(150) { open(Screen.Map, 0) }

        val going = left(Screen.Account)
        assertTrue("$going", going > 0.dp && going < 360.dp)
        assertEquals(0.dp, drawn("fake-map").getUnclippedBoundsInRoot().left)
        compose.onNodeWithTag("screen-Account").assertDoesNotExist()
        compose.onNodeWithTag("map-button").assertExists()
        finish()
        drawn("screen-Account").assertDoesNotExist()
    }

    @Test
    fun `Back in the middle of the movement turns it round, and so does the way in again`() {
        stage()
        after(120) { open(Screen.Account, 1) }
        val half = left(Screen.Account)

        after(0) { open(Screen.Map, 0) }

        val turned = left(Screen.Account)
        assertTrue("$half then $turned: it goes on from where it was", turned >= half - 40.dp && turned < 360.dp)
        after(40) { }

        after(0) { open(Screen.Account, 1) }

        assertTrue(left(Screen.Account) < 360.dp)
        finish()
        assertEquals(0.dp, left(Screen.Account))
        assertEquals("the same screen, not a new one", 1, screensBuilt)
    }

    @Test
    fun `a screen that was covered does not show again when the one over it goes back to the map`() {
        stage()
        settle { open(Screen.Settings, 1) }
        settle { open(Screen.Account, 2) }

        after(100) { open(Screen.Map, 0) }

        drawn("screen-Account").assertExists()
        drawn("screen-Settings").assertDoesNotExist()
        finish()
    }

    @Test
    fun `a screen still on its way out is drawn on until it is gone, also when another is opened meanwhile`() {
        stage()
        settle { open(Screen.Settings, 1) }
        after(100) { open(Screen.Map, 0) }
        val going = left(Screen.Settings)

        after(0) { open(Screen.Friends, 1) }

        drawn("screen-Settings").assertExists()
        assertTrue(left(Screen.Settings) >= going)
        compose.mainClock.advanceTimeBy(60)
        assertTrue("it goes on out", left(Screen.Settings) > going)
        assertTrue(left(Screen.Friends) < 360.dp)
        compose.onNodeWithTag("screen-Settings").assertDoesNotExist()
        finish()
        drawn("screen-Settings").assertDoesNotExist()
        assertEquals(0.dp, left(Screen.Friends))
    }

    @Test
    fun `a screen uncovered by a move back lies under all that is on its way out`() {
        stage()
        settle { open(Screen.Settings, 1) }
        after(100) { open(Screen.Map, 0) }
        after(20) { open(Screen.Friends, 2) }
        val going = left(Screen.Settings)

        // Back to a screen that was not there: it is composed at rest, and must not count as covering the one still leaving.
        after(0) { open(Screen.Account, 1) }

        drawn("screen-Settings").assertExists()
        assertTrue(left(Screen.Settings) >= going)
        finish()
        drawn("screen-Settings").assertDoesNotExist()
        compose.onNodeWithTag("screen-Account").assertIsDisplayed()
    }

    @Test
    fun `Back before a second screen has arrived lets the one under it slide out too`() {
        stage()
        settle { open(Screen.Settings, 1) }
        after(100) { open(Screen.SharedLink, 2) }
        val standing = left(Screen.Settings)

        after(0) { open(Screen.Map, 0) }

        drawn("screen-Settings").assertExists()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("it goes out", left(Screen.Settings) > standing)
        finish()
        drawn("screen-Settings").assertDoesNotExist()
        drawn("screen-SharedLink").assertDoesNotExist()
    }

    @Test
    fun `a map first built after a screen took its place fades in, as one built anew does`() {
        // As after a rotation in the 3D page, or a change of language in the settings: the activity is new, and behind a screen.
        open(Screen.Settings, 1)
        stage()
        assertEquals("none is built behind a screen", 0, mapsBuilt)

        after(100) { open(Screen.Map, 0) }

        compose.onNode(SemanticsMatcher.keyIsDefined(MapCover), useUnmergedTree = true).assertExists()
        compose.runOnUiThread { draw() }
        finish()
        compose.onNode(SemanticsMatcher.keyIsDefined(MapCover), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `the first map of a start in front has nothing over it`() {
        stage()

        compose.onNode(SemanticsMatcher.keyIsDefined(MapCover), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `what is on its way out takes no second press`() {
        stage()
        settle { open(Screen.Account, 1) }
        compose.mainClock.autoAdvance = false

        touch("button-Account")
        compose.mainClock.advanceTimeBy(100)
        touch("button-Account")
        compose.mainClock.advanceTimeBy(50)

        assertEquals(1, screenPresses)
        finish()
    }

    @Test
    fun `a quick double press on the map opens one screen, and the map beside it takes no more`() {
        stage()
        compose.mainClock.autoAdvance = false

        touch("map-button")
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        touch("map-button")
        compose.mainClock.advanceTimeBy(50)

        assertEquals(1, mapPresses)
        finish()
        assertEquals(1, screensBuilt)
    }

    @Test
    fun `the covered map is out of reach of finger, keyboard, screen reader and Back`() {
        stage()
        settle { mapFocus.requestFocus() }
        assertTrue(mapFocused)

        after(50) { open(Screen.Account, 1) }

        // Half-way in: the map is still to be seen, and already takes nothing.
        compose.onNodeWithTag("map-button").assertDoesNotExist()
        assertFalse(mapFocused)
        touch("map-button")
        compose.runOnUiThread { mapFocus.requestFocus() }
        assertFalse(mapFocused)
        finish()
        assertEquals(0, mapPresses)

        back()

        assertEquals(1 to 0, screenBacks to mapBacks)
        compose.onNodeWithTag("map-button").assertExists()
        back()
        assertEquals("in front again it has its Back", 1 to 1, screenBacks to mapBacks)
    }

    @Test
    fun `with remove animations a screen is there and gone at once`() {
        scale.scaleFactor = 0f
        stage()

        after(16) { open(Screen.Account, 1) }

        assertEquals(0.dp, left(Screen.Account))

        after(16) { open(Screen.Map, 0) }

        drawn("screen-Account").assertDoesNotExist()
        finish()
    }

    @Test
    fun `behind the 3D page the map is let go once the page has arrived, and fades in on the way back`() {
        stage()

        after(100) { open(Screen.Flyover, 1) }

        assertEquals("still to be seen beside the page", 0, mapsThrown)
        finish()
        assertEquals(1, mapsThrown)
        drawn("fake-map").assertDoesNotExist()
        assertFalse(RecordingHost.visible.value)

        after(100) { open(Screen.Map, 0) }

        assertEquals(2, mapsBuilt)
        compose.onNode(SemanticsMatcher.keyIsDefined(MapCover), useUnmergedTree = true).assertExists()
        compose.runOnUiThread { draw() }
        finish()
        compose.onNode(SemanticsMatcher.keyIsDefined(MapCover), useUnmergedTree = true).assertDoesNotExist()
        assertTrue(RecordingHost.visible.value)
    }

    @Test
    fun `an emptied map is thrown away behind a screen and built anew on the way back`() {
        stage()
        settle { open(Screen.Settings, 1) }

        settle { emptied++ }

        assertEquals(1, mapsThrown)
        drawn("fake-map").assertDoesNotExist()

        settle { open(Screen.Account, 2) }

        assertEquals("none is built behind a screen", 1, mapsBuilt)

        settle { open(Screen.Map, 0) }

        assertEquals(2, mapsBuilt)
        compose.onNodeWithTag("map-button").assertExists()
    }

    @Test
    fun `a map emptied in front is not thrown away, and a later screen keeps it`() {
        stage()

        settle { emptied++ }
        settle { open(Screen.Account, 1) }

        assertEquals(1 to 0, mapsBuilt to mapsThrown)
        drawn("fake-map").assertExists()
    }

    @Test
    fun `what was saved under a map built anew is there again in an activity made anew`() {
        val activity = StateRestorationTester(compose)
        stage(activity::setContent)
        settle { open(Screen.Flyover, 1) }
        settle { open(Screen.Map, 0) }
        assertEquals("the second map", 2, mapsBuilt)
        settle { mapSaved.value = "synthetic" }

        activity.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals("synthetic", mapSaved.value)

        settle { open(Screen.Settings, 1) }
        activity.emulateSavedInstanceStateRestore()
        settle { open(Screen.Map, 0) }

        assertEquals("also when it was made anew behind a screen", "synthetic", mapSaved.value)
    }

    @Test
    fun `what was saved under a map that has been emptied does not come back`() {
        val activity = StateRestorationTester(compose)
        stage(activity::setContent)
        settle { mapSaved.value = "synthetic" }
        settle { open(Screen.Settings, 1) }

        // The activity is new and has built no map yet when what the old one showed is emptied.
        activity.emulateSavedInstanceStateRestore()
        settle { emptied++ }
        settle { open(Screen.Map, 0) }

        assertEquals("", mapSaved.value)
    }

    @Test
    fun `the walk's question is not asked over another screen`() {
        walk = RecorderState(phase = Phase.RECORDING, still = true)
        stage()
        compose.onNodeWithTag("map-still").assertExists()

        settle { open(Screen.Settings, 1) }

        compose.onNodeWithTag("map-still").assertDoesNotExist()
        assertFalse("so the service notifies", RecordingHost.visible.value)

        settle { open(Screen.Map, 0) }

        compose.onNodeWithTag("map-still").assertExists()
    }

    @Test
    fun `a window stays secure until the last screen that asked for it has let go`() {
        val window = Any()

        assertTrue(SecureHolds.take(window))
        assertFalse(SecureHolds.take(window))
        assertFalse(SecureHolds.drop(window))
        assertTrue(SecureHolds.drop(window))
        assertFalse(SecureHolds.drop(window))
    }

    @Test
    fun `a screen on its way out keeps what it was about, which the app has dropped by then`() {
        stage()
        settle {
            code = "syntheticSyntheticCode1"
            open(Screen.SharedLink, 1)
        }
        assertEquals("syntheticSyntheticCode1", codeDrawn)
        codeDrawn = null

        after(100) {
            code = null
            open(Screen.Map, 0)
        }

        drawn("screen-SharedLink").assertExists()
        assertEquals("syntheticSyntheticCode1", codeDrawn)
        finish()
        drawn("screen-SharedLink").assertDoesNotExist()
    }
}
