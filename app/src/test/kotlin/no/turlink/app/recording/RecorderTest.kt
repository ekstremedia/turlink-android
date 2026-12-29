package no.turlink.app.recording

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recorder, driven by hand: a feed that delivers fixes when a test says, a clock a test moves and the memory stores
 * (`WalkStoreContractTest` proves they behave as SQLite does). One test for each rule of R13 to R19 the recorder keeps; what the
 * recorder does not decide (the upload, the notifications) is not here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecorderTest {
    /** Everything a recorder needs, with the knobs a test turns. */
    private class Rig(
        val stores: MemoryStores = MemoryStores(),
        val clock: TestClock = TestClock(),
        val feed: FakeFeed = FakeFeed(),
    ) {
        /** The test's background scope: the recorders' actors live in it and end with the test. */
        lateinit var backgroundScope: CoroutineScope
        var owner: Owner = Owners.GUEST
        var ended: Owner? = null
        var zones: List<Zone> = emptyList()
        var settings = DeviceSettings()
        val sensors = FakeSensors()
        private var uuids = 0

        fun recorder(scope: CoroutineScope) =
            Recorder(
                RecorderDeps(
                    walks = stores.walks,
                    originals = stores.originals,
                    queue = stores.queue,
                    feed = feed,
                    clock = clock,
                    uuid = { "walk-${++uuids}" },
                    settings = { settings },
                    sensors = { sensors },
                    zones = { zones },
                    owner = { owner },
                    running = { stores.walks.runningWalk(it, ended) },
                    utcOffsetS = { 3_600 },
                    lang = { "nb" },
                ),
                scope,
            )

        /** The clock is at the fix's time when the recorder takes it, as it is on a phone. */
        suspend fun Recorder.take(vararg fixes: Fix) {
            for (fix in fixes) {
                clock.ms = fix.t
                feed.deliver(fix)
                idle()
            }
        }

        suspend fun queued(uuid: String) = stores.queue.range(uuid, 0, 10_000)

        suspend fun originals(
            uuid: String,
            owner: Owner = this.owner,
        ) = stores.originals.originals(owner, uuid)
    }

    private fun rig(block: suspend Rig.(TestScope) -> Unit) =
        runTest {
            val rig = Rig()
            rig.backgroundScope = backgroundScope
            rig.block(this)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R13: waiting, recording, paused

    @Test
    fun `start makes a walk that is waiting for its first fix, with the clock stopped`() =
        rig { scope ->
            val recorder = recorder(backgroundScope)
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertEquals(StartResult.STARTED, recorder.start())
            val state = recorder.state.value
            assertEquals(Phase.RECORDING, state.phase)
            val walk = state.walk!!
            // Waiting: recording, and not one fix kept yet.
            assertEquals(0, walk.nextN)
            assertNull(walk.clockFromMs)
            assertEquals(Owners.GUEST, walk.owner)
            assertEquals(3_600, walk.utcOffsetS)
            assertEquals("nb", walk.lang)
            assertTrue(walk.running)
            assertTrue(feed.running)
            // Written before the first fix: a kill in the first second leaves it to be found again.
            assertEquals(walk, stores.walks.walk(walk.uuid))
            assertEquals(0L, walk.runningMs(clock.now() + 99_000))
        }

    @Test
    fun `a second start while a walk is in progress is busy and starts nothing`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            assertEquals(StartResult.BUSY, recorder.start())
            assertEquals(1, stores.walks.allWalks().size)
            assertEquals(1, feed.starts)
        }

    @Test
    fun `the first fix starts the clock and every fix is an original and a queue entry`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(10, metresNorth = 100.0))
            val state = recorder.state.value
            assertEquals(clock.ms - 10_000, state.walk!!.clockFromMs)
            assertEquals(2, state.walk!!.nextN)
            assertEquals(100.0, state.distanceM, 0.5)
            assertEquals(1, state.line.size)
            assertEquals(2, state.line.single().size)
            assertEquals(listOf(0, 1), originals(uuid).map { it.n })
            assertEquals(listOf(0, 1), queued(uuid).map { it.n })
            assertEquals(listOf(false, false), queued(uuid).map { it.newSegment })
            // The running time is the clock's since the first fix.
            assertEquals(10_000, state.walk!!.runningMs(clock.now()))
        }

    @Test
    fun `a fix worse than 150 metres, one too soon and one with no place are dropped, and the rest of it is bounded`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(
                fixAt(0, hAcc = 151.0),
                fixAt(1, hAcc = 150.0),
                // The interval is 5 s: 3 s after the last kept fix is too soon.
                fixAt(4),
                fixAt(10, ele = 9_999.0),
                Fix(t = clock.ms + 20_000, lat = Double.NaN, lon = 10.0),
                Fix(t = clock.ms + 30_000, lat = 91.0, lon = 10.0),
            )
            assertEquals(listOf(1_000L, 10_000L).map { TestClock.START + it }, originals(uuid).map { it.fix.t })
            // A height outside what the contract takes is left out, the fix stays.
            assertNull(originals(uuid).last().fix.ele)
        }

    @Test
    fun `a faster interval keeps fixes closer together`() =
        rig { _ ->
            settings = DeviceSettings(interval = FixInterval.TWO)
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(1), fixAt(2), fixAt(3))
            assertEquals(listOf(0, 1), originals(uuid).map { it.n })
            assertEquals(2, originals(uuid).size)
        }

    @Test
    fun `pause stops the feed and the clock, drops the fix that arrives after it, and keeps the walk open`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            clock.ms = TestClock.START + 15_000
            recorder.pause()
            val paused = recorder.state.value
            assertEquals(Phase.PAUSED, paused.phase)
            assertEquals(TestClock.START + 15_000, paused.walk!!.pausedAtMs)
            assertEquals(15_000, paused.walk!!.runMs)
            assertNull(paused.walk!!.clockFromMs)
            assertTrue(paused.walk!!.paused)
            assertEquals(1, feed.stops)
            // The running time does not move while paused.
            assertEquals(15_000, paused.walk!!.runningMs(clock.now() + 600_000))
            // A fix the feed still delivers after the press is dropped, whatever its time.
            recorder.take(fixAt(20, metresNorth = 20.0))
            assertEquals(2, originals(uuid).size)
            assertTrue(stores.walks.walk(uuid)!!.running)
        }

    @Test
    fun `continue after a pause starts a new segment, measures nothing across it and starts the feed again`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            clock.ms = TestClock.START + 15_000
            recorder.pause()
            clock.ms = TestClock.START + 60_000
            recorder.continueAfterPause()
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertNull(
                recorder.state.value.walk!!
                    .pausedAtMs,
            )
            assertEquals(
                TestClock.START + 60_000,
                recorder.state.value.walk!!
                    .clockFromMs,
            )
            assertEquals(2, feed.starts)
            recorder.take(fixAt(70, metresNorth = 5_000.0))
            val state = recorder.state.value
            // 5 km away, and none of it counted: the distance is the 10 m before the pause.
            assertEquals(10.0, state.distanceM, 0.5)
            assertEquals(2, state.line.size)
            assertEquals(true, originals(uuid).last().gap)
            assertEquals(listOf(false, false, true), queued(uuid).map { it.newSegment })
            // 15 s before the pause and 10 s since Continue.
            assertEquals(25_000, state.walk!!.runningMs(clock.now()))
        }

    @Test
    fun `continue or pause in the wrong phase does nothing`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.pause()
            recorder.continueAfterPause()
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            recorder.start()
            recorder.continueAfterPause()
            assertEquals(1, feed.starts)
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
        }

    @Test
    fun `save ends the walk now, with the typed name tidied, and lets the feed go`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            clock.ms = TestClock.START + 30_000
            val ended = recorder.stop("  Fjelltur\n")!!
            assertFalse(ended.running)
            assertEquals(TestClock.START + 30_000, ended.endedAtMs)
            assertEquals("Fjelltur", ended.typedName)
            assertEquals(30_000, ended.runMs)
            assertNull(ended.clockFromMs)
            assertEquals(ended, stores.walks.walk(ended.uuid))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertEquals(1, feed.stops)
        }

    @Test
    fun `a walk that ends loses its live secret and owes the server a Stop when it was shared`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            val share = LiveShare(2, listOf(7), TestClock.START + 1_000_000)
            stores.walks.updateWalk(uuid) {
                it.copy(live = LiveState(secret = "secret", revision = "r4", generation = "g", share = share))
            }
            val ended = recorder.stop(null)!!
            assertEquals(LiveState(generation = "g", share = share, stop = true), ended.live)
        }

    @Test
    fun `a paused walk ends at the moment of its pause`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            clock.ms = TestClock.START + 15_000
            recorder.pause()
            clock.ms = TestClock.START + 3_600_000
            val ended = recorder.stop()!!
            assertEquals(TestClock.START + 15_000, ended.endedAtMs)
            assertEquals(15_000, ended.runMs)
        }

    @Test
    fun `a walk that never had a fix is not kept when it is saved`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            assertNull(recorder.stop("name"))
            assertNull(stores.walks.walk(uuid))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
        }

    @Test
    fun `discard throws the walk, its originals and its queue away and gives the record back`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            stores.walks.updateWalk(uuid) { it.copy(putSent = true) }
            assertNull("nobody asked", recorder.discardWalk())
            recorder.askDiscard()
            val record = recorder.discardWalk()!!
            assertEquals(uuid, record.uuid)
            // Whether the server may hold the trip is in the record the person's Discard gets back.
            assertTrue(record.putSent)
            assertNull(stores.walks.walk(uuid))
            assertEquals(0, stores.queue.length(uuid))
            assertEquals(emptyList<Original>(), originals(uuid))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertEquals(1, feed.stops)
            // What the feed still delivers is not a walk.
            recorder.take(fixAt(20))
            assertEquals(emptyList<Walk>(), stores.walks.allWalks())
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R19: hidden zones

    @Test
    fun `a fix in a hidden zone is an original and never a queue entry`() =
        rig { _ ->
            // Cut circle: 60 m north of home, 260 m wide. 0 m north is inside, 1 km is not.
            zones = listOf(zoneAt(0.0))
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(
                fixAt(0),
                fixAt(10, metresNorth = 1_000.0),
                fixAt(20, metresNorth = 1_010.0),
                fixAt(30),
                fixAt(40, metresNorth = 1_000.0),
            )
            assertEquals(listOf(true, false, false, true, false), originals(uuid).map { it.hidden })
            // The queue holds the outside fixes only, and none of them is inside the zone.
            val queue = queued(uuid)
            assertEquals(listOf(1, 2, 4), queue.map { it.n })
            queue.forEach { assertFalse(Zones.insideAny(zones, it.fix.place, Geodesy)) }
            // The first point of a track is no continuation; the one after a hidden stretch starts a segment.
            assertEquals(listOf(false, false, true), queue.map { it.newSegment })
            // The person's own numbers are the whole walk, hidden stretches included.
            assertTrue(recorder.state.value.distanceM > 3_000)
            assertEquals(
                5,
                recorder.state.value.walk!!
                    .nextN,
            )
        }

    @Test
    fun `a zone made while recording cuts the fixes that follow it`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0, metresNorth = 1_000.0), fixAt(10, metresNorth = 1_010.0))
            zones = listOf(zoneAt(1_000.0))
            recorder.take(fixAt(20, metresNorth = 1_020.0), fixAt(30, metresNorth = 3_000.0))
            assertEquals(listOf(false, false, true, false), originals(uuid).map { it.hidden })
            assertEquals(listOf(0, 1, 3), queued(uuid).map { it.n })
            assertEquals(listOf(false, false, true), queued(uuid).map { it.newSegment })
        }

    @Test
    fun `a zone that is not whole hides everything the recorder takes`() =
        rig { _ ->
            zones = listOf(Zone(1, Double.NaN, Double.NaN, Double.NaN, null, Double.NaN, Double.NaN))
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0, metresNorth = 5_000.0), fixAt(10, metresNorth = 9_000.0))
            assertEquals(2, originals(uuid).size)
            assertEquals(0, stores.queue.length(uuid))
        }

    @Test
    fun `the steps in a hidden zone and the step across its edge are not in what is queued`() =
        rig { _ ->
            zones = listOf(zoneAt(500.0, radius = 100.0))
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            val counters = listOf(1_000L, 1_020L, 1_100L, 1_130L, 1_140L)
            val places = listOf(0.0, 0.0, 500.0, 0.0, 0.0)
            counters.forEachIndexed { i, counter ->
                sensors.steps = counter
                recorder.take(fixAt(i * 10L, metresNorth = places[i]))
            }
            // The original keeps them all: the person's own record.
            assertEquals(listOf(0, 20, 100, 130, 140), originals(uuid).map { it.fix.steps })
            // What goes up leaves out the 80 inside the zone and the 30 that span its edge.
            assertEquals(listOf(0, 20, 20, 30), queued(uuid).map { it.fix.steps })
            val walk = stores.walks.walk(uuid)!!
            assertEquals(140, walk.stepsTotal)
            assertEquals(30, walk.stepsOutside)
        }

    @Test
    fun `a step counter that went down counts from zero, and a switched-off one leaves steps out`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            sensors.steps = 5_000
            recorder.take(fixAt(0))
            // The phone restarted: the counter is 40 now.
            sensors.steps = 40
            recorder.take(fixAt(10))
            assertEquals(listOf(0, 40), queued(uuid).map { it.fix.steps })
            settings = DeviceSettings(sensors = SensorKey.entries.toSet() - SensorKey.STEPS)
            recorder.take(fixAt(20))
            assertNull(queued(uuid).last().fix.steps)
            assertNull(originals(uuid).last().fix.steps)
        }

    @Test
    fun `the sensors are merged on each fix and a sensor that throws leaves its reading out`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            sensors.battery = 80
            sensors.pressure = Timed(1_013.2, TestClock.START)
            recorder.take(fixAt(0))
            sensors.throwing = true
            recorder.take(fixAt(10))
            val queue = queued(uuid)
            assertEquals(80, queue[0].fix.battery)
            assertEquals(1_013.2, queue[0].fix.pressure!!, 1e-9)
            // The second fix is still taken, with what could not be read left out.
            assertEquals(2, queue.size)
            assertNull(queue[1].fix.battery)
            assertNull(queue[1].fix.pressure)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R13: the reminder of a long pause

    private suspend fun Rig.pausedRecorder(scope: CoroutineScope): Recorder {
        val recorder = recorder(scope)
        recorder.start()
        recorder.run { take(fixAt(0), fixAt(10, metresNorth = 10.0)) }
        clock.ms = TestClock.START + 15_000
        recorder.pause()
        return recorder
    }

    private val minute = 60_000L

    @Test
    fun `a pause is reminded of once, after 30 minutes`() =
        rig { _ ->
            val recorder = pausedRecorder(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            clock.ms = TestClock.START + 15_000 + 30 * minute - 1
            recorder.tick()
            assertFalse(recorder.state.value.reminder)
            clock.ms += 1
            recorder.tick()
            assertTrue(recorder.state.value.reminder)
            // It is given once the notification says it showed it.
            assertFalse(stores.walks.walk(uuid)!!.pauseReminded)
            recorder.reminded()
            assertTrue(stores.walks.walk(uuid)!!.pauseReminded)
            recorder.dismissReminder()
            assertFalse(recorder.state.value.reminder)
            clock.advance(10 * 60 * minute)
            recorder.tick()
            assertFalse(recorder.state.value.reminder)
        }

    @Test
    fun `closing the reminder counts as given`() =
        rig { _ ->
            val recorder = pausedRecorder(backgroundScope)
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            clock.advance(31 * minute)
            recorder.tick()
            assertTrue(recorder.state.value.reminder)
            recorder.dismissReminder()
            assertTrue(stores.walks.walk(uuid)!!.pauseReminded)
            recorder.tick()
            assertFalse(recorder.state.value.reminder)
        }

    @Test
    fun `a reminder the system dropped is still due after a kill, and one that was given is not`() =
        rig { _ ->
            val first = pausedRecorder(backgroundScope)
            val uuid =
                first.state.value.walk!!
                    .uuid
            clock.advance(45 * minute)
            first.tick()
            assertTrue(first.state.value.reminder)
            // Killed before the notification showed: nothing was written down.
            val second = recorder(backgroundScope)
            assertEquals(Recovered.PAUSED, second.recover())
            second.tick()
            assertTrue("a pause found long ago shows it at once", second.state.value.reminder)
            second.reminded()
            // Killed again after it showed.
            val third = recorder(backgroundScope)
            assertEquals(Recovered.PAUSED, third.recover())
            third.tick()
            assertFalse(third.state.value.reminder)
            assertTrue(stores.walks.walk(uuid)!!.pauseReminded)
        }

    @Test
    fun `a new pause is reminded of again`() =
        rig { _ ->
            val recorder = pausedRecorder(backgroundScope)
            clock.advance(31 * minute)
            recorder.tick()
            recorder.reminded()
            recorder.continueAfterPause()
            assertFalse(
                recorder.state.value.walk!!
                    .pauseReminded,
            )
            recorder.pause()
            clock.advance(31 * minute)
            recorder.tick()
            assertTrue(recorder.state.value.reminder)
        }

    @Test
    fun `there is no reminder while recording`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0))
            clock.advance(99 * minute)
            recorder.tick()
            assertFalse(recorder.state.value.reminder)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R14: still recording?

    /** Three fixes 100 m apart, then standing still (5 m) every 10 minutes: the question comes at the third of those. */
    private suspend fun Rig.walkThenStand(recorder: Recorder): String {
        recorder.start()
        val uuid =
            recorder.state.value.walk!!
                .uuid
        recorder.run {
            take(fixAt(0), fixAt(10, metresNorth = 100.0), fixAt(20, metresNorth = 200.0))
            take(fixAt(620, metresNorth = 205.0), fixAt(1_220, metresNorth = 200.0))
        }
        return uuid
    }

    @Test
    fun `thirty minutes within fifty metres asks once, and a pause takes the question away`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            walkThenStand(recorder)
            assertFalse(recorder.state.value.still)
            recorder.take(fixAt(1_820, metresNorth = 203.0))
            assertTrue(recorder.state.value.still)
            recorder.stillContinue()
            assertFalse(recorder.state.value.still)
            // The stretch is not asked about again.
            recorder.take(fixAt(2_420, metresNorth = 203.0))
            assertFalse(recorder.state.value.still)
            recorder.take(fixAt(3_020, metresNorth = 5_000.0), fixAt(5_000, metresNorth = 5_001.0))
            assertTrue("moved on and stood still again", recorder.state.value.still)
            recorder.pause()
            assertFalse(recorder.state.value.still)
        }

    @Test
    fun `stop on still recording ends the walk where the movement ended and drops the stretch`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            val uuid = walkThenStand(recorder)
            recorder.take(fixAt(1_820, metresNorth = 203.0))
            assertTrue(recorder.state.value.still)
            recorder.askStillStop()
            val ended = recorder.stillStop()!!
            assertFalse(ended.running)
            // The anchor is the last fix that moved: the third, at 20 s.
            assertEquals(TestClock.START + 20_000, ended.endedAtMs)
            assertEquals(3, ended.nextN)
            assertEquals(200.0, ended.distanceM, 1.0)
            assertEquals(listOf(0, 1, 2), originals(uuid).map { it.n })
            assertEquals(listOf(0, 1, 2), queued(uuid).map { it.n })
            // Nothing was sent, so nothing has to be deleted on the server.
            assertEquals(emptyList<SeqRange>(), ended.pendingDeletes)
            assertEquals(Phase.IDLE, recorder.state.value.phase)
        }

    @Test
    fun `stop on still recording has the server delete what it already holds of the stretch`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            val uuid = walkThenStand(recorder)
            recorder.take(fixAt(1_820, metresNorth = 203.0))
            // The upload had sent all 6 points.
            stores.walks.updateWalk(uuid) { it.copy(created = true, nextSeq = 6) }
            recorder.askStillStop()
            val ended = recorder.stillStop()!!
            assertEquals(listOf(SeqRange(3, 5)), ended.pendingDeletes)
            assertEquals(3, ended.nextSeq)
        }

    @Test
    fun `the delete reaches as far as a batch that may have been sent and not answered`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            val uuid = walkThenStand(recorder)
            recorder.take(fixAt(1_820, metresNorth = 203.0))
            stores.walks.updateWalk(uuid) { it.copy(created = true, nextSeq = 2, maybeSentTo = 6) }
            recorder.askStillStop()
            val ended = recorder.stillStop()!!
            // Three entries stay (0 to 2): the delete is from where the stretch began to as far as the doubt reaches (seq 5).
            assertEquals(listOf(SeqRange(3, 5)), ended.pendingDeletes)
            assertEquals(2, ended.nextSeq)
            assertEquals(6, ended.maybeSentTo)
        }

    @Test
    fun `stop on still recording with nothing to answer does nothing`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.askStillStop()
            assertNull(recorder.stillStop())
            recorder.start()
            recorder.askStillStop()
            assertNull(recorder.stillStop())
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
        }

    // ------------------------------------------------------------------------------------------------------------------
    // R15: after a kill

    @Test
    fun `a recording found after a kill goes on with a break in the track and the numbers where they were`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0), fixAt(10, metresNorth = 100.0), fixAt(20, metresNorth = 200.0))
            val distance = before.state.value.distanceM

            // The process died. A new recorder over the same stores:
            clock.ms = TestClock.START + 80_000
            val after = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, after.recover())
            val state = after.state.value
            assertEquals(Phase.RECORDING, state.phase)
            assertEquals(3, state.walk!!.nextN)
            assertEquals(distance, state.distanceM, 0.0)
            assertEquals(3, state.line.single().size)
            // The clock ran to the last fix, stopped there, and starts again now.
            assertEquals(20_000, state.walk!!.runMs)
            assertEquals(clock.ms, state.walk!!.clockFromMs)
            after.take(fixAt(90, metresNorth = 5_000.0))
            assertEquals(listOf(0, 1, 2, 3), originals(uuid).map { it.n })
            assertEquals(true, originals(uuid).last().gap)
            assertEquals(listOf(false, false, false, true), queued(uuid).map { it.newSegment })
            // No distance across the break, and a new segment on the line.
            assertEquals(distance, after.state.value.distanceM, 0.5)
            assertEquals(2, after.state.value.line.size)
        }

    @Test
    fun `after more than 30 minutes the person is asked first, and Continue goes on`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            before.take(fixAt(0), fixAt(10, metresNorth = 100.0))
            clock.ms = TestClock.START + 10_000 + 31 * minute
            val after = recorder(backgroundScope)
            assertEquals(Recovered.ASK, after.recover())
            assertEquals(Phase.RESUME, after.state.value.phase)
            assertEquals(31, after.state.value.gapMinutes)
            // Nothing records while the question is open.
            assertEquals(1, feed.starts)
            after.resumeAfterGap()
            assertEquals(Phase.RECORDING, after.state.value.phase)
            assertNull(after.state.value.gapMinutes)
            assertEquals(2, feed.starts)
        }

    @Test
    fun `exactly 30 minutes is not asked about`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            before.take(fixAt(0))
            clock.ms = TestClock.START + 30 * minute
            assertEquals(Recovered.RESUMED, recorder(backgroundScope).recover())
        }

    @Test
    fun `Stop after the question ends the walk at its last fix`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0), fixAt(10, metresNorth = 100.0))
            clock.ms = TestClock.START + 10_000 + 2 * 60 * minute
            val after = recorder(backgroundScope)
            assertEquals(Recovered.ASK, after.recover())
            val ended = after.stopFromResume()!!
            assertEquals(TestClock.START + 10_000, ended.endedAtMs)
            assertEquals(10_000, ended.runMs)
            assertFalse(stores.walks.walk(uuid)!!.running)
            assertEquals(Phase.IDLE, after.state.value.phase)
        }

    @Test
    fun `a walk with no fix that is found after a long gap is dropped when the person says stop`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            clock.advance(60 * minute)
            val after = recorder(backgroundScope)
            assertEquals(Recovered.ASK, after.recover())
            assertNull(after.stopFromResume())
            assertNull(stores.walks.walk(uuid))
        }

    @Test
    fun `a paused walk comes back paused, asks nothing and records nothing until Continue`() =
        rig { _ ->
            val before = pausedRecorder(backgroundScope)
            val uuid =
                before.state.value.walk!!
                    .uuid
            clock.advance(5 * 60 * minute)
            val after = recorder(backgroundScope)
            assertEquals(Recovered.PAUSED, after.recover())
            assertEquals(Phase.PAUSED, after.state.value.phase)
            assertEquals(1, feed.starts)
            after.take(fixAt(99_999))
            assertEquals(2, originals(uuid).size)
            after.continueAfterPause()
            assertEquals(Phase.RECORDING, after.state.value.phase)
            assertEquals(2, feed.starts)
            after.take(fixAt(100_000, metresNorth = 500.0))
            assertEquals(true, originals(uuid).last().gap)
            assertEquals(listOf(false, false, true), queued(uuid).map { it.newSegment })
        }

    @Test
    fun `nothing to find is none, and a walk in progress is not found again`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            assertEquals(Recovered.NONE, recorder.recover())
            recorder.start()
            assertEquals(Recovered.NONE, recorder.recover())
            assertEquals(1, stores.walks.allWalks().size)
        }

    @Test
    fun `a crash between an original and its queue entry is mended at the next start`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0), fixAt(10, metresNorth = 100.0))
            // The process died after the original of the third fix and before its queue entry.
            stores.originals.append(uuid, Original(2, fixAt(20, metresNorth = 200.0), hidden = false))
            clock.ms = TestClock.START + 30_000
            val after = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, after.recover())
            assertEquals(listOf(0, 1, 2), queued(uuid).map { it.n })
            assertEquals(
                3,
                after.state.value.walk!!
                    .nextN,
            )
        }

    @Test
    fun `the mending does not queue a point a zone made since would cut`() =
        rig { _ ->
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0, metresNorth = 5_000.0))
            stores.originals.append(uuid, Original(1, fixAt(10, metresNorth = 100.0), hidden = false))
            zones = listOf(zoneAt(100.0))
            clock.ms = TestClock.START + 30_000
            recorder(backgroundScope).recover()
            assertEquals(listOf(0), queued(uuid).map { it.n })
        }

    @Test
    fun `a walk is never found by another account`() =
        rig { _ ->
            owner = "a1"
            val mine = recorder(backgroundScope)
            mine.start()
            val uuid =
                mine.state.value.walk!!
                    .uuid
            mine.take(fixAt(0))
            owner = "a2"
            val recorder = recorder(backgroundScope)
            assertEquals(Recovered.NONE, recorder.recover())
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            // Nor can its originals be read as another account.
            assertEquals(emptyList<Original>(), originals(uuid, "a2"))
            assertTrue(stores.walks.walk(uuid)!!.running)
            owner = "a1"
            assertEquals(Recovered.RESUMED, recorder(backgroundScope).recover())
        }

    @Test
    fun `a walk whose login ended during it is taken up again after a kill, and stays its account's`() =
        rig { _ ->
            owner = "a1"
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0), fixAt(10, metresNorth = 10.0))

            owner = Owners.GUEST
            // Left by a log out, or by an earlier version: the login that ended by itself here is another's, or there was none.
            for (other in listOf(null, "a2")) {
                ended = other
                assertEquals(Recovered.NONE, recorder(backgroundScope).recover())
            }

            ended = "a1"
            val after = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, after.recover())
            after.take(fixAt(20, metresNorth = 20.0))

            val walk = stores.walks.walk(uuid)!!
            assertEquals("a1", walk.owner)
            assertEquals(3, originals(uuid, "a1").size)
        }

    /** Somebody signs in during a guest's walk, and the app is killed: the walk goes on, still the guest's (R10a, R15). */
    @Test
    fun `a guest's walk is taken up again after a kill also when somebody has signed in, and stays the guest's`() =
        rig { _ ->
            owner = Owners.GUEST
            val before = recorder(backgroundScope)
            before.start()
            val uuid =
                before.state.value.walk!!
                    .uuid
            before.take(fixAt(0), fixAt(10, metresNorth = 10.0))

            owner = "a1"
            val after = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, after.recover())
            after.take(fixAt(20, metresNorth = 20.0))

            assertEquals(Owners.GUEST, stores.walks.walk(uuid)!!.owner)
            assertEquals(3, originals(uuid, Owners.GUEST).size)
        }

    @Test
    fun `the account's own unfinished walk is taken up before the guest's`() =
        rig { _ ->
            stores.walks.putWalk(Walk("guest", Owners.GUEST, TestClock.START, nextN = 1, lastFixMs = TestClock.START))
            stores.walks.putWalk(Walk("mine", "a1", TestClock.START - 1000, nextN = 1, lastFixMs = TestClock.START))
            owner = "a1"
            val after = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, after.recover())
            assertEquals(
                "mine",
                after.state.value.walk
                    ?.uuid,
            )
        }

    @Test
    fun `an account that is signed in does not find the walk of one whose login ended, and a guest finds their own first`() =
        rig { _ ->
            stores.walks.putWalk(Walk(uuid = "theirs", owner = "a1", startedAtMs = clock.now()))
            ended = "a1"
            owner = "a2"
            assertEquals(Recovered.NONE, recorder(backgroundScope).recover())

            stores.walks.putWalk(Walk(uuid = "guest", owner = Owners.GUEST, startedAtMs = clock.now()))
            owner = Owners.GUEST
            val guest = recorder(backgroundScope)
            assertEquals(Recovered.RESUMED, guest.recover())
            assertEquals(
                "guest",
                guest.state.value.walk!!
                    .uuid,
            )
        }

    @Test
    fun `a Save that cannot be written takes a waiting Discard back too`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            recorder.askDiscard()
            stores.failing = true
            assertTrue(runCatching { recorder.stop("Fjelltur") }.isFailure)
            stores.failing = false

            assertNull(recorder.discardWalk())
            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            assertEquals("Fjelltur", recorder.stop("Fjelltur")!!.typedName)
        }

    @Test
    fun `a walk started as an account is that account's, and a guest's is the guest's`() =
        rig { _ ->
            owner = "a42"
            val signedIn = recorder(backgroundScope)
            signedIn.start()
            assertEquals(
                "a42",
                signedIn.state.value.walk!!
                    .owner,
            )
            signedIn.stop()

            owner = Owners.GUEST
            val guest = recorder(backgroundScope)
            guest.start()
            assertEquals(
                Owners.GUEST,
                guest.state.value.walk!!
                    .owner,
            )
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The account changes under a recording

    @Test
    fun `the walk of a deleted account is stopped and thrown away, another's is left alone`() =
        rig { _ ->
            owner = "a1"
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0))
            recorder.dropFor("a2")
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            recorder.dropFor("a1")
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertNull(stores.walks.walk(uuid))
            assertEquals(0, stores.queue.length(uuid))
            assertEquals(1, feed.stops)
        }

    @Test
    fun `a recording whose account changed is stopped and kept, locked to its owner, but a guest's is not`() =
        rig { _ ->
            owner = "a1"
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            assertTrue(recorder.stopIfNotOf("a2"))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            val kept = stores.walks.walk(uuid)!!
            assertFalse(kept.running)
            assertEquals("a1", kept.owner)

            owner = Owners.GUEST
            val guest = recorder(backgroundScope)
            guest.start()
            guest.take(fixAt(100))
            assertFalse(guest.stopIfNotOf("a2"))
            assertEquals(Phase.RECORDING, guest.state.value.phase)
            assertFalse(recorder.stopIfNotOf("a1"))
        }

    @Test
    fun `an upload that moves the walk to a new uuid is followed between two fixes`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val from =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0))
            recorder.rekey(from, "moved")
            assertEquals(
                "moved",
                recorder.state.value.walk!!
                    .uuid,
            )
            recorder.take(fixAt(10, metresNorth = 10.0))
            assertEquals(2, stores.queue.length("moved"))
            assertEquals(0, stores.queue.length(from))
            assertNull(stores.walks.walk(from))
        }

    // ------------------------------------------------------------------------------------------------------------------
    // Failures

    @Test
    fun `permission refused before the first fix drops the walk and says so`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            feed.fail(LocationError.DENIED)
            recorder.idle()
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertEquals(RecorderError.DENIED, recorder.state.value.error)
            assertNull(stores.walks.walk(uuid))
        }

    @Test
    fun `permission taken away during a walk pauses it, and Continue asks again`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0))
            clock.ms = TestClock.START + 20_000
            feed.fail(LocationError.DENIED)
            recorder.idle()
            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            assertEquals(RecorderError.DENIED, recorder.state.value.error)
            recorder.continueAfterPause()
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            assertNull(recorder.state.value.error)
        }

    @Test
    fun `no position for a while is shown as an error and goes when a fix comes`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            feed.fail(LocationError.UNAVAILABLE)
            recorder.idle()
            assertEquals(RecorderError.UNAVAILABLE, recorder.state.value.error)
            assertEquals(Phase.RECORDING, recorder.state.value.phase)
            recorder.take(fixAt(0))
            assertNull(recorder.state.value.error)
        }

    @Test
    fun `a disk that fails says so, loses only that fix and records on when it works again`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0))
            stores.failing = true
            recorder.take(fixAt(10, metresNorth = 10.0))
            assertEquals(RecorderError.STORAGE, recorder.state.value.error)
            stores.failing = false
            recorder.take(fixAt(20, metresNorth = 20.0))
            assertNull(recorder.state.value.error)
            assertEquals(listOf(0, 1), originals(uuid).map { it.n })
        }

    // ------------------------------------------------------------------------------------------------------------------
    // The storage is full

    /** What a command that cannot be written leaves is asked after it: the failure is the caller's to say. */
    private suspend fun refused(command: suspend () -> Unit) {
        assertTrue("a write that failed was not told", runCatching { command() }.isFailure)
    }

    @Test
    fun `a pause that cannot be written still stops the recording, and Continue loses no walking time`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(60, metresNorth = 60.0))
            stores.failing = true

            recorder.pause()

            val paused = recorder.state.value
            assertEquals(Phase.PAUSED, paused.phase)
            assertEquals(RecorderError.STORAGE, paused.error)
            assertFalse("the position is still read", feed.running)
            assertEquals(clock.ms, paused.walk!!.pausedAtMs)
            assertEquals(60_000L, paused.walk!!.runningMs(clock.ms + 99_000))

            stores.failing = false
            clock.advance(10 * 60_000L)
            recorder.continueAfterPause()

            assertNull(recorder.state.value.error)
            assertTrue(feed.running)
            val going =
                stores.walks.walk(
                    recorder.state.value.walk!!
                        .uuid,
                )!!
            assertEquals("the minute before the pause, and none of the pause", 60_000L, going.runningMs(clock.ms))
        }

    @Test
    fun `a walk whose pause was not written ends where it was paused`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0), fixAt(60, metresNorth = 60.0))
            val at = clock.ms
            stores.failing = true
            recorder.pause()
            stores.failing = false
            clock.advance(10 * 60_000L)

            val saved = recorder.stop()!!

            assertEquals(at, saved.endedAtMs)
            assertEquals(60_000L, saved.runMs)
        }

    @Test
    fun `a Discard that cannot be written keeps the walk for Continue, and the next one throws it away`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0))
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.askDiscard()
            stores.failing = true

            refused { recorder.discardWalk("a1") }

            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            assertNull("what is pressed next is asked anew", recorder.state.value.asked)
            assertEquals(
                uuid,
                recorder.state.value.walk
                    ?.uuid,
            )
            stores.failing = false
            assertNull("nobody asked for it now", recorder.discardWalk("a1"))
            recorder.continueAfterPause()
            recorder.take(fixAt(10, metresNorth = 10.0))
            assertEquals(listOf(0, 1), originals(uuid).map { it.n })

            recorder.askDiscard()
            assertEquals(uuid, recorder.discardWalk("a1")?.uuid)
            assertNull(stores.walks.walk(uuid))
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertFalse(feed.running)
        }

    @Test
    fun `a removed account's walk stops also when its delete cannot be written`() =
        rig { _ ->
            owner = "a1"
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0))
            stores.failing = true

            recorder.dropFor("a1")

            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertEquals(RecorderError.STORAGE, recorder.state.value.error)
            assertFalse(feed.running)
        }

    @Test
    fun `a walk that cannot be taken up leaves nothing behind, and is taken up when there is room`() =
        rig { _ ->
            recorder(backgroundScope).also {
                it.start()
                it.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            }
            stores.failing = true
            val recorder = recorder(backgroundScope)

            refused { recorder.recover() }

            assertEquals(Phase.IDLE, recorder.state.value.phase)
            assertNull(recorder.state.value.walk)
            assertTrue(
                "the walk that was not taken up is drawn",
                recorder.state.value.line
                    .isEmpty(),
            )
            stores.failing = false
            assertEquals(Recovered.RESUMED, recorder.recover())
            assertEquals(
                2,
                recorder.state.value.walk
                    ?.nextN,
            )
        }

    @Test
    fun `a walk whose clock cannot be started again is not half taken up`() =
        rig { _ ->
            recorder(backgroundScope).also {
                it.start()
                it.take(fixAt(0), fixAt(10, metresNorth = 10.0))
            }
            // What a kill between the two writes of a recovery leaves: the clock is folded, and not started.
            stores.walks.allWalks().forEach { walk -> stores.walks.updateWalk(walk.uuid) { it.copy(runMs = 10_000, clockFromMs = null) } }
            stores.failing = true
            val recorder = recorder(backgroundScope)

            refused { recorder.recover() }

            assertEquals(RecorderState(), recorder.state.value)
        }

    @Test
    fun `the reminder of a pause is given and closed though it cannot be written down`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            recorder.take(fixAt(0))
            recorder.pause()
            clock.advance(31 * 60_000L)
            recorder.tick()
            assertTrue(recorder.state.value.reminder)
            stores.failing = true

            recorder.reminded()
            recorder.dismissReminder()
            recorder.tick()

            assertFalse(recorder.state.value.reminder)
            assertEquals(Phase.PAUSED, recorder.state.value.phase)
        }

    @Test
    fun `a waiting walk whose permission went is paused when it cannot be dropped`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            stores.failing = true

            feed.fail(LocationError.DENIED)
            recorder.idle()

            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            assertEquals(RecorderError.DENIED, recorder.state.value.error)
            assertFalse(feed.running)
        }

    @Test
    fun `a fix the feed delivers after the walk ended is not taken`() =
        rig { _ ->
            val recorder = recorder(backgroundScope)
            recorder.start()
            val uuid =
                recorder.state.value.walk!!
                    .uuid
            recorder.take(fixAt(0))
            recorder.stop()
            recorder.take(fixAt(10, metresNorth = 10.0))
            assertEquals(1, originals(uuid).size)
            assertNotNull(stores.walks.walk(uuid))
        }
}
