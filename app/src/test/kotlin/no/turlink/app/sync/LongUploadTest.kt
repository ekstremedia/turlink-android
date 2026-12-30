package no.turlink.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Clock
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Fix
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A long upload of older walks beside a walk that is shared live (R11, D72): the lease is 60 seconds, and an upload of some thousand
 * points on a slow connection takes minutes. The service's own beat drives both, every request takes the test's time, and the points
 * are made up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LongUploadTest {
    private class Rig(
        private val test: TestScope,
    ) {
        val stores = MemoryStores()
        val clock = Clock { TestClock.START + test.testScheduler.currentTime }
        val server = FakeServer().also { it.now = clock::now }

        /** How long each request takes, the upload's and the sharing's. */
        var slow = 0L
        private val api =
            object : TripApi by server {
                override suspend fun put(
                    token: String,
                    uuid: String,
                    startedAtMs: Long,
                    utcOffsetS: Int,
                    live: LivePut?,
                    fenceUpload: Boolean,
                ): Reply {
                    delay(slow)
                    return server.put(token, uuid, startedAtMs, utcOffsetS, live, fenceUpload)
                }

                override suspend fun points(
                    token: String,
                    uuid: String,
                    points: List<NumberedPoint>,
                    live: LiveBatch?,
                    uploadEpoch: Long,
                ): Reply {
                    delay(slow)
                    return server.points(token, uuid, points, live, uploadEpoch)
                }

                override suspend fun deleteTrip(
                    token: String,
                    uuid: String,
                ): Reply {
                    delay(slow)
                    return server.deleteTrip(token, uuid)
                }

                override suspend fun end(
                    token: String,
                    uuid: String,
                    endedAtMs: Long,
                    lang: String,
                    name: String?,
                ): Reply {
                    delay(slow)
                    return server.end(token, uuid, endedAtMs, lang, name)
                }

                override suspend fun deletePoints(
                    token: String,
                    uuid: String,
                    ranges: String,
                ): Reply {
                    delay(slow)
                    return server.deletePoints(token, uuid, ranges)
                }
            }
        private val liveApi =
            object : LiveOwnerApi {
                override suspend fun liveState(
                    token: String,
                    uuid: String,
                ): Reply {
                    delay(slow)
                    return server.liveState(token, uuid)
                }

                override suspend fun liveConfirm(
                    token: String,
                    uuid: String,
                    proof: ShareProof,
                    choice: LiveChoice,
                    eligible: String,
                    confirmation: String,
                ): Reply {
                    delay(slow)
                    return server.liveConfirm(token, uuid, proof, choice, eligible, confirmation)
                }

                override suspend fun liveRenew(
                    token: String,
                    uuid: String,
                    proof: ShareProof,
                    pulse: Long,
                ): Reply {
                    delay(slow)
                    return server.liveRenew(token, uuid, proof, pulse)
                }

                override suspend fun liveStop(
                    token: String,
                    uuid: String,
                    generation: String,
                    epoch: Long,
                ): Reply {
                    delay(slow)
                    return server.liveStop(token, uuid, generation, epoch)
                }
            }
        private val login = Login("tok-a1", "a1")
        private var uuids = 0
        lateinit var sharing: LiveSharing
        val uploader: Uploader =
            Uploader(
                UploaderDeps(
                    walks = stores.walks,
                    queue = stores.queue,
                    api = api,
                    login = { login },
                    clock = clock,
                    uuid = { "new-${++uuids}" },
                    settings = { DeviceSettings() },
                    zones = { emptyList() },
                    io = Dispatchers.Unconfined,
                    lock = Mutex(),
                    sharing = { sharing.state.value.standing },
                    stops = { sharing.stopHeld() },
                    stopped = { sharing.holdsStop(it) },
                ),
            )

        init {
            sharing =
                LiveSharing(
                    SharingDeps(
                        walks = stores.walks,
                        queue = stores.queue,
                        api = liveApi,
                        login = { login },
                        clock = clock,
                        elapsed = { test.testScheduler.currentTime },
                        settings = { DeviceSettings() },
                        barred = { false },
                        zones = { emptyList() },
                        uuid = { "confirmation-${++uuids}" },
                        refused = { _, _ -> },
                        stopOwed = {},
                        io = Dispatchers.Unconfined,
                    ),
                    uploader,
                )
        }

        suspend fun move(
            uuid: String,
            points: Int,
        ) {
            val from = stores.queue.length(uuid)
            repeat(points) {
                stores.queue.append(uuid, QueueEntry(from + it, Fix(t = clock.now(), lat = 60.0 + it / 100_000.0, lon = 10.0)))
            }
        }

        /** An ended walk of the account from long before, with [points] that never went up. */
        suspend fun older(
            uuid: String,
            points: Int,
            startedAtMs: Long = TestClock.START - 90_000_000,
        ) {
            stores.walks.putWalk(Walk(uuid, "a1", startedAtMs, running = false, endedAtMs = startedAtMs + 10_000))
            move(uuid, points)
        }

        /** The walk being recorded, up on the server and shared with a friend. */
        suspend fun shared() {
            stores.walks.putWalk(Walk("w1", "a1", TestClock.START, running = true, utcOffsetS = 3_600, lang = "nb"))
            move("w1", 3)
            uploader.flush()
            assertEquals(ShareResult.SHARED, sharing.share("w1", listOf(7), all = false))
        }

        /** The person walks on: a position every three seconds, whatever the upload does. */
        fun walkOn() {
            test.backgroundScope.launch {
                while (true) {
                    delay(3_000)
                    move("w1", 1)
                }
            }
        }

        /** The service's beats, while the person walks on. */
        fun serve() {
            walkOn()
            val beat = SyncBeat(test.backgroundScope, uploader, sharing)
            test.backgroundScope.launch {
                while (true) {
                    delay(5_000)
                    beat.beat(upload = true)
                }
            }
        }

        fun seenByFriends() =
            server.trips
                .getValue("w1")
                .sharing
                .run { audience.isNotEmpty() && sourceUntilMs > clock.now() }

        suspend fun sent(uuid: String) = stores.walks.walk(uuid)!!.endSent
    }

    private fun rig(block: suspend TestScope.(Rig) -> Unit) = runTest { block(Rig(this)) }

    /** [seconds] of the service's time, with [look] at each. */
    private suspend fun TestScope.pass(
        seconds: Int,
        look: suspend (Int) -> Unit = {},
    ) = repeat(seconds) {
        advanceTimeBy(1_000)
        runCurrent()
        look(it + 1)
    }

    @Test
    fun `a walk stays shared through a long upload of an older one, which goes up whole`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 10_000)
            rig.slow = 8_000
            rig.serve()
            // Most of the connection's time is the shared walk's own.
            pass(720) { second ->
                assertTrue("friends see it after $second s", rig.seenByFriends())
                assertEquals("after $second s", SharePhase.SHARING, rig.sharing.state.value.phase)
            }
            assertTrue(rig.sent("old"))
            assertEquals(
                10_000,
                rig.server.trips
                    .getValue("old")
                    .points.size,
            )
            assertEquals("each batch once", 20, rig.server.callsOf("points").count { it.uuid == "old" })
        }

    /** The few points of the shared walk get through on any signal. They say nothing of how many it carries. */
    @Test
    fun `an older walk gets through a weak signal beside a walk that is shared`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 600)
            rig.server.carries = 130
            rig.slow = 1_000
            rig.serve()
            pass(1_800)
            assertTrue(rig.sent("old"))
            assertTrue(rig.seenByFriends())
        }

    /** A request that takes longer than the next position: a round that sent whatever had come meanwhile would never end. */
    @Test
    fun `a walk stays shared on a connection where new points come faster than they are sent`() =
        rig { rig ->
            rig.shared()
            rig.slow = 8_000
            rig.serve()
            pass(300) { second -> assertEquals("after $second s", SharePhase.SHARING, rig.sharing.state.value.phase) }
            assertTrue(rig.seenByFriends())
            val waiting =
                rig.stores.queue.length("w1") -
                    rig.stores.walks
                        .walk("w1")!!
                        .nextSeq
            assertTrue("$waiting points wait", waiting <= 10)
        }

    @Test
    fun `a walk can be shared on such a connection`() =
        rig { rig ->
            rig.stores.walks.putWalk(Walk("w1", "a1", TestClock.START, running = true, utcOffsetS = 3_600, lang = "nb"))
            rig.move("w1", 3)
            rig.slow = 8_000
            rig.walkOn()
            var result: ShareResult? = null
            backgroundScope.launch { result = rig.sharing.share("w1", listOf(7), all = false) }
            pass(60)
            assertEquals(ShareResult.SHARED, result)
        }

    @Test
    fun `Stop in the middle of a long upload is sent after the request that is out`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 10_000)
            rig.slow = 8_000
            rig.serve()
            pass(30)
            backgroundScope.launch { rig.sharing.stop() }
            // The one that is out, the state it stops, and the Stop.
            pass(25)
            assertEquals(1, rig.server.callsOf("liveStop").size)
            assertFalse(rig.seenByFriends())
            assertFalse("the older walk is not through yet", rig.sent("old"))
            pass(400)
            assertTrue(rig.sent("old"))
        }

    @Test
    fun `many short walks and many deletes stand back as one long walk does`() =
        rig { rig ->
            rig.shared()
            repeat(6) { n ->
                rig.older("short-$n", 2, startedAtMs = TestClock.START - 90_000_000 + n)
                rig.older("gone-$n", 2, startedAtMs = TestClock.START - 80_000_000 + n)
                rig.stores.walks.updateWalk("gone-$n") { it.copy(putSent = true) }
                rig.stores.walks.discardWalk("gone-$n", "a1")
            }
            rig.slow = 8_000
            rig.serve()
            pass(800) { second -> assertTrue("friends see it after $second s", rig.seenByFriends()) }
            repeat(6) { assertTrue("short-$it", rig.sent("short-$it")) }
            assertEquals(6, rig.server.callsOf("deleteTrip").size)
        }

    /** The shared walk is due again after each of its own requests here, and a beat of the sharing always waits. */
    @Test
    fun `older walks and deletes get on also where the shared walk is always due`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 2_000)
            rig.older("gone", 2)
            rig.stores.walks.updateWalk("gone") { it.copy(putSent = true) }
            rig.stores.walks.discardWalk("gone", "a1")
            rig.slow = 11_000
            rig.serve()
            pass(500) { second -> assertTrue("friends see it after $second s", rig.seenByFriends()) }
            assertEquals(1, rig.server.callsOf("deleteTrip").size)
            assertTrue(rig.sent("old"))
        }

    /** The server says no to a number, whatever is read again: that walk waits on its own, and the ones behind it go up (R11). */
    @Test
    fun `a walk whose numbering does not mend waits on its own, also while others wait for the round`() =
        rig { rig ->
            rig.older("bad", 2, startedAtMs = TestClock.START - 95_000_000)
            rig.older("old", 2)
            rig.server.fail("points", Reply(422, JSONObject("""{"errors":{"points.0.seq":["api.error.invalid"]}}""")), times = 4)
            rig.slow = 1_000
            val round = backgroundScope.launch { rig.uploader.tick() }
            backgroundScope.launch { while (true) rig.uploader.exclusive { delay(100) } }
            pass(60)
            assertTrue("the round ends", round.isCompleted)
            assertFalse(rig.sent("bad"))
            assertTrue(rig.sent("old"))
        }

    /** The service is destroyed, or the worker is stopped, while the map's own tick waits for its round. */
    @Test
    fun `the round that waited sends the rest where the one before it was called off while it stood back`() =
        rig { rig ->
            rig.older("old", 5_000)
            rig.slow = 1_000
            val first = backgroundScope.launch { rig.uploader.tick() }
            // Asks for the lock before the second round does, so that it holds it when the first is called off.
            backgroundScope.launch { rig.uploader.exclusive { delay(5_000) } }
            runCurrent()
            val second = backgroundScope.launch { rig.uploader.tick() }
            pass(3)
            first.cancel()
            pass(20)
            assertTrue(second.isCompleted)
            assertTrue(rig.sent("old"))
        }

    @Test
    fun `the round that waited sends the rest where the one before it was called off during a request`() =
        rig { rig ->
            rig.older("old", 5_000)
            rig.slow = 1_000
            val first = backgroundScope.launch { rig.uploader.tick() }
            runCurrent()
            val second = backgroundScope.launch { rig.uploader.tick() }
            advanceTimeBy(2_500)
            first.cancel()
            pass(20)
            assertTrue(second.isCompleted)
            assertTrue(rig.sent("old"))
            assertEquals(SyncState(), rig.uploader.state.value)
        }

    @Test
    fun `the walk that is shared goes up before the older ones`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 3)
            rig.move("w1", 2)
            rig.server.calls.clear()
            rig.uploader.flush()
            assertEquals(listOf("w1", "old"), rig.server.callsOf("points").map { it.uuid })
        }

    @Test
    fun `a forced round comes to the older walks too, however often it stands back`() =
        rig { rig ->
            rig.shared()
            rig.older("old", 5_000)
            rig.slow = 8_000
            rig.serve()
            val flush = backgroundScope.launch { rig.uploader.flush() }
            pass(400)
            assertTrue(rig.sent("old"))
            assertTrue("and ends", flush.isCompleted)
            assertTrue(rig.seenByFriends())
        }

    /** The worker's and the map's: they read the state when their round is over, so it is over when everything is sent. */
    @Test
    fun `a round that stands back goes on until all is sent, also when the round that waited for it goes on instead`() =
        rig { rig ->
            rig.older("old", 5_000)
            rig.slow = 1_000
            val rounds =
                listOf(
                    backgroundScope.launch { rig.uploader.tick() },
                    backgroundScope.launch { rig.uploader.tick() },
                )
            val changes = mutableListOf<Long>()
            backgroundScope.launch {
                repeat(4) {
                    delay(1_500)
                    rig.uploader.exclusive { changes += testScheduler.currentTime }
                }
            }
            pass(8)
            assertEquals("each waited for one request at most", listOf(2_000L, 4_000L, 6_000L, 8_000L), changes)
            assertFalse(rig.sent("old"))
            rounds.forEach { it.join() }
            assertTrue(rig.sent("old"))
            assertEquals(SyncState(), rig.uploader.state.value)
            assertEquals("each batch once", 10, rig.server.callsOf("points").size)
        }

    @Test
    fun `what is sent before a confirmation is sent whole, whoever waits`() =
        rig { rig ->
            rig.stores.walks.putWalk(Walk("w1", "a1", TestClock.START, running = true, utcOffsetS = 3_600, lang = "nb"))
            rig.move("w1", 1_200)
            rig.slow = 1_000
            var left: Int? = null
            backgroundScope.launch {
                rig.uploader.exclusive {
                    rig.uploader.sendHeld("w1")
                    left = rig.stores.queue.length("w1") -
                        rig.stores.walks
                            .walk("w1")!!
                            .nextSeq
                }
            }
            backgroundScope.launch { rig.uploader.exclusive {} }
            pass(3)
            assertNull(left)
            pass(3)
            assertEquals(0, left)
        }
}
