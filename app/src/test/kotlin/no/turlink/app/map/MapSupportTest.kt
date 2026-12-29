package no.turlink.app.map

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scale bar's steps and the ring around a place (the map screen's two small drawings that are not MapLibre's). */
class MapSupportTest {
    @Test
    fun `the bar is the longest round length that fits`() {
        // 10 m for each pixel and room for 100 px: 1000 m is the longest of 1, 2 and 5 times a power of ten that fits.
        assertEquals(1000, ScaleSteps.choose(10.0, 100f)!!.metres)
        // 0.5 m for each pixel: 50 m fits (100 px), 100 m does not.
        assertEquals(50, ScaleSteps.choose(0.5, 100f)!!.metres)
        assertEquals(200, ScaleSteps.choose(2.5, 100f)!!.metres)
    }

    @Test
    fun `the bar's width is its length at that scale, and never wider than the room`() {
        val bar = ScaleSteps.choose(3.0, 100f)!!
        assertEquals(bar.metres / 3.0, bar.widthPx.toDouble(), 0.01)
        assertTrue(bar.widthPx <= 100f)
    }

    @Test
    fun `a scale that is not a number, or no room, is no bar`() {
        assertNull(ScaleSteps.choose(Double.NaN, 100f))
        assertNull(ScaleSteps.choose(0.0, 100f))
        assertNull(ScaleSteps.choose(-1.0, 100f))
        assertNull(ScaleSteps.choose(1.0, 0f))
        assertNotNull(ScaleSteps.choose(0.01, 100f))
    }

    @Test
    fun `the label is metres below a kilometre and kilometres from it`() {
        assertEquals("500 m", ScaleSteps.label(500))
        assertEquals("1 km", ScaleSteps.label(1000))
        assertEquals("20 km", ScaleSteps.label(20_000))
    }

    @Test
    fun `a ring is closed and every point of it is the radius from the centre`() {
        val centre = LatLon(61.6, 8.3)
        val ring = Circles.around(centre, 300.0)
        assertEquals(ring.first(), ring.last())
        ring.forEach { assertEquals(300.0, Geodesy.between(centre, it), 3.0) }
    }
}
