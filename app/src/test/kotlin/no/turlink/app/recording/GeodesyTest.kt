package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class GeodesyTest {
    @Test
    fun `a degree of latitude is 111195 metres on the core's sphere`() {
        assertEquals(111_195.08, Geodesy.METRES_PER_DEGREE, 0.01)
        assertEquals(111_195.08, Geodesy.between(LatLon(60.0, 10.0), LatLon(61.0, 10.0)), 0.01)
    }

    @Test
    fun `a degree of longitude shrinks with the cosine of the latitude`() {
        // Half at 60 N, to the metre.
        assertEquals(111_195.08 / 2, Geodesy.between(LatLon(60.0, 10.0), LatLon(60.0, 11.0)), 20.0)
    }

    @Test
    fun `the distance of a place to itself is zero and the ruler is symmetric`() {
        val a = LatLon(59.9139, 10.7522)
        val b = LatLon(60.3913, 5.3221)
        assertEquals(0.0, Geodesy.between(a, a), 0.0)
        assertEquals(Geodesy.between(a, b), Geodesy.between(b, a), 1e-6)
    }

    @Test
    fun `Oslo to Bergen is about 305 kilometres as the crow flies`() {
        assertEquals(305_000.0, Geodesy.between(LatLon(59.9139, 10.7522), LatLon(60.3913, 5.3221)), 3_000.0)
    }

    @Test
    fun `antipodes do not make a square root of a number past one`() {
        val half = Math.PI * Geodesy.EARTH_RADIUS_M
        assertEquals(half, Geodesy.between(LatLon(0.0, 0.0), LatLon(0.0, 180.0)), 1e-6)
        assertEquals(half, Geodesy.between(LatLon(90.0, 0.0), LatLon(-90.0, 0.0)), 1e-6)
    }

    // The core's own tests (`crates/turlink-core/src/geo.rs`), with its tolerances.

    @Test
    fun `a degree of latitude is a degree of arc to a micrometre, as the core pins it`() {
        val expected = Geodesy.EARTH_RADIUS_M * Math.PI / 180.0
        assertEquals(expected, Geodesy.between(LatLon(61.0, 8.0), LatLon(62.0, 8.0)), 1e-6)
        assertEquals(111_195.0, expected, 1.0)
    }

    @Test
    fun `the same point is exactly zero away`() {
        assertEquals(0.0, Geodesy.between(LatLon(61.5, 8.8), LatLon(61.5, 8.8)), 0.0)
    }

    @Test
    fun `a parallel shrinks with the cosine of the latitude, the great circle bowing a little`() {
        val equator = Geodesy.between(LatLon(0.0, 8.0), LatLon(0.0, 9.0))
        val sixty = Geodesy.between(LatLon(60.0, 8.0), LatLon(60.0, 9.0))
        assertEquals(0.5, sixty / equator, 0.001)
    }

    @Test
    fun `distances equal the numbers the core's formula gives, to a micrometre`() {
        // Worked out outside this code with the core's haversine (atan2 form, R = 6,371,008.8 m).
        assertEquals(305_067.1348058615, Geodesy.between(LatLon(59.9139, 10.7522), LatLon(60.3913, 5.3221)), 1e-6)
        assertEquals(55_597.01086489692, Geodesy.between(LatLon(60.0, 8.0), LatLon(60.0, 9.0)), 1e-6)
        assertEquals(111_195.0802335329, Geodesy.between(LatLon(0.0, 8.0), LatLon(0.0, 9.0)), 1e-6)
        assertEquals(100.07557221119194, Geodesy.between(LatLon(60.0, 10.0), LatLon(60.0009, 10.0)), 1e-6)
    }

    @Test
    fun `across the antimeridian and near the pole the short way is measured`() {
        assertEquals(11.119508022827116, Geodesy.between(LatLon(60.0, 179.9999), LatLon(60.0, -179.9999)), 1e-6)
        assertEquals(22.239016047711765, Geodesy.between(LatLon(89.9999, 0.0), LatLon(89.9999, 180.0)), 1e-6)
    }
}
