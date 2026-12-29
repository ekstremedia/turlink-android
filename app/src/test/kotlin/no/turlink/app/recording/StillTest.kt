package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Still recording?" (R14): one question after 30 minutes within 50 m, never twice for a stretch. */
class StillTest {
    private val minute = 60_000L
    private val here = LatLon(60.0, 10.0)

    /** A ruler where a longitude degree is a kilometre and latitude does not count: easy to move "50 m". */
    private val ruler = Metres { a, b -> Math.abs(a.lon - b.lon) * 1000 }

    private fun fix(
        t: Long,
        metres: Double,
    ) = Fix(t = t, lat = here.lat, lon = here.lon + metres / 1000)

    private fun fold(vararg fixes: Fix): List<Still.Step> {
        val steps = mutableListOf<Still.Step>()
        var state: Still.State? = null
        fixes.forEachIndexed { n, fix ->
            val step = Still.step(state, n, fix, ruler)
            steps += step
            state = step.state
        }
        return steps
    }

    @Test
    fun `the first fix is the anchor and asks nothing`() {
        val steps = fold(fix(0, 0.0))
        assertFalse(steps.single().prompt)
        assertEquals(0, steps.single().state.anchorN)
    }

    @Test
    fun `thirty minutes within fifty metres asks once, at the first fix that is thirty minutes on`() {
        val steps = fold(fix(0, 0.0), fix(10 * minute, 10.0), fix(29 * minute, 20.0), fix(30 * minute, 30.0), fix(31 * minute, 20.0))
        assertEquals(listOf(false, false, false, true, false), steps.map { it.prompt })
        assertTrue(steps.last().state.prompted)
    }

    @Test
    fun `a fix farther than fifty metres moves the anchor and starts over`() {
        val steps = fold(fix(0, 0.0), fix(20 * minute, 51.0), fix(49 * minute, 55.0), fix(50 * minute, 60.0))
        // The anchor moved at minute 20: 30 minutes from there is minute 50.
        assertEquals(listOf(false, false, false, true), steps.map { it.prompt })
        assertEquals(1, steps.last().state.anchorN)
        assertEquals(20 * minute, steps.last().state.anchorT)
    }

    @Test
    fun `exactly fifty metres is still standing still`() {
        // The ruler is handed in, so the edge is hit exactly instead of through the rounding of a longitude.
        val anchor = Still.step(null, 0, fix(0, 0.0), ruler).state
        assertTrue(Still.step(anchor, 1, fix(30 * minute, 0.0)) { _, _ -> 50.0 }.prompt)
        assertFalse(Still.step(anchor, 1, fix(30 * minute, 0.0)) { _, _ -> 50.0001 }.prompt)
    }

    @Test
    fun `a stretch that was asked about is not asked about again until the person moves and stands still again`() {
        val steps =
            fold(
                fix(0, 0.0),
                fix(30 * minute, 5.0),
                fix(90 * minute, 5.0),
                // Moves on and stands still again: a new question waits another 30 minutes.
                fix(91 * minute, 500.0),
                fix(120 * minute, 505.0),
                fix(121 * minute, 505.0),
            )
        assertEquals(listOf(false, true, false, false, false, true), steps.map { it.prompt })
    }
}
