package no.turlink.app.recording

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import no.turlink.app.sync.loginOf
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
        disk: MemoryStores = MemoryStores(),
        owed: OwedStore = MemoryOwed(),
    ) {
        val stores = disk
        val clock = TestClock(TestClock.START + 600_000)
        val feed = FakeFeed()
        var login: Login? = Login("tok-a1", "a1")
        var ended: Owner? = null
        val graph =
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = loginOf({ login }, { ended }),
                api = api,
                liveOwner = server,
                clock = clock,
                elapsed = { clock.now() },
                io = Dispatchers.Unconfined,
                owedStore = owed,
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
    fun `a Discard that cannot be written says so and keeps the walk paused, and nothing is owed the server`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.stores.walks.updateWalk(uuid) { it.copy(putSent = true) }
            rig.stores.failing = true

            assertTrue("the failure was not told", runCatching { rig.graph.discardRecording() }.isFailure)

            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            rig.stores.failing = false
            assertEquals(emptyList<String>(), rig.stores.walks.pendingDiscards("a1"))
            assertNotNull(rig.stores.walks.walk(uuid))
            assertTrue(rig.graph.discardRecording())
            assertNull(rig.stores.walks.walk(uuid))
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
            // The walk ended with the sign-out, and nothing of its sharing is left.
            assertNull(
                rig.stores.walks
                    .walk(uuid)!!
                    .live
                    ?.share,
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

    /** A server whose `PUT` hangs until [release], as on a network that carries nothing. */
    private class HungPut(
        private val server: FakeServer = FakeServer(),
    ) : TripApi by server {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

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

    @Test
    fun `a Discard goes on when the screen that asked for it is gone, and nothing is recorded meanwhile`() =
        runTest {
            val hung = HungPut()
            val rig = Rig(api = hung)
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.clock.advance(60_000)
            val round = backgroundScope.launch(Dispatchers.Default) { rig.graph.uploader.tick() }
            hung.reached.await()

            // The app is swiped away while the request hangs: the screen's scope ends.
            val screen = CoroutineScope(Dispatchers.Default + Job())
            val discard = screen.launch { rig.graph.discardRecording() }
            withContext(Dispatchers.Default) { withTimeout(5_000) { while (rig.feed.running) delay(10) } }
            screen.cancel()
            val held =
                rig.stores.walks
                    .walk(uuid)!!
                    .nextN
            rig.feed.deliver(fixAt(60, metresNorth = 200.0))
            recorder.idle()
            assertEquals(
                "no fix after Discard",
                held,
                rig.stores.walks
                    .walk(uuid)!!
                    .nextN,
            )

            hung.release.complete(Unit)
            round.join()
            discard.join()

            assertNull(rig.stores.walks.walk(uuid))
            assertEquals(listOf(uuid), rig.stores.walks.pendingDiscards("a1"))
        }

    @Test
    fun `a saved trip deleted while a request hangs is gone after the process ended too`() =
        runTest {
            val hung = HungPut()
            val rig = Rig(api = hung)
            val recorder = rig.recording(backgroundScope)
            val uuid = recorder.stop()!!.uuid
            rig.clock.advance(60_000)
            val round = backgroundScope.launch(Dispatchers.Default) { rig.graph.uploader.tick() }
            hung.reached.await()

            // The process ends while the delete waits: only what is on the disk is left.
            val process = CoroutineScope(Dispatchers.Default + Job())
            process.launch { rig.graph.library.discard(uuid, "a1") }
            withContext(Dispatchers.Default) { delay(100) }
            val disk = rig.stores.leftOnDisk()
            hung.release.complete(Unit)
            round.join()

            val server = FakeServer()
            val next = Rig(server, disk = disk)
            next.graph.uploader.tick()
            assertTrue("the upload leaves it alone", server.callsOf("put").isEmpty())
            assertEquals(listOf(uuid), next.graph.finishDiscards())

            assertNull(disk.walks.walk(uuid))
            next.graph.uploader.tick()
            assertEquals(listOf(uuid), server.callsOf("deleteTrip").map { it.uuid })
            assertTrue("never sent", server.callsOf("put").isEmpty())
        }

    @Test
    fun `signing out ends the account's walk first, so that its end is sent with the token`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid

            AccountViewModel.sendBeforeSignOut(rig.graph)

            assertEquals(Phase.IDLE, recorder.state.value.phase)
            val kept = rig.stores.walks.walk(uuid)!!
            assertFalse(kept.running)
            assertEquals("a1", kept.owner)
            assertTrue("the end went too", kept.endSent)
        }

    @Test
    fun `signing out leaves a guest's walk going`() =
        runTest {
            val rig = Rig()
            rig.login = null
            val recorder = rig.recording(backgroundScope)
            rig.login = Login("tok-a1", "a1")

            AccountViewModel.sendBeforeSignOut(rig.graph)

            assertEquals(Phase.RECORDING, recorder.state.value.phase)
        }

    /** The app was killed while the walk went on, and no recorder has taken it up again: the location permission is gone. */
    private suspend fun TestScope.onlyOnDisk(
        rig: Rig,
        paused: Boolean = false,
    ): String {
        val life = endingScope()
        val recorder = rig.recording(life)
        if (paused) recorder.pause()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        life.cancel()
        runCurrent()
        return uuid
    }

    @Test
    fun `a walk that is only on the disk ends at its last fix when its account logs out, and no guest finds it`() =
        runTest {
            val rig = Rig()
            val uuid = onlyOnDisk(rig)
            rig.clock.advance(20 * 60_000)

            AccountViewModel.sendBeforeSignOut(rig.graph)
            rig.login = null

            val kept = rig.stores.walks.walk(uuid)!!
            assertFalse(kept.running)
            assertEquals("a1", kept.owner)
            assertEquals(fixAt(10).t, kept.endedAtMs)
            assertNull("no clock runs on", kept.clockFromMs)
            assertTrue("the end went too", kept.endSent)
            assertEquals(Recovered.NONE, rig.graph.newRecorder(rig.feed, backgroundScope).recover())
        }

    @Test
    fun `a guest does not find an account's walk that was left running, whoever left it`() =
        runTest {
            val rig = Rig()
            val uuid = onlyOnDisk(rig)
            // An earlier version left it at a log out, or the login of another account came between.
            rig.login = null

            for (other in listOf(null, "a2")) {
                rig.ended = other
                assertEquals(Recovered.NONE, rig.graph.newRecorder(rig.feed, backgroundScope).recover())
            }
            assertTrue(
                "it waits for its own account",
                rig.stores.walks
                    .walk(uuid)!!
                    .running,
            )

            rig.ended = "a1"
            assertEquals(Recovered.RESUMED, rig.graph.newRecorder(rig.feed, backgroundScope).recover())
        }

    @Test
    fun `a paused walk on the disk ends at its pause at the log out, one with no fix goes, and nobody else's is touched`() =
        runTest {
            val rig = Rig()
            val paused = onlyOnDisk(rig, paused = true)
            val pausedAt =
                rig.stores.walks
                    .walk(paused)!!
                    .pausedAtMs
            val waiting = Walk(uuid = "waiting", owner = "a1", startedAtMs = rig.clock.now())
            val others = listOf(waiting.copy(uuid = "a2s", owner = "a2"), waiting.copy(uuid = "guests", owner = Owners.GUEST))
            (others + waiting).forEach { rig.stores.walks.putWalk(it) }
            rig.clock.advance(20 * 60_000)

            AccountViewModel.sendBeforeSignOut(rig.graph)

            assertEquals(
                pausedAt,
                rig.stores.walks
                    .walk(paused)!!
                    .endedAtMs,
            )
            assertNull(rig.stores.walks.walk("waiting"))
            others.forEach { assertEquals(it, rig.stores.walks.walk(it.uuid)) }
        }

    @Test
    fun `a walk that is only on the disk and is shared is stopped at the log out, while the token holds`() =
        runTest {
            val rig = Rig()
            rig.server.now = { rig.clock.now() }
            val life = endingScope()
            val uuid =
                rig
                    .recording(life)
                    .state.value.walk!!
                    .uuid
            rig.graph.uploader.flush()
            assertEquals(ShareResult.SHARED, rig.graph.sharing.share(uuid, listOf(7), all = false))
            life.cancel()
            runCurrent()

            AccountViewModel.sendBeforeSignOut(rig.graph)

            assertEquals(listOf(uuid), rig.server.callsOf("liveStop").map { it.uuid })
        }

    /** Holds the upload's lock, as a request on a dead connection does, until the answer is completed. */
    private fun TestScope.holdUpload(rig: Rig): CompletableDeferred<Unit> {
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch { rig.graph.uploader.exclusive { release.await() } }
        runCurrent()
        return release
    }

    private suspend fun Rig.walked(
        recorder: Recorder,
        vararg fixes: Fix,
    ) = fixes.forEach {
        feed.deliver(it)
        recorder.idle()
    }

    @Test
    fun `a Discard that waits for the upload never throws away the walk after the one it was pressed for`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val release = holdUpload(rig)
            val discard = async { rig.graph.discardRecording() }
            runCurrent()

            // The person changed their mind, saved, and set out again.
            val saved = recorder.stop()!!.uuid
            recorder.start()
            rig.walked(recorder, fixAt(60, metresNorth = 200.0))
            release.complete(Unit)

            assertFalse("nothing was thrown away", discard.await())
            rig.walked(recorder, fixAt(70, metresNorth = 250.0))
            val next = recorder.state.value
            assertEquals(Phase.RECORDING, next.phase)
            assertEquals(2, next.walk!!.nextN)
            assertFalse(
                rig.stores.walks
                    .walk(saved)!!
                    .running,
            )
            assertEquals(emptyList<String>(), rig.stores.walks.pendingDiscards("a1"))
        }

    @Test
    fun `Continue takes a waiting Discard back, and a new Discard after it holds`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            val release = holdUpload(rig)
            val discard = async { rig.graph.discardRecording() }
            runCurrent()

            recorder.continueAfterPause()
            rig.walked(recorder, fixAt(60, metresNorth = 200.0))
            release.complete(Unit)

            assertFalse(discard.await())
            rig.walked(recorder, fixAt(70, metresNorth = 250.0))
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertEquals(
                4,
                rig.stores.walks
                    .walk(uuid)!!
                    .nextN,
            )

            assertTrue(rig.graph.discardRecording())
            assertNull(rig.stores.walks.walk(uuid))
        }

    @Test
    fun `a waiting Discard follows its walk to another uuid`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            val release = holdUpload(rig)
            val discard = async { rig.graph.discardRecording() }
            runCurrent()

            // The server no longer had the trip: the round that was waited for keeps the walk as a new one.
            recorder.rekey(uuid, "kept-as-new")
            release.complete(Unit)

            assertTrue(discard.await())
            assertEquals(emptyList<Walk>(), rig.stores.walks.allWalks())
        }

    /** A walk whose person has not moved for half an hour: "Still recording?" is open. */
    private suspend fun Rig.resting(scope: CoroutineScope): Recorder {
        val recorder = recording(scope)
        for (minute in 1..32) walked(recorder, fixAt(10 + minute * 60L, metresNorth = 50.0))
        assertTrue(recorder.state.value.still)
        return recorder
    }

    @Test
    fun `a Stop to Still recording that waits for the upload never ends the walk after the one it was pressed for`() =
        runTest {
            val rig = Rig()
            val recorder = rig.resting(backgroundScope)
            val release = holdUpload(rig)
            val stop = async { rig.graph.stopWhereStill() }
            runCurrent()

            recorder.stop()
            recorder.start()
            rig.walked(recorder, fixAt(3_000, metresNorth = 900.0), fixAt(3_010, metresNorth = 950.0))
            release.complete(Unit)

            assertNull(stop.await())
            val next = recorder.state.value
            assertEquals(Phase.RECORDING, next.phase)
            assertEquals(2, next.walk!!.nextN)
            assertFalse("the new walk is not asked about", next.still)
        }

    @Test
    fun `Pause and Continue take a waiting Stop to Still recording back`() =
        runTest {
            val rig = Rig()
            val recorder = rig.resting(backgroundScope)
            val before = recorder.state.value.walk!!
            val release = holdUpload(rig)
            val stop = async { rig.graph.stopWhereStill() }
            runCurrent()

            recorder.pause()
            recorder.continueAfterPause()
            rig.walked(recorder, fixAt(3_000, metresNorth = 900.0), fixAt(3_010, metresNorth = 950.0))
            release.complete(Unit)

            assertNull(stop.await())
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertEquals(
                before.nextN + 2,
                recorder.state.value.walk!!
                    .nextN,
            )
        }

    @Test
    fun `signing out on a full storage stops the sharing and the recording all the same, and the walk's end is written later`() =
        runTest {
            for (unreadable in listOf(false, true)) {
                val rig = Rig()
                rig.server.now = { rig.clock.now() }
                val recorder = rig.recording(backgroundScope)
                val uuid =
                    recorder.state.value.walk!!
                        .uuid
                rig.graph.uploader.flush()
                assertEquals(ShareResult.SHARED, rig.graph.sharing.share(uuid, listOf(7), all = false))
                rig.stores.failing = true
                rig.stores.closed = unreadable
                val left = rig.clock.now()

                AccountViewModel.sendBeforeSignOut(rig.graph)

                assertEquals(listOf(uuid), rig.server.callsOf("liveStop").map { it.uuid })
                assertEquals(Phase.IDLE, recorder.state.value.phase)
                assertFalse("the position is let go", rig.feed.running)

                rig.login = null
                rig.clock.advance(60_000)
                assertNull("over, though it could not be written", runCatching { rig.graph.runningWalk(Owners.GUEST) }.getOrNull())
                rig.stores.failing = false
                rig.stores.closed = false
                assertNull("and not the guest's to go on with", rig.graph.runningWalk(Owners.GUEST))
                val kept = rig.stores.held(uuid)!!
                assertFalse(kept.running)
                assertEquals("where Log out was pressed", left, kept.endedAtMs)
                assertEquals("a1", kept.owner)
            }
        }

    @Test
    fun `a walk whose end could not be written is over after a restart too`() =
        runTest {
            val owed = MemoryOwed()
            val rig = Rig(owed = owed)
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.stores.failing = true
            val left = rig.clock.now()
            AccountViewModel.sendBeforeSignOut(rig.graph)

            val disk = rig.stores.leftOnDisk()
            assertTrue("this is what the next process finds", disk.held(uuid)!!.running)
            val next = Rig(disk = disk, owed = owed)
            next.clock.advance(3_600_000)
            // The storage is still full at first.
            disk.failing = true
            val back = next.graph.newRecorder(next.feed, backgroundScope)
            assertEquals(Recovered.NONE, back.recover())
            disk.failing = false

            assertEquals(Recovered.NONE, back.recover())
            assertEquals(left, disk.held(uuid)!!.endedAtMs)
        }

    @Test
    fun `an end that is written later is where the walk stopped, and a walk with no position leaves nothing`() =
        runTest {
            // Paused: at the pause.
            val paused = Rig()
            val recorder = paused.recording(backgroundScope)
            paused.clock.advance(20_000)
            recorder.pause()
            val pausedAt = paused.clock.now()
            val time =
                recorder.state.value.walk!!
                    .runningMs(pausedAt)
            paused.clock.advance(600_000)
            paused.stores.failing = true
            paused.graph.endAccountWalk()
            paused.stores.failing = false
            paused.graph.owed.settle()
            val ended =
                paused.stores.walks
                    .walks("a1")
                    .single()
            assertEquals(pausedAt, ended.endedAtMs)
            assertEquals(time, ended.runMs)

            // Found after a long gap, and not yet answered for: at its last position.
            val before = Rig()
            before.recording(backgroundScope)
            val found = Rig(disk = before.stores.leftOnDisk())
            found.clock.advance(24 * 3_600_000)
            val asking = found.graph.newRecorder(found.feed, backgroundScope)
            asking.recover()
            assertEquals(Phase.RESUME, asking.state.value.phase)
            val last =
                asking.state.value.walk!!
                    .lastFixMs
            found.stores.failing = true
            found.graph.endAccountWalk()
            assertEquals(Phase.IDLE, asking.state.value.phase)
            found.stores.failing = false
            found.graph.owed.settle()
            assertEquals(
                last,
                found.stores.walks
                    .walks("a1")
                    .single()
                    .endedAtMs,
            )

            val empty = Rig()
            empty.recording(backgroundScope, points = 0)
            empty.stores.failing = true
            empty.graph.endAccountWalk()
            empty.stores.failing = false
            empty.graph.owed.settle()
            assertEquals(emptyList<Walk>(), empty.stores.walks.allWalks())
        }

    /** The storage was full when the app was opened again: the walk was not taken up, and no recorder has it to end. */
    @Test
    fun `signing out ends a walk that a full storage kept from being taken up`() =
        runTest {
            for (unreadable in listOf(false, true)) {
                for (paused in listOf(false, true)) {
                    val before = Rig()
                    val recorder = before.recording(backgroundScope)
                    before.clock.advance(20_000)
                    if (paused) recorder.pause()
                    val walk = recorder.state.value.walk!!
                    val found = Rig(disk = before.stores.leftOnDisk())
                    found.clock.advance(60_000)
                    found.stores.failing = true
                    found.stores.closed = unreadable
                    val back = found.graph.newRecorder(found.feed, backgroundScope)
                    // A paused walk needs nothing written to come back: this is a phone where the service did not get that far.
                    if (!paused) assertTrue(runCatching { back.recover() }.isFailure)
                    assertEquals(Phase.IDLE, back.state.value.phase)

                    AccountViewModel.sendBeforeSignOut(found.graph)
                    found.login = null

                    assertNull(runCatching { found.graph.runningWalk(Owners.GUEST) }.getOrNull())
                    found.stores.failing = false
                    found.stores.closed = false
                    assertNull("not the next person's to go on with", found.graph.runningWalk(Owners.GUEST))
                    val kept = found.stores.held(walk.uuid)!!
                    assertFalse(kept.running)
                    assertEquals("a1", kept.owner)
                    assertEquals("where it stopped", if (paused) walk.pausedAtMs else walk.lastFixMs, kept.endedAtMs)
                }
            }
        }

    @Test
    fun `an end of an account's walks that is owed leaves the guest's, another's and one that is started later`() =
        runTest {
            fun walk(
                uuid: String,
                owner: Owner,
                startedAtMs: Long,
            ) = Walk(uuid, owner, startedAtMs, running = true, nextN = 2, lastFixMs = startedAtMs + 10_000)
            val rig = Rig()
            val now = rig.clock.now()
            rig.stores.walks.putWalk(walk("guest", Owners.GUEST, now - 50_000))
            rig.stores.walks.putWalk(walk("left", "a1", now - 40_000))
            rig.stores.walks.putWalk(walk("other", "b2", now - 30_000))
            rig.stores.failing = true
            assertFalse(rig.graph.owed.endWalks("a1"))
            rig.stores.failing = false
            rig.stores.walks.putWalk(walk("later", "a1", now + 1_000))

            rig.graph.owed.settle()

            assertEquals(
                setOf("guest", "other", "later"),
                rig.stores.walks
                    .allWalks()
                    .filter { it.running }
                    .map { it.uuid }
                    .toSet(),
            )
            assertEquals(now - 30_000, rig.stores.held("left")!!.endedAtMs)
        }

    @Test
    fun `a walk of a deleted account that could not be erased yet is nobody's to go on with`() =
        runTest {
            val rig = Rig()
            val recorder = rig.recording(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            rig.stores.failing = true
            assertFalse(rig.graph.removeOwner("a1"))
            assertEquals(Phase.IDLE, recorder.state.value.phase)

            rig.login = null
            assertNull("while it is still there", rig.graph.runningWalk(Owners.GUEST))
            assertTrue(rig.stores.held(uuid)!!.running)
            rig.stores.failing = false
            assertNull(rig.graph.runningWalk(Owners.GUEST))
            assertNull(rig.stores.held(uuid))
        }

    @Test
    fun `without a walk being recorded Discard does nothing`() =
        runTest {
            val rig = Rig()
            assertFalse(rig.graph.discardRecording())
        }
}
