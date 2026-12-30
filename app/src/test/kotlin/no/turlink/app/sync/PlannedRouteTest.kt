package no.turlink.app.sync

import no.turlink.app.recording.Zone
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of the web's `public-route.test.ts`: what of a planned route may leave the phone. All places are made up. */
class PlannedRouteTest {
    private val zone = Zone(1, 60.0, 10.0, 200.0, shiftBearing = 0.0, shiftFraction = 0.5)

    private fun line(vararg at: Pair<Double, Double>) = at.map { (lon, lat) -> LonLatPoint(lon, lat) }

    private fun encoded(
        zones: List<Zone>,
        vararg lines: List<LonLatPoint>,
    ) = PlannedRoute("r", lines.toList()).encoded(zones)

    @Test
    fun `keeps the breaks, and leaves out lone points and every stretch a zone reaches`() {
        val route =
            arrayOf(
                line(7.0 to 60.0, 8.0 to 60.0, 10.0 to 60.0, 11.0 to 60.0, 12.0 to 60.0),
                line(14.0 to 60.0),
                line(15.0 to 60.0, 16.0 to 60.0),
            )
        assertEquals(
            "[[[7.0,60.0],[8.0,60.0]],[[11.0,60.0],[12.0,60.0]],[[15.0,60.0],[16.0,60.0]]]",
            encoded(listOf(zone), *route),
        )
        // Two safe ends with the zone between them.
        assertNull(encoded(listOf(zone), line(9.0 to 60.0, 11.0 to 60.0)))
        assertNull(encoded(listOf(zone.copy(radius = Double.NaN)), *route))
    }

    @Test
    fun `refuses nothing, and places that are none`() {
        assertNull(encoded(emptyList()))
        assertNull(encoded(emptyList(), line(1.0 to 2.0)))
        for (bad in listOf(
            181.0 to 60.0,
            -181.0 to 0.0,
            0.0 to 91.0,
            10.0 to -91.0,
            Double.NaN to 12.0,
            12.0 to Double.POSITIVE_INFINITY,
        )) {
            assertNull(encoded(emptyList(), line(1.0 to 2.0, 3.0 to 4.0, bad)))
            assertNull(encoded(emptyList(), line(1.0 to 2.0, 3.0 to 4.0), line(bad)))
        }
    }

    @Test
    fun `cuts a zone at the date line, and a stretch across it`() {
        val zones = listOf(zone.copy(lon = 179.9999))
        assertNull(encoded(zones, line(-179.9999 to 60.0, -179.0 to 60.0)))
        assertNull(encoded(zones, line(179.0 to 60.0, -179.0 to 60.0)))
    }

    @Test
    fun `is bounded by points and by bytes`() {
        val full = List(8_000) { LonLatPoint(it / 100.0, 60.0) }
        assertTrue(encoded(emptyList(), full)!!.length < 256_000)
        assertNull(encoded(emptyList(), full, line(12.0 to 59.0, 12.0 to 60.0)))
        assertNull(encoded(emptyList(), full.map { LonLatPoint(it.lon + 0.123456789012345, 60.12345678901234) }))
        assertFalse(PlannedRoute("r", listOf(full)).toString().contains("60.0"))
    }
}
