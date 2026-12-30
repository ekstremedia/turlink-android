package no.turlink.app.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Fix
import no.turlink.app.recording.LiveEnd
import no.turlink.app.recording.LiveShare
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sharing one's own walk live (D72; `docs/app-api.md`, "Sharing my own walk" and "Hidden zones"): the walk's secret and revision
 * through the upload, the choice, the lease, Stop, and everything that must end it. The server is [FakeServer], the clock is the
 * test's, and the points are made up.
 */
class LiveSharingTest {
    private companion object {
        /** The trail and the position. */
        const val MASK = 3
    }

    @Suppress("ktlint:standard:function-signature")
    private class Rig {
        /** The choice for the walk the tests record. */
        suspend fun LiveSharing.share(friends: List<Int>, all: Boolean) = share("w1", friends, all)

        val stores = MemoryStores()
        val clock = TestClock()
        val server = FakeServer().also { it.now = { clock.now() } }
        var login: Login? = Login("tok-a1", "a1")
        var ended: Owner? = null
        var settings = DeviceSettings()
        var network = true
        var barred = false
        var zones: List<Zone>? = emptyList()
        val refused = mutableListOf<Owner>()

        /** How often the sharing has asked for a round to deliver a Stop. */
        var asked = 0

        /** The choice is durable but the request has not left the phone. */
        var beforeConfirmation: () -> Unit = {}

        /** Runs once during the next potentially suspending account lookup. */
        var atNextLogin: (() -> Unit)? = null
        private var uuids = 0
        private val lock = Mutex()
        lateinit var uploader: Uploader
        lateinit var sharing: LiveSharing

        /** When set, the next read of an account's walks by the sharing answers with this older one. */
        var stale: List<Walk>? = null

        /** The sharing's own writes, or reads, of the walks fail: a full disk, a broken database. */
        var failWrites = false
        var failReads = false

        private val walksAsSeen =
            object : WalkStore by stores.walks {
                override suspend fun walks(owner: Owner): List<Walk> {
                    check(!failReads) { "cannot read" }
                    return stale?.also { stale = null } ?: stores.walks.walks(owner)
                }

                override suspend fun walk(uuid: String): Walk? {
                    check(!failReads) { "cannot read" }
                    return stores.walks.walk(uuid)
                }

                override suspend fun updateWalk(
                    uuid: String,
                    change: (Walk) -> Walk,
                ): Walk? {
                    check(!failWrites) { "disk full" }
                    return stores.walks.updateWalk(uuid, change)
                }
            }

        init {
            start()
        }

