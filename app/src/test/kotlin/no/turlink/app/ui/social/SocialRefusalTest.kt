package no.turlink.app.ui.social

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.Outcome
import no.turlink.app.social.ShareDefaults
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.FakeBrowseApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A `401` on the friends screen is a refused login like any other (D14, D15): it reaches the one writer of the login. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SocialRefusalTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val api = FakeSocialApi()
    private val account = Owners.account(1)
    private val target = SocialViewModel.ShareTarget("trip-1", "Test", account)
    private var login: Login? = Login("tok-a1", account)

    @Before
    fun setUp() {
        val stores = MemoryStores()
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
            ),
        )
    }

    @After
    fun tearDown() {
        RecordingGraph.install(null)
    }

    @Test
    fun `a refused press is heard where every 401 is, and only for the token still current`() =
        runTest {
            val heard = mutableListOf<SyncEvent>()
            val listening = launch(UnconfinedTestDispatcher(testScheduler)) { RecordingGraph.syncEvents.collect { heard += it } }
            val model = SocialViewModel(app)
            api.askReply = { Reply(401) }
            assertEquals(Outcome.SIGNED_OUT, model.friends.ask("kari"))
            assertEquals(listOf<SyncEvent>(SyncEvent.SignInNeeded(account)), heard)

            heard.clear()
            // The login changed while the request was out: the old token's refusal says nothing about the new one.
            api.askReply = {
                login = Login("tok-b", Owners.account(2))
                Reply(401)
            }
            model.friends.ask("kari")
            assertEquals(emptyList<SyncEvent>(), heard)
            listening.cancel()
        }

    @Test
    fun `a sheet does not use a new owner's login while the previous screen is going away`() =
        runTest {
            val model = SocialViewModel(app)
            val sheet = model.shares(target)
            login = Login("tok-b", Owners.account(2))
            assertNull(sheet.make(ShareDefaults(200, false, 30)))
            assertEquals(0, api.made.size)
        }

    @Test
    fun `the share sheet and the flyover's code are heard the same way`() =
        runTest {
            val heard = mutableListOf<SyncEvent>()
            val listening = launch(UnconfinedTestDispatcher(testScheduler)) { RecordingGraph.syncEvents.collect { heard += it } }
            val model = SocialViewModel(app)
            val signIn = listOf<SyncEvent>(SyncEvent.SignInNeeded(account))

            // Reading the sheet: the three requests are said once.
            api.sharesReply = { Reply(401) }
            api.meReply = { Reply(401) }
            model.shares(target).load()
            assertEquals(signIn, heard)

            heard.clear()
            api.makeReply = { Reply(401) }
            model.shares(target).make(ShareDefaults(200, false, 30))
            assertEquals(signIn, heard)

            heard.clear()
            api.viewReply = { Reply(401) }
            assertNull(model.viewCode("trip-1"))
            assertEquals(signIn, heard)

            // A sheet closed while its request was out still says it: the login is refused all the same.
            heard.clear()
            api.makeReply = {
                model.forget(target)
                Reply(401)
            }
            model.shares(target).make(ShareDefaults(200, false, 30))
            assertEquals(signIn, heard)
            listening.cancel()
        }
}
