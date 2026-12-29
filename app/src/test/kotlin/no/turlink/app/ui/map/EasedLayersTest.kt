package no.turlink.app.ui.map

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** My tracks, the trip that is looked at and the followed route ease in and out on the map (R43), and go at once when they must. */
class EasedLayersTest {
    /** A screen that draws as fast as it is asked to, 16 ms apart. */
    private class Frames : MonotonicFrameClock {
        private var at = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            yield()
            at += 16_000_000
            return onFrame(at)
        }
    }

    private val eased = EasedLayers()
    private val seen = mutableListOf<String>()

    private suspend fun ease(
        there: Boolean,
        emptied: Int = 0,
        onDraw: () -> Unit = {},
    ) = eased.ease(
        there,
        emptied,
        fill = { seen += "fill" },
        draw = {
            seen += it.toString()
            onDraw()
        },
        empty = { seen += "empty" },
    )

    private fun levels() = seen.mapNotNull { it.toFloatOrNull() }

    @Test
    fun `what comes is on the map before it is seen, and what goes is taken off once it is not`() =
        runTest {
            withContext(Frames()) {
                ease(there = true)
                assertEquals("fill", seen.first())
                assertEquals(0f, levels().first())
                assertEquals(1f, levels().last())
                assertTrue("in steps: $seen", levels().size > 8 && levels() == levels().sorted())

                seen.clear()
                ease(there = false)
                assertEquals("empty", seen.last())
                assertEquals(1f, levels().first())
                assertEquals(0f, levels().last())
                assertTrue("in steps: $seen", levels().size > 8 && levels() == levels().sortedDescending())
            }
        }

    @Test
    fun `what must not be seen any more goes in one step`() =
        runTest {
            withContext(Frames()) {
                ease(there = true)
                seen.clear()
                ease(there = false, emptied = 1)
                assertEquals("never seen again, and off the map in the same step", listOf("0.0", "empty"), seen)

                // The next one's come as anybody's do.
                seen.clear()
                ease(there = true, emptied = 1)
                assertTrue("in steps: $seen", levels().size > 8)
            }
        }

    @Test
    fun `what was on its way out already goes at once too when whose it was is gone`() =
        runTest {
            withContext(Frames()) {
                ease(there = true)
                var drawn = 0
                val leaving = launch { ease(there = false) { drawn++ } }
                while (drawn < 5) yield()
                leaving.cancel()
                leaving.join()
                seen.clear()
                ease(there = false, emptied = 1)
                assertEquals(listOf("0.0", "empty"), seen)
            }
        }

    @Test
    fun `one that comes back half-way turns round from where it is, and is not taken off`() =
        runTest {
            withContext(Frames()) {
                ease(there = true)
                seen.clear()
                var drawn = 0
                val leaving = launch { ease(there = false) { drawn++ } }
                while (drawn < 5) yield()
                leaving.cancel()
                leaving.join()
                val left = levels().last()
                assertTrue("half-way: $left", left > 0f && left < 1f)
                seen.clear()
                ease(there = true)
                assertEquals(left, levels().first())
                assertEquals(1f, levels().last())
                assertTrue("empty" !in seen)
            }
        }

    @Test
    fun `with Remove animations it is there, or gone, at the next frame`() =
        runTest {
            val removed =
                object : MotionDurationScale {
                    override val scaleFactor = 0f
                }
            withContext(Frames() + removed) {
                ease(there = true)
                assertTrue("nothing between: $seen", levels().all { it == 0f || it == 1f })
                assertEquals(1f, levels().last())
            }
        }
}
