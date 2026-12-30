package no.turlink.app.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.Fix
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LiveEnd
import no.turlink.app.recording.LiveShare
import no.turlink.app.recording.LiveState
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.SeqRange
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.testRecorder
import no.turlink.app.recording.zoneAt
import no.turlink.app.serverAnswer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The upload, rule by rule (map-screen R11, R19, R24; `docs/app-api.md`, "Trips"): a fake server that behaves as the server does,
 * a clock a test moves, and the memory stores. Each refusal has its row, as `sync.test.ts` has on the web.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UploaderTest {
    private class Rig(
        val stores: MemoryStores = MemoryStores(),
        val clock: TestClock = TestClock(),
        val server: FakeServer = FakeServer(),
    ) {
        var login: Login? = Login("tok-a1", "a1")
        var settings = DeviceSettings()
        var zones: List<Zone>? = emptyList()
        var network = true
        val events = mutableListOf<SyncEvent>()
        val order = mutableListOf<String>()
        private var uuids = 0
        var recorderStopped = mutableListOf<Owner>()

        val uploader: Uploader =
            Uploader(
                UploaderDeps(
                    walks = stores.walks,
                    queue = stores.queue,
                    api = server,
                    login = { login },
                    clock = clock,
                    uuid = { "new-${++uuids}" },
                    settings = { settings },
                    zones = { zones },
                    network = { network },
                    beforeDelete = { recorderStopped += it },
                    onEvent = { events += it },
                    io = Dispatchers.Unconfined,
                    lock = Mutex(),
                ),
            )

        /** A second uploader over the same stores and server: the process was killed and the app started again. */
        fun restarted(): Uploader =
            Uploader(
                UploaderDeps(
                    walks = stores.walks,
                    queue = stores.queue,
                    api = server,
                    login = { login },
                    clock = clock,
                    uuid = { "again-${++uuids}" },
                    settings = { settings },
                    zones = { zones },
                    onEvent = { events += it },
                    io = Dispatchers.Unconfined,
                    lock = Mutex(),
                ),
            )

        fun point(i: Int) = Fix(t = TestClock.START + i * 1_000L, lat = 60.0 + i / 10_000.0, lon = 10.0 + i / 10_000.0)

        /** A walk of [points] queued points; ended unless it is [running]. */
        suspend fun seed(
            uuid: String,
            points: Int,
            owner: Owner = "a1",
            running: Boolean = false,
            startedAtMs: Long = TestClock.START,
            build: (Walk) -> Walk = { it },
        ): Walk {
            val walk =
                build(
                    Walk(
                        uuid = uuid,
                        owner = owner,
                        startedAtMs = startedAtMs,
                        running = running,
                        endedAtMs =
                            if (running) {
                                null
                            } else {
                                TestClock.START +
                                    points * 1_000L
                            },
                        utcOffsetS = 3_600,
                        lang = "nb",
                        nextN = points,
                    ),
                )
            stores.walks.putWalk(walk)
            (0 until points).forEach { stores.queue.append(uuid, QueueEntry(it, point(it))) }
            return walk
        }

        suspend fun walk(uuid: String) = stores.walks.walk(uuid)!!
    }

    private fun rig(block: suspend Rig.(TestScope) -> Unit) =
        runTest {
            val rig = Rig()
            rig.block(this)
        }

    private fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (key, value) -> put(key, value) } }

    private fun refusal(
        status: Int,
        message: String? = null,
        vararg more: Pair<String, Any?>,
    ) = Reply(status, json(*(listOfNotNull(message?.let { "message" to it }) + more).toTypedArray()))

    // ------------------------------------------------------------------------------------------------------------------
    // The happy path

    @Test
    fun `R45 the owning screen receives walking totals directly from the finish PATCH`() =
        rig { _ ->
            seed("w1", 3)
            val summary = json("uuid" to "w1", "access" to "owner", "ended_at_ms" to 1000, "in_stats" to true)
            val totals = json("distance_m" to 321, "moving_s" to 45, "steps" to 0)
            server.fail("end", Reply(200, json("trip" to summary, "walk" to totals)))
            uploader.tick()
            val finished = events.single() as SyncEvent.Finished
            assertEquals("a1", finished.owner)
            assertEquals("w1", finished.uuid)
            assertEquals(321L, finished.stats.totals?.distance)
            assertEquals(0L, finished.stats.totals?.steps)
            assertEquals(listOf("put", "points", "end"), server.calls.map { it.op })
        }

    @Test
    fun `an ended walk goes up as a PUT, numbered batches in order, and the end last`() =
        rig { _ ->
            seed("w1", 3, build = { it.copy(typedName = null, lang = "nn") })
            uploader.tick()
            assertEquals(listOf("put", "points", "end"), server.calls.map { it.op })
            assertEquals("tok-a1", server.calls.first().token)
            val trip = server.trips.getValue("w1")
            assertEquals(listOf(0, 1, 2), trip.points.map { it.first })
            assertEquals(TestClock.START, trip.startedAtMs)
            // The end carries the time of the last point that went up, and the walk's language.
            assertEquals(TestClock.START + 2_000, trip.endedAtMs)
            assertEquals("nn", trip.lang)
            assertNull(trip.typedName)
            val walk = walk("w1")
            assertTrue(walk.created && walk.putSent && walk.endSent)
            assertEquals(3, walk.nextSeq)
            assertNull(walk.maybeSentTo)
            // The server's name is the device's; the queue's job is done.
            assertEquals(server.serverName, walk.name)
            assertEquals(0, stores.queue.length("w1"))
            assertEquals(SyncState.Status.IDLE, uploader.state.value.status)
            assertEquals(0, uploader.state.value.waiting)
        }

    @Test
    fun `a walk that is sent, refused or gone is told as settled, and a lost network is not`() =
        rig { _ ->
            // What says a trip is not sent (R46) looks again at once when this moves.
            seed("w1", 3)
            server.fail("put", refusal(503))
            uploader.flush()
            assertEquals(0, uploader.settled.value)
            uploader.flush()
            assertTrue(walk("w1").endSent)
            assertEquals(1, uploader.settled.value)

            seed("w2", 3)
            server.fail("put", refusal(422))
            uploader.flush()
            assertEquals(UploadFailure.REJECTED, walk("w2").failed)
            assertEquals(2, uploader.settled.value)

            seed("w3", 3)
            server.delete("w3")
            uploader.flush()
            assertEquals(UploadFailure.GONE, walk("w3").failed)
            assertEquals(3, uploader.settled.value)
        }

    @Test
    fun `a long walk goes up in batches of 500 with unbroken numbers`() =
        rig { _ ->
            seed("w1", 1_200)
            uploader.tick()
            assertEquals(listOf(500, 500, 200), server.callsOf("points").map { it.detail.split(',').size })
            assertEquals(
                (0 until 1_200).toList(),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
            assertEquals(listOf("put", "points", "points", "points", "end"), server.calls.map { it.op })
        }

    @Test
    fun `the name the person typed travels with the end and is the server's name`() =
        rig { _ ->
            seed("w1", 2, build = { it.copy(typedName = "Min tur") })
            uploader.tick()
            assertEquals("Min tur", server.trips.getValue("w1").typedName)
            assertEquals("Min tur", walk("w1").name)
        }

    @Test
    fun `an idle round after everything is sent sends nothing`() =
        rig { _ ->
            seed("w1", 2)
            uploader.tick()
            val sent = server.calls.size
            uploader.tick()
            uploader.flush()
            assertEquals(sent, server.calls.size)
        }

    @Test
    fun `an ended walk with nothing queued is ended on the device and the server is not asked`() =
        rig { _ ->
            seed("w1", 0)
            uploader.tick()
            assertTrue(walk("w1").endSent)
            assertEquals(0, server.calls.size)
        }

    @Test
    fun `walks go oldest first`() =
        rig { _ ->
            seed("late", 1, startedAtMs = TestClock.START + 5_000)
            seed("early", 1, startedAtMs = TestClock.START)
            uploader.tick()
            assertEquals(listOf("early", "late"), server.callsOf("put").map { it.uuid })
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R11: when a walk goes up

    @Test
    fun `a running walk is sent about every 15 seconds, or at once at 500 waiting`() =
        rig { _ ->
            seed("w1", 3, running = true)
            // Never tried: the walk's start is the last time, and it began long ago.
            clock.ms = TestClock.START + 60_000
            uploader.tick()
            assertEquals(listOf("put", "points"), server.calls.map { it.op })
            assertEquals(3, walk("w1").nextSeq)
            // Another point and a beat 5 s later: not yet.
            stores.queue.append("w1", QueueEntry(3, point(3)))
            clock.advance(5_000)
            uploader.tick()
            assertEquals(2, server.calls.size)
            clock.advance(10_000)
            uploader.tick()
            assertEquals(listOf("put", "points", "points"), server.calls.map { it.op })
            assertEquals(4, walk("w1").nextSeq)
            // 500 waiting: sent without waiting for the cadence.
            (4 until 504).forEach { stores.queue.append("w1", QueueEntry(it, point(it))) }
            clock.advance(1_000)
            uploader.tick()
            assertEquals(504, walk("w1").nextSeq)
            // A running walk is never ended.
            assertTrue(server.callsOf("end").isEmpty())
        }

    @Test
    fun `the upload mode decides what goes up`() =
        rig { _ ->
            seed("running", 2, running = true, startedAtMs = TestClock.START - 100_000)
            seed("ended", 2)
            settings = DeviceSettings(upload = UploadMode.AFTER)
            uploader.tick()
            // After the walk: the ended one goes, the one being recorded does not.
            assertEquals(setOf("ended"), server.calls.mapNotNull { it.uuid }.toSet())
            assertFalse(walk("running").putSent)

            server.calls.clear()
            settings = DeviceSettings(upload = UploadMode.NEVER)
            stores.walks.putWalk(walk("ended").copy(endSent = false))
            uploader.flush()
            assertEquals(emptyList<FakeServer.Call>(), server.calls)

            settings = DeviceSettings(upload = UploadMode.LIVE)
            uploader.tick()
            assertTrue(server.callsOf("points").any { it.uuid == "running" })
        }

    @Test
    fun `a guest and a missing login send nothing and keep everything`() =
        rig { _ ->
            seed("guest", 2, owner = Owners.GUEST)
            seed("mine", 2)
            login = null
            uploader.tick()
            assertEquals(0, server.calls.size)
            // The guest's walk waits for an adoption; the owner's for its owner.
            assertEquals(2, stores.queue.length("guest"))
            assertEquals(2, stores.queue.length("mine"))
        }

    @Test
    fun `a network the person does not allow sends nothing`() =
        rig { _ ->
            seed("w1", 2)
            network = false
            uploader.tick()
            assertEquals(0, server.calls.size)
            assertEquals(SyncState.Status.IDLE, uploader.state.value.status)
            assertEquals(2, uploader.state.value.waiting)
            network = true
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `the process is killed mid-walk and the new one goes on from next_seq`() =
        rig { _ ->
            seed("w1", 1_200)
            // The first batch passes, the second is refused by a server error just as it is sent.
            server.onCall = { if (it.op == "points" && server.callsOf("points").size == 2) server.fail("points", Reply(500)) }
            uploader.tick()
            assertEquals(500, walk("w1").nextSeq)
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)

            // The process is killed. The new one has no memory of the wait, only the walk's record.
            server.calls.clear()
            server.onCall = {}
            clock.advance(10 * 60_000)
            restarted().tick()
            assertTrue(walk("w1").endSent)
            // The first batch is not sent again: a fence settles the second, and it goes on from where the server stood.
            assertEquals(1, server.callsOf("put").size)
            assertEquals(
                "500",
                server
                    .callsOf("points")
                    .first()
                    .detail
                    .substringBefore(','),
            )
            assertEquals(
                (0 until 1_200).toList(),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Backoff and the whole round's wait

    @Test
    fun `the network failing backs the whole round off 15, 30, 60, 120, 240 and then 300 seconds, and a success resets it`() =
        rig { _ ->
            assertEquals(listOf(15L, 30L, 60L, 120L, 240L, 300L, 300L), (1..7).map { Uploader.backoffSeconds(it) })
            seed("w1", 2)
            seed("w2", 2, startedAtMs = TestClock.START + 1)
            server.fail("put", Reply(0), times = 6)
            val waits = mutableListOf<Long>()
            repeat(6) {
                val before = clock.ms
                uploader.tick()
                assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
                waits += (uploader.state.value.retryAtMs!! - before) / 1000
                // Within the wait nothing is sent.
                val calls = server.calls.size
                clock.advance(1_000)
                uploader.tick()
                assertEquals(calls, server.calls.size)
                clock.ms = uploader.state.value.retryAtMs!!
            }
            assertEquals(listOf(15L, 30L, 60L, 120L, 240L, 300L), waits)
            // The wait was the whole round's: w2 was never tried while w1 failed.
            assertEquals(6, server.calls.size)
            assertTrue(server.calls.all { it.uuid == "w1" })
            uploader.tick()
            assertTrue(walk("w1").endSent && walk("w2").endSent)
            // A success reset the count: the next failure waits 15 s again.
            seed("w3", 1, startedAtMs = TestClock.START + 2)
            server.fail("put", Reply(503))
            val before = clock.ms
            uploader.tick()
            assertEquals(15L, (uploader.state.value.retryAtMs!! - before) / 1000)
        }

    @Test
    fun `a flush sends through the wait`() =
        rig { _ ->
            seed("w1", 1)
            server.fail("put", Reply(0))
            uploader.tick()
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            uploader.flush()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a flush that waited for the lock and then met a failing store is a pause, not a throw`() =
        rig { scope ->
            seed("w1", 2)
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            // Something holds the lock (a change of the library, a round of the worker) while the flush is asked for.
            val holder =
                scope.launch {
                    uploader.exclusive {
                        inside.complete(Unit)
                        release.await()
                    }
                }
            inside.await()
            val flush = scope.async { runCatching { uploader.flush() } }
            scope.testScheduler.runCurrent()
            assertFalse(flush.isCompleted)

            stores.failing = true
            release.complete(Unit)
            holder.join()

            // `flush` says it never throws (but for a cancellation): the failing disk is the round's pause.
            assertTrue(flush.await().exceptionOrNull()?.toString(), flush.await().isSuccess)
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            stores.failing = false
            clock.advance(15_000)
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a 429 waits for Retry-After, a minute when it names none, and does not count as a failure`() =
        rig { _ ->
            seed("w1", 1)
            server.fail("put", Reply(429, retryAfterS = 37))
            uploader.tick()
            assertEquals(clock.ms + 37_000, uploader.state.value.retryAtMs)
            assertFalse(walk("w1").failed != null)
            clock.advance(37_000)
            server.fail("put", Reply(429))
            uploader.tick()
            assertEquals(clock.ms + 60_000, uploader.state.value.retryAtMs)
            clock.advance(60_000)
            // The count of failures was left as it was: the next real failure is the first.
            server.fail("put", Reply(500))
            uploader.tick()
            assertEquals(clock.ms + 15_000, uploader.state.value.retryAtMs)
        }

    @Test
    fun `a server error stops the round and the walk is not marked`() =
        rig { _ ->
            seed("w1", 2)
            server.fail("points", Reply(503))
            uploader.tick()
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            assertNull(walk("w1").failed)
            clock.advance(15_000)
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a store that fails is a pause, never a crash`() =
        rig { _ ->
            seed("w1", 2)
            stores.failing = true
            uploader.tick()
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            stores.failing = false
            clock.advance(15_000)
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // 401

    @Test
    fun `a plain 401 stops, keeps everything and asks for a sign-in, and a new login goes on`() =
        rig { _ ->
            seed("w1", 2)
            server.fail("put", refusal(401, "api.error.unauthenticated"))
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.SignInNeeded("a1")), events)
            assertEquals(SyncState.Status.SIGN_IN, uploader.state.value.status)
            assertEquals(2, stores.queue.length("w1"))
            assertNull(walk("w1").failed)
            // Nothing is sent with the refused token, however often the beat comes.
            val calls = server.calls.size
            uploader.tick()
            uploader.flush()
            assertEquals(calls, server.calls.size)
            assertEquals(SyncState.Status.SIGN_IN, uploader.state.value.status)
            // The person signs in again: another token.
            login = Login("tok-a1-new", "a1")
            uploader.tick()
            assertTrue(walk("w1").endSent)
            assertEquals("tok-a1-new", server.calls.last().token)
        }

    /** `docs/app-api.md`, "Banned accounts": the plain 401, never `account_deleted`, so the device keeps everything it holds. */
    @Test
    fun `walks not sent when the account is closed are kept through it, and go up after it is opened and signed in again`() =
        rig { _ ->
            seed("sent-in-part", 3)
            seed("never-sent", 2, startedAtMs = TestClock.START + 60_000)
            server.fail("points", refusal(401, "api.error.unauthenticated"))
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.SignInNeeded("a1")), events)

            // Closed: the app is signed out, and a restart of it changes nothing.
            login = null
            val calls = server.calls.size
            uploader.flush()
            val again = restarted()
            again.flush()
            assertEquals(calls, server.calls.size)
            assertEquals(3, stores.queue.length("sent-in-part"))
            assertEquals(2, stores.queue.length("never-sent"))
            assertNull(walk("sent-in-part").failed)
            assertNull(walk("never-sent").failed)

            // Opened again: a new sign-in sends all of it.
            login = Login("tok-a1-after", "a1")
            again.flush()
            assertEquals(
                listOf(0, 1, 2),
                server.trips
                    .getValue("sent-in-part")
                    .points
                    .map { it.first },
            )
            assertEquals(
                listOf(0, 1),
                server.trips
                    .getValue("never-sent")
                    .points
                    .map { it.first },
            )
            assertTrue(walk("sent-in-part").endSent && walk("never-sent").endSent)
        }

    @Test
    fun `a 401 of a deleted account removes everything for that account, after the recording was stopped`() =
        rig { _ ->
            seed("mine", 2)
            seed("theirs", 2, owner = "a2")
            seed("guest", 1, owner = Owners.GUEST)
            stores.walks.queueDiscard("a1", "d")
            server.fail("deleteTrip", refusal(401, Uploader.ACCOUNT_DELETED))
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.AccountDeleted("a1")), events)
            assertEquals(listOf("a1"), recorderStopped)
            assertNull(stores.walks.walk("mine"))
            assertEquals(0, stores.queue.length("mine"))
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards("a1"))
            // Another account's walks and the guest's are not this account's to lose.
            assertNotNull(stores.walks.walk("theirs"))
            assertNotNull(stores.walks.walk("guest"))
        }

    // ------------------------------------------------------------------------------------------------------------------
    // 404

    @Test
    fun `the server not having a running walk keeps it as a new trip with a new uuid and sends it whole`() =
        rig { _ ->
            seed(
                "old",
                3,
                running = true,
                startedAtMs = TestClock.START - 100_000,
                build = { it.copy(created = true, putSent = true, nextSeq = 2) },
            )
            server.delete("old")
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.KeptAsNew("old", "new-1")), events)
            assertNull(stores.walks.walk("old"))
            val kept = walk("new-1")
            assertTrue(kept.created)
            assertEquals(3, kept.nextSeq)
            // Sent from the beginning under the new uuid: the server has no memory of the old one.
            assertEquals(
                listOf(0, 1, 2),
                server.trips
                    .getValue("new-1")
                    .points
                    .map { it.first },
            )
            assertFalse(server.trips.containsKey("old"))
        }

    @Test
    fun `a walk kept as new says its sharing stopped by itself only when the person was not already stopping it`() =
        rig { _ ->
            for ((uuid, stopping) in listOf("standing" to false, "stopping" to true)) {
                val live = LiveState(share = LiveShare(epoch = 1, friends = listOf(9), untilMs = TestClock.START), stop = stopping)
                seed(
                    uuid,
                    3,
                    running = true,
                    startedAtMs = TestClock.START - 100_000,
                    build = { it.copy(created = true, putSent = true, nextSeq = 2, live = live) },
                )
                server.delete(uuid)
                uploader.tick()
                val kept = events.filterIsInstance<SyncEvent.KeptAsNew>().last()
                assertEquals(uuid, if (stopping) null else LiveEnd.FAILED, walk(kept.to).live?.ended)
                stores.walks.updateWalk(kept.to) { it.copy(running = false) }
            }
        }

    @Test
    fun `the new trip that is not taken either is rejected, once`() =
        rig { _ ->
            seed("old", 2, running = true, startedAtMs = TestClock.START - 100_000)
            server.fail("put", refusal(404, "api.error.not_found"), times = 2)
            uploader.tick()
            assertEquals(1, events.count { it is SyncEvent.KeptAsNew })
            assertEquals(1, events.count { it is SyncEvent.Failed })
            assertEquals(UploadFailure.REJECTED, walk("new-1").failed)
        }

    @Test
    fun `the server not having an ended walk leaves it alone and says gone, and it is not sent again`() =
        rig { _ ->
            seed("w1", 3, build = { it.copy(created = true, putSent = true, nextSeq = 1) })
            server.delete("w1")
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.Gone("w1")), events)
            val walk = walk("w1")
            assertEquals(UploadFailure.GONE, walk.failed)
            // The unsent fixes stay: a walk with fixes the server never got is not lost to a delete elsewhere.
            assertEquals(3, stores.queue.length("w1"))
            val calls = server.calls.size
            uploader.tick()
            uploader.flush()
            assertEquals(calls, server.calls.size)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // 409 and 422

    @Test
    fun `a PUT that finds the server ahead (a lost reply) goes on from the server's number`() =
        rig { _ ->
            seed("w1", 5)
            // The device sent the PUT and a batch of 3 whose reply was lost: the device knows nothing.
            server.trips["w1"] =
                FakeServer.Trip("w1", TestClock.START, nextSeq = 3, points = (0 until 3).map { it to rigPoint(it) }.toMutableList())
            uploader.tick()
            assertEquals(listOf("3,4"), server.callsOf("points").map { it.detail })
            assertEquals(
                listOf(0, 1, 2, 3, 4),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
        }

    private fun rigPoint(i: Int) = Fix(t = TestClock.START + i * 1_000L, lat = 60.0 + i / 10_000.0, lon = 10.0 + i / 10_000.0)

    @Test
    fun `a 409 names where the server stands and the walk goes on from there`() =
        rig { _ ->
            // The device thinks 5 are sent; the server holds 3 (it lost some).
            seed("w1", 8, build = { it.copy(created = true, putSent = true, nextSeq = 5) })
            server.trips["w1"] =
                FakeServer.Trip("w1", TestClock.START, nextSeq = 3, points = (0 until 3).map { it to rigPoint(it) }.toMutableList())
            uploader.tick()
            assertEquals(listOf("5,6,7", "3,4,5,6,7"), server.callsOf("points").map { it.detail })
            assertEquals(
                (0 until 8).toList(),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a lost reply is mended by sending the same batch again, which the server ignores`() =
        rig { _ ->
            seed("w1", 4)
            server.loseReply("points")
            uploader.tick()
            // The batch was applied and the answer never came: the walk records the doubt and the round backs off.
            assertEquals(4, walk("w1").maybeSentTo)
            assertEquals(0, walk("w1").nextSeq)
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            clock.advance(15_000)
            uploader.tick()
            assertEquals(
                listOf(0, 1, 2, 3),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
            assertNull(walk("w1").maybeSentTo)
            assertTrue(walk("w1").endSent)
        }

    // A weak signal (R11) ----------------------------------------------------------------------------------------------

    /** The number of points of each batch the server was sent. */
    private fun Rig.sizes() = server.callsOf("points").map { it.detail.split(',').size }

    /** Rounds as the service and the system make them, each when the pause after the one before is over. */
    private suspend fun Rig.rounds(
        times: Int,
        by: Uploader = uploader,
    ) = repeat(times) {
        clock.advance(300_000)
        by.tick()
    }

    @Test
    fun `a batch that got no answer is followed by one half as large, and the walk gets through a weak signal`() =
        rig {
            seed("w1", points = 1_200)
            server.carries = 130
            rounds(3)
            assertEquals(listOf(500, 250, 125, 250), sizes())
            rounds(20)
            val trip = server.trips.getValue("w1")
            assertEquals((0 until 1_200).toList(), trip.points.map { it.first })
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a batch grows again with each one that is taken, up to 500`() =
        rig {
            seed("w1", points = 2_000)
            server.carries = 60
            rounds(5)
            server.calls.clear()
            server.carries = Int.MAX_VALUE
            rounds(1)
            assertEquals(listOf(50, 100, 200, 400, 500), sizes().take(5))
        }

    @Test
    fun `no batch is made smaller than 50, and one that small goes again as it was`() =
        rig {
            seed("w1", points = 600)
            server.carries = 0
            rounds(8)
            assertEquals(listOf(500, 250, 125, 63, 50, 50, 50, 50), sizes())
            // Each larger one was settled first. The small ones need no checkpoint.
            assertEquals(1 + 4, server.callsOf("put").size)
        }

    @Test
    fun `a busy server and one that fails make no batch smaller`() =
        rig {
            seed("w1", points = 600)
            server.fail("points", Reply(503))
            server.fail("points", Reply(429, retryAfterS = 10))
            rounds(3)
            assertEquals(listOf(500, 500, 500, 100), sizes())
            assertEquals("no checkpoint", 1, server.callsOf("put").size)
        }

    @Test
    fun `points that had arrived though their answer did not are not sent again`() =
        rig {
            seed("w1", points = 600)
            server.carries = 300
            server.storesUnanswered = true
            rounds(2)
            assertEquals(listOf(500, 100), sizes())
            assertEquals(
                (0 until 600).toList(),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
        }

    @Test
    fun `a checkpoint without an answer leaves the batch in doubt and is asked for again`() =
        rig {
            seed("w1", points = 600)
            server.carries = 300
            rounds(1)
            server.fail("put", Reply(0), times = 2)
            rounds(2)
            assertEquals("nothing is sent before it is settled", listOf(500), sizes())
            assertEquals(500, walk("w1").maybeSentTo)
            server.carries = Int.MAX_VALUE
            rounds(1)
            assertEquals(listOf(500, 250, 350), sizes())
        }

    @Test
    fun `a new process goes by the batch that the last one left in doubt`() =
        rig {
            seed("w1", points = 600)
            server.carries = 300
            rounds(1)
            rounds(1, by = restarted())
            assertEquals(listOf(500, 250, 350), sizes())
        }

    /** Another client with the same login has written the walk's points up to number [to], from the server's [from] on. */
    private suspend fun Rig.elsewhere(
        to: Int,
        from: Int = 0,
        uuid: String = "w1",
    ) {
        val points = (from until to).map { NumberedPoint(it, QueueEntry(it, point(it))) }
        assertEquals(200, server.points("tok-a1", uuid, points, uploadEpoch = server.trips.getValue(uuid).uploadEpoch).status)
        server.calls.clear()
    }

    /** A walk of [points] whose first batch, of 500, got no answer and never arrived. */
    private suspend fun Rig.doubtful(
        points: Int,
        running: Boolean = false,
    ) {
        seed("w1", points, running = running)
        server.fail("points", Reply(0))
        rounds(1)
        assertEquals(500, walk("w1").maybeSentTo)
    }

    private fun Rig.stored() =
        server.trips
            .getValue("w1")
            .points
            .map { it.first }

    @Test
    fun `a walk that the server has more of than the batch in doubt goes on from there`() =
        rig {
            doubtful(points = 800)
            elsewhere(to = 600)
            rounds(1)
            assertEquals(1L, walk("w1").uploadEpoch)
            assertEquals("sent once, from the server's number", (600 until 800).joinToString(","), server.callsOf("points").single().detail)
            assertEquals((0 until 800).toList(), stored())
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a walk that the server has more of than this phone is ended`() =
        rig {
            doubtful(points = 550)
            elsewhere(to = 600)
            rounds(1)
            assertTrue(walk("w1").endSent)
            assertEquals(listOf("put", "end"), server.calls.map { it.op })
        }

    @Test
    fun `a walk being recorded goes on when it is longer than what the server had`() =
        rig {
            doubtful(points = 550, running = true)
            elsewhere(to = 600)
            rounds(1)
            assertNull(walk("w1").maybeSentTo)
            (550 until 640).forEach { stores.queue.append("w1", QueueEntry(it, point(it))) }
            rounds(1)
            assertEquals((0 until 640).toList(), stored())
            assertEquals(640, walk("w1").nextSeq)
        }

    @Test
    fun `a server that has lost points it had confirmed is given them again`() =
        rig {
            seed("w1", points = 700)
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START)
            elsewhere(to = 300)
            stores.walks.updateWalk("w1") { it.copy(putSent = true, created = true, nextSeq = 400, maybeSentTo = 700) }
            rounds(1)
            assertEquals((0 until 700).toList(), stored())
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `what the server has of a hidden zone past the batch in doubt is deleted, and nothing more of it is sent`() =
        rig {
            doubtful(points = 800)
            elsewhere(to = 600)
            // It covers the last points that the server has and the first that it has not.
            val place = point(600)
            zones = listOf(Zone(1, place.lat, place.lon, 100.0, null, 0.0, 0.3))
            rounds(1)
            val trip = server.trips.getValue("w1")
            assertTrue(trip.points.none { Zones.insideAny(zones!!, it.second.place, Geodesy) })
            val hidden = (0 until 800).filter { Zones.insideAny(zones!!, point(it).place, Geodesy) }
            assertTrue("on both sides of the server's number", hidden.first() in 501..599 && hidden.last() > 600)
            assertEquals("${hidden.first()}-599", server.callsOf("deletePoints").single().detail)
            assertEquals("every other point is there once", 800 - hidden.size, trip.points.size)
            assertEquals(trip.points.size, trip.points.distinctBy { it.second.t }.size)
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a lost checkpoint and a closed app do not keep the walk from going on`() =
        rig {
            doubtful(points = 800)
            elsewhere(to = 600)
            server.loseReply("put")
            rounds(1)
            assertEquals("nothing is known of it", 0L to 500, walk("w1").run { uploadEpoch to maybeSentTo })
            rounds(1, by = restarted())
            assertEquals((0 until 800).toList(), stored())
            assertEquals(2L, walk("w1").uploadEpoch)
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a checkpoint that comes after the account changed is kept for the walk, and nothing is sent as the other`() =
        rig {
            doubtful(points = 800)
            elsewhere(to = 600)
            server.onCall = { if (it.op == "put") login = Login("tok-a2", "a2") }
            rounds(1)
            assertEquals(listOf("put"), server.calls.map { it.op })
            server.onCall = {}
            login = Login("tok-a1", "a1")
            rounds(1)
            assertEquals(listOf("tok-a1"), server.calls.map { it.token }.distinct())
            assertEquals((0 until 800).toList(), stored())
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a rejected retry cannot renumber a batch still in flight without a fence`() =
        rig { _ ->
            seed("w1", 5)
            server.fail("points", Reply(0))
            uploader.flush()
            server.fail("points", refusal(422, "api.error.invalid", "errors" to json("points.2.lat" to listOf("x"))))
            restarted().flush()
            val trip = server.trips.getValue("w1")
            assertEquals(1L, trip.uploadEpoch)
            assertEquals(listOf(0, 1, 3, 4).map { rigPoint(it).t }, trip.points.map { it.second.t })
        }

    @Test
    fun `a rejection outside the uncertain batch does not clear its bound`() =
        rig { _ ->
            seed("w1", 6, build = { it.copy(created = true, putSent = true, maybeSentTo = 3) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START)
            server.fail("points", refusal(422, "api.error.invalid", "errors" to json("points.5.lat" to listOf("x"))))
            server.onCall = { if (it.op == "points") zones = null }
            uploader.flush()
            assertEquals(3, walk("w1").maybeSentTo)
            assertEquals(5, stores.queue.length("w1"))
            assertTrue(server.callsOf("put").isEmpty())
        }

    @Test
    fun `a 422 that names a point drops it for good and numbers the rest again`() =
        rig { _ ->
            seed("w1", 5)
            server.fail("points", refusal(422, "api.error.invalid", "errors" to json("points.2.lat" to listOf("api.error.invalid"))))
            uploader.tick()
            // The third point (n = 2) is gone, and the others are numbered 0 to 3 without a hole.
            assertEquals(
                listOf(0, 1, 2, 3),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
            assertEquals(
                listOf(0, 1, 3, 4).map { rigPoint(it).t },
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.second.t },
            )
            assertNull(walk("w1").failed)
        }

    @Test
    fun `a 422 about the numbering reads where the server stands, and a walk it does not mend waits alone`() =
        rig { _ ->
            seed("bad", 2)
            seed("good", 2, startedAtMs = TestClock.START + 1)
            server.fail("points", refusal(422, "api.error.invalid", "errors" to json("seq" to listOf("api.error.invalid"))), times = 4)
            uploader.tick()
            // Re-read by a repeated PUT three times, then the walk waits; the round goes on with the next walk.
            assertEquals(4, server.callsOf("put").count { it.uuid == "bad" })
            assertNull(walk("bad").failed)
            assertTrue(walk("good").endSent)
            assertFalse(walk("bad").endSent)
            // Not the network's wait: the round is not paused.
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            clock.advance(15_000)
            uploader.tick()
            assertTrue(walk("bad").endSent)
            assertEquals(
                listOf(0, 1),
                server.trips
                    .getValue("bad")
                    .points
                    .map { it.first },
            )
        }

    @Test
    fun `a 422 that names nothing is no refusal of the trip, and drops nothing`() =
        rig { _ ->
            seed("w1", 3)
            server.fail("points", refusal(422, "api.error.invalid"))
            uploader.tick()
            assertEquals(3, stores.queue.length("w1"))
            assertNull(walk("w1").failed)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Refusals of the trip itself

    @Test
    fun `a 4xx of the PUT rejects the walk, says so, leaves it alone and goes on with the next`() =
        rig { _ ->
            seed("bad", 2)
            seed("good", 2, startedAtMs = TestClock.START + 1)
            server.fail("put", refusal(403, "api.error.forbidden"))
            uploader.tick()
            assertEquals(listOf<SyncEvent>(SyncEvent.Failed("bad")), events)
            assertEquals(UploadFailure.REJECTED, walk("bad").failed)
            assertTrue(walk("good").endSent)
            // The GPX is still there: the walk and its queue stay.
            assertEquals(2, stores.queue.length("bad"))
            val calls = server.calls.size
            uploader.tick()
            assertEquals(calls, server.calls.size)
        }

    @Test
    fun `a 4xx of the end rejects the walk`() =
        rig { _ ->
            seed("w1", 2)
            server.fail("end", refusal(422, "api.error.invalid"))
            uploader.tick()
            assertEquals(UploadFailure.REJECTED, walk("w1").failed)
            assertEquals(listOf<SyncEvent>(SyncEvent.Failed("w1")), events)
        }

    @Test
    fun `a name the server would refuse is tidied before the end is sent, so the end is accepted`() =
        rig { _ ->
            // A walk saved by an older build, or written by any path that did not tidy: 121 characters and a line break.
            seed("w1", 2, build = { it.copy(typedName = "x".repeat(121) + "\n") })
            uploader.tick()
            assertNull(walk("w1").failed)
            assertTrue(walk("w1").endSent)
            assertEquals("x".repeat(120), server.trips.getValue("w1").typedName)
            assertEquals(1, server.callsOf("end").size)
        }

    @Test
    fun `a 422 of the end that names only the name sends the end again without it, and the walk is not rejected`() =
        rig { _ ->
            seed("w1", 2, build = { it.copy(typedName = "Min tur") })
            // Whatever the server finds wrong with a name the device thought fine: the trip must not stay running for it.
            server.fail("end", Reply(422, json("message" to "api.error.invalid", "errors" to json("name" to listOf("api.error.invalid")))))
            uploader.tick()
            assertNull(walk("w1").failed)
            assertTrue(walk("w1").endSent)
            assertEquals(2, server.callsOf("end").size)
            assertNull("the second end carries no name", server.trips.getValue("w1").typedName)
            assertEquals("the server named it", server.serverName, server.trips.getValue("w1").name)
            assertNull("the refused name is not shown as the trip's", walk("w1").typedName)
            assertTrue(events.none { it is SyncEvent.Failed })
        }

    @Test
    fun `a 422 of the end that names something besides the name still rejects the walk`() =
        rig { _ ->
            seed("w1", 2, build = { it.copy(typedName = "Min tur") })
            val errors = json("name" to listOf("x"), "ended_at_ms" to listOf("api.error.invalid"))
            server.fail("end", Reply(422, json("message" to "api.error.invalid", "errors" to errors)))
            uploader.tick()
            assertEquals(UploadFailure.REJECTED, walk("w1").failed)
            assertEquals(1, server.callsOf("end").size)
        }

    @Test
    fun `a 4xx of a batch is waited out by that walk alone and marks nothing`() =
        rig { _ ->
            seed("odd", 2)
            seed("good", 2, startedAtMs = TestClock.START + 1)
            server.fail("points", refusal(403, "api.error.forbidden"))
            uploader.tick()
            assertNull(walk("odd").failed)
            assertTrue(events.isEmpty())
            assertTrue(walk("good").endSent)
            clock.advance(15_000)
            uploader.tick()
            assertTrue(walk("odd").endSent)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R19: the last gate, the account, the originals

    @Test
    fun `a point inside a zone stored now never goes up, whatever put it in the queue`() =
        rig { _ ->
            seed("w1", 6)
            // A zone that appeared after the points were queued: it covers point 2 and 3.
            val inside = Fix(t = TestClock.START + 2_000, lat = 61.0, lon = 11.0)
            stores.queue.remove("w1", listOf(2, 3))
            stores.queue.append("w1", QueueEntry(2, inside))
            stores.queue.append("w1", QueueEntry(3, inside.copy(t = inside.t + 1_000)))
            zones = listOf(Zone(1, 61.0, 11.0, 150.0, null, 0.0, 0.3))
            uploader.tick()
            val sent =
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.second }
            assertTrue(sent.none { it.lat == 61.0 })
            assertEquals(listOf(0, 1, 4, 5).map { rigPoint(it).t }, sent.map { it.t })
            // The server learns a break and nothing else: the point after the cut starts a new segment, and seq has no hole.
            assertEquals(
                listOf(0, 1, 2, 3),
                server.trips
                    .getValue("w1")
                    .points
                    .map { it.first },
            )
            assertEquals(listOf(2), server.trips.getValue("w1").breaks)
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `the cut leaves a break on the first point kept after it, and not at the start`() =
        rig { _ ->
            seed("w1", 0)
            // Points 0 and 1 are inside the zone (60 N 10 E is its place), 2 and 3 are not, 4 is inside again and 5 is out.
            val lats = listOf(60.0, 60.0001, 60.5, 60.6, 60.0002, 60.7)
            lats.forEachIndexed {
                i,
                lat,
                ->
                stores.queue.append("w1", QueueEntry(i, Fix(t = TestClock.START + i * 1_000L, lat = lat, lon = 10.0)))
            }
            zones = listOf(zoneAt(0.0, radius = 100.0))
            uploader.tick()
            val trip = server.trips.getValue("w1")
            assertEquals(listOf(60.5, 60.6, 60.7), trip.points.map { it.second.lat })
            assertEquals(listOf(0, 1, 2), trip.points.map { it.first })
            // No break at the start (nothing stood before it); one where the cut took a point between 60.6 and 60.7.
            assertEquals(listOf(2), trip.breaks)
        }

    @Test
    fun `when the zones cannot be read nothing is sent and nothing is marked`() =
        rig { _ ->
            seed("w1", 3)
            zones = null
            uploader.tick()
            assertEquals(emptyList<FakeServer.Call>(), server.calls)
            assertNull(walk("w1").failed)
            assertEquals(3, stores.queue.length("w1"))
            zones = emptyList()
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a zone that is not whole stops every point at the gate`() =
        rig { _ ->
            seed("w1", 3)
            zones = listOf(Zone(1, Double.NaN, 11.0, Double.NaN, null, Double.NaN, Double.NaN))
            uploader.tick()
            assertTrue(
                server.trips["w1"]
                    ?.points
                    .orEmpty()
                    .isEmpty(),
            )
            assertTrue(server.calls.isEmpty())
            assertEquals(3, stores.queue.length("w1"))
            zones = emptyList()
            uploader.tick()
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a second zone saved while a fence is in flight defers settlement until both can be checked`() =
        rig { _ ->
            seed("w1", 50)
            server.loseReply("points")
            uploader.flush()
            clock.advance(90_000)
            val end = rigPoint(49)
            val both = listOf(zoneAt(0.0, radius = 100.0), Zone(2, end.lat, end.lon, 100.0, null, 0.0, 0.3))
            zones = both.take(1)
            server.onCall = { if (it.op == "put") zones = both }
            restarted().flush()
            assertEquals(clock.now(), server.fenceTime)
            assertEquals(50, walk("w1").maybeSentTo)
            assertEquals(0, walk("w1").nextSeq)
            assertTrue(server.callsOf("deletePoints").isEmpty())
            server.onCall = { if (it.op == "put") zones = null }
            restarted().flush()
            assertEquals(50, walk("w1").maybeSentTo)
            assertTrue(server.callsOf("end").isEmpty())
            server.onCall = {}
            zones = both
            restarted().flush()
            val trip = server.trips.getValue("w1")
            assertTrue(trip.points.isNotEmpty())
            assertTrue(trip.points.none { Zones.insideAny(both, it.second.place, Geodesy) })
            assertEquals(
                trip.points
                    .last()
                    .second.t,
                trip.endedAtMs,
            )
        }

    /** Three moving fixes followed by three still fixes. The first three may already be confirmed. */
    private suspend fun Rig.standing(
        scope: TestScope,
        confirm: Boolean,
    ): Recorder {
        val feed = FakeFeed()
        val recorder = testRecorder(stores, scope.backgroundScope, clock, feed)
        recorder.start()

        suspend fun take(
            seconds: Long,
            metres: Double,
        ) {
            val fix = fixAt(seconds, metres)
            clock.ms = fix.t
            feed.deliver(fix)
            recorder.idle()
        }
        take(0, 0.0)
        take(10, 100.0)
        take(20, 200.0)
        if (confirm) uploader.flush()
        take(620, 205.0)
        take(1220, 200.0)
        take(1820, 203.0)
        assertTrue(recorder.state.value.still)
        return recorder
    }

    @Test
    fun `stopping where movement ended keeps confirmed points before a deleted tail`() =
        rig { scope ->
            val recorder = standing(scope, confirm = true)
            server.loseReply("points")
            uploader.flush()
            zones = listOf(zoneAt(203.0, radius = 100.0))
            restarted().flush()
            recorder.askStillStop()
            val uuid = recorder.stillStop()!!.uuid
            restarted().flush()
            val trip = server.trips.getValue(uuid)
            assertEquals(listOf(0, 1, 2), trip.points.map { it.first })
            assertEquals(fixAt(20).t, trip.endedAtMs)
        }

    @Test
    fun `a still stop settles a longer committed batch and cuts the newly hidden end of the retained queue`() =
        rig { scope ->
            val recorder = standing(scope, confirm = false)
            server.loseReply("points")
            uploader.flush()
            zones = listOf(zoneAt(203.0, radius = 100.0))
            recorder.askStillStop()
            val uuid = recorder.stillStop()!!.uuid
            restarted().flush()
            val trip = server.trips.getValue(uuid)
            assertEquals(6, trip.nextSeq)
            assertEquals(listOf(0, 1), trip.points.map { it.first })
            assertEquals(fixAt(10).t, trip.endedAtMs)
        }

    @Test
    fun `a still stop fences the delayed batch before deleting the discarded stretch`() =
        rig { scope ->
            val recorder = standing(scope, confirm = false)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            val delayed = stores.queue.range(uuid, 0, 6).mapIndexed { i, entry -> NumberedPoint(i, entry) }
            server.fail("points", Reply(0))
            uploader.flush()
            recorder.askStillStop()
            recorder.stillStop()
            server.calls.clear()
            server.loseReply("put")
            restarted().flush()
            assertEquals(listOf("put"), server.calls.map { it.op })
            assertEquals(6, walk(uuid).maybeSentTo)
            restarted().flush()
            assertEquals(409, server.points("tok-a1", uuid, delayed).status)
            val trip = server.trips.getValue(uuid)
            assertEquals(listOf(0, 1, 2), trip.points.map { it.first })
            assertEquals(fixAt(20).t, trip.endedAtMs)
        }

    @Test
    fun `a delayed batch cannot claim the recut positions even across a restart`() =
        rig { _ ->
            seed("w1", 30)
            val old = stores.queue.range("w1", 0, 30).mapIndexed { i, entry -> NumberedPoint(i, entry) }
            server.fail("points", Reply(0))
            uploader.flush()
            zones = listOf(zoneAt(0.0, radius = 100.0))
            server.fail("points", Reply(0))
            restarted().flush()
            assertEquals(1L, walk("w1").uploadEpoch)
            assertEquals(409, server.points("tok-a1", "w1", old).status)
            restarted().flush()
            val trip = server.trips.getValue("w1")
            assertTrue(trip.points.size in 1..29)
            assertEquals(trip.points.size, trip.nextSeq)
            assertEquals(rigPoint(29).t, trip.endedAtMs)
            assertTrue(trip.points.none { Zones.insideAny(zones!!, it.second.place, Geodesy) })
        }

    @Test
    fun `an uncertain hidden tail is deleted before the visible end is sent even after a lost delete reply`() =
        rig { _ ->
            seed("w1", 30)
            server.loseReply("points")
            uploader.flush()
            val end = rigPoint(29)
            zones = listOf(Zone(1, end.lat, end.lon, 100.0, null, 0.0, 0.3))
            server.loseReply("deletePoints")
            restarted().flush()
            assertTrue(walk("w1").pendingDeletes.isNotEmpty())
            assertTrue(server.callsOf("end").isEmpty())
            restarted().flush()
            val trip = server.trips.getValue("w1")
            assertEquals(30, trip.nextSeq)
            assertTrue(trip.points.size in 1..29)
            assertEquals(
                trip.points
                    .last()
                    .second.t,
                trip.endedAtMs,
            )
            assertEquals(2, server.callsOf("deletePoints").size)
        }

    @Test
    fun `a new zone reaches only the batch in doubt and the next upload starts a new segment`() =
        rig { _ ->
            seed("w1", 6, running = true, build = { it.copy(created = true, putSent = true, nextSeq = 3) })
            val trip = FakeServer.Trip("w1", TestClock.START, nextSeq = 3, points = (0..2).map { it to rigPoint(it) }.toMutableList())
            server.trips["w1"] = trip
            server.loseReply("points")
            uploader.flush()
            zones = listOf(zoneAt(0.0, radius = 100.0))
            restarted().flush()
            assertEquals(listOf(0, 1, 2), trip.points.map { it.first })
            assertEquals(6, walk("w1").nextSeq)
            stores.queue.append("w1", QueueEntry(6, rigPoint(40)))
            restarted().flush()
            assertEquals(listOf(0, 1, 2, 6), trip.points.map { it.first })
            assertEquals(listOf(6), trip.breaks)
        }

    @Test
    fun `a late batch refused for a newer epoch starts the walk again past the epoch that the refusal names`() =
        rig { _ ->
            val refusal = serverAnswer("upload-conflict")
            val epoch = refusal.getLong("upload_epoch")
            seed("w1", 5, build = { it.copy(putSent = true, created = true, nextSeq = 3) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START, nextSeq = refusal.getInt("next_seq"), uploadEpoch = epoch)
            server.fail("points", Reply(409, refusal))
            uploader.flush()
            assertEquals(listOf("3,4", "0,1,2,3,4"), server.callsOf("points").map { it.detail })
            assertEquals(epoch + 1, walk("w1").uploadEpoch)
            assertEquals((0 until 5).toList(), stored())
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a late batch refused in its own epoch goes on from the number that the refusal names`() =
        rig { _ ->
            val refusal = serverAnswer("upload-conflict")
            val epoch = refusal.getLong("upload_epoch")
            seed("w1", 5, build = { it.copy(putSent = true, created = true, nextSeq = 3, uploadEpoch = epoch) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START, nextSeq = refusal.getInt("next_seq"), uploadEpoch = epoch)
            server.fail("points", Reply(409, refusal))
            uploader.flush()
            assertEquals(listOf("3,4", "0,1,2,3,4"), server.callsOf("points").map { it.detail })
            assertEquals(epoch, walk("w1").uploadEpoch)
            assertEquals((0 until 5).toList(), stored())
        }

    @Test
    fun `an epoch conflict is not an acknowledgement of the submitted batch`() =
        rig { _ ->
            seed("w1", 5, build = { it.copy(putSent = true, created = true) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START, uploadEpoch = 7)
            uploader.flush()
            assertEquals(listOf("points", "put", "points", "end"), server.calls.map { it.op })
            assertEquals(8L, walk("w1").uploadEpoch)
            assertEquals(
                5,
                server.trips
                    .getValue("w1")
                    .points.size,
            )
        }

    @Test
    fun `a checkpoint without an upload fence leaves the uncertain prefix untouched`() =
        rig { _ ->
            seed("w1", 5, build = { it.copy(putSent = true, created = true, maybeSentTo = 5) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START)
            server.fail("put", Reply(200, json("trip" to json("next_seq" to 0))))
            zones = listOf(zoneAt(0.0, radius = 100.0))
            uploader.flush()
            assertEquals(listOf("put"), server.calls.map { it.op })
            assertEquals(5, stores.queue.length("w1"))
            assertEquals(5, walk("w1").maybeSentTo)
            assertFalse(walk("w1").endSent)
        }

    @Test
    fun `a newly empty upload drops only its server reservation even if the first delete answer is lost`() =
        rig { _ ->
            seed("w1", 3, build = { it.copy(putSent = true, created = true) })
            server.trips["w1"] = FakeServer.Trip("w1", TestClock.START)
            server.loseReply("deleteTrip")
            zones = listOf(zoneAt(0.0, radius = 100.0))
            uploader.flush()
            assertFalse(walk("w1").created)
            assertFalse(walk("w1").endSent)
            restarted().flush()
            assertEquals(listOf("deleteTrip", "deleteTrip"), server.calls.map { it.op })
            assertTrue(walk("w1").endSent)
            assertFalse(walk("w1").putSent)
            assertNull(walk("w1").failed)
        }

    @Test
    fun `when a reply may have been lost the server is asked where it stands before the queue is cut`() =
        rig { _ ->
            seed("w1", 4, build = { it.copy(created = true, putSent = true, nextSeq = 0, maybeSentTo = 4) })
            // The server already holds all four (the earlier reply was lost). A zone now covers all four.
            server.trips["w1"] =
                FakeServer.Trip("w1", TestClock.START, nextSeq = 4, points = (0 until 4).map { it to rigPoint(it) }.toMutableList())
            val covered = rigPoint(3)
            zones = listOf(Zone(1, covered.lat, covered.lon, 100.0, null, 0.0, 0.3))
            uploader.tick()
            assertEquals(listOf("put", "deletePoints", "deleteTrip"), server.calls.map { it.op })
            assertEquals(4, walk("w1").nextSeq)
            assertNull(server.trips["w1"])
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a walk is never sent with another account's token`() =
        rig { _ ->
            seed("mine", 2, owner = "a1")
            seed("theirs", 2, owner = "a2")
            uploader.tick()
            assertTrue(server.calls.all { it.token == "tok-a1" })
            assertEquals(setOf("mine"), server.calls.mapNotNull { it.uuid }.toSet())
            assertFalse(walk("theirs").putSent)
            // Signed in as a2 now: the same in the other direction.
            server.calls.clear()
            login = Login("tok-a2", "a2")
            uploader.tick()
            assertEquals(setOf("theirs"), server.calls.mapNotNull { it.uuid }.toSet())
            assertTrue(server.calls.all { it.token == "tok-a2" })
        }

    @Test
    fun `an answer that comes while another account is signed in is not believed`() =
        rig { _ ->
            seed("w1", 2)
            // The person signs out and in as a2 while the PUT is on its way, and the answer is a 404.
            server.fail("put", refusal(404, "api.error.not_found"))
            server.onCall = { if (it.op == "put") login = Login("tok-a2", "a2") }
            uploader.tick()
            // a1's walk is not marked gone, not rekeyed, not rejected: the 404 was for a1's token, and it says nothing now.
            assertNull(walk("w1").failed)
            assertTrue(events.isEmpty())
            assertEquals(2, stores.queue.length("w1"))
            assertEquals(1, server.calls.size)
        }

    @Test
    fun `a late plain 401 for a token that is no longer current says nothing about the new login`() =
        rig { _ ->
            seed("w1", 2)
            server.fail("put", refusal(401, "api.error.unauthenticated"))
            server.onCall = { if (it.op == "put") login = Login("tok-a1-new", "a1") }
            uploader.tick()
            assertTrue(events.isEmpty())
            assertEquals(false, uploader.state.value.status == SyncState.Status.SIGN_IN)
            server.onCall = {}
            uploader.flush()
            assertTrue(walk("w1").endSent)
            assertEquals("tok-a1-new", server.calls.last().token)
        }

    @Test
    fun `a plain 401 under another account does not stop the account that is signed in now`() =
        rig { _ ->
            seed("w1", 2)
            server.fail("put", refusal(401, "api.error.unauthenticated"))
            server.onCall = { if (it.op == "put") login = Login("tok-a2", "a2") }
            uploader.tick()
            assertTrue(events.isEmpty())
            assertNotNull(stores.walks.walk("w1"))
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Discards, and a stretch taken back

    @Test
    fun `a discarded trip's delete goes before any batch, and 204 and 404 both settle it`() =
        rig { _ ->
            seed("w1", 2)
            stores.walks.queueDiscard("a1", "gone-1")
            stores.walks.queueDiscard("a1", "gone-2")
            server.trips["gone-1"] = FakeServer.Trip("gone-1", TestClock.START)
            uploader.tick()
            assertEquals(listOf("deleteTrip", "deleteTrip", "put", "points", "end"), server.calls.map { it.op })
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards("a1"))
            assertFalse(server.trips.containsKey("gone-1"))
        }

    @Test
    fun `a discard is sent when the mode is never, and not for a guest or another account's login`() =
        rig { _ ->
            settings = DeviceSettings(upload = UploadMode.NEVER)
            stores.walks.queueDiscard("a1", "x")
            stores.walks.queueDiscard("a2", "y")
            uploader.tick()
            assertEquals(listOf("x"), server.callsOf("deleteTrip").map { it.uuid })
            assertEquals(listOf("y"), stores.walks.pendingDiscards("a2"))
            login = null
            uploader.tick()
            assertEquals(1, server.calls.size)
        }

    @Test
    fun `a discard that cannot be told waits and tries again, and holds the round meanwhile`() =
        rig { _ ->
            seed("w1", 1)
            stores.walks.queueDiscard("a1", "x")
            server.fail("deleteTrip", Reply(0))
            uploader.tick()
            assertEquals(listOf("x"), stores.walks.pendingDiscards("a1"))
            assertEquals(SyncState.Status.WAITING, uploader.state.value.status)
            assertEquals(listOf("deleteTrip"), server.calls.map { it.op })
            clock.advance(15_000)
            uploader.tick()
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards("a1"))
            assertTrue(walk("w1").endSent)
        }

    @Test
    fun `a discard's walk goes off the device before its delete is sent`() =
        rig { _ ->
            seed("x", 2)
            stores.walks.queueDiscard("a1", "x")
            server.onCall =
                {
                    if (it.op ==
                        "deleteTrip"
                    ) {
                        order +=
                            if (runCatching { kotlinx.coroutines.runBlocking { stores.walks.walk("x") } }.getOrNull() ==
                                null
                            ) {
                                "gone"
                            } else {
                                "still-there"
                            }
                    }
                }
            uploader.tick()
            assertEquals(listOf("gone"), order)
            assertTrue(server.callsOf("put").isEmpty())
        }

    @Test
    fun `a stretch the person took back is deleted on the server before anything else, a hundred pairs at a time`() =
        rig { _ ->
            seed("w1", 2, build = {
                it.copy(
                    created = true,
                    putSent = true,
                    nextSeq = 2,
                    pendingDeletes =
                        (0 until 250).map {
                            SeqRange(
                                it * 2,
                                it * 2,
                            )
                        },
                )
            })
            server.trips["w1"] =
                FakeServer.Trip("w1", TestClock.START, nextSeq = 2, points = (0 until 2).map { it to rigPoint(it) }.toMutableList())
            uploader.tick()
            assertEquals(listOf(100, 100, 50), server.callsOf("deletePoints").map { it.detail.split(',').size })
            assertEquals(
                "0-0,2-2",
                server
                    .callsOf("deletePoints")
                    .first()
                    .detail
                    .split(',')
                    .take(2)
                    .joinToString(","),
            )
            assertEquals("deletePoints", server.calls.first().op)
            assertTrue(walk("w1").pendingDeletes.isEmpty())
            assertTrue(walk("w1").endSent)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The round: one at a time, and what it shows

    @Test
    fun `exclusive work waits for the request that is out, and the round goes on after it`() =
        rig { scope ->
            seed("w1", 2)
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val log = mutableListOf<String>()
            // A server that holds the PUT's answer until the test lets it go: the round is in flight.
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
            val lock = Mutex()
            val uploader =
                Uploader(
                    UploaderDeps(
                        walks = stores.walks,
                        queue = stores.queue,
                        api = slow,
                        login = { login },
                        clock = clock,
                        uuid = { "n" },
                        settings = { settings },
                        zones = { zones },
                        io = Dispatchers.Unconfined,
                        lock = lock,
                    ),
                )
            val round =
                scope.launch {
                    uploader.tick()
                    log += "round done"
                }
            reached.await()
            val exclusive = scope.launch { uploader.exclusive { log += "exclusive after ${server.calls.map { it.op }}" } }
            // Another beat while the round runs: it joins, it does not start a second round.
            val beat =
                scope.launch {
                    uploader.tick()
                    log += "beat done"
                }
            scope.testScheduler.runCurrent()
            assertTrue(log.isEmpty())
            release.complete(Unit)
            round.join()
            exclusive.join()
            beat.join()
            assertEquals(listOf("beat done", "exclusive after [put]", "round done"), log.sorted())
            assertEquals("the round stands back for it", "exclusive after [put]", log.first())
            assertEquals(listOf("put", "points", "end"), server.calls.map { it.op })
        }

    @Test
    fun `the state counts what is waiting and says sending, waiting or idle`() =
        rig { _ ->
            seed("w1", 3)
            uploader.refresh()
            assertEquals(3, uploader.state.value.waiting)
            assertEquals(SyncState.Status.IDLE, uploader.state.value.status)
            uploader.tick()
            assertEquals(0, uploader.state.value.waiting)
        }

    @Test
    fun `a walk the upload failed on is not counted as waiting`() =
        rig { _ ->
            seed("w1", 3, build = { it.copy(failed = UploadFailure.REJECTED) })
            uploader.refresh()
            assertEquals(0, uploader.state.value.waiting)
        }

    @Test
    fun `the login is read at each request`() =
        rig { _ ->
            seed("w1", 2)
            val tokens = mutableListOf<String>()
            server.onCall = { tokens += it.token }
            uploader.tick()
            assertEquals(listOf("tok-a1", "tok-a1", "tok-a1"), tokens)
            assertNotNull(login)
        }
}