        /** A new process over the same stores and server: what was only in memory is gone. */
        fun start() {
            uploader =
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
                        io = Dispatchers.Unconfined,
                        lock = lock,
                        sharing = { sharing.state.value.standing },
                        stops = { sharing.stopHeld() },
                        stopped = { sharing.holdsStop(it) },
                    ),
                )
            sharing =
                LiveSharing(
                    SharingDeps(
                        walks = walksAsSeen,
                        queue = stores.queue,
                        api = server,
                        login =
                            loginOf({
                                val hook = atNextLogin
                                atNextLogin = null
                                hook?.invoke()
                                login
                            }, { ended }),
                        clock = clock,
                        elapsed = { clock.now() - TestClock.START },
                        settings = { settings },
                        barred = { barred },
                        zones = { zones },
                        uuid = {
                            beforeConfirmation()
                            "confirmation-${++uuids}"
                        },
                        refused = { owner, _ -> refused += owner },
                        stopOwed = { asked++ },
                        io = Dispatchers.Unconfined,
                    ),
                    uploader,
                )
        }

        /** A walk being recorded, with [points] queued. */
        suspend fun record(
            points: Int = 3,
            owner: Owner = "a1",
        ) {
            stores.walks.putWalk(
                Walk("w1", owner, TestClock.START, running = true, utcOffsetS = 3_600, lang = "nb"),
            )
            move(points)
        }

        /** [points] more fixes, made now. */
        suspend fun move(points: Int = 1) {
            repeat(points) {
                val n = stores.queue.length("w1")
                stores.queue.append("w1", QueueEntry(n, Fix(t = clock.now(), lat = 60.0 + n / 10_000.0, lon = 10.0)))
            }
        }

        /** A recording walk that is up on the server and shared with the friendships 7 and 9. */
        suspend fun shared() {
            record()
            uploader.flush()
            assertEquals(ShareResult.SHARED, sharing.share(listOf(9, 7), all = false))
        }

        /** The service's beat, every 5 s for [seconds]. */
        suspend fun beat(seconds: Int) {
            repeat(seconds / 5) {
                clock.advance(5_000)
                uploader.tick()
                sharing.beat()
            }
        }

        suspend fun walk() = stores.walks.walk("w1")!!

        val trip get() = server.trips.getValue("w1")

        fun batches() = server.callsOf("points").map { it.live as LiveBatch? }

        val state get() = sharing.state.value

        suspend fun hide() = stores.walks.putZone(Zone(0, 59.0, 9.0, 200.0, shiftBearing = 10.0, shiftFraction = 0.4))
    }

    private fun rig(block: suspend Rig.() -> Unit) = runTest { Rig().block() }

    // ------------------------------------------------------------------------------------------------------------------
    // A refused Stop, a rename that cannot wait, an earlier walk's Stop, and whose Stop it was

    @Test
    fun `a Stop the server keeps refusing goes at the beat while friends may see, then less and less often`() =
        rig {
            shared()
            server.fail("liveStop", Reply(422), times = 1_000)
            sharing.stop()

            fun tries() = server.callsOf("liveStop").size
            val first = tries()
            beat(60)
            assertTrue("every beat while friends may see", tries() - first >= 12)
            beat(120)
            val after = tries()
            beat(600)
            assertTrue("backed off: ${tries() - after} tries in ten minutes", tries() - after in 1..6)
            // A new press of Stop goes at once.
            val before = tries()
            sharing.stop()
            assertTrue(tries() > before)
        }

    @Test
    fun `after a 401 the Stop is not tried again with that token, nor is it work for the system`() =
        rig {
            shared()
            server.fail("liveStop", Reply(401), times = 1_000)
            sharing.stop()
            assertEquals(1, server.callsOf("liveStop").size)
            beat(60)
            assertEquals(1, server.callsOf("liveStop").size)
            assertFalse(sharing.owesStop())
            // A new sign-in of the account tries again.
            server.clearFailures()
            login = Login("tok-a2", "a1")
            assertTrue(sharing.owesStop())
            sharing.beat()
            assertEquals(2, server.callsOf("liveStop").size)
            assertFalse(sharing.owesStop())
        }

    /** A recording walk with a batch whose reply was lost. */
    private suspend fun Rig.lostBatch() {
        move(1)
        server.loseReply("points")
        clock.advance(20_000)
        uploader.tick()
        assertNotNull(walk().maybeSentTo)
    }

    @Test
    fun `a rename goes through when the batch in doubt may not be sent and nothing is shared, and ends shareability`() =
        rig {
            record()
            uploader.flush()
            lostBatch()
            settings = DeviceSettings(upload = UploadMode.AFTER)
            var renamed = false
            val reply =
                sharing.renaming("w1") {
                    renamed = true
                    Reply(200)
                }
            assertEquals(200, reply.status)
            assertTrue(renamed)
            assertNull(walk().live?.secret)
            settings = DeviceSettings()
            uploader.flush()
            assertNull("the batch sent again carries none of the fields", batches().last())
            sharing.refresh()
            assertEquals(ShareBlock.NEVER, state.block)
        }

    @Test
    fun `a rename of a shared walk whose batch may not be sent says that sharing has to stop first`() =
        rig {
            shared()
            lostBatch()
            barred = true
            network = false
            var renamed = false
            val reply =
                sharing.renaming("w1") {
                    renamed = true
                    Reply(200)
                }
            assertEquals(LiveSharing.RENAME_WHILE_SHARED, reply.status)
            assertFalse(renamed)
            assertNotNull(walk().live!!.secret)
        }

    @Test
    fun `an unanswered choice long after a refused one has its Stop tried at every beat`() =
        rig {
            record()
            uploader.flush()
            server.fail("liveConfirm", Reply(422))
            assertEquals(ShareResult.FAILED, sharing.share(listOf(9, 7), all = false))
            clock.advance(10 * 60_000)
            server.loseReply("liveConfirm")
            server.fail("liveStop", Reply(422), times = 1_000)
            assertEquals(ShareResult.UNCONFIRMED, sharing.share(listOf(9, 7), all = false))
            val first = server.callsOf("liveStop").size
            beat(60)
            assertTrue("every beat while friends may see", server.callsOf("liveStop").size - first >= 12)
            assertTrue(state.stopping)
        }

    @Test
    fun `a press of Share tries a Stop that has been backed off at once`() =
        rig {
            shared()
            server.fail("liveStop", Reply(422), times = 1_000)
            sharing.stop()
            beat(600)
            server.clearFailures()
            assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
        }

    @Test
    fun `a press of Share still waits as long as a 429 asked for`() =
        rig {
            shared()
            server.fail("liveStop", Reply(429, retryAfterS = 600))
            sharing.stop()
            val tries = server.callsOf("liveStop").size
            assertEquals(ShareResult.OFFLINE, sharing.share(listOf(7), all = false))
            assertEquals(tries, server.callsOf("liveStop").size)
        }

    /** A batch that never arrived, then a rename past it whose reply is lost; [landed]: the server took the name. */
    private suspend fun Rig.lostRename(landed: Boolean) {
        record()
        uploader.flush()
        move(1)
        server.fail("points", Reply(0))
        clock.advance(20_000)
        uploader.tick()
        assertNotNull(walk().maybeSentTo)
        settings = DeviceSettings(upload = UploadMode.AFTER)
        sharing.renaming("w1") {
            if (landed) trip.sharing.revision++
            Reply(0)
        }
        settings = DeviceSettings()
        assertNotNull(walk().live?.secret)
        // The app may be gone and back before the person chooses.
        start()
    }

    @Test
    fun `a choice refused after a rename that may have landed says the walk can no longer be shared`() =
        rig {
            lostRename(landed = true)
            assertEquals(ShareResult.NEVER, sharing.share(listOf(7), all = false))
            assertNull(walk().live?.secret)
            sharing.refresh()
            assertEquals(ShareBlock.NEVER, state.block)
        }

    @Test
    fun `a rename with a lost reply that had not landed leaves the walk shareable`() =
        rig {
            lostRename(landed = false)
            assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
            // Settled: a later refusal is an ordinary one again.
            assertFalse(walk().live!!.renameUnsure)
            server.fail("liveConfirm", Reply(412))
            assertEquals(ShareResult.CHANGED, sharing.share(listOf(9), all = false))
            assertNotNull(walk().live?.secret)
        }

    @Test
    fun `a refusal over something that moved does not give the walk up, whatever the rename did`() =
        rig {
            lostRename(landed = false)
            server.fail("liveConfirm", Reply(412))
            var confirming = false
            server.onCall = {
                if (it.op == "liveConfirm") confirming = true
                // A friend answered while the choice was out: the version the person saw is not the server's any more.
                if (it.op == "liveState" && confirming) trip.sharing.version++
            }
            assertEquals(ShareResult.CHANGED, sharing.share(listOf(7), all = false))
            assertNotNull(walk().live?.secret)
        }

    /** The walk ends as the recorder ends it, and another starts. */
    private suspend fun Rig.nextWalk() {
        stores.walks.updateWalk("w1") { it.copy(running = false, endedAtMs = clock.now(), live = it.live?.walkOver()) }
        stores.walks.putWalk(Walk("w2", "a1", clock.now(), running = true, utcOffsetS = 3_600, lang = "nb"))
    }

    @Test
    fun `a new walk does not hide the unconfirmed Stop of the one before`() =
        runTest {
            Rig().run {
                shared()
                backgroundScope.launch { sharing.watch() }
                testScheduler.runCurrent()
                server.fail("liveState", Reply(0), times = 1_000)
                nextWalk()
                sharing.refresh()
                testScheduler.runCurrent()
                assertEquals("w2", state.uuid)
                assertEquals(SharePhase.OFF, state.phase)
                assertTrue(state.earlierStopping)
                assertTrue(state.awake)
                assertEquals(SharePhase.STOPPING, state.sign)

                // Past the lease's margin it is no longer said, and it is still owed.
                clock.advance(180_000)
                testScheduler.advanceTimeBy(180_001)
                testScheduler.runCurrent()
                assertFalse(state.earlierStopping)
                assertFalse(state.awake)
                assertTrue(sharing.owesStop())
            }
        }

    @Test
    fun `the person's own Stop is never told as stopped by itself, whatever answer comes after the press`() =
        runTest {
            for (answer in listOf("nobody left", "404", "422")) {
                Rig().run {
                    shared()
                    clock.advance(20_000)
                    var pressed: Job? = null
                    if (answer == "404") server.fail("liveRenew", Reply(404))
                    if (answer == "422") server.fail("liveRenew", Reply(422))
                    server.onCall = {
                        if (it.op == "liveRenew" && pressed == null) {
                            if (answer == "nobody left") trip.sharing.audience.clear()
                            pressed = launch(start = CoroutineStart.UNDISPATCHED) { sharing.stop() }
                        }
                    }
                    sharing.beat()
                    pressed!!.join()
                    sharing.beat()
                    assertNull(answer, state.ended)
                    assertNull(answer, walk().live!!.ended)
                }
            }
        }

    // ------------------------------------------------------------------------------------------------------------------
    // What is said follows its own time, a store that fails, an owed Stop, the account, the clocks

    @Test
    fun `what is said runs out by itself, without a beat`() =
        runTest {
            Rig().run {
                shared()
                backgroundScope.launch { sharing.watch() }
                testScheduler.runCurrent()
                assertEquals(SharePhase.SHARING, state.phase)

                suspend fun pass(ms: Long) {
                    clock.advance(ms)
                    testScheduler.advanceTimeBy(ms + 1)
                    testScheduler.runCurrent()
                }
                pass(60_000)
                assertEquals(SharePhase.UNVERIFIED, state.phase)
                pass(60_000)
                assertEquals(SharePhase.OFF, state.phase)
                assertFalse(state.awake)
                assertTrue(server.callsOf("liveRenew").isEmpty())
            }
        }

    @Test
    fun `walks that cannot be read fail nothing that asks about them`() =
        rig {
            shared()
            failReads = true
            sharing.refresh()
            sharing.dismiss()
            sharing.prepare()
            sharing.stopHeld()
            beat(20)
            assertEquals(false, sharing.owesStop())
            var renamed = false
            val reply =
                sharing.renaming("w1") {
                    renamed = true
                    Reply(200)
                }
            assertEquals(0, reply.status)
            assertEquals(false, renamed)
        }

    @Test
    fun `a Stop that is not through is owed work, and keeps the phone awake while friends may see`() =
        rig {
            shared()
            settings = DeviceSettings(upload = UploadMode.NEVER)
            server.fail("liveState", Reply(0), times = 100)
            val before = asked
            sharing.stop()
            assertEquals(SharePhase.STOPPING, state.phase)
            assertTrue(state.awake)
            assertTrue(sharing.owesStop())
            assertTrue(asked > before)

            // The lease has run out by its margin: nobody can see, the phone may sleep, and the Stop is still owed.
            beat(180)
            assertFalse(state.awake)
            assertTrue(sharing.owesStop())
            server.clearFailures()
            sharing.beat()
            assertFalse(sharing.owesStop())
        }

    @Test
    fun `a beat that waited for the upload works for who is signed in then`() =
        runTest {
            Rig().run {
                shared()
                clock.advance(20_000)
                val gate = CompletableDeferred<Unit>()
                launch(start = CoroutineStart.UNDISPATCHED) { uploader.exclusive { gate.await() } }
                val beating = launch(start = CoroutineStart.UNDISPATCHED) { sharing.beat() }
                login = Login("tok-b1", "b1")
                val before = server.calls.size
                gate.complete(Unit)
                beating.join()
                assertTrue(server.calls.drop(before).none { it.token == "tok-a1" })
            }
        }

    @Test
    fun `a 401 for a token that is no longer the current one says nothing`() =
        rig {
            shared()
            clock.advance(20_000)
            server.fail("liveRenew", Reply(401))
            server.onCall = { if (it.op == "liveRenew") login = Login("tok-a2", "a1") }
            sharing.beat()
            assertEquals(1, server.callsOf("liveRenew").size)
            assertTrue(refused.isEmpty())
            assertEquals(false, walk().live!!.stop)
        }

    @Test
    fun `how long a point has waited is not read from its own time`() =
        rig {
            shared()
            network = false
            // A fix stamped an hour back: by the wall clock it would end the sharing at once.
            stores.queue.append("w1", QueueEntry(3, Fix(t = clock.now() - 3_600_000, lat = 60.0003, lon = 10.0)))
            beat(90)
            assertEquals(SharePhase.SHARING, state.phase)
            beat(5)
            assertEquals(LiveEnd.LAPSED, state.ended)
        }

    @Test
    fun `a point stamped ahead of the wall clock ends the sharing too when it does not get through`() =
        rig {
            shared()
            network = false
            stores.queue.append("w1", QueueEntry(3, Fix(t = clock.now() + 3_600_000, lat = 60.0003, lon = 10.0)))
            beat(95)
            assertEquals(LiveEnd.LAPSED, state.ended)
        }

    @Test
    fun `points cut from the queue again are not waited for`() =
        rig {
            shared()
            network = false
            move(2)
            beat(45)
            stores.queue.remove("w1", (walk().nextSeq until stores.queue.length("w1")).toList())
            network = true
            beat(90)
            assertEquals(SharePhase.SHARING, state.phase)
        }

    @Test
    fun `a process killed after the zones changed and before the Stop renews nothing and stops`() =
        rig {
            shared()
            hide()
            start()
            val before = server.calls.size
            move(1)
            beat(20)
            val after = server.calls.drop(before)
            assertTrue(after.none { it.op == "liveRenew" })
            assertEquals(1, after.count { it.op == "liveStop" })
            assertTrue(after.filter { it.op == "points" }.all { it.live == null })
            assertEquals(LiveEnd.ZONES, state.ended)
        }

    @Test
    fun `a walk that started before the zones changed sends none of the live fields`() =
        rig {
            shared()
            hide()
            move(1)
            uploader.flush()
            assertNull(batches().last())
        }

    @Test
    fun `a walk marked before its first upload is put without a secret`() =
        rig {
            record()
            hide()
            uploader.flush()
            assertNull(server.callsOf("put").single().live)
            assertNull(walk().live?.secret)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The review's findings 1 to 4

    @Test
    fun `opening the friends screen sends nothing of a walk whose uploads are for after the trip`() =
        rig {
            settings = DeviceSettings(upload = UploadMode.AFTER)
            record()
            sharing.prepare()
            assertEquals(emptyList<String>(), server.calls.map { it.op })
            assertEquals(ShareBlock.UPLOAD, state.block)

            // Nothing went without its secret, so the walk can still be shared once uploading is while recording.
            settings = DeviceSettings()
            sharing.prepare()
            assertNotNull((server.callsOf("put").single().live as LivePut).secret)
            assertNull(state.block)
        }

    @Test
    fun `a rename does not send an unanswered batch once uploads are no longer while I record`() =
        rig {
            record()
            uploader.flush()
            lostBatch()
            settings = DeviceSettings(upload = UploadMode.AFTER)
            val before = server.calls.size
            sharing.renaming("w1") { Reply(200) }
            assertEquals(before, server.calls.size)
        }

    @Test
    fun `a choice made for one walk is never applied to the next`() =
        runTest {
            Rig().run {
                record()
                uploader.flush()
                val gate = CompletableDeferred<Unit>()
                launch(start = CoroutineStart.UNDISPATCHED) { uploader.exclusive { gate.await() } }
                var result: ShareResult? = null
                val choosing = launch(start = CoroutineStart.UNDISPATCHED) { result = sharing.share("w1", listOf(7), all = false) }
                // While the choice waits for the upload, the walk ends and another starts.
                stores.walks.updateWalk("w1") { it.copy(running = false, endedAtMs = clock.now(), live = it.live?.walkOver()) }
                stores.walks.putWalk(Walk("w2", "a1", clock.now(), running = true, utcOffsetS = 3_600, lang = "nb"))
                stores.queue.append("w2", QueueEntry(0, Fix(t = clock.now(), lat = 60.0, lon = 10.0)))
                gate.complete(Unit)
                choosing.join()
                assertEquals(ShareResult.UNAVAILABLE, result)
                assertTrue(server.callsOf("liveConfirm").isEmpty())
            }
        }

    @Test
    fun `Stop holds when the walk cannot be written, and is sent anyway`() =
        rig {
            shared()
            failWrites = true
            sharing.stop()
            assertEquals(1, server.callsOf("liveStop").size)
            assertEquals(SharePhase.OFF, state.phase)
            move(1)
            beat(40)
            assertTrue(server.callsOf("liveRenew").isEmpty())
            // The upload's own store works and still holds the sharing: it has to obey the Stop.
            assertNull(batches().last()!!.epoch)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `an unwritten Stop without an answer keeps the epoch off and the renewals stopped`() =
        rig {
            shared()
            failWrites = true
            server.fail("liveStop", Reply(0))
            sharing.stop()
            assertEquals(SharePhase.STOPPING, state.phase)
            server.fail("liveStop", Reply(0))
            move(1)
            clock.advance(20_000)
            uploader.tick()
            assertNull(batches().last()!!.epoch)
            sharing.beat()
            assertTrue(server.callsOf("liveRenew").isEmpty())
            server.clearFailures()
            sharing.beat()
            assertEquals(SharePhase.OFF, state.phase)
            assertTrue(trip.sharing.audience.isEmpty())

            // The disk is back: what was held in memory is written down.
            failWrites = false
            sharing.beat()
            assertNull(walk().live!!.share)
        }

    @Test
    fun `a Stop is sent also when the walks cannot be read`() =
        rig {
            shared()
            failReads = true
            sharing.stop()
            assertEquals(1, server.callsOf("liveStop").size)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `the phone stays awake for a Stop also when the walks cannot be read`() =
        rig {
            shared()
            failReads = true
            server.fail("liveState", Reply(0))
            sharing.stop()
            assertEquals(SharePhase.STOPPING, state.phase)
            assertTrue(state.awake)
        }

    @Test
    fun `a sharing that has to stop by itself stops also when the walk cannot be written`() =
        rig {
            shared()
            failWrites = true
            barred = true
            beat(5)
            assertEquals(1, server.callsOf("liveStop").size)
            assertTrue(server.callsOf("liveRenew").isEmpty())
        }

    @Test
    fun `a pause from before the sharing is over once a batch is answered`() =
        rig {
            record()
            uploader.flush()
            move(1)
            server.fail("points", Reply(503), times = 5)
            repeat(5) { uploader.flush() }
            assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
            val sent = server.callsOf("points").size
            move(1)
            beat(20)
            assertTrue("the upload goes on while friends watch", server.callsOf("points").size > sent)
        }

    @Test
    fun `a pause from before the sharing is over once the choice is answered, with nothing left to send`() =
        rig {
            record()
            uploader.flush()
            stores.walks.queueDiscard("a1", "gone")
            server.fail("deleteTrip", Reply(503), times = 5)
            repeat(5) { uploader.flush() }
            assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
            val sent = server.callsOf("points").size
            move(1)
            beat(20)
            assertTrue(server.callsOf("points").size > sent)
        }

    @Test
    fun `the wait of a 429 is not cut short by an answer`() =
        rig {
            shared()
            move(1)
            server.fail("points", Reply(429, retryAfterS = 120))
            uploader.flush()
            val sent = server.callsOf("points").size
            beat(30)
            uploader.flush()
            assertEquals("a forced round sends, the server's wait stands for the others", sent + 1, server.callsOf("points").size)
            move(1)
            beat(30)
            assertEquals(sent + 1, server.callsOf("points").size)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The secret and the batches

    @Test
    fun `the secret is stored before the first PUT and goes with the same walk again when the PUT is lost`() =
        rig {
            record()
            server.fail("put", Reply(503))
            uploader.flush()
            val secret = walk().live!!.secret!!
            assertEquals("43 characters of base64url", 43, secret.length)
            assertTrue(secret.all { it.isLetterOrDigit() || it == '-' || it == '_' })
            assertEquals(secret, (server.callsOf("put").single().live as LivePut).secret)

            uploader.flush()
            assertEquals(secret, (server.callsOf("put").last().live as LivePut).secret)
            assertEquals(secret, trip.sharing.secret)
        }

    @Test
    fun `every batch carries the secret and the last revision, and no epoch until the person has chosen`() =
        rig {
            record()
            uploader.flush()
            move(2)
            beat(30)
            val sent = batches()
            assertEquals(2, sent.size)
            assertEquals(listOf("r1", "r2"), sent.map { it!!.revision })
            assertTrue(sent.all { it!!.secret == walk().live!!.secret && it.epoch == null })
            assertTrue("sharing starts off", server.callsOf("liveConfirm").isEmpty())
            assertTrue(server.callsOf("liveRenew").isEmpty())
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `a batch whose answer was lost goes again exactly as it was`() =
        rig {
            record()
            uploader.flush()
            move(1)
            server.loseReply("points")
            clock.advance(20_000)
            uploader.tick()
            move(2)
            uploader.flush()
            val calls = server.callsOf("points").drop(1)
            assertEquals(listOf("3", "3", "4,5"), calls.map { it.detail })
            assertEquals((calls[0].live as LiveBatch).revision, (calls[1].live as LiveBatch).revision)
        }

    /** Hours without coverage, then a signal too weak for what waits (R11). [stores]: what was cut off had arrived. */
    private suspend fun Rig.weakSignal(stores: Boolean) {
        move(400)
        server.carries = 250
        server.storesUnanswered = stores
        clock.advance(20_000)
        uploader.tick()
        assertNotNull(walk().maybeSentTo)
        clock.advance(300_000)
        uploader.tick()
        assertNull(walk().maybeSentTo)
        assertEquals(stores.toString(), 403, trip.nextSeq)
    }

    @Test
    fun `a walk that got through a weak signal in smaller batches can still be shared`() {
        for (stores in listOf(false, true)) {
            rig {
                record()
                uploader.flush()
                weakSignal(stores)
                assertEquals("every point is proved to be this recorder's", 403, trip.sharing.recorderNext)
                assertEquals(ShareResult.SHARED, sharing.share(listOf(9, 7), all = false))
                beat(30)
                assertEquals(Triple(true, null, true), Triple(state.standing, state.ended, trip.sharing.verifiedNext == trip.nextSeq))
            }
        }
    }

    @Test
    fun `a number inside the batch in doubt or past it is somebody else's writing, and ends the sharing with a word to the walker`() {
        for (written in listOf(10, 420)) {
            rig {
                shared()
                move(400)
                server.carries = 250
                uploader.flush()
                assertEquals(403, walk().maybeSentTo)
                move(50)
                // Another device with the same login writes to the walk.
                val theirs = stores.queue.range("w1", 3, written).mapIndexed { i, entry -> NumberedPoint(3 + i, entry) }
                server.carries = Int.MAX_VALUE
                assertEquals(200, server.points("tok-a1", "w1", theirs, null, trip.uploadEpoch).status)
                server.carries = 250
                beat(20)

                assertEquals("the walk itself goes on up", (0 until 453).toList(), trip.points.map { it.first })
                assertNull(walk().live?.secret)
                assertEquals(LiveEnd.FAILED, state.ended)
                assertFalse(state.standing)
            }
        }
    }

    @Test
    fun `a walk that had its first upload without a secret cannot be shared`() =
        rig {
            record()
            settings = DeviceSettings(upload = UploadMode.AFTER)
            uploader.flush()
            assertNull(walk().live)
            settings = DeviceSettings()
            sharing.refresh()
            assertEquals(ShareBlock.NEVER, state.block)
            assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
            assertTrue(server.callsOf("liveConfirm").isEmpty())
        }

    @Test
    fun `a rename waits for a lost batch, and the revision is read again before anything else is sent`() =
        rig {
            shared()
            move(1)
            server.loseReply("points")
            clock.advance(20_000)
            uploader.tick()
            val before = server.calls.size

            val reply =
                sharing.renaming("w1") {
                    trip.sharing.revision++
                    Reply(200)
                }
            assertEquals(200, reply.status)
            move(1)
            uploader.flush()

            assertEquals(listOf("points", "put", "points"), server.calls.drop(before).map { it.op })
            assertEquals(server.revision(trip), walk().live!!.revision)
            beat(20)
            assertEquals(SharePhase.SHARING, state.phase)
        }

    @Test
    fun `a rename is not sent while a batch stays unanswered`() =
        rig {
            shared()
            move(1)
            server.fail("points", Reply(0), times = 5)
            clock.advance(20_000)
            uploader.tick()
            var sent = false
            val reply =
                sharing.renaming("w1") {
                    sent = true
                    Reply(200)
                }
            assertEquals(0, reply.status)
            assertEquals(false, sent)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The choice and the lease

    @Test
    fun `only an explicit choice opens an empty walk and dates it at the request`() =
        rig {
            record(points = 0)
            clock.advance(40_000)
            sharing.prepare()
            assertTrue(server.calls.isEmpty())
            assertNull(state.block)

            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertEquals(clock.now(), trip.startedAtMs)
            assertEquals("link:-", server.callsOf("liveConfirm").single().detail)
            assertTrue(state.publicLink)
            assertFalse(state.protectedLink)
            assertTrue(state.audience.isEmpty())
            assertNotNull(state.link)
            assertFalse(state.toString().contains(state.link!!.code))
            assertFalse(walk().live.toString().contains(state.link!!.code))

            move()
            beat(30)
            assertEquals(1, trip.sharing.publications)
            assertEquals(3, (server.callsOf("liveRenew").last().live as ShareProof).publicMask)
            assertEquals(SharePhase.SHARING, state.phase)
            sharing.stop()
            assertFalse(trip.sharing.visible)
            assertNull(state.link)
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `an empty walk stays private when uploads are off or hidden zones cannot be read`() =
        rig {
            record(points = 0)
            settings = DeviceSettings(upload = UploadMode.AFTER)
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", MASK, null))
            settings = DeviceSettings()
            zones = null
            assertEquals(ShareResult.OFFLINE, sharing.shareLink("w1", MASK, null))
            assertTrue(server.calls.isEmpty())
        }

    @Test
    fun `a protected link survives restart without keeping its code or password and never becomes an open link`() =
        rig {
            record()
            val password = "made-up password"
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, password))
            assertTrue(state.protectedLink)
            assertNotNull(state.link)
            assertFalse(walk().live.toString().contains(password))

            start()
            sharing.beat()
            assertEquals(SharePhase.SHARING, state.phase)
            assertTrue(state.protectedLink)
            assertNull(state.link)
            assertEquals(1, server.callsOf("liveRenew").size)

            trip.sharing.protectedLink = false
            sharing.friendsChanged()
            assertEquals(1, server.callsOf("liveRenew").size)
            assertFalse(trip.sharing.visible)
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `a link confirmation without the exact choice and a valid short code is stopped`() =
        rig {
            record()
            val corruptions =
                listOf<(JSONObject) -> Unit>(
                    { it.remove("public_protected") },
                    { it.put("public_mask", 7) },
                    { it.remove("source_until_ms") },
                    { it.put("public_has_route", true) },
                    { it.put("public_short_code", "invalid/path") },
                    { it.put("audience", JSONArray("""[{"id":7,"state":"accepted"}]""")) },
                )
            for (change in corruptions) {
                server.changeConfirmation = change
                assertEquals(ShareResult.UNCONFIRMED, sharing.shareLink("w1", MASK, "synthetic password"))
                assertFalse(trip.sharing.visible)
                assertNull(state.link)
            }
        }

    @Test
    fun `Stop needs only the generation and epoch even when the audience cannot be read`() =
        rig {
            record()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            val owner = JSONObject().put("generation", trip.sharing.generation).put("epoch", trip.sharing.epoch)
            server.fail("liveState", Reply(200, owner))
            sharing.stop()
            assertFalse(trip.sharing.visible)
            assertEquals(SharePhase.OFF, state.phase)
            assertNull(state.link)
        }

    @Test
    fun `a link cannot be combined with friends and switching protection needs Stop`() =
        rig {
            shared()
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", MASK, null))
            sharing.stop()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", MASK, "made-up password"))
            assertEquals(2, server.callsOf("liveConfirm").size)
            server.fail("liveStop", Reply(0))
            sharing.stop()
            assertNull(state.link)
            assertEquals(SharePhase.STOPPING, state.phase)
            sharing.beat()
            assertFalse(trip.sharing.visible)
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, "made-up password"))
            assertTrue(state.protectedLink)
            hide()
            beat(5)
            assertNull(state.link)
            assertFalse(trip.sharing.visible)
        }

    @Test
    fun `a lost answer or account change cannot deliver a link to a different sign-in`() =
        rig {
            record()
            server.loseReply("liveConfirm")
            assertEquals(ShareResult.UNCONFIRMED, sharing.shareLink("w1", MASK, null))
            assertFalse(trip.sharing.visible)
            assertNull(state.link)

            server.onCall = { if (it.op == "liveConfirm") login = Login("tok-b1", "b1") }
            assertEquals(ShareResult.UNCONFIRMED, sharing.shareLink("w1", MASK, null))
            assertNull(state.link)
            assertNull(state.uuid)
            assertTrue(server.calls.none { it.token == "tok-b1" })
            login = Login("tok-a2", "a1")
            sharing.beat()
            assertFalse(trip.sharing.visible)
            assertNull(state.link)
        }

    @Test
    fun `a failed walk lookup after switching accounts must not expose the old link`() =
        rig {
            record()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertNotNull(state.link)
            failReads = true
            login = Login("tok-b1", "b1")
            sharing.refresh()
            assertNull(state.link)
            assertNull(state.uuid)
            failReads = false
            login = Login("tok-a2", "a1")
            sharing.refresh()
            assertTrue(state.publicLink)
            assertNull(state.link)
        }

    @Test
    fun `invalid passwords are never submitted or downgraded to an open link`() =
        rig {
            record()
            assertTrue(validLivePassword("ø".repeat(36)))
            assertTrue(validLivePassword("🌧".repeat(8)))
            for (bad in listOf("", "🌧".repeat(7), "ø".repeat(37), "12345678 ", " 12345678", "1234\n5678")) {
                assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", MASK, bad))
            }
            assertTrue(server.calls.isEmpty())
        }

    @Test
    fun `an online snapshot must not turn a different friendship into a reviewed id`() =
        rig {
            record()
            server.online += 7
            server.changeConfirmation = { it.getJSONArray("audience").getJSONObject(0).put("id", (1L shl 32) + 7) }
            assertEquals(ShareResult.UNCONFIRMED, sharing.shareOnline("w1", listOf(7)))
            assertFalse(trip.sharing.visible)
        }

    @Test
    fun `online grants only the confirmed snapshot and never expands on a later renewal`() =
        rig {
            record()
            val friends = listOf(9, 7)
            assertEquals(ShareResult.NOBODY_ONLINE, sharing.shareOnline("w1", friends))
            assertEquals(SharePhase.OFF, state.phase)
            server.online += 9
            assertEquals(ShareResult.SHARED, sharing.shareOnline("w1", friends))
            assertEquals("online:7,9:0-2", server.callsOf("liveConfirm").last().detail)
            assertEquals(listOf(9), walk().live!!.share!!.friends)
            assertEquals(listOf(9), state.audience.map { it.id })
            server.online.clear()
            assertEquals(ShareResult.NOBODY_ONLINE, sharing.shareOnline("w1", friends))
            assertEquals(listOf(9), walk().live!!.share!!.friends)
            server.online += 7
            beat(30)
            assertEquals(listOf(9), state.audience.map { it.id })
            trip.sharing.audience[7] = "accepted"
            sharing.friendsChanged()
            assertFalse(trip.sharing.visible)
        }

    @Test
    fun `a choice names everything the server holds, and the batches that follow carry its epoch`() =
        rig {
            shared()
            assertEquals("selected:7,9:0-2", server.callsOf("liveConfirm").single().detail)
            assertEquals(SharePhase.SHARING, state.phase)
            assertEquals(listOf(7, 9), state.audience.map { it.id })

            move(1)
            beat(15)
            assertEquals(1L, batches().last()!!.epoch)
            assertEquals(1, trip.sharing.publications)
        }

    @Test
    fun `the lease is renewed every 15 to 20 seconds, paused or not, and the walk stays shared`() =
        rig {
            shared()
            stores.walks.updateWalk("w1") { it.copy(pausedAtMs = clock.now()) }
            beat(120)
            val renewed = server.callsOf("liveRenew")
            assertEquals(8, renewed.size)
            assertEquals((0L..7L).map { it.toString() }, renewed.map { it.detail })
            assertEquals(SharePhase.SHARING, state.phase)
        }

    @Test
    fun `an answer to the choice that is lost is never guessed at, the sharing is stopped`() =
        rig {
            record()
            uploader.flush()
            server.loseReply("liveConfirm")
            assertEquals(ShareResult.UNCONFIRMED, sharing.share(listOf(7), all = false))
            assertTrue("the server holds no audience", trip.sharing.audience.isEmpty())
            assertNull(walk().live!!.share)
            assertEquals(LiveEnd.UNCONFIRMED, state.ended)
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `an answer that does not show the chosen friends as accepted is stopped`() =
        rig {
            record()
            uploader.flush()
            server.notAccepted += 7
            assertEquals(ShareResult.UNCONFIRMED, sharing.share(listOf(7), all = false))
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `a refused choice changes nothing that stood before it`() =
        rig {
            shared()
            server.fail("liveConfirm", Reply(412))
            assertEquals(ShareResult.CHANGED, sharing.share(listOf(7), all = false))
            assertEquals(listOf(7, 9), walk().live!!.share!!.friends)
            assertTrue(server.callsOf("liveStop").isEmpty())
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Stop

    @Test
    fun `Stop takes live_epoch off the next batch and is repeated until it has its 204`() =
        rig {
            shared()
            server.fail("liveStop", Reply(0))
            sharing.stop()
            assertEquals(SharePhase.STOPPING, state.phase)

            move(1)
            clock.advance(20_000)
            server.fail("liveStop", Reply(412))
            uploader.tick()
            assertNull(batches().last()!!.epoch)
            assertEquals(SharePhase.STOPPING, state.phase)

            sharing.beat()
            assertEquals(SharePhase.OFF, state.phase)
            assertNull(state.ended)
            assertNull(walk().live!!.share)
            assertTrue(trip.sharing.audience.isEmpty())
            assertEquals(3, server.callsOf("liveStop").size)
            assertTrue(server.callsOf("liveRenew").isEmpty())
        }

    @Test
    fun `a Stop that is owed is also delivered by the upload's round, with uploads set to never`() =
        rig {
            shared()
            server.fail("liveStop", Reply(0))
            sharing.stop()
            settings = DeviceSettings(upload = UploadMode.NEVER)
            start()
            uploader.tick()
            assertNull(walk().live!!.share)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `a last moment Stop prevents the pending online choice from leaving the phone`() =
        runTest {
            Rig().run {
                record()
                server.online += 7
                var pressed: Job? = null
                beforeConfirmation = { pressed = launch(start = CoroutineStart.UNDISPATCHED) { sharing.stop() } }

                assertEquals(ShareResult.UNAVAILABLE, sharing.shareOnline("w1", listOf(7)))
                pressed!!.join()
                assertTrue(server.callsOf("liveConfirm").isEmpty())
                assertNull(walk().live!!.share)
                assertEquals(SharePhase.OFF, state.phase)
            }
        }

    @Test
    fun `a last moment zone change prevents sending the pending link choice`() =
        rig {
            record()
            beforeConfirmation = { runBlocking { hide() } }

            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", MASK, null))
            assertTrue(server.callsOf("liveConfirm").isEmpty())
            assertNull(walk().live!!.share)
            assertEquals(LiveEnd.ZONES, state.ended)
        }

    @Test
    fun `a last moment Stop during sign-in lookup prevents a renewal`() =
        runTest {
            Rig().run {
                shared()
                var pressed: Job? = null
                server.onCall = {
                    if (it.op == "liveState" && pressed == null) {
                        atNextLogin = { pressed = launch(start = CoroutineStart.UNDISPATCHED) { sharing.stop() } }
                    }
                }

                sharing.friendsChanged()
                pressed!!.join()
                assertTrue(server.callsOf("liveRenew").isEmpty())
                assertFalse(trip.sharing.visible)
                assertEquals(SharePhase.OFF, state.phase)
            }
        }

    @Test
    fun `Stop pressed while the choice is out stops what the choice made`() =
        runTest {
            Rig().run {
                record()
                uploader.flush()
                var pressed: Job? = null
                server.onCall = {
                    if (it.op == "liveConfirm") pressed = launch(start = CoroutineStart.UNDISPATCHED) { sharing.stop() }
                }
                assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
                pressed!!.join()
                assertNull(walk().live!!.share)
                assertTrue(trip.sharing.audience.isEmpty())
                assertEquals(SharePhase.OFF, state.phase)
            }
        }

    @Test
    fun `Stop counts also when it looked before the choice was written`() =
        runTest {
            Rig().run {
                record()
                uploader.flush()
                val before = stores.walks.walks("a1")
                var pressed: Job? = null
                server.onCall = {
                    if (it.op == "liveConfirm") {
                        // The Stop's read of the walks is the one from before the choice: it finds no sharing to mark.
                        stale = before
                        pressed = launch(start = CoroutineStart.UNDISPATCHED) { sharing.stop() }
                    }
                }
                assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
                pressed!!.join()
                assertNull(walk().live!!.share)
                assertTrue(trip.sharing.audience.isEmpty())
            }
        }

    @Test
    fun `ending the walk stops the sharing and takes the secret away`() =
        rig {
            shared()
            stores.walks.updateWalk("w1") {
                it.copy(running = false, endedAtMs = clock.now(), live = it.live?.walkOver())
            }
            assertNull(walk().live!!.secret)
            uploader.flush()
            assertNull(walk().live)
            assertEquals(1, server.callsOf("liveStop").size)
            sharing.refresh()
            assertNull(state.uuid)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Hidden zones

    @Test
    fun `a change of the hidden zones ends the sharing for good, also after a restart`() =
        rig {
            shared()
            hide()
            assertTrue(walk().zonesChanged)
            beat(5)
            assertEquals(LiveEnd.ZONES, state.ended)
            assertEquals(SharePhase.OFF, state.phase)
            assertTrue("never renewed after the mark", server.callsOf("liveRenew").isEmpty())
            assertEquals(1, server.callsOf("liveStop").size)

            start()
            move(1)
            beat(20)
            assertNull("no batch carries any of the three fields", batches().last())
            assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
            sharing.refresh()
            assertEquals(ShareBlock.ZONES, state.block)
            assertEquals(1, server.callsOf("liveConfirm").size)
        }

    @Test
    fun `the mark is looked for after the state a confirmation names has been read`() =
        rig {
            record()
            uploader.flush()
            server.onCall = { if (it.op == "liveState") runBlocking { hide() } }
            assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
            assertTrue(server.callsOf("liveConfirm").isEmpty())
        }

    @Test
    fun `the mark is looked for after the state a renewal names has been read`() =
        rig {
            shared()
            server.onCall = { if (it.op == "liveState") runBlocking { hide() } }
            // A friend changed: the state is read again before the next renewal.
            sharing.friendsChanged()
            assertTrue(server.callsOf("liveRenew").isEmpty())
            assertEquals(LiveEnd.ZONES, walk().live!!.ended)
        }

    @Test
    fun `a damaged stored zone stops a sharing without renewal`() =
        rig {
            shared()
            zones = listOf(Zone(1, 60.0, 10.0, 99.0, null, 0.0, 0.3))
            beat(20)
            assertTrue(server.callsOf("liveRenew").isEmpty())
            assertEquals(1, server.callsOf("liveStop").size)
        }

    @Test
    fun `while the zones cannot be read nothing is renewed and the sharing stops`() =
        rig {
            shared()
            zones = null
            beat(20)
            assertTrue(server.callsOf("liveRenew").isEmpty())
            assertEquals(1, server.callsOf("liveStop").size)
        }

    @Test
    fun `a walk that started before the mark keeps none of the live fields, and a new walk is not marked`() =
        rig {
            hide()
            record()
            uploader.flush()
            assertNotNull(walk().live!!.secret)
            assertEquals(false, walk().zonesChanged)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // What else ends it

    @Test
    fun `an empty audience sends Stop`() =
        rig {
            shared()
            trip.sharing.audience.clear()
            trip.sharing.version++
            beat(20)
            assertEquals(LiveEnd.NOBODY, state.ended)
            assertEquals(1, server.callsOf("liveStop").size)
        }

    @Test
    fun `a friend who left is left out, and one the person did not choose ends the sharing`() =
        rig {
            shared()
            trip.sharing.audience.remove(9)
            trip.sharing.version++
            beat(30)
            assertEquals(SharePhase.SHARING, state.phase)
            assertEquals(listOf(7), state.audience.map { it.id })

            trip.sharing.audience[11] = "accepted"
            trip.sharing.version++
            beat(30)
            assertEquals(LiveEnd.FAILED, state.ended)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `a lease that ran out is not taken up again`() =
        rig {
            shared()
            clock.advance(70_000)
            sharing.refresh()
            assertEquals(SharePhase.UNVERIFIED, state.phase)
            sharing.beat()
            assertEquals(LiveEnd.LAPSED, state.ended)
            assertEquals(SharePhase.OFF, state.phase)
            assertEquals(0L, trip.sharing.pulse)
        }

    @Test
    fun `without a network it is never called shared, then it is said to have stopped, and Stop still goes later`() =
        rig {
            shared()
            network = false
            server.fail("liveRenew", Reply(0), times = 100)
            server.fail("liveState", Reply(0), times = 100)
            beat(40)
            assertEquals(SharePhase.SHARING, state.phase)
            beat(25)
            assertEquals(SharePhase.UNVERIFIED, state.phase)
            beat(60)
            assertEquals(SharePhase.OFF, state.phase)
            assertEquals(LiveEnd.LAPSED, state.ended)
            assertNotNull("still owed to the server", walk().live!!.share)
            assertTrue(server.callsOf("liveStop").isEmpty())

            network = true
            server.clearFailures()
            sharing.beat()
            assertNull(walk().live!!.share)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `points that do not get through end the sharing, so that no old place is shown as live`() =
        rig {
            shared()
            move(1)
            network = false
            beat(90)
            assertEquals(SharePhase.SHARING, state.phase)
            beat(5)
            assertEquals(LiveEnd.LAPSED, state.ended)
            assertTrue(trip.sharing.audience.isEmpty())
        }

    @Test
    fun `a restart within the lease goes on, and a choice left unanswered by a kill is stopped`() =
        rig {
            shared()
            clock.advance(20_000)
            start()
            sharing.beat()
            assertEquals(SharePhase.SHARING, state.phase)
            assertEquals(1, server.callsOf("liveRenew").size)

            stores.walks.updateWalk("w1") {
                it.copy(live = it.live!!.copy(share = LiveShare(2, listOf(7), clock.now() + 1_000_000, pending = true)))
            }
            start()
            sharing.beat()
            assertEquals(LiveEnd.UNCONFIRMED, state.ended)
            assertEquals(1, server.callsOf("liveStop").size)
        }

    @Test
    fun `eight hours, uploads that are not while I record, and mobile data while Wi-Fi only each end it`() =
        rig {
            val causes =
                listOf<Pair<LiveEnd, suspend () -> Unit>>(
                    LiveEnd.EXPIRED to {
                        stores.walks.updateWalk("w1") {
                            it.copy(live = it.live!!.copy(share = it.live.share!!.copy(untilMs = clock.now())))
                        }
                    },
                    LiveEnd.UPLOAD to { settings = DeviceSettings(upload = UploadMode.AFTER) },
                    LiveEnd.UPLOAD to { barred = true },
                )
            record()
            uploader.flush()
            causes.forEach { (why, cause) ->
                settings = DeviceSettings()
                barred = false
                assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
                cause()
                beat(5)
                assertEquals(why, state.ended)
                assertTrue(trip.sharing.audience.isEmpty())
            }
        }

    @Test
    fun `a refused token is told to the account, and nothing more is shared`() =
        rig {
            shared()
            server.fail("liveRenew", Reply(401))
            server.fail("liveState", Reply(401), times = 20)
            beat(20)
            assertEquals(setOf("a1"), refused.toSet())
            assertEquals(true, walk().live!!.stop)
            assertEquals(LiveEnd.FAILED, walk().live!!.ended)
        }

    /** The login ended elsewhere: it is off the device, which knows whose it was. */
    private fun Rig.loginEnds() {
        ended = login!!.owner
        login = null
    }

    @Test
    fun `a login that ends during a shared walk is told once nobody can see, and its next login sends the Stop`() =
        rig {
            shared()
            loginEnds()
            beat(5)
            assertEquals("friends may still see", SharePhase.STOPPING, state.phase)
            assertNull(state.endedToTell)

            // Two leases after the last answer.
            beat(120)
            assertEquals(SharePhase.OFF, state.phase)
            assertTrue(state.running)
            assertEquals(LiveEnd.FAILED, state.endedToTell)
            assertFalse(state.awake)
            assertFalse("nothing can be sent", sharing.owesStop())
            assertEquals(0, server.callsOf("liveStop").size)
            beat(60)
            assertEquals("until it has been seen", LiveEnd.FAILED, state.endedToTell)

            sharing.dismiss()
            assertEquals("a guest is offered no sharing", SharingState(), state)
            beat(5)
            assertEquals(SharingState(), state)

            login = Login("tok-a2", "a1")
            ended = null
            sharing.beat()
            assertEquals(1, server.callsOf("liveStop").size)
            assertNull(walk().live!!.share)
        }

    @Test
    fun `the code of a link is told to nobody once the login has ended, nor to who logs in after it`() =
        rig {
            record()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertNotNull(state.link)
            loginEnds()
            sharing.refresh()
            assertTrue("whoever has the link may still see the walk", state.publicLink)
            assertNull(state.link)

            login = Login("tok-a2", "a1")
            ended = null
            sharing.refresh()
            assertNull(state.link)
        }

    @Test
    fun `the same is told when it was the sharing's own request that was refused, and after a restart of the process`() =
        rig {
            shared()
            server.fail("liveRenew", Reply(401))
            server.fail("liveState", Reply(401), times = 20)
            beat(20)
            assertEquals(listOf("a1"), refused.distinct())
            loginEnds()
            start()
            beat(125)
            assertEquals(LiveEnd.FAILED, state.endedToTell)
        }

    /** "Save trip" of the walk: what its end leaves on it. */
    private suspend fun Rig.finish() {
        stores.walks.updateWalk("w1") { it.copy(running = false, endedAtMs = clock.now(), live = it.live!!.walkOver()) }
        sharing.refresh()
    }

    @Test
    fun `a walk that is finished after its login ended says it is stopping only until nobody can see`() =
        rig {
            shared()
            loginEnds()
            beat(5)
            finish()
            assertEquals("friends may still see", SharePhase.STOPPING, state.phase)
            beat(120)
            assertEquals(SharingState(), state)
        }

    @Test
    fun `a shared walk whose login ended and that is finished says nothing when the app is opened again`() =
        listOf(false, true).forEach { pending ->
            rig {
                shared()
                stores.walks.updateWalk("w1") { it.copy(live = it.live!!.copy(share = it.live.share!!.copy(pending = pending))) }
                loginEnds()
                beat(130)
                assertEquals("pending: $pending", LiveEnd.FAILED, state.endedToTell)
                finish()
                assertEquals("pending: $pending", SharingState(), state)

                start()
                sharing.refresh()
                assertEquals("another process, pending: $pending", SharingState(), state)

                // The walk that is recorded next has nothing of it beside it either.
                stores.walks.putWalk(Walk("w2", Owners.GUEST, clock.now(), running = true, utcOffsetS = 3_600, lang = "nb"))
                sharing.beat()
                assertEquals(SharingState(), state)

                // The Stop is still owed, and goes with the account's next login.
                login = Login("tok-a2", "a1")
                ended = null
                sharing.beat()
                assertEquals(1, server.callsOf("liveStop").size)
            }
        }

    @Test
    fun `a walk that nobody follows has nothing to tell when its login ends, nor has one of another account`() =
        rig {
            record()
            loginEnds()
            beat(130)
            assertEquals(SharingState(), state)
            assertNull(walk().live?.ended)
        }

    @Test
    fun `after a log out a guest is told nothing of a sharing the account left`() =
        rig {
            shared()
            login = null
            beat(130)
            assertEquals(SharingState(), state)
            assertEquals(false, walk().live!!.stop)
        }

    @Test
    fun `a 429 is waited out`() =
        rig {
            shared()
            server.fail("liveRenew", Reply(429, retryAfterS = 30))
            beat(40)
            assertEquals(1, server.callsOf("liveRenew").size)
            beat(10)
            assertEquals(2, server.callsOf("liveRenew").size)
        }

    @Test
    fun `another account and a guest are offered nothing and send nothing`() =
        rig {
            shared()
            val before = server.calls.size
            login = Login("tok-b1", "b1")
            sharing.beat()
            sharing.stop()
            assertNull(state.uuid)
            assertEquals(ShareResult.UNAVAILABLE, sharing.share(listOf(7), all = false))
            assertEquals(before, server.calls.size)

            login = null
            stores.walks.putWalk(Walk("g1", Owners.GUEST, TestClock.START, running = true, utcOffsetS = 0, lang = "nb"))
            sharing.beat()
            assertNull(state.uuid)
            assertEquals(before, server.calls.size)
        }

    @Test
    fun `the state and its descriptions hold no secret`() =
        rig {
            shared()
            val secret = walk().live!!.secret!!
            assertEquals(false, walk().toString().contains(secret))
            assertEquals(false, state.toString().contains(secret))
        }

    // ------------------------------------------------------------------------------------------------------------------
    // What a link shows, changed while it stands

    /** A recording walk with an open link that shows [mask]. */
    private suspend fun Rig.linked(
        mask: Int = MASK,
        password: String? = null,
    ) {
        record()
        assertEquals(ShareResult.SHARED, sharing.shareLink("w1", mask, password))
    }

    @Test
    fun `a link shows exactly the choice, and one the server would refuse is never sent`() =
        rig {
            record()
            // Nothing of the walk, the picture without the trail, an unknown bit, and the picture with a password.
            for (mask in listOf(0, 48, 66, 129)) assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", mask, null))
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", 65, "made-up password"))
            assertTrue(server.calls.isEmpty())
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", 127, null))
            assertEquals(127, trip.sharing.publicMask)
            assertEquals(127, state.linkMask)
            assertEquals("/w/" + "1".padStart(24, 'p') + "#" + state.link!!.code, state.link!!.path)
            assertFalse(state.toString().contains("ppp"))
            beat(60)
            assertEquals(SharePhase.SHARING, state.phase)
        }

    @Test
    fun `a change keeps the code and the eight hours, and is what gets renewed`() =
        rig {
            linked()
            val code = state.link!!.code
            val until = state.untilMs
            move(1)
            beat(60)
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", 1 or 4 or 16, null))
            assertEquals(21, trip.sharing.publicMask)
            assertEquals(21, state.linkMask)
            assertEquals(code, state.link!!.code)
            assertEquals(until, state.untilMs)
            move(1)
            beat(60)
            assertEquals(SharePhase.SHARING, state.phase)
            assertTrue(trip.sharing.visible)
            assertEquals(5, trip.nextSeq)
        }

    @Test
    fun `a change brings back the code that a restart lost, but never of a link with a password`() =
        rig {
            linked()
            val code = state.link!!.code
            start()
            sharing.beat()
            assertNull(state.link)
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertEquals(code, state.link!!.code)
            sharing.stop()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, "made-up password"))
            val asked = server.callsOf("liveConfirm").size
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", 1, null))
            assertEquals(asked, server.callsOf("liveConfirm").size)
            assertTrue(trip.sharing.protectedLink)
        }

    @Test
    fun `a change with a lost answer is settled by asking what stands`() =
        rig {
            linked()
            val code = state.link!!.code
            // It had arrived.
            server.loseReply("liveConfirm")
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", 1, null))
            assertEquals(1, state.linkMask)
            assertEquals(code, state.link!!.code)
            // It had not.
            server.fail("liveConfirm", Reply(0))
            assertEquals(ShareResult.UNCHANGED, sharing.shareLink("w1", 7, null))
            assertEquals(1, state.linkMask)
            assertEquals(code, state.link!!.code)
            beat(60)
            assertEquals(SharePhase.SHARING, state.phase)
            assertTrue(server.callsOf("liveStop").isEmpty())
        }

    @Test
    fun `a change lost with the network holds the points until it is settled, also after a restart`() =
        rig {
            for (arrived in listOf(true, false)) {
                stores.queue.length("w1").let { if (it == 0) linked() }
                val mask = if (arrived) 1 else 7
                if (arrived) server.loseReply("liveConfirm") else server.fail("liveConfirm", Reply(0))
                // The state before the change is read. After it the network is gone.
                server.onCall = { if (it.op == "liveConfirm") server.fail("liveState", Reply(0), times = 3) }
                assertEquals(ShareResult.UNSETTLED, sharing.shareLink("w1", mask, null))
                server.onCall = {}
                assertTrue(state.changing)
                val sent = trip.nextSeq
                move(1)
                if (!arrived) start()
                uploader.flush()
                assertEquals(sent, trip.nextSeq)
                beat(30)
                assertFalse(state.changing)
                assertEquals(1, state.linkMask)
                assertEquals(SharePhase.SHARING, state.phase)
                assertEquals(sent + 1, trip.nextSeq)
            }
            assertTrue(server.callsOf("liveStop").isEmpty())
        }

    @Test
    fun `a refused change leaves the link, and Stop or a zone during one ends it`() =
        rig {
            linked()
            server.fail("liveConfirm", Reply(412))
            assertEquals(ShareResult.UNCHANGED, sharing.shareLink("w1", 1, null))
            assertNotNull(state.link)
            assertEquals(MASK, state.linkMask)
            beat(30)
            assertEquals(SharePhase.SHARING, state.phase)
            beforeConfirmation = { runBlocking { hide() } }
            assertEquals(ShareResult.UNAVAILABLE, sharing.shareLink("w1", 7, null))
            assertFalse(trip.sharing.visible)
            assertNull(state.link)
        }

    @Test
    fun `an answer with another code, or not what was chosen, stops the link`() =
        rig {
            val corruptions =
                listOf<(JSONObject) -> Unit>(
                    { it.put("public_short_code", "b".repeat(22)) },
                    { it.put("public_mask", 7) },
                    { it.put("public_has_route", true) },
                )
            record()
            for (change in corruptions) {
                assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
                server.changeConfirmation = change
                assertEquals(ShareResult.UNCONFIRMED, sharing.shareLink("w1", 1, null))
                assertFalse(trip.sharing.visible)
                server.changeConfirmation = {}
            }
        }

    @Test
    fun `a planned route is shown as chosen, and a change without it takes it away`() =
        rig {
            record()
            val route = PlannedRoute("r1", listOf(listOf(LonLatPoint(10.0, 61.0), LonLatPoint(10.1, 61.0))))
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null, route))
            assertEquals("[[[10.0,61.0],[10.1,61.0]]]", trip.sharing.route)
            assertTrue(state.linkRoute)
            assertEquals("r1", state.linkRouteId)
            beat(30)
            assertEquals(SharePhase.SHARING, state.phase)
            start()
            sharing.beat()
            assertTrue(state.linkRoute)
            assertNull(state.linkRouteId)
            assertEquals(ShareResult.ROUTE, sharing.shareLink("w1", MASK, null, PlannedRoute("r2", emptyList())))
            assertTrue(state.linkRoute)
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null))
            assertNull(trip.sharing.route)
            assertFalse(state.linkRoute)
        }

    @Test
    fun `the number watching is told while it is fresh, and none is never told as zero`() =
        rig {
            linked()
            sharing.countViewers()
            assertNull(state.viewers)
            trip.sharing.viewers = 3
            sharing.countViewers()
            assertEquals(3, state.viewers)
            beat(35)
            assertNull(state.viewers)
            sharing.stop()
            val asked = server.callsOf("liveState").size
            sharing.countViewers()
            assertEquals(asked, server.callsOf("liveState").size)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // A link through a lost connection

    /** No request gets through until [FakeServer.clearFailures]. */
    private fun Rig.offline() {
        for (op in listOf("liveState", "liveRenew", "liveStop", "liveConfirm", "points", "put")) {
            server.fail(op, Reply(0), times = 5_000)
        }
    }

    @Test
    fun `a link goes on with the same code after twenty minutes without contact`() =
        rig {
            linked()
            val code = state.link!!.code
            move(1)
            offline()
            beat(20 * 60)
            assertEquals(SharePhase.UNVERIFIED, state.phase)
            assertTrue(state.waits)
            server.clearFailures()
            beat(360)
            assertEquals(SharePhase.SHARING, state.phase)
            assertEquals(code, state.link!!.code)
            assertEquals(4, trip.nextSeq)
            assertTrue(trip.sharing.visible)
        }

    @Test
    fun `after half an hour without contact the sharing ends and the recording goes on`() =
        rig {
            linked()
            offline()
            beat(32 * 60)
            assertEquals(SharePhase.OFF, state.phase)
            assertEquals(LiveEnd.LAPSED, state.endedToTell)
            assertTrue(walk().running)
            server.clearFailures()
            beat(60)
            assertFalse(trip.sharing.visible)
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `a restart without a network keeps waiting, and a Stop is told as unconfirmed for as long as the link can show`() =
        rig {
            linked()
            offline()
            beat(300)
            start()
            beat(10 * 60)
            assertEquals(SharePhase.UNVERIFIED, state.phase)
            sharing.stop()
            beat(10 * 60)
            assertEquals(SharePhase.STOPPING, state.phase)
            server.clearFailures()
            beat(5)
            assertEquals(SharePhase.OFF, state.phase)
            assertFalse(trip.sharing.visible)
        }

    @Test
    fun `friends, and a link on an older server, still end after the minute`() =
        rig {
            server.knowsWaiting = false
            linked()
            assertFalse(state.waits)
            offline()
            beat(150)
            assertEquals(LiveEnd.LAPSED, state.ended)
            server.clearFailures()
            beat(60)
            server.knowsWaiting = true
            assertEquals(ShareResult.SHARED, sharing.share(listOf(7), all = false))
            offline()
            beat(150)
            assertEquals(LiveEnd.LAPSED, state.ended)
        }

    @Test
    fun `a Stop without a network is told for as long as the link can show, also when a restart follows at once`() =
        rig {
            linked()
            offline()
            sharing.stop()
            start()
            beat(5 * 60)
            assertEquals(SharePhase.STOPPING, state.phase)
            assertTrue(state.waits)
            assertTrue(state.awake)
            beat(30 * 60)
            assertEquals(SharePhase.OFF, state.phase)
        }

    @Test
    fun `a new link without an answer may wait on the server, so its Stop is told as long`() =
        rig {
            record()
            server.loseReply("liveConfirm")
            server.onCall = {
                if (it.op == "liveConfirm") listOf("liveState", "liveStop").forEach { op -> server.fail(op, Reply(0), times = 5_000) }
            }
            sharing.shareLink("w1", MASK, null)
            server.onCall = {}
            assertTrue(trip.sharing.visible)
            start()
            beat(5 * 60)
            assertEquals(SharePhase.STOPPING, state.phase)
            assertTrue(state.waits)
        }

    @Test
    fun `while a change is unsettled everything that may be seen is told, and a lost one is told as lost`() =
        rig {
            val line = listOf(listOf(LonLatPoint(10.0, 61.0), LonLatPoint(10.1, 61.0)))
            record()
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", MASK, null, PlannedRoute("a", line)))
            server.fail("liveConfirm", Reply(0))
            server.onCall = { if (it.op == "liveConfirm") server.fail("liveState", Reply(0), times = 3) }
            assertEquals(ShareResult.UNSETTLED, sharing.shareLink("w1", 4, null, PlannedRoute("b", line)))
            server.onCall = {}
            assertEquals(MASK or 4, state.linkMask)
            assertTrue(state.linkRoute)
            assertNull(state.linkRouteId)
            beat(30)
            assertEquals(MASK, state.linkMask)
            assertEquals("a", state.linkRouteId)
            assertTrue(state.unchanged)
            assertEquals(ShareResult.SHARED, sharing.shareLink("w1", 4, null, PlannedRoute("b", line)))
            assertEquals("b", state.linkRouteId)
            assertFalse(state.unchanged)
        }
}
