package no.turlink.app.routes

import no.turlink.app.trips.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteGateTest {
    private fun sent(view: Box) = (RouteGate.admit(view) as RouteGate.Gated.Sent).box

    @Test
    fun `a view is sent rounded outward to a thousandth of a degree`() {
        assertEquals(Box(10.123, 59.951, 10.457, 60.0), sent(Box(10.12345, 59.9519, 10.45601, 59.99901)))
    }

    @Test
    fun `a view that lies on the grid stays where it is`() {
        val box = Box(10.6, 59.85, 10.9, 60.0)
        assertEquals(box, sent(box))
    }

    @Test
    fun `a view over 200 km is refused and never shrunk`() {
        assertEquals(RouteGate.Gated.Refused(RouteProblem.TOO_WIDE), RouteGate.admit(Box(8.0, 59.0, 9.0, 61.0)))
        assertTrue(RouteGate.fits(Box(8.0, 59.0, 9.0, 60.7)))
    }

    @Test
    fun `the 200 km limit applies after rounding the view out to the grid`() {
        // The unrounded height fits. Rounding expands it from 1.7982 to 1.799 degrees.
        val view = Box(8.0, 59.0004, 9.0, 60.7986)
        assertTrue(RouteGate.longestSideM(view) < 200_000.0)
        assertFalse(RouteGate.fits(view))
        assertEquals(RouteGate.Gated.Refused(RouteProblem.TOO_WIDE), RouteGate.admit(view))
    }

    @Test
    fun `what is no rectangle on the globe is refused`() {
        val refused = RouteGate.Gated.Refused(RouteProblem.INVALID)
        assertEquals(refused, RouteGate.admit(Box(179.0, 60.0, 181.0, 61.0)))
        assertEquals(refused, RouteGate.admit(Box(10.0, 61.0, 11.0, 60.0)))
        assertEquals(refused, RouteGate.admit(Box(Double.NaN, 60.0, 11.0, 61.0)))
    }

    @Test
    fun `a walk withholds everything, and so does not knowing`() {
        assertEquals(RouteProblem.RECORDING, RouteGate.withheld(true))
        assertEquals(RouteProblem.UNREAD, RouteGate.withheld(null))
        assertNull(RouteGate.withheld(false))
    }

    @Test
    fun `the middle of a large view is asked about, of a huge one only for a name`() {
        val large = Box(8.0, 59.0, 11.0, 62.0)
        assertTrue(RouteAreas.of(large, named = false).middle)
        assertTrue(RouteGate.fits(RouteAreas.of(large, named = false).box))
        val norway = Box(4.0, 57.0, 31.0, 71.0)
        assertEquals(RouteArea(norway), RouteAreas.of(norway, named = false))
        val named = RouteAreas.of(norway, named = true)
        assertTrue(named.middle && named.forName)
    }

    @Test
    fun `another area is a twentieth of the view away, and half of it while the map follows a walk`() {
        val near = Box(HERE.west + 0.01, HERE.south, HERE.east + 0.01, HERE.north)
        val beside = Box(HERE.west + 0.03, HERE.south, HERE.east + 0.03, HERE.north)
        assertFalse(RouteAreas.movedAway(HERE, near))
        assertTrue(RouteAreas.movedAway(HERE, beside))
        assertFalse(RouteAreas.movedAway(HERE, beside, RouteAreas.FOLLOWED_SHARE))
        assertTrue(RouteAreas.movedAway(HERE, THERE, RouteAreas.FOLLOWED_SHARE))
    }

    @Test
    fun `the paths go at the same distance on the ground in the south and the north`() {
        assertEquals(7.6, RouteAreas.farZoom(58.0), 0.05)
        assertEquals(6.9, RouteAreas.farZoom(71.0), 0.05)
    }
}
