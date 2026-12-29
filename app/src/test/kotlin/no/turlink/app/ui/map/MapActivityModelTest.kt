package no.turlink.app.ui.map

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.social.ActivityItem
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.Wire
import no.turlink.app.sync.Connection
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.FakeBrowseApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Recent activity on the map's model (D73): what of the app drops it, and that nothing is asked then. With made-up people. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class MapActivityModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val api = FakeSocialApi()
    private val account = Owners.account(MARI.id)
    private var login: Login? = Login("tok", account)
    private lateinit var model: MapScreenModel

    private val items get() = model.activity.state.value.items
    private val asked get() = api.calls.count { it.startsWith("activity") }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                browse = FakeBrowseApi(),
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { login },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                social = api,
                connection = flowOf(Connection(online = true, metered = false)),
            ),
        )
        api.activityReply = { Reply(200, Wire.activityBody(Wire.activityItem(2), Wire.activityItem(1))) }
        model = MapScreenModel(app)
    }

    @After
    fun tearDown() {
        runBlocking { model.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        RecordingGraph.current()?.recorder?.let(RecordingHost::detach)
        RecordingGraph.install(null)
        Dispatchers.resetMain()
    }

    private fun <T : Any> eventually(block: () -> T?): T {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(10)
        }
        error("did not happen")
    }

    private fun idle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** The friends screen is in front for a signed-in person, and the list has been read. */
    private fun shown() {
        model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = true)
        model.activity.use(true)
        eventually { items.takeIf { it.isNotEmpty() } }
    }

    /** A read that is on its way when [drop] happens: nothing of it is listed, and nothing more is asked. */
    private fun droppedBy(drop: () -> Unit) {
        shown()
        api.holdActivity = CompletableDeferred()
        val before = asked
        model.activity.reload()
        eventually { asked.takeIf { it > before } }
        drop()
        assertEquals(emptyList<ActivityItem>(), items)
        api.holdActivity?.complete(Unit)
        model.activity.reload()
        model.activity.retry()
        idle()
        assertEquals("a late answer brings nothing back", emptyList<ActivityItem>(), items)
        assertEquals("and nothing is asked for nobody", before + 1, asked)
    }

    @Test
    fun `a log out drops the activity`() =
        droppedBy {
            login = null
            model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        }

    @Test
    fun `a deleted account drops the activity`() =
        droppedBy {
            login = null
            model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.AccountDeleted), mapCovered = true)
        }

    @Test
    fun `Remove everything drops the activity at once`() =
        droppedBy {
            model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        }

    @Test
    fun `another account drops the activity`() =
        droppedBy {
            login = null
            model.setOwner(Owners.account(MARI.id + 1))
        }

    @Test
    fun `a 401 drops the activity and goes where every refused login goes`() {
        val heard = mutableListOf<SyncEvent>()
        val listening = model.viewModelScope.launch { RecordingGraph.syncEvents.collect { heard += it } }
        shown()
        api.activityReply = { Reply(401) }
        model.activity.reload()
        assertNotNull(eventually { heard.firstOrNull { it is SyncEvent.SignInNeeded } })
        assertEquals(emptyList<ActivityItem>(), items)
        listening.cancel()
    }
}
