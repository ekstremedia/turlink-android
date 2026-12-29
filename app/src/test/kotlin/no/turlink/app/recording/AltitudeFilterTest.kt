package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Height above **mean** sea level, smoothed by the barometer where there is one (decision 12, `docs/app-api.md` "One point"). */
class AltitudeFilterTest {
    @Test
    fun `the standard atmosphere says 1013 hPa is sea level and about 8 metres for each hPa below it`() {
        assertEquals(0.0, AltitudeFilter.baroAltitude(1013.25), 1e-9)
        assertEquals(1000.0, AltitudeFilter.baroAltitude(898.7), 10.0)
        assertEquals(8.3, AltitudeFilter.baroAltitude(1012.25), 0.2)
    }

    @Test
    fun `without a barometer the height is the sea level height the satellites gave, as it is`() {
        val filter = AltitudeFilter()
        assertEquals(1234.5, filter.next(msl = 1234.5, pressureHpa = null)!!, 0.0)
        assertEquals(1240.0, filter.next(msl = 1240.0, pressureHpa = null)!!, 0.0)
    }

    @Test
    fun `without a sea level height and without ever having had one there is no height (never an ellipsoid height)`() {
        assertNull(AltitudeFilter().next(msl = null, pressureHpa = 950.0))
        assertNull(AltitudeFilter().next(msl = null, pressureHpa = null))
    }

    @Test
    fun `the first fix with both is anchored to the satellites and the barometer then carries the climb`() {
        val filter = AltitudeFilter()
        val first = filter.next(msl = 500.0, pressureHpa = 955.0)!!
        assertEquals(500.0, first, 1e-9)

        // The satellites' height jumps about (a 15 m wobble), the barometer says 8.3 m up: the answer follows the barometer.
        val second = filter.next(msl = 515.0, pressureHpa = 954.0)!!
        assertEquals(508.3, second, 1.0)
        assertTrue("a satellite wobble must not be passed on whole", second < 512.0)
    }

    @Test
    fun `a slow disagreement between the barometer and the satellites (the weather) is followed in the end`() {
        val filter = AltitudeFilter()
        filter.next(msl = 500.0, pressureHpa = 955.0)
        var last = 0.0
        repeat(400) { last = filter.next(msl = 530.0, pressureHpa = 955.0)!! }
        assertEquals(530.0, last, 1.0)
    }

    @Test
    fun `a fix with no satellite height still gets one from the barometer once it has been anchored`() {
        val filter = AltitudeFilter()
        filter.next(msl = 500.0, pressureHpa = 955.0)
        assertEquals(508.3, filter.next(msl = null, pressureHpa = 954.0)!!, 1.0)
    }

    @Test
    fun `a pressure outside what air can be is ignored, and the satellites' height stands`() {
        val filter = AltitudeFilter()
        assertEquals(700.0, filter.next(msl = 700.0, pressureHpa = 12.0)!!, 0.0)
        assertEquals(700.0, filter.next(msl = 700.0, pressureHpa = Double.NaN)!!, 0.0)
        assertNotNull(filter.next(msl = 701.0, pressureHpa = 1200.0))
    }

    @Test
    fun `a barometer that goes away and comes back anchors again instead of carrying an old offset`() {
        val filter = AltitudeFilter()
        filter.next(msl = 500.0, pressureHpa = 955.0)
        filter.next(msl = 900.0, pressureHpa = null)
        // New anchor: 900 m at 900 hPa, not the old offset applied to the new pressure.
        assertEquals(900.0, filter.next(msl = 900.0, pressureHpa = 900.0)!!, 1e-9)
    }
}
