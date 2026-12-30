package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import no.turlink.app.links.ViewLink
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.SensorKey
import no.turlink.app.recording.TestClock
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.sharedTripBody
import no.turlink.app.ui.Behind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The map's permission questions when another screen comes over the map (R43) between a question and its answer: nothing more is
 * asked and no walk starts until the map is in front again. The system's side is a registry that only notes what was asked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class PermissionFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var model: MapScreenModel
    private lateinit var flow: PermissionFlow
    private var behind by mutableStateOf(false)
    private var walkAsk by mutableStateOf(false)
    private var built by mutableStateOf(true)
    private var sensors by mutableStateOf(emptySet<SensorKey>())
    private val restore by lazy { StateRestorationTester(compose) }

    private val browse = FakeBrowseApi()

    /** How many routes were written as the one being followed. */
    private var written = 0

    /** What was asked of the system: the request's number and the permissions. */
    private val asked = mutableListOf<Pair<Int, List<String>>>()

    private val registry =
        object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                asked += requestCode to (input as Array<*>).map { it.toString() }
            }
        }

    private val owner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = registry
        }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        val stores = MemoryStores()
        val kept = MemoryTripsCache()
        RecordingGraph.install(
            RecordingGraph(
                browse = browse,
                tripsCache =
                    object : TripsCache by kept {
                        override suspend fun follow(
                            owner: Owner,
                            route: CachedRoute,
                        ) {
                            written++
                            kept.follow(owner, route)
                        }
                    },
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
        restore.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                if (built) Behind(behind) { flow = rememberPermissionFlow(model, sensors, walkAsk) }
            }
        }
    }

    /** The activity is made anew, with what it had saved. */
    private fun recreate() {
        restore.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
    }

    /** A map built anew with a walk already pressed and nothing answered yet, as after "Remove everything" and a link. */
    private fun buildWithWalkPressed() {
        on { built = false }
        asked.clear()
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
            built = true
        }
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        RecordingGraph.install(null)
    }

    private fun on(change: () -> Unit) {
        compose.runOnUiThread(change)
        compose.waitForIdle()
    }

    /** The person's answer to the newest question, when it asked for the location: given, or refused. */
    private fun answerLocation(granted: Boolean) {
        val (code, permissions) = asked.last()
        if (granted) shadowOf(app).grantPermissions(*permissions.toTypedArray())
        on { registry.dispatchResult(code, permissions.associateWith { granted }) }
    }

    /** The zone offer is the first thing a Record does on a device that has never recorded: here it stands for the walk starting. */
    private fun recordWentOn(): Boolean {
        repeat(10) {
            compose.waitForIdle()
            shadowOf(app.mainLooper).idle()
            if (model.ui.value.zoneOffer) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test
    fun `a location given behind a screen asks nothing more and records nothing until the map is in front`() {
        on { flow.press(AfterPermission.RECORD) }
        val before = asked.size

        on { behind = true }
        answerLocation(granted = true)

        assertEquals("no question over another screen", before, asked.size)
        assertFalse(recordWentOn())

        on { behind = false }

        assertEquals(before + 1, asked.size)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in asked.last().second)

        on { behind = true }
        on { registry.dispatchResult(asked.last().first, mapOf(Manifest.permission.POST_NOTIFICATIONS to true)) }

        assertFalse("no walk from behind a screen", recordWentOn())

        on { behind = false }

        assertTrue(recordWentOn())
    }

    @Test
    fun `a walk of a shared trip answered behind a screen is gone on with once`() {
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }
        val before = asked.size

        on { behind = true }
        answerLocation(granted = true)
        on { behind = false }

        assertEquals("one question for the notifications, not two", before + 1, asked.size)
    }

    /**
     * A first start from a link: the start's own question, or Record's, is answered while the link's screen covers the map, and then
     * "Walk the same trip" is pressed there, which brings the map in front with both waiting.
     */
    private fun walkPressedWithAnAnswerWaiting(granted: Boolean) {
        on { behind = true }
        answerLocation(granted)
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }
        on { behind = false }
    }

    private fun answerNotifications() =
        on { registry.dispatchResult(asked.last().first, mapOf(Manifest.permission.POST_NOTIFICATIONS to true)) }

    @Test
    fun `a walk pressed while the start's question waited is gone on with after it`() {
        val before = asked.size

        walkPressedWithAnAnswerWaiting(granted = true)

        assertEquals("the walk asks for the notifications", before + 1, asked.size)
        answerNotifications()
        assertFalse("the shared trip is being followed", model.ui.value.walkAsk)
        assertEquals(before + 1, asked.size)
    }

    @Test
    fun `a walk pressed while a refusal of the start's question waited is asked for like a press`() {
        walkPressedWithAnAnswerWaiting(granted = false)

        assertNotNull("the person is told what the walk needs", model.ui.value.permission)
    }

    @Test
    fun `a walk pressed while Record's answer waited follows once Record has gone on`() {
        on { flow.press(AfterPermission.RECORD) }
        val before = asked.size

        walkPressedWithAnAnswerWaiting(granted = true)

        assertEquals("Record asks for the notifications, and nothing else is asked meanwhile", before + 1, asked.size)
        assertTrue("the walk waits for Record", model.ui.value.walkAsk)
        // The map entered again with Record's second question still out, as after a rotation.
        on { behind = true }
        on { behind = false }
        assertEquals("no second question beside the one that is out", before + 1, asked.size)
        answerNotifications()
        assertTrue(recordWentOn())
        assertFalse("and the shared trip is followed", model.ui.value.walkAsk)
        assertEquals(before + 1, asked.size)
    }

    @Test
    fun `a walk pressed while a refusal of Record's question waited is still asked for`() {
        on { flow.press(AfterPermission.RECORD) }

        walkPressedWithAnAnswerWaiting(granted = false)
        assertNotNull(model.ui.value.permission)

        // Allowed in the system's settings, then "Allow" on the pane: it goes on with the walk, the last thing pressed.
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        on { flow.again(false) }
        answerNotifications()

        assertFalse("the shared trip is being followed", model.ui.value.walkAsk)
        assertFalse(recordWentOn())
    }

    @Test
    fun `a map built with a walk already pressed asks for the location once, and the walk follows`() {
        buildWithWalkPressed()

        assertEquals("one question for the location, the walk's", 1, asked.size)
        answerLocation(granted = true)
        assertEquals("then the one for the notifications", 2, asked.size)
        answerNotifications()
        assertFalse("the shared trip is being followed", model.ui.value.walkAsk)
        assertEquals(2, asked.size)
    }

    @Test
    fun `the walk's own location question is not asked again beside itself when the activity is made anew`() {
        buildWithWalkPressed()
        val before = asked.size

        recreate()

        assertEquals(before, asked.size)
        answerLocation(granted = true)
        answerNotifications()
        assertFalse(model.ui.value.walkAsk)
        assertEquals(before + 1, asked.size)
    }

    @Test
    fun `the walk's own notification question is not asked again beside itself when the activity is made anew`() {
        answerLocation(granted = true)
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }
        val before = asked.size

        recreate()

        assertEquals(before, asked.size)
        answerNotifications()
        assertFalse(model.ui.value.walkAsk)
        assertEquals(before, asked.size)
    }

    @Test
    fun `the start's question is not asked again beside itself when the activity is made anew`() {
        recreate()

        assertEquals(1, asked.size)
    }

    /** The person allows the newest question, whatever it asks. */
    private fun allow() {
        val (code, permissions) = asked.last()
        shadowOf(app).grantPermissions(*permissions.toTypedArray())
        on { registry.dispatchResult(code, permissions.associateWith { true }) }
    }

    /** The location is given at the first start and the step sensor is on: what is left to ask is the extras. */
    private fun locatedAndCountingSteps() {
        on { sensors = setOf(SensorKey.STEPS) }
        allow()
        asked.clear()
    }

    private val questions get() = asked.map { it.second }

    /** Gives what goes by a storage thread time to come to [done]; whether it did. */
    private fun within(done: () -> Boolean): Boolean {
        repeat(25) {
            compose.waitForIdle()
            shadowOf(app.mainLooper).idle()
            if (done()) return true
            Thread.sleep(20)
        }
        return false
    }

    /** A link's `walk=` that the person has said Follow to, and the map waits to go on with. */
    private fun linkWalk() {
        browse.sharedReply = { Reply(200, sharedTripBody("u1", access = "link")) }
        // A code of a real one's shape: any other is never asked of the server.
        on { model.openLink(ViewLink(walk = "ExampleCode0000000000x")) }
        assertTrue(within { model.ui.value.linkAsk != null })
        on { model.followLinkWalk() }
    }

    /** The location was refused once, and the system will still ask: the app's own pane says why first. */
    private fun refusedOnce() {
        answerLocation(granted = false)
        on { model.setPermission(null) }
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION, true)
        asked.clear()
    }

    @Test
    fun `Follow on a link's question goes straight to the system's location question, also after a refusal`() {
        refusedOnce()
        linkWalk()

        on { walkAsk = true }

        assertEquals(1, asked.size)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in asked.single().second)
        assertEquals("no pane that asks the same first", null, model.ui.value.permission)
    }

    @Test
    fun `the person's own Walk the same trip says why first, as any Follow does`() {
        refusedOnce()

        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }

        assertEquals(emptyList<Pair<Int, List<String>>>(), asked)
        assertEquals(PermissionNote.EXPLAIN, model.ui.value.permission)
    }

    @Test
    fun `closing the permission pane ends the person's own walk, which nothing starts later`() {
        refusedOnce()
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }

        on { model.closePermission() }

        assertFalse(model.ui.value.walkAsk)
        // The location given later, in the phone's settings, and the map in front again: the walk is not taken up.
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        on { behind = true }
        on { behind = false }
        assertFalse(within { written > 0 || browse.sharedCodesAsked.isNotEmpty() })
    }

    @Test
    fun `the person's Follow of a trip or a route takes the place of their own walk that waits`() {
        refusedOnce()
        for (chosen in listOf(AfterPermission.FOLLOW, AfterPermission.FOLLOW_ROUTE)) {
            on { model.askWalkShared("syntheticSyntheticCode1") }

            on { flow.press(chosen) }

            assertFalse("$chosen", model.ui.value.walkAsk)
        }
    }

    @Test
    fun `the person's Follow of a trip or a route drops a link's walk that waits for the permission`() {
        for (chosen in listOf(AfterPermission.FOLLOW, AfterPermission.FOLLOW_ROUTE)) {
            linkWalk()

            on { flow.press(chosen) }

            assertFalse("$chosen", model.ui.value.walkAsk)
        }
    }

    @Test
    fun `the person's Follow drops a link's walk that is being read, which then follows nothing`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        on { model.setOwner(Owners.GUEST) }
        for (chosen in listOf(AfterPermission.FOLLOW, AfterPermission.FOLLOW_ROUTE)) {
            // The read for the question's name goes through; the one that follows is held.
            browse.holdSharedRead = null
            linkWalk()
            val held = CompletableDeferred<Unit>()
            browse.holdSharedRead = held
            val asked = browse.sharedCodesAsked.size
            on { model.followShared() }
            assertTrue("$chosen: the code is being read", within { browse.sharedCodesAsked.size > asked })

            on { flow.press(chosen) }
            on { held.complete(Unit) }

            assertFalse("$chosen", within { written > 0 })
        }
    }

    @Test
    fun `Record or Locate taking over the permission flow drops a link's walk, and leaves the person's own`() {
        for (chosen in listOf(AfterPermission.RECORD, AfterPermission.LOCATE)) {
            linkWalk()

            on { flow.press(chosen) }

            assertFalse("$chosen", model.ui.value.walkAsk)
        }

        on { model.askWalkShared("syntheticSyntheticCode1") }
        on { flow.press(AfterPermission.LOCATE) }
        assertTrue(model.ui.value.walkAsk)
    }

    /** As [refusedOnce], with the app not yet noted as having asked: the next press is the system's own question. */
    private fun neverAsked() {
        answerLocation(granted = false)
        app
            .getSharedPreferences("map_ui", Context.MODE_PRIVATE)
            .edit()
            .remove("asked_location")
            .commit()
        on { model.setPermission(null) }
        asked.clear()
    }

    /** The system will say why before it asks again, as after one refusal. */
    private fun willExplain() =
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION, true)

    /** The press's own system question, refused: the pane is up. */
    private fun pressAndRefuse(what: AfterPermission) {
        neverAsked()
        willExplain()
        on { flow.press(what) }
        answerLocation(granted = false)
        assertEquals(PermissionNote.EXPLAIN, model.ui.value.permission)
        asked.clear()
    }

    private val locationQuestion =
        listOf(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))

    @Test
    fun `Allow after a refused Locate asks the system and then locates, and records nothing`() {
        pressAndRefuse(AfterPermission.LOCATE)

        on { flow.again(false) }

        assertEquals(locationQuestion, questions)
        allow()
        assertTrue(model.ui.value.locate != LocateMode.OFF)
        assertFalse(recordWentOn())
    }

    @Test
    fun `a location given in the system's settings after a refused Locate is for Locate, not for Record`() {
        pressAndRefuse(AfterPermission.LOCATE)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        on { flow.again(false) }

        assertFalse(recordWentOn())
        assertTrue(model.ui.value.locate != LocateMode.OFF)
        assertEquals(null, model.ui.value.permission)
    }

    /** The start's question was refused, and Android asks no more. */
    private fun blocked() {
        answerLocation(granted = false)
        on { model.setPermission(null) }
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION, false)
        asked.clear()
    }

    /** The pane that sends the person to the phone's settings is up. */
    private fun pressWhenBlocked(what: AfterPermission) {
        blocked()
        on { flow.press(what) }
        assertEquals(PermissionNote.SETTINGS, model.ui.value.permission)
        assertFalse(flow.granted)
        asked.clear()
    }

    /** The phone's settings lie over the app, the location is given there, and the person comes back. */
    private fun allowInSettings() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    @Test
    fun `a location given in the phone's settings is seen on the way back, and the pane goes`() {
        pressWhenBlocked(AfterPermission.LOCATE)

        allowInSettings()

        assertTrue("the position may be read", flow.granted)
        assertEquals(null, model.ui.value.permission)
        assertEquals("nothing is asked", emptyList<List<String>>(), questions)
    }

    @Test
    fun `nothing is recorded by coming back from the phone's settings`() {
        pressWhenBlocked(AfterPermission.RECORD)

        allowInSettings()

        assertTrue(flow.granted)
        assertEquals(null, model.ui.value.permission)
        assertFalse(recordWentOn())
        on { flow.again(false) }
        assertFalse("nor later", recordWentOn())
    }

    @Test
    fun `a shared trip whose walk waited for the phone's settings is gone on with`() {
        blocked()
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }
        assertEquals(PermissionNote.SETTINGS, model.ui.value.permission)
        asked.clear()

        allowInSettings()

        assertEquals(null, model.ui.value.permission)
        assertEquals(listOf(listOf(Manifest.permission.POST_NOTIFICATIONS)), questions)
    }

    @Test
    fun `the pane stays when the location was not given in the phone's settings`() {
        pressWhenBlocked(AfterPermission.LOCATE)

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()

        assertFalse(flow.granted)
        assertEquals(PermissionNote.SETTINGS, model.ui.value.permission)
    }

    @Test
    fun `Allow after a refused Follow goes on following, and records nothing`() {
        on { sensors = setOf(SensorKey.STEPS) }
        pressAndRefuse(AfterPermission.FOLLOW_ROUTE)

        on { flow.again(false) }
        allow()

        // A Follow's own question, not Record's, which asks for the step counter too.
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), questions.last())
        allow()
        assertFalse(recordWentOn())
    }

    @Test
    fun `Allow after a refused Follow of a reviewed trip goes on as a Follow`() {
        on { sensors = setOf(SensorKey.STEPS) }
        pressAndRefuse(AfterPermission.FOLLOW)

        on { flow.again(false) }
        allow()

        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), questions.last())
        allow()
        assertFalse(recordWentOn())
    }

    @Test
    fun `Allow after a link's Follow was refused asks for the location alone and starts nothing`() {
        neverAsked()
        willExplain()
        linkWalk()
        on { walkAsk = true }
        answerLocation(granted = false)
        on { walkAsk = false }
        assertEquals(PermissionNote.EXPLAIN, model.ui.value.permission)
        asked.clear()

        on { flow.again(false) }

        assertEquals(locationQuestion, questions)
        allow()
        assertEquals("nothing more is asked", locationQuestion, questions)
        assertFalse(recordWentOn())
        assertEquals("the refusal forgot the walk's code", 0, written)
        assertEquals(null, model.ui.value.permission)
    }

    @Test
    fun `Allow on the pane that explains asks the system for a walk that waits, which is then followed`() {
        refusedOnce()
        on {
            model.askWalkShared("syntheticSyntheticCode1")
            walkAsk = true
        }
        assertEquals(PermissionNote.EXPLAIN, model.ui.value.permission)

        on { flow.again(false) }

        assertEquals("the question, not the pane once more", locationQuestion, questions)
        allow()
        allow()
        assertFalse("the shared trip is being followed", model.ui.value.walkAsk)
        assertFalse(recordWentOn())
    }

    @Test
    fun `Allow on the pane of a walk to take up again asks the system, also after that question is refused`() {
        refusedOnce()

        on { flow.again(true) }
        assertEquals(locationQuestion, questions)
        answerLocation(granted = false)
        asked.clear()

        on { flow.again(false) }

        assertEquals(locationQuestion, questions)
        allow()
        assertFalse(recordWentOn())
    }

    @Test
    fun `no kind of Follow asks for the step counter`() {
        locatedAndCountingSteps()

        // Following records nothing and counts no steps. None of the questions is answered, so each asks anew.
        on { flow.press(AfterPermission.FOLLOW) }
        on { flow.press(AfterPermission.FOLLOW_ROUTE) }
        on { flow.press(AfterPermission.FOLLOW_SHARED) }

        assertEquals(List(3) { listOf(Manifest.permission.POST_NOTIFICATIONS) }, questions)
    }

    @Test
    fun `the first Record after a Follow asks for the step counter alone, once`() {
        locatedAndCountingSteps()
        on { flow.press(AfterPermission.FOLLOW_ROUTE) }
        allow()
        asked.clear()

        on { flow.press(AfterPermission.RECORD) }
        assertEquals(listOf(listOf(Manifest.permission.ACTIVITY_RECOGNITION)), questions)

        allow()
        asked.clear()
        on { flow.press(AfterPermission.RECORD) }
        assertEquals(emptyList<List<String>>(), questions)
    }

    @Test
    fun `an install that was asked for the extras before is not asked again`() {
        app
            .getSharedPreferences("map_ui", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("asked_extras", true)
            .commit()
        locatedAndCountingSteps()

        on { flow.press(AfterPermission.RECORD) }
        on { flow.press(AfterPermission.FOLLOW) }

        assertEquals(emptyList<List<String>>(), questions)
    }

    @Test
    fun `a refusal behind a screen is not asked about again when the map comes back`() {
        assertEquals("the question of the first start", 1, asked.size)

        on { behind = true }
        answerLocation(granted = false)
        on { behind = false }

        assertEquals(1, asked.size)
    }
}
