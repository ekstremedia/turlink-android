package no.turlink.app.recording

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.FakeBrowseApi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** A `401` to a request of the graph's own is a refused login like the upload's (D14, D15), and only for the token still current. */
@OptIn(ExperimentalCoroutinesApi::class)
class RefusedTokenTest {
    private val account = Owners.account(1)
    private var login: Login? = Login("tok-a1", account)
    private val server = FakeServer()
    private var saveReply: () -> Reply = { Reply(200) }
    private val stores = MemoryStores()
    private val graph =
        RecordingGraph(
            walks = stores.walks,
            browse = FakeBrowseApi(),
            queue = stores.queue,
            originals = stores.originals,
            settings = MemorySettingsStore(),
            login = { login },
            api = server,
            clock = TestClock(),
            io = Dispatchers.Unconfined,
            saveMapChoices = { _, _ -> saveReply() },
        )

    private fun TestScope.listen(): Pair<MutableList<SyncEvent>, () -> Unit> {
        val heard = mutableListOf<SyncEvent>()
        val listening = launch(UnconfinedTestDispatcher(testScheduler)) { RecordingGraph.syncEvents.collect { heard += it } }
        return heard to { listening.cancel() }
    }

    @Test
    fun `the library's requests are heard`() =
        runTest {
            val (heard, stop) = listen()
            server.fail("list", Reply(401))
            graph.library.refreshTrips(account)
            assertEquals(listOf<SyncEvent>(SyncEvent.SignInNeeded(account)), heard)
            stop()
        }

    @Test
    fun `a map choice that could not be sent for the token's sake is heard, a deleted account as such`() =
        runTest {
            val (heard, stop) = listen()
            saveReply = { Reply(401, JSONObject().put("message", "api.error.account_deleted")) }
            graph.mapChoices.chose(account, mapOf("style" to "outdoors"))
            graph.mapChoices.flush()
            assertEquals(listOf<SyncEvent>(SyncEvent.AccountDeleted(account)), heard)
            stop()
        }

    @Test
    fun `a token the login has moved past says nothing about the new one`() =
        runTest {
            val (heard, stop) = listen()
            saveReply = {
                login = Login("tok-b", Owners.account(2))
                Reply(401)
            }
            graph.mapChoices.chose(account, mapOf("style" to "outdoors"))
            graph.mapChoices.flush()
            assertEquals(emptyList<SyncEvent>(), heard)
            stop()
        }
}
