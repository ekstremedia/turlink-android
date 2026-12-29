package no.turlink.app.trips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a track's fixes lie on the trimmer's slider, its profile, and the two ends (R44): the web's `TrimStrip.test.ts`. */
class TrimAxisTest {
    private fun fix(
        north: Double,
        t: Long? = null,
        ele: Double? = null,
        speed: Double? = null,
        gap: Boolean = false,
    ) = TrimFix(60 + north / 111_195.0, 10.0, ele, t, speed, gap)

    private fun shares(
        axis: TrimAxis,
        size: Int,
    ) = List(size) { axis.share(it) }

    @Test
    fun `it runs over time, and the time of a break passes on it`() {
        val fixes = listOf(fix(0.0, 0), fix(10.0, 10_000), fix(500.0, 90_000, gap = true), fix(510.0, 100_000))
        val axis = TrimAxis.of(fixes)
        assertEquals(TrimAxis.By.TIME, axis.by)
        assertEquals(listOf(0.0, 0.1, 0.9, 1.0), shares(axis, 4))
        val profile = TrimProfile.of(fixes, axis)
        assertEquals(TrimProfile.Of.SPEED, profile.of)
        // The first fix after a break has no speed: one point on each side, and nothing joins them.
        assertEquals(listOf(1, 1), profile.runs.map { it.size })
    }

    @Test
    fun `a fix without a time and a clock that ran back stand still`() {
        val axis = TrimAxis.of(listOf(fix(0.0, 0), fix(10.0), fix(20.0, 5_000), fix(30.0, 4_000), fix(40.0, 9_000)))
        assertEquals(listOf(0.0, 0.0, 0.5, 0.5, 1.0), shares(axis, 5))
    }

    @Test
    fun `without times it runs over the distance and draws the heights, and without either it counts the fixes`() {
        val fixes = listOf(fix(0.0, ele = 100.0), fix(100.0, ele = 200.0), fix(400.0, ele = 150.0))
        val axis = TrimAxis.of(fixes)
        assertEquals(TrimAxis.By.DISTANCE, axis.by)
        assertEquals(0.25, axis.share(1), 1e-6)
        val profile = TrimProfile.of(fixes, axis)
        assertEquals(TrimProfile.Of.HEIGHT, profile.of)
        assertEquals(listOf(0.94f, 0.08f, 0.51f), profile.runs.single().map { it.second })

        val still = List(3) { fix(0.0) }
        assertEquals(TrimAxis.By.INDEX, TrimAxis.of(still).by)
        assertEquals(TrimProfile.Of.NONE, TrimProfile.of(still, TrimAxis.of(still)).of)
    }

    @Test
    fun `the recorded speed goes before the one of the positions`() {
        val fixes = listOf(fix(0.0, 0), fix(30.0, 10_000), fix(60.0, 20_000, speed = 6.0))
        val run = TrimProfile.of(fixes, TrimAxis.of(fixes)).runs.single()
        // 3 m/s of 6, and 6 of 6.
        assertEquals(0.51f, run[0].second, 0.001f)
        assertEquals(0.08f, run[1].second, 0.001f)
    }

    @Test
    fun `the nearest fix is the earlier of two that are as near`() {
        val axis = TrimAxis.of(listOf(fix(0.0, 0), fix(1.0, 1_000), fix(2.0, 2_000), fix(3.0, 10_000)))
        assertEquals(0, axis.nearest(0.05))
        assertEquals(1, axis.nearest(0.11))
        assertEquals(2, axis.nearest(0.6))
        assertEquals(3, axis.nearest(1.0))
    }

    @Test
    fun `20,000 fixes give about a point for each pixel`() {
        val fixes = List(20_000) { fix(it.toDouble(), it * 1000L) }
        val points =
            TrimProfile
                .of(fixes, TrimAxis.of(fixes))
                .runs
                .single()
                .size
        assertTrue("$points", points in 290..TrimProfile.COLUMNS)
    }

    @Test
    fun `a handle put back is an end that is not cut, and the two never cross`() {
        val from = TrimEnds.End.FROM
        val to = TrimEnds.End.TO
        val ends = TrimEnds().moved(from, 3, last = 9).moved(to, 7, last = 9)
        assertEquals(TrimEnds(3, 7), ends)
        assertEquals(TrimEnds(6, 7), ends.moved(from, 9, last = 9))
        assertEquals(TrimEnds(3, 4), ends.moved(to, 0, last = 9))
        assertEquals(TrimEnds(null, 7), ends.moved(from, 0, last = 9))
        assertEquals(TrimEnds(3, null), ends.moved(to, 9, last = 9))
        assertEquals(4..9, ends.limits(to, last = 9))
        assertEquals(0..6, ends.limits(from, last = 9))
    }
}
