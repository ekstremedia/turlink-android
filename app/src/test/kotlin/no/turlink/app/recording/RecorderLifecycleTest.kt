package no.turlink.app.recording

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What happens to a [Recorder] around its own life: the scope it runs in ending, commands that arrive back to back, and a long walk
 * found again after a kill. The rules of recording are `RecorderTest`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecorderLifecycleTest {
    // A recorder whose scope has ended -------------------------------------------------------------------------------------

    @Test
    fun `a recorder whose scope ended fails every command at once instead of waiting for a reader that is gone`() =
        runTest {
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            val feed = FakeFeed()
            val recorder = testRecorder(MemoryStores(), scope, feed = feed)
            recorder.start()
            assertTrue(recorder.isActive)
            assertTrue(feed.running)

            scope.cancel()
            runCurrent()

            assertFalse(recorder.isActive)
            // The feed was let go with it: a service that died must not leave a location client running.
            assertFalse(feed.running)
            // Not a hang (an unbounded channel accepts a send that nobody will read): every command throws.
            assertStopped { recorder.dropFor("a1") }
            assertStopped { recorder.idle() }
            assertStopped { recorder.pause() }
            assertStopped { recorder.askDiscard() }
            assertStopped { recorder.discardWalk("a1") }
        }

    /** The command throws [RecorderStoppedException] within a second (of virtual time: a hang would be a timeout instead). */
    private suspend fun assertStopped(command: suspend () -> Unit) {
        val failure = runCatching { withTimeout(1_000) { command() } }.exceptionOrNull()
        assertTrue("expected RecorderStoppedException, got $failure", failure is RecorderStoppedException)
    }

    @Test
    fun `a command waiting behind a job when the scope ends fails with it and does not wait for ever`() =
        runTest {
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            val holding = CompletableDeferred<List<Zone>>()
            val feed = FakeFeed()
            val recorder = testRecorder(MemoryStores(), scope, feed = feed, zones = { holding.await() })
            recorder.start()
            // A fix is being taken and cannot finish (the zones are being read) ...
            feed.deliver(fixAt(0))
            runCurrent()
            // ... and a command waits behind it.
            val waiting = async { runCatching { recorder.idle() } }
            runCurrent()
            assertFalse(waiting.isCompleted)

            scope.cancel()
            runCurrent()

            val outcome = withTimeout(1_000) { waiting.await() }
            assertTrue(outcome.exceptionOrNull() is RecorderStoppedException)
        }

    // Commands that arrive back to back ------------------------------------------------------------------------------------

    @Test
    fun `a Pause tapped while a Continue is still waiting is not lost`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val feed = FakeFeed()
            val recorder = testRecorder(stores, backgroundScope, clock, feed)
            recorder.start()
            clock.ms = fixAt(0).t
            feed.deliver(fixAt(0))
            recorder.idle()
            recorder.pause()
            assertEquals(Phase.PAUSED, recorder.state.value.phase)

            // Both are asked before either has run: Continue first, Pause right behind it.
            val resumed = launch { recorder.continueAfterPause() }
            val paused = launch { recorder.pause() }
            resumed.join()
            paused.join()

            assertEquals(Phase.PAUSED, recorder.state.value.phase)
            assertEquals(2, feed.starts)
            assertFalse(feed.running)
            assertTrue(
                stores.walks
                    .walk(
                        recorder.state.value.walk!!
                            .uuid,
                    )!!
                    .pausedAtMs != null,
            )
        }

    @Test
    fun `a Pause with nothing to pause is not an error and leaves the next recording working`() =
        runTest {
            val feed = FakeFeed()
            val recorder = testRecorder(MemoryStores(), backgroundScope, feed = feed)
            recorder.pause()
            assertEquals(Phase.IDLE, recorder.state.value.phase)
            recorder.start()
            val clockFix = fixAt(0)
            feed.deliver(clockFix)
            recorder.idle()
            // A Pause while idle did not leave the feed switched off for the walk that began after it.
            assertEquals(
                1,
                recorder.state.value.walk!!
                    .nextN,
            )
        }

    // A long walk ---------------------------------------------------------------------------------------------------------

    @Test
    fun `a walk of 21000 fixes is found again after a kill in a bounded time, with the whole line`() =
        runTest {
            val stores = MemoryStores()
            val clock = TestClock()
            val walk = Walk("long", "a1", TestClock.START, running = true, nextN = 21_000, lastFixMs = TestClock.START + 21_000 * 5_000L)
            stores.walks.putWalk(walk)
            repeat(21_000) { n ->
                val fix = fixAt(n * 5L, metresNorth = n * 6.0, ele = 100.0 + n % 50)
                stores.originals.append("long", Original(n, fix, hidden = false))
                stores.queue.append("long", QueueEntry(n, fix))
            }
            clock.ms = TestClock.START + 21_000 * 5_000L + 60_000
            val recorder = testRecorder(stores, backgroundScope, clock)

            val started = System.nanoTime()
            val found = recorder.recover()
            val seconds = (System.nanoTime() - started) / 1e9

            assertEquals(Recovered.RESUMED, found)
            val state = recorder.state.value
            assertEquals(21_000, state.line.sumOf { it.size })
            assertEquals(21_000, state.heights.fixes)
            assertEquals(1, state.line.size)
            // Linear, not quadratic: 21,000 copies of a list that grows to 21,000 would be hundreds of millions of reference copies
            // and a pile of garbage on a phone. The bound is generous for a slow test machine; what it excludes is the quadratic one.
            assertTrue("took $seconds s", seconds < 10.0)
        }

    @Test
    fun `an older view of the line never changes when the walk grows`() =
        runTest {
            val feed = FakeFeed()
            val clock = TestClock()
            val recorder = testRecorder(MemoryStores(), backgroundScope, clock, feed)
            recorder.start()
            clock.ms = fixAt(0).t
            feed.deliver(fixAt(0))
            recorder.idle()
            val before = recorder.state.value.line
            val frozen = before.map { it.toList() }
            clock.ms = fixAt(10).t
            feed.deliver(fixAt(10, metresNorth = 50.0))
            recorder.idle()
            assertEquals(
                2,
                recorder.state.value.line
                    .single()
                    .size,
            )
            // The state a screen already holds is untouched by the fix that came after it.
            assertEquals(frozen, before.map { it.toList() })
            assertEquals(1, before.single().size)
        }
}
