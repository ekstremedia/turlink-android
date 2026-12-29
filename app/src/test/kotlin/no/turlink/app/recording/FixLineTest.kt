package no.turlink.app.recording

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Where a fix's height comes from, and that finding it never changes the order of a walk or holds it up. */
@OptIn(ExperimentalCoroutinesApi::class)
class FixLineTest {
    private val fixes = CopyOnWriteArrayList<Fix>()

    /** The geoid lies 46 m over the ellipsoid here (a round number for the test; `GeoidHeightsTest` reads the real tables). */
    private var heights = SeaLevelHeights { _, _, ellipsoid -> ellipsoid - 46.0 }
    private var asked = 0

    private fun raw(
        n: Int,
        msl: Double? = null,
        ellipsoid: Double? = 1166.0 + n,
    ) = RawLocation(timeMs = n * 1000L, lat = 61.62, lon = 8.28, mslAltitudeM = msl, altitudeEllipsoidM = ellipsoid)

    private fun TestScope.line() =
        FixLine(
            LocationMapper(AltitudeFilter()),
            { lat, lon, m ->
                asked++
                heights.fromEllipsoid(lat, lon, m)
            },
            StandardTestDispatcher(testScheduler),
            onFix = fixes::add,
        )

    @Test
    fun `a phone that gives only the ellipsoid's height gets one above the sea, and a climb is a climb`() =
        runTest {
            val line = line()
            repeat(3) { line.offer(raw(it), null) }
            advanceUntilIdle()
            assertEquals(listOf(1120.0, 1121.0, 1122.0), fixes.map { it.ele })
            line.close()
        }

    @Test
    fun `the platform's own sea level height is used as it is and nothing is converted`() =
        runTest {
            val line = line()
            line.offer(raw(0, msl = 1118.5), null)
            advanceUntilIdle()
            assertEquals(1118.5, fixes.single().ele!!, 0.0)
            assertEquals(0, asked)
            line.close()
        }

    @Test
    fun `no height at all is a fix without one`() =
        runTest {
            val line = line()
            line.offer(raw(0, ellipsoid = null), null)
            line.offer(raw(1, ellipsoid = Double.NaN), null)
            advanceUntilIdle()
            assertEquals(listOf(null, null), fixes.map { it.ele })
            assertEquals(0, asked)
            line.close()
        }

    @Test
    fun `a conversion that fails keeps the fix and leaves the height out, never the ellipsoid's`() =
        runTest {
            val line = line()
            heights = SeaLevelHeights { _, _, _ -> throw IOException("no tables") }
            line.offer(raw(0), null)
            heights = SeaLevelHeights { _, _, _ -> null }
            line.offer(raw(1), null)
            advanceUntilIdle()
            assertEquals(listOf(0L, 1000L), fixes.map { it.t })
            assertTrue(fixes.all { it.ele == null })
            line.close()
        }

    @Test
    fun `a converted height anchors the barometer, which then carries it through a fix without one`() =
        runTest {
            val line = line()
            line.offer(raw(0), 880.0)
            line.offer(raw(1, ellipsoid = null), 879.0)
            advanceUntilIdle()
            assertEquals(1120.0, fixes[0].ele!!, 0.001)
            assertEquals(1129.3, fixes[1].ele!!, 0.5)
            line.close()
        }

    @Test
    fun `without a height to anchor it the barometer alone gives none`() =
        runTest {
            val line = line()
            line.offer(raw(0, ellipsoid = null), 880.0)
            advanceUntilIdle()
            assertNull(fixes.single().ele)
            line.close()
        }

    @Test
    fun `after close nothing comes out, not what was waiting either`() =
        runTest {
            val line = line()
            line.offer(raw(0), null)
            line.close()
            line.offer(raw(1), null)
            advanceUntilIdle()
            assertTrue(fixes.isEmpty())
        }

    /** On real threads: a read that hangs cannot be cancelled, so the test holds one for good and lets it go at the end. */
    @Test
    fun `a conversion that hangs costs the heights and not the walk, and the order stays`() {
        val hang = CountDownLatch(1)
        val done = CountDownLatch(3)
        var calls = 0
        val line =
            FixLine(
                LocationMapper(AltitudeFilter()),
                { _, _, _ ->
                    calls++
                    hang.await()
                    0.0
                },
                Dispatchers.IO,
                convertMs = 100,
            ) {
                fixes += it
                done.countDown()
            }
        repeat(3) { line.offer(raw(it), null) }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(0L, 1000L, 2000L), fixes.map { it.t })
        assertTrue(fixes.all { it.ele == null })
        assertEquals("no second read is started behind one that hangs", 1, calls)
        hang.countDown()
        line.close()
    }
}
