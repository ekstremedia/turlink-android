package no.turlink.app.recording

import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.Reply
import no.turlink.app.trips.DeviceTracks
import org.json.JSONArray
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

    /** What the server answers for the corrected line, and for the one before the corrections. */
    private var line: JSONObject? = null
    private var before: JSONObject? = null
    private val reads = mutableListOf<String>()

    private suspend fun follow(summary: JSONObject?) =
        follower.follow(stores.walks.walk("w")!!, summary) { original ->
            reads += if (original) "original" else "line"
            (if (original) before else line)?.let { Reply(200, it) } ?: Reply(0)
        }

    /** The list's word of a correction: the ends do not move with it. */
    private fun corrected(
        version: Int = 1,
        updated: String = "2026-12-29T10:00:00Z",
    ) = summary(0, 9).put("uuid", "w").put("edit_version", version).put("updated_at", updated)

    /** The server's line of the fixes [kept], some of them [moved], with a new segment at the [starts]. */
    private fun lineOf(
        kept: List<Int>,
        starts: List<Int> = emptyList(),
        moved: Map<Int, LatLon> = emptyMap(),
        trip: JSONObject = corrected(),
    ): JSONObject {
        val at = kept.map { moved[it] ?: fixes[it].place }
        val track =
            JSONObject()
                .put("seq", JSONArray(kept))
                .put("t", JSONArray(kept.map(::time)))
                .put("lat", JSONArray(at.map { it.lat }))
                .put("lon", JSONArray(at.map { it.lon }))
                .put("starts", JSONArray(starts))
        return JSONObject().put("trip", trip).put("track", track)
    }

    private suspend fun drawn() = DeviceTracks.points(stores.originals.originals("a1", "w"), cut())

    @Test
    fun `a stretch taken out on the website is left out here, with a break and the server's numbers, and no original goes`() =
        runTest {
            seed()
            line = lineOf(listOf(0, 1, 2, 6, 7, 8, 9), starts = listOf(3))
            assertTrue(follow(corrected()))

            assertEquals(listOf(0, 1, 2, 6, 7, 8, 9).map(::time), drawn().map { it.timeMs })
            assertEquals(listOf(time(6)), drawn().filter { it.newSegment }.map { it.timeMs })
            assertEquals(Triple(700.0, 12.0, 35.0), cut()!!.run { Triple(distanceM, ascentM, durationS) })
            assertEquals("Tur ved vannet", stores.walks.walk("w")!!.name)
            assertEquals(10, stores.originals.originals("a1", "w").size)
            assertEquals("one read is enough", listOf("line"), reads)
            // Every list names it again: nothing is read or written while it says the same.
            assertFalse(follow(corrected()))
            assertEquals(1, reads.size)
        }

    @Test
    fun `a moved point is drawn where it was moved to, found by the line before the corrections`() =
        runTest {
            seed()
            val place = fixAt(0, metresNorth = 430.0).place
            line = lineOf(listOf(0, 1, 2, 4, 5, 6, 7, 8, 9), moved = mapOf(4 to place))
            before = lineOf((0..9).toList())
            assertTrue(follow(corrected()))

            assertEquals(listOf("line", "original"), reads)
            assertEquals(mapOf(4 to place), cut()!!.correction!!.moved)
            assertEquals(listOf(SeqRange(3, 3)), cut()!!.correction!!.removed)
            val point = drawn().single { it.timeMs == time(4) }
            assertEquals(place, LatLon(point.lat, point.lon))
        }

    @Test
    fun `undoing a correction brings the line back, and an older answer changes nothing`() =
        runTest {
            seed()
            line = lineOf(listOf(0, 1, 2, 9))
            follow(corrected(version = 1))
            line = lineOf((0..9).toList(), trip = corrected(version = 2, updated = "2026-12-29T11:00:00Z"))
            assertTrue(follow(corrected(version = 2, updated = "2026-12-29T11:00:00Z")))
            assertEquals(10, drawn().size)
            assertEquals(2, reads.size)

            assertFalse(follow(corrected(version = 1)))
            assertFalse(follow(summary(0, 9)))
            assertEquals(2L, cut()!!.correction!!.version)
            assertEquals(2, reads.size)
        }

    @Test
    fun `points the server never had, or that were deleted for a hidden zone, do not hinder the match`() =
        runTest {
            seed(hidden = setOf(0, 1))
            // Fix 5 was taken out of the queue by a zone made before the walk was sent, so the server's numbers close up there.
            line = lineOf(listOf(2, 3, 4, 6, 9), starts = listOf(3, 4))
            assertTrue(follow(corrected()))
            assertEquals(listOf(2, 3, 4, 6, 9).map(::time), drawn().map { it.timeMs })
        }

    @Test
    fun `a line that cannot be read, or changed between the two reads, marks nothing and is asked for again`() =
        runTest {
            seed()

            suspend fun refused() = assertTrue(runCatching { follow(corrected()) }.isFailure)
            refused()
            line = lineOf(listOf(0, 1), moved = mapOf(1 to fixAt(0, metresNorth = 5.0).place))
            refused()
            before = lineOf((0..9).toList(), trip = corrected(version = 2))
            refused()
            line = lineOf(listOf(0, 1)).apply { getJSONObject("track").put("lat", JSONArray(listOf(60.0))) }
            refused()
            assertNull(cut())
            assertNull(stores.walks.walk("w")!!.name)
        }

    @Test
    fun `a line that is not of this recording gives its ends and numbers, and is not read again before it changes`() =
        runTest {
            seed()
            val trip = summary(0, 7).put("uuid", "w").put("edit_version", 1).put("updated_at", "2026-12-29T10:00:00Z")
            val elsewhere = (0..7).associateWith { LatLon(61.0, 9.0 + it / 100.0) }
            line = lineOf((0..7).toList(), moved = elsewhere, trip = trip)
            before = lineOf((0..7).toList(), moved = elsewhere, trip = trip)
            assertTrue(follow(trip))
            assertEquals((0..7).map(::time), drawn().map { it.timeMs })
            assertEquals(700.0, cut()!!.distanceM)
            assertFalse(follow(trip))
            assertEquals(2, reads.size)
        }

    @Test
    fun `a new name from another device is taken, also over one that was typed here`() =
        runTest {
            seed()
            stores.walks.updateWalk("w") { it.copy(name = "Fra telefonen", typedName = "Fra telefonen") }
            assertTrue(follow(summary(0, 9)))
            assertEquals("Tur ved vannet", stores.walks.walk("w")!!.run { typedName ?: name })
            assertNull(cut())
            assertFalse("the same again writes nothing", follow(summary(0, 9)))
        }

    @Test
    fun `a name typed here that is not sent yet stays`() =
        runTest {
            seed(endSent = false)
            stores.walks.updateWalk("w") { it.copy(typedName = "Fra telefonen") }
            assertFalse(follow(summary(0, 9)))
            assertEquals("Fra telefonen", stores.walks.walk("w")!!.typedName)
        }

    @Test
    fun `a walk that was not cut is not marked`() =
        runTest {
            seed()
            stores.walks.updateWalk("w") { it.copy(name = "Tur ved vannet") }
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
    fun `a cut made here while an older answer was on its way stays`() =
        runTest {
            val asked = seed()
            follow(summary(0, 7))
            assertFalse(follower.follow(asked, summary(0, 9).put("name", "Fra listen")) { null })
            assertEquals(null to 7, cut()!!.fromN to cut()!!.toN)
            assertEquals("Tur ved vannet", stores.walks.walk("w")!!.name)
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
            follow(summary(2, 8))
            assertNull(cut())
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
            follow(summary(outside, 9))
            assertNull(cut())
            assertTrue("further in: that is a cut", follow(summary(outside + 1, 9)))
            assertEquals(outside + 1, cut()!!.fromN)
        }

    @Test
    fun `it is read back as it was kept`() {
        val correction =
            Correction(3, "2026-12-29T10:00:00Z", listOf(SeqRange(1, 4), SeqRange(9, 9)), setOf(5), mapOf(6 to LatLon(60.25, 10.5)))
        listOf(Cut(3, null, 1, 2), Cut(null, 7, 1, 2, 3.5, 4.0, 5.0), Cut(null, null, 1, 2, correction = correction))
            .forEach { assertEquals(it, Cut.ofJson(it.toJson())) }
        assertNull(Cut.ofJson("{}"))
        assertTrue(Cut(3, 7, 1, 2).keeps(3) && Cut(3, 7, 1, 2).keeps(7))
        assertFalse(Cut(3, 7, 1, 2).keeps(2) || Cut(3, 7, 1, 2).keeps(8))
    }
}
