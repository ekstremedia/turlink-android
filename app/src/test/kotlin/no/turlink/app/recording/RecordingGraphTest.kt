package no.turlink.app.recording

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.UploadVerdicts
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.LivePut
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.ShareResult
import no.turlink.app.sync.SyncEvent
import no.turlink.app.sync.TripApi
import no.turlink.app.sync.Uploader
import no.turlink.app.sync.forwardVerdicts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wiring (`RecordingGraph`): a recorder whose scope ended, the upload's events on their way to the account, and the Discard of
 * the walk being recorded, in the order the web does it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingGraphTest {
    private class Rig(
        val server: FakeServer = FakeServer(),
        api: TripApi = server,
    ) {
        val stores = MemoryStores()
        val clock = TestClock(TestClock.START + 600_000)
        val feed = FakeFeed()
        var login: Login? = Login("tok-a1", "a1")
        val graph =
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { login },
                api = api,
                liveOwner = server,
                clock = clock,
                elapsed = { clock.now() },
                io = Dispatchers.Unconfined,
            )

        /** A walk of [points] fixes recorded by a recorder of the graph, which runs in [scope]. */
        suspend fun recording(
            scope: CoroutineScope,
            points: Int = 2,
        ): Recorder {
            val recorder = graph.newRecorder(feed, scope)
            recorder.start()
            repeat(points) { n ->
                feed.deliver(fixAt(n * 10L, metresNorth = n * 50.0))
                recorder.idle()
            }
            return recorder
        }
    }

    private fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (key, value) -> put(key, value) } }

    private fun TestScope.endingScope() = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

    // A recorder whose scope has ended -------------------------------------------------------------------------------------

    @Test
    fun `the graph lets go of a recorder when its scope ends`() =
        runTest {
            val rig = Rig()
            val scope = endingScope()
            val recorder = rig.recording(scope)
            assertTrue(rig.graph.recorder === recorder)
            scope.cancel()
            runCurrent()
            assertNull(rig.graph.recorder)
        }

    @Test
    fun `a deleted account does not wait for a recorder that is gone, and nothing is held for ever`() =
        runTest {
            val rig = Rig()
            val scope = endingScope()
            val dead = rig.recording(scope)
            val uuid =
                dead.state.value.walk!!
                    .uuid
            scope.cancel()
            runCurrent()
            // The race the field's clearing does not cover: the dead recorder is still the graph's when the upload asks.
            rig.graph.recorder = dead
            rig.server.fail("put", Reply(401, json("message" to Uploader.ACCOUNT_DELETED)))
            // A walk being recorded is sent about every 15 seconds.
            rig.clock.advance(60_000)

            withTimeout(5_000) { rig.graph.uploader.tick() }

            // The data went, and the lock is free again: another round and a library change both run.
            assertNull(rig.stores.walks.walk(uuid))
            withTimeout(5_000) { rig.graph.uploader.tick() }
            withTimeout(5_000) { rig.graph.library.saveZone(zoneAt(0.0).copy(id = 0)) }
            // The dead recorder was let go of when the upload found it out.
            assertNull(rig.graph.recorder)
        }

    @Test
    fun `a zone saved after the recorder's scope ended still cuts what is queued`() =
        runTest {
            val rig = Rig()
            val scope = endingScope()
            val dead = rig.recording(scope, points = 3)
            val uuid =
                dead.state.value.walk!!
                    .uuid
            scope.cancel()
            runCurrent()
            rig.graph.recorder = dead

            // Waits for the recorder to have written its last fix: there is none to wait for.
            withTimeout(5_000) { rig.graph.library.saveZone(zoneAt(0.0).copy(id = 0)) }

            assertEquals(0, rig.stores.queue.length(uuid))
        }

    // The upload's verdicts on the login ----------------------------------------------------------------------------------

    private class Verdicts : UploadVerdicts {
        val refused = mutableListOf<Owner>()
        val deleted = mutableListOf<Owner>()

        override fun uploadRefused(owner: Owner) {
            refused += owner
        }

        override fun uploadSawAccountDeleted(owner: Owner) {
            deleted += owner
        }
    }

    @Test
    fun `a refused token and a deleted account reach the account's view model through the graph's events`() =
        runTest {
            val rig = Rig()
            val verdicts = Verdicts()
            backgroundScope.launch(Dispatchers.Unconfined) { forwardVerdicts(RecordingGraph.syncEvents, verdicts) }
            val seen = mutableListOf<SyncEvent>()
            backgroundScope.launch(Dispatchers.Unconfined) { RecordingGraph.syncEvents.collect { seen += it } }

            rig.stores.walks.putWalk(Walk("w1", "a1", TestClock.START, running = false, endedAtMs = TestClock.START + 1, nextN = 1))
            rig.stores.queue.append("w1", QueueEntry(0, fixAt(0, metresNorth = 100.0)))
            rig.server.fail("put", Reply(401, json("message" to "api.error.unauthenticated")))
            rig.graph.uploader.tick()
            assertEquals(listOf("a1"), verdicts.refused)
            assertEquals(emptyList<Owner>(), verdicts.deleted)

            rig.login = Login("tok-new", "a1")
            rig.server.fail("put", Reply(401, json("message" to Uploader.ACCOUNT_DELETED)))
            rig.graph.uploader.tick()
            assertEquals(listOf("a1"), verdicts.deleted)
            assertEquals(listOf<SyncEvent>(SyncEvent.SignInNeeded("a1"), SyncEvent.AccountDeleted("a1")), seen)
        }

    @Test
    fun `the events of the other kinds are notes for the screens and are not verdicts on the login`() =
        runTest {
            val verdicts = Verdicts()
            val events = kotlinx.coroutines.flow.flowOf(SyncEvent.KeptAsNew("a", "b"), SyncEvent.Failed("x"), SyncEvent.Gone("y"))
            forwardVerdicts(events, verdicts)
            assertEquals(emptyList<Owner>(), verdicts.refused + verdicts.deleted)
        }

    // Discard of the walk being recorded ------------------------------------------------------------------------------------

    @Test
    fun `discarding the walk being recorded deletes it and writes down the delete for the server in one step`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.stores.walks.updateWalk(uuid) { it.copy(putSent = true) }

            assertTrue(rig.graph.discardRecording())

            assertNull(rig.stores.walks.walk(uuid))
            assertEquals(0, rig.stores.queue.length(uuid))
            assertEquals(emptyList<Original>(), rig.stores.originals.originals("a1", uuid))
            assertEquals(listOf(uuid), rig.stores.walks.pendingDiscards("a1"))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            // The server hears of it in the next round.
            rig.graph.uploader.tick()
            assertEquals(listOf(uuid), rig.server.callsOf("deleteTrip").map { it.uuid })
            assertEquals(emptyList<String>(), rig.stores.walks.pendingDiscards("a1"))
        }

    @Test
    fun `a walk the server never heard of leaves no delete behind, and a guest's none either`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            assertTrue(rig.graph.discardRecording())
            assertEquals(emptyList<String>(), rig.stores.walks.pendingDiscards("a1"))
            assertNull(rig.stores.walks.walk(uuid))

            rig.login = null
            val guest = rig.recording(backgroundScope)
            val guestUuid =
                guest.state.value.walk!!
                    .uuid
            rig.stores.walks.updateWalk(guestUuid) { it.copy(putSent = true) }
            assertTrue(rig.graph.discardRecording())
            assertEquals(emptyList<String>(), rig.stores.walks.pendingDiscards(Owners.GUEST))
            // And nothing to discard is not a discard.
            assertFalse(rig.graph.discardRecording())
        }

    @Test
    fun `discarding a walk that is shared stops the sharing before the walk goes, also when the Stop gets no answer`() =
        runTest {
            for (lost in listOf(false, true)) {
                val rig = Rig()
                rig.server.now = { rig.clock.now() }
                val recorder = rig.recording(backgroundScope)
                val uuid =
                    recorder.state.value.walk!!
                        .uuid
                rig.graph.uploader.flush()
                assertEquals(ShareResult.SHARED, rig.graph.sharing.share(uuid, listOf(7), all = false))
                if (lost) rig.server.fail("liveStop", Reply(0))

                assertTrue(rig.graph.discardRecording())

                assertEquals(listOf(uuid), rig.server.callsOf("liveStop").map { it.uuid })
                assertNull(rig.stores.walks.walk(uuid))
                // A Stop that did not get through is covered by the trip's delete, which the next round sends.
                rig.graph.uploader.tick()
                assertEquals(listOf(uuid), rig.server.callsOf("deleteTrip").map { it.uuid })
            }
        }

    @Test
    fun `signing out stops a live sharing while the token still holds, and then sends what is queued`() =
        runTest {
            val rig = Rig()
            rig.server.now = { rig.clock.now() }
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.graph.uploader.flush()
            assertEquals(ShareResult.SHARED, rig.graph.sharing.share(uuid, listOf(7), all = false))
            val before = rig.server.calls.size

            AccountViewModel.sendBeforeSignOut(rig.graph)

            assertEquals(listOf(uuid), rig.server.callsOf("liveStop").map { it.uuid })
            assertTrue(
                rig.server.calls
                    .drop(before)
                    .any { it.op == "liveStop" },
            )
            assertNull(
                rig.stores.walks
                    .walk(uuid)!!
                    .live!!
                    .share,
            )
        }

    @Test
    fun `a PUT in flight when Discard is pressed is waited for, so that the trip it made is deleted on the server`() =
        runTest {
            val server = FakeServer()
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow =
                object : TripApi by server {
                    override suspend fun put(
                        token: String,
                        uuid: String,
                        startedAtMs: Long,
                        utcOffsetS: Int,
                        live: LivePut?,
                        fenceUpload: Boolean,
                    ): Reply {
                        reached.complete(Unit)
                        release.await()
                        return server.put(token, uuid, startedAtMs, utcOffsetS, live, fenceUpload)
                    }
                }
            val rig = Rig(server, slow)
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            // The round begins: the PUT is on its way and the walk's record does not say so yet.
            rig.clock.advance(60_000)
            val round = backgroundScope.launch(Dispatchers.Default) { rig.graph.uploader.tick() }
            reached.await()
            // The upload writes "the server may hold it" before the request goes (a lost reply must still be deleted on the server).
            assertTrue(
                rig.stores.walks
                    .walk(uuid)!!
                    .putSent,
            )

            val discard = backgroundScope.async(Dispatchers.Default) { rig.graph.discardRecording() }
            // It waits for the round: nothing is decided on a record the round is about to change.
            kotlinx.coroutines.withContext(Dispatchers.Default) { kotlinx.coroutines.delay(100) }
            assertFalse(discard.isCompleted)
            assertNotNull(rig.stores.walks.walk(uuid))

            release.complete(Unit)
            round.join()
            assertTrue(discard.await())

            // Decided on what the round did: the server has the trip, so the delete is written down, and sent.
            assertEquals(listOf(uuid), rig.stores.walks.pendingDiscards("a1"))
            rig.graph.uploader.tick()
            assertEquals(listOf(uuid), server.callsOf("deleteTrip").map { it.uuid })
            assertFalse(server.trips.containsKey(uuid))
        }

    @Test
    fun `without a walk being recorded Discard does nothing`() =
        runTest {
            val rig = Rig()
            assertFalse(rig.graph.discardRecording())
        }
}
