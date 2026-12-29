package no.turlink.app.recording

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.ui.map.liveNumbers
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The live height, profile and ascent of a walk are the smoothed ones (R44), the recorded fixes are not changed, and a walk found
 * again after a kill says the same. The rule itself is pinned by the core's cases (`NumbersTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SmoothedHeightsTest {
    private val stores = MemoryStores()
    private val clock = TestClock()

    /** A walk of level ground at 100 m, five seconds a fix, with one bad height at [spikeAt]. */
    private suspend fun TestScope.walk(
        count: Int,
        spikeAt: Int,
    ): Recorder {
        val feed = FakeFeed()
        val recorder = testRecorder(stores, backgroundScope, clock, feed)
        recorder.start()
        repeat(count) { i ->
            val fix = fixAt(i * 5L, metresNorth = i * 6.0, ele = if (i == spikeAt) 160.0 else 100.0)
            clock.ms = fix.t
            feed.deliver(fix)
        }
        runCurrent()
        return recorder
    }

    private fun Recorder.shown() = liveNumbers(state.value, clock.ms)!!

    @Test
    fun `a single bad height in the middle of a walk reaches neither the profile nor the ascent`() =
        runTest {
            val numbers = walk(count = 12, spikeAt = 6).shown()

            assertEquals(Numbers.Profile.Drawn(List(12) { 100.0 }), numbers.profile)
            assertEquals(100.0, numbers.heightM!!, 0.0)
            assertEquals(0.0, numbers.ascentM!!, 0.0)
            // The recorded points are never changed (R44).
            assertEquals(
                160.0,
                stores.originals
                    .originals("a1", "walk-1")[6]
                    .fix.ele!!,
                0.0,
            )
        }

    @Test
    fun `a bad height on the latest fix does not become the live height`() =
        runTest {
            assertEquals(100.0, walk(count = 8, spikeAt = 7).shown().heightM!!, 0.0)
        }

    @Test
    fun `a walk found again after a kill shows the same smoothed numbers`() =
        runTest {
            val before = walk(count = 12, spikeAt = 6).shown()
            val again = testRecorder(stores, backgroundScope, clock)

            again.recover()

            val after = again.shown()
            assertEquals(before.profile, after.profile)
            assertEquals(before.heightM, after.heightM)
            assertEquals(before.ascentM, after.ascentM)
        }
}
