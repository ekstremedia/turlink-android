package no.turlink.app.recording.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Phase
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.testRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the foreground service decides (R13 to R15), on the JVM: [RecordingSession] with a fake notification shade and upload. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingSessionTest {
    private class Ports : SessionPorts {
        var flushes = 0
        var schedules = 0
        var discards = 0
        var ended = 0
        var inFront = false
        val shown = mutableListOf<NotificationKind>()
        val cancelled = mutableListOf<NotificationKind>()
        var stillStops = 0
        var noRoom = 0

        override suspend fun flushUpload() {
            flushes++
        }

        override suspend fun scheduleUpload() {
            schedules++
        }

        /** What a Discard waits for: nothing, until a test keeps the upload busy. */
        var beforeDiscard: suspend () -> Unit = {}

        override suspend fun discardRecording() {
            discards++
            beforeDiscard()
        }

        override suspend fun stopWhereStill() {
            stillStops++
        }

        override fun couldNotStart() {
            noRoom++
        }

        override fun showPrompt(kind: NotificationKind) {
            shown += kind
        }

        override fun cancelPrompt(kind: NotificationKind) {
            cancelled += kind
        }

        override fun endService() {
            ended++
        }

        override fun screenInFront() = inFront
    }

    /** One service life: its scope, recorder, feed and session over [stores]. A "kill" is [kill]: the scope ends, the stores stay. */
    private class Life(
        test: TestScope,
        stores: MemoryStores,
        clock: TestClock,
        val ports: Ports = Ports(),
    ) {
        val scope = CoroutineScope(StandardTestDispatcher(test.testScheduler) + Job())
        val feed = FakeFeed()
        val recorder: Recorder = testRecorder(stores, scope, clock = clock, feed = feed)
        val session = RecordingSession(recorder, ports)

        fun kill() = scope.cancel()

        /** The uuid of the walk this life holds, or null when it holds none. */
        fun walkId(): String? =
            recorder.state.value.walk
                ?.uuid
    }

    private suspend fun walkOfThreeFixes(
        life: Life,
        test: TestScope,
    ) {
        life.recorder.start()
        listOf(0L to 0.0, 10L to 20.0, 20L to 40.0).forEach { (t, m) ->
            life.feed.deliver(fixAt(t, metresNorth = m))
            test.runCurrent()
        }
        life.recorder.idle()
    }

    @Test
    fun `two restores of a live walk keep it, never end the service and never send it`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val dead = Life(this, stores, clock)
            walkOfThreeFixes(dead, this)
            dead.kill()
            runCurrent()

            // The cold start from the "Resume recording" notification: the activity's intent and the screen both ask.
            val life = Life(this, stores, clock)
            launch { life.session.begin(restore = true) }
            launch { life.session.begin(restore = true) }
            runCurrent()
            life.session.begin(restore = true)

            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)
            assertTrue(life.session.began)
            assertEquals("the walk was ended by a second restore", 0, life.ports.ended)
            assertEquals("the running walk was sent", 0, life.ports.flushes)
            assertEquals(1, life.feed.starts)
            life.scope.cancel()
        }

    @Test
    fun `ending never sends or stops while a walk is running`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())
            life.session.begin(restore = false)
            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)

            life.session.end()

            assertEquals(0, life.ports.flushes)
            assertEquals(0, life.ports.ended)
            assertEquals(0, life.ports.schedules)
            life.scope.cancel()
        }

    @Test
    fun `a restore that finds no walk sends the finished ones once and ends the service`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())

            life.session.begin(restore = true)

            assertFalse(life.session.began)
            assertEquals(1, life.ports.flushes)
            assertEquals(1, life.ports.ended)
            life.scope.cancel()
        }

    @Test
    fun `Record next to a stranded walk takes that walk up and does not make a second one`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val dead = Life(this, stores, clock)
            walkOfThreeFixes(dead, this)
            val strandedUuid = dead.walkId()
            dead.kill()
            runCurrent()

            val life = Life(this, stores, clock)
            life.session.begin(restore = false)

            assertEquals(strandedUuid, life.walkId())
            assertEquals(1, stores.walks.allWalks().count { it.running })
            assertTrue(life.session.began)
            life.scope.cancel()
        }

    @Test
    fun `Stop pressed after the process died recovers the walk first and saves it`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val dead = Life(this, stores, clock)
            walkOfThreeFixes(dead, this)
            val uuid = dead.walkId()
            dead.kill()
            runCurrent()

            // A fresh service whose recorder never recovered: the button arrives first.
            val life = Life(this, stores, clock)
            life.session.command(NotifyAction.STOP)
            // The service's watcher sees the recorder go idle.
            life.session.idled()

            val saved = stores.walks.walk(checkNotNull(uuid))
            assertNotNull(saved)
            assertFalse("the walk is still running", saved!!.running)
            assertNotNull(saved.endedAtMs)
            assertEquals(Phase.IDLE, life.recorder.state.value.phase)
            assertEquals(1, life.ports.ended)
            life.scope.cancel()
        }

    @Test
    fun `a button with no walk ends the service at once and records nothing`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())

            life.session.command(NotifyAction.CONTINUE)
            life.session.command(NotifyAction.PAUSE)

            assertEquals(Phase.IDLE, life.recorder.state.value.phase)
            assertEquals(0, life.feed.starts)
            assertTrue("the service stayed as a zombie", life.ports.ended >= 1)
            life.scope.cancel()
        }

    @Test
    fun `Stop with fewer than two fixes throws the walk away, with two or more it is saved`() =
        runTest {
            val short = Life(this, MemoryStores(), TestClock())
            short.session.begin(restore = false)
            short.feed.deliver(fixAt(0))
            runCurrent()
            short.session.command(NotifyAction.STOP)
            assertEquals(1, short.ports.discards)

            val stores = MemoryStores()
            val long = Life(this, stores, TestClock())
            long.session.begin(restore = false)
            listOf(0L to 0.0, 10L to 20.0, 20L to 40.0).forEach { (t, m) ->
                long.feed.deliver(fixAt(t, metresNorth = m))
                runCurrent()
            }
            long.session.command(NotifyAction.STOP)
            assertEquals(0, long.ports.discards)
            assertNull(stores.walks.allWalks().firstOrNull { it.running })
            short.scope.cancel()
            long.scope.cancel()
        }

    @Test
    fun `Pause from the notification pauses the walk and Continue records again`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())
            life.session.begin(restore = false)

            life.session.command(NotifyAction.PAUSE)
            assertEquals(Phase.PAUSED, life.recorder.state.value.phase)

            life.session.command(NotifyAction.CONTINUE)
            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)
            life.scope.cancel()
        }

    @Test
    fun `Continue from the notification does not wait for a Discard that waits for the upload`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())
            val release = CompletableDeferred<Unit>()
            life.ports.beforeDiscard = {
                life.recorder.askDiscard()
                release.await()
            }
            life.session.begin(restore = false)
            life.feed.deliver(fixAt(0))
            runCurrent()

            // Stop on a walk of one fix throws it away.
            launch { life.session.command(NotifyAction.STOP) }
            runCurrent()
            assertEquals(Phase.PAUSED, life.recorder.state.value.phase)
            launch { life.session.command(NotifyAction.CONTINUE) }
            runCurrent()

            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)
            release.complete(Unit)
            runCurrent()
            life.scope.cancel()
        }

    @Test
    fun `Stop on Still recording ends the walk through the graph, which closes the question first`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())
            life.session.begin(restore = false)

            life.session.command(NotifyAction.STILL_STOP)

            assertEquals(1, life.ports.stillStops)
            assertEquals(1, life.ports.schedules)
            life.scope.cancel()
        }

    @Test
    fun `the questions are notifications only while the map is not in front, each once`() =
        runTest {
            val life = Life(this, MemoryStores(), TestClock())
            val current = life.recorder.state.value
            val still = current.copy(still = true)

            life.ports.inFront = true
            life.session.prompts(still)
            assertTrue(life.ports.shown.isEmpty())

            life.ports.inFront = false
            life.session.prompts(still)
            life.session.prompts(still)
            assertEquals(listOf(NotificationKind.STILL), life.ports.shown)

            life.session.prompts(still.copy(still = false))
            assertEquals(listOf(NotificationKind.STILL), life.ports.cancelled)
            life.scope.cancel()
        }

    // ---- The storage is full

    @Test
    fun `Record with no room says so and ends the service, and works when there is room`() =
        runTest {
            val stores = MemoryStores().apply { failing = true }
            val life = Life(this, stores, TestClock())

            life.session.begin(restore = false)

            assertEquals(1, life.ports.noRoom)
            assertEquals(1, life.ports.ended)
            assertEquals(Phase.IDLE, life.recorder.state.value.phase)
            stores.failing = false
            // The system may give the next start to the service that has not gone yet.
            life.session.begin(restore = false)
            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)
            life.scope.cancel()
        }

    @Test
    fun `a walk that cannot be taken up is said and ends the service, and is taken up when there is room`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val dead = Life(this, stores, clock)
            walkOfThreeFixes(dead, this)
            val uuid = dead.walkId()
            dead.kill()
            runCurrent()
            stores.failing = true
            val life = Life(this, stores, clock)

            life.session.begin(restore = true)
            life.session.command(NotifyAction.STOP)

            assertEquals(2, life.ports.noRoom)
            assertEquals(2, life.ports.ended)
            assertEquals("a walk that could not be taken up is not sent as ended", 0, life.ports.flushes)
            stores.failing = false
            life.session.begin(restore = true)
            assertEquals(uuid, life.walkId())
            life.scope.cancel()
        }

    @Test
    fun `the notification's buttons with no room leave the walk going, and say so on the map`() =
        runTest {
            val stores = MemoryStores()
            val life = Life(this, stores, TestClock())
            life.session.begin(restore = false)
            life.feed.deliver(fixAt(0))
            life.feed.deliver(fixAt(10, metresNorth = 20.0))
            life.recorder.idle()
            stores.failing = true

            life.session.command(NotifyAction.STOP)
            assertEquals(Phase.RECORDING, life.recorder.state.value.phase)
            assertEquals(RecorderError.STORAGE, life.recorder.state.value.error)

            life.session.command(NotifyAction.PAUSE)
            assertEquals(Phase.PAUSED, life.recorder.state.value.phase)

            life.session.command(NotifyAction.CONTINUE)
            assertEquals("nothing records behind a pause", Phase.PAUSED, life.recorder.state.value.phase)
            assertEquals(RecorderError.STORAGE, life.recorder.state.value.error)
            assertEquals(0, life.ports.ended)
            life.scope.cancel()
        }

    @Test
    fun `the reminder is posted though it cannot be written down, and once`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val life = Life(this, stores, clock)
            life.session.begin(restore = false)
            life.feed.deliver(fixAt(0))
            life.recorder.idle()
            life.recorder.pause()
            clock.advance(31 * 60_000L)
            life.recorder.tick()
            stores.failing = true

            life.session.prompts(life.recorder.state.value)
            life.session.prompts(life.recorder.state.value)

            assertEquals(listOf(NotificationKind.REMINDER), life.ports.shown)
            life.scope.cancel()
        }
}
