package no.turlink.app.ui.map

import no.turlink.app.trips.TrimEnds
import no.turlink.app.trips.TrimFix
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The cut as the map draws it (R44): the web's `trim-layers.test.ts`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimLineTest {
    private fun line(
        size: Int,
        vararg gaps: Int,
    ) = TrimLine(List(size) { TrimFix(60.0, it.toDouble(), gap = it in gaps) })

    /** The fixes of each line of [part]: a fix's longitude is its number here. */
    private fun TrimLine.drawn(
        ends: TrimEnds,
        part: String,
    ): List<List<Int>> {
        val features = JSONObject(geoJson(ends)).getJSONArray("features")
        val one =
            (0 until features.length()).map(features::getJSONObject).single {
                it.getJSONObject("properties").getString("part") == part
            }
        val coordinates = one.getJSONObject("geometry").getJSONArray("coordinates")
        if (one.getJSONObject("geometry").getString("type") == "Point") return listOf(listOf(coordinates.getDouble(0).toInt()))
        return List(coordinates.length()) { i ->
            coordinates.getJSONArray(i).let { l -> List(l.length()) { l.getJSONArray(it).getDouble(0).toInt() } }
        }
    }

    @Test
    fun `the whole line is kept until an end is cut`() {
        val line = line(5)
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), line.drawn(TrimEnds(), "kept"))
        assertEquals(emptyList<Any>(), line.drawn(TrimEnds(), "cut"))
    }

    @Test
    fun `each cut end reaches the new end's fix, and a dot stands there`() {
        val line = line(6)
        val ends = TrimEnds(1, 4)
        assertEquals(listOf(listOf(1, 2, 3, 4)), line.drawn(ends, "kept"))
        assertEquals(listOf(listOf(0, 1), listOf(4, 5)), line.drawn(ends, "cut"))
        assertEquals(listOf(listOf(1)), line.drawn(ends, "from"))
        assertEquals(listOf(listOf(4)), line.drawn(ends, "to"))
    }

    @Test
    fun `nothing is joined across a break`() {
        val line = line(6, 3)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), line.drawn(TrimEnds(), "kept"))
        // The new start is the first fix after the break: what lies before it stops where it stopped.
        assertEquals(listOf(listOf(0, 1, 2)), line.drawn(TrimEnds(from = 3), "cut"))
    }

    @Test
    fun `a long track is thinned, with the two ends and each segment's exactly`() {
        val line = line(20_000, 9_998)
        val kept = line.drawn(TrimEnds(3, 19_996), "kept")
        assertTrue("${kept.sumOf { it.size }}", kept.sumOf { it.size } in 3_900..TrimLine.DRAWN + 6)
        assertEquals(listOf(3 to 9_997, 9_998 to 19_996), kept.map { it.first() to it.last() })
    }

    @Test
    fun `the end that was moved is the one the map keeps in view`() {
        val line = line(9)
        val before = TrimShown(line, TrimEnds(1, 7))
        assertEquals(5.0, TrimShown(line, TrimEnds(1, 5)).movedFrom(before)!!.longitude, 0.0)
        assertEquals(0.0, TrimShown(line, TrimEnds(null, 7)).movedFrom(before)!!.longitude, 0.0)
        assertNull(before.movedFrom(before))
        assertNull(before.movedFrom(null))
    }
}
