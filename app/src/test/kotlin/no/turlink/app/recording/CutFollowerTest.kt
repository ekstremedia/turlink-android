package no.turlink.app.recording

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The phone's copy of a walk follows a cut made anywhere (R44), and keeps every fix it recorded. A made-up walk, 100 m a fix. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CutFollowerTest {
    private val stores = MemoryStores()
    private val follower = CutFollower(stores.walks, stores.originals)
    private val fixes = (0..9).map { fixAt(it.toLong() * 5, metresNorth = it * 100.0) }

    private fun time(n: Int) = fixes[n].t

    private fun summary(
        from: Int,
        to: Int,
    ) = JSONObject()
        .put("started_at_ms", time(from))
        .put("ended_at_ms", time(to))
        .put("name", "Tur ved vannet")
        .put("totals", JSONObject().put("distance_m", 700.0).put("ascent_m", 12.0).put("duration_s", 35.0))

    private suspend fun seed(
        hidden: Set<Int> = emptySet(),
        endSent: Boolean = true,
    ): Walk {
        val walk = Walk("w", "a1", time(0), endedAtMs = time(9) + 9_000, running = false, created = true, endSent = endSent)
        stores.walks.putWalk(walk)
        fixes.forEachIndexed { n, fix -> stores.originals.append("w", Original(n, fix, n in hidden)) }
        return walk
    }

    private suspend fun cut() = stores.walks.walk("w")!!.cut

    private suspend fun follow(summary: JSONObject?) = follower.follow(stores.walks.walk("w")!!, summary)

    @Test
    fun `a walk that was not cut is not marked`() =
        runTest {
            seed()
            assertFalse(follow(summary(0, 9)))
            assertFalse(follow(null))
            assertFalse(follow(JSONObject()))
            assertNull(cut())
        }

    @Test
    fun `each end that moved is marked, with the server's numbers and name, and every original stays`() =
        runTest {
            seed()
            assertTrue(follow(summary(0, 7)))
            assertEquals(Cut(null, 7, time(0), time(7), 700.0, 12.0, 35.0), cut())
            assertEquals("Tur ved vannet", stores.walks.walk("w")!!.name)
            assertFalse("the same again writes nothing", follow(summary(0, 7)))
            assertTrue(follow(summary(2, 7)))
            assertEquals(2 to 7, cut()!!.fromN to cut()!!.toN)
            assertFalse("an answer older than the mark", follow(summary(0, 9)))
            assertEquals(2 to 7, cut()!!.fromN to cut()!!.toN)
            assertEquals(10, stores.originals.originals("a1", "w").size)
        }

    @Test
    fun `a walk still being sent is not judged`() =
        runTest {
            seed(endSent = false)
            assertFalse(follow(summary(0, 5)))
            assertNull(cut())
        }

    @Test
    fun `hidden ends were never sent, so the server's times are those of the rest`() =
        runTest {
            seed(hidden = setOf(0, 1, 9))
            assertFalse(follow(summary(2, 8)))
            assertTrue(follow(summary(2, 6)))
            assertEquals(null to 6, cut()!!.fromN to cut()!!.toN)
        }

    @Test
    fun `a zone made before the walk was sent explains a moved end only at the first fix outside it`() =
        runTest {
            seed()
            // Its cut circle takes the first fixes, and none of the last.
            stores.walks.putZone(Zone(0, fixes[0].lat, fixes[0].lon, 250.0, shiftBearing = 180.0, shiftFraction = 0.3))
            val zone = stores.walks.zones().single()
            val outside = fixes.indexOfFirst { !Zones.insideCut(zone, it.place, Geodesy) }
            assertTrue("the zone cuts some fixes", outside in 1..5)
            assertFalse(follow(summary(outside, 9)))
            assertTrue("further in: that is a cut", follow(summary(outside + 1, 9)))
            assertEquals(outside + 1, cut()!!.fromN)
        }

    @Test
    fun `it is read back as it was kept`() {
        listOf(Cut(3, null, 1, 2), Cut(null, 7, 1, 2, 3.5, 4.0, 5.0)).forEach { assertEquals(it, Cut.ofJson(it.toJson())) }
        assertNull(Cut.ofJson("{}"))
        assertTrue(Cut(3, 7, 1, 2).keeps(3) && Cut(3, 7, 1, 2).keeps(7))
        assertFalse(Cut(3, 7, 1, 2).keeps(2) || Cut(3, 7, 1, 2).keeps(8))
    }
}
