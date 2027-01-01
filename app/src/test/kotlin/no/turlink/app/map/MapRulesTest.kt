package no.turlink.app.map

import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small rules of the map screen that are not drawing: where Fit goes (R38), what Locate does (decision 38), the badge. */
class MapRulesTest {
    private val here = LatLon(61.0, 8.0)
    private val a = LatLon(61.1, 8.1)
    private val b = LatLon(61.2, 8.2)
    private val c = LatLon(61.3, 8.3)

    // ----- Fit (R38)

    @Test
    fun `a route clears wrapped credits while reserving at least half a short map for its line`() {
        fun bottom(
            height: Double,
            credits: Double,
        ) = Fit.margins(400.0, 0.0, 100.0, 0.0, 0.0, height, publicRoute = true, creditsDp = credits).bottom
        assertEquals(464.0, bottom(900.0, 24.0), 0.0)
        assertEquals(496.0, bottom(900.0, 56.0), 0.0)
        assertEquals(425.0, bottom(600.0, 56.0), 0.0)
    }

    @Test
    fun `the label above the high end of a route clears the weather chip even at the left edge`() {
        fun margins(
            height: Double,
            side: Double = 0.0,
        ) = Fit.margins(420.0, side, 88.0, 0.0, 0.0, height, publicRoute = true)
        assertEquals(88.0 + 84.0, margins(900.0).top, 0.0)
        val short = margins(588.0)
        assertEquals(40.0, 588.0 - short.top - short.bottom, 0.0)
        assertEquals(88.0 + 36.0, margins(900.0, side = 392.0).top, 0.0)
    }

    @Test
    fun `fit frames the walk being recorded before anything else`() {
        val target = Fit.target(walk = listOf(listOf(a, b)), tracks = listOf(listOf(c)), position = here)!!
        assertEquals(listOf(a, b), target.points)
    }

    @Test
    fun `without a walk fit frames every track shown, with the position if there is one`() {
        val target = Fit.target(walk = emptyList(), tracks = listOf(listOf(a, b), listOf(c)), position = here)!!
        assertEquals(setOf(a, b, c, here), target.points.toSet())
        val withoutPosition = Fit.target(emptyList(), listOf(listOf(a)), position = null)!!
        assertEquals(listOf(a), withoutPosition.points)
    }

    @Test
    fun `with My tracks off, or nothing to show, fit goes to the position, and with no position nowhere`() {
        assertEquals(listOf(here), Fit.target(emptyList(), emptyList(), position = here)!!.points)
        assertEquals(listOf(here), Fit.target(emptyList(), emptyList(), position = here)!!.points)
        assertNull(Fit.target(emptyList(), emptyList(), position = null))
    }

    @Test
    fun `a walk whose segments are empty is no walk, and fit never zooms past level 16`() {
        val target = Fit.target(walk = listOf(emptyList()), tracks = emptyList(), position = here)!!
        assertEquals(listOf(here), target.points)
        assertEquals(16.0, target.maxZoom, 0.0)
    }

    // ----- Locate (decision 38: off, follow, released; D49: facing)

    @Test
    fun `a press of locate follows, the next turns the map with the person and the next puts north up again`() {
        assertEquals(LocateMode.FOLLOW, Locate.press(LocateMode.OFF, canFace = true))
        assertEquals(LocateMode.FOLLOW, Locate.press(LocateMode.RELEASED, canFace = true))
        assertEquals(LocateMode.FACING, Locate.press(LocateMode.FOLLOW, canFace = true))
        assertEquals(LocateMode.FOLLOW, Locate.press(LocateMode.FACING, canFace = true))
    }

    @Test
    fun `a phone without a compass only follows`() {
        LocateMode.entries.forEach { assertEquals(LocateMode.FOLLOW, Locate.press(it, canFace = false)) }
    }

    @Test
    fun `a pan, a rotation or a pinch lets go of the person, and fit does too`() {
        listOf(LocateMode.FOLLOW, LocateMode.FACING, LocateMode.RELEASED).forEach {
            assertEquals(LocateMode.RELEASED, Locate.gesture(it))
            assertEquals(LocateMode.RELEASED, Locate.fit(it))
        }
        assertEquals(LocateMode.OFF, Locate.gesture(LocateMode.OFF))
        assertEquals(LocateMode.OFF, Locate.fit(LocateMode.OFF))
    }

    @Test
    fun `a walk that starts keeps a map that turns with the person, and north up ends only the turning`() {
        assertEquals(LocateMode.FACING, Locate.start(LocateMode.FACING))
        assertEquals(LocateMode.FOLLOW, Locate.start(LocateMode.OFF))
        assertEquals(LocateMode.FOLLOW, Locate.start(LocateMode.RELEASED))
        assertEquals(LocateMode.FOLLOW, Locate.north(LocateMode.FACING))
        assertEquals(LocateMode.RELEASED, Locate.north(LocateMode.RELEASED))
        assertEquals(LocateMode.OFF, Locate.north(LocateMode.OFF))
    }

    // ----- The badge (R7, the menu)

    @Test
    fun `the badge is none at zero, the number to nine and 9+ above`() {
        assertNull(Badge.text(0))
        assertNull(Badge.text(-3))
        assertEquals("1", Badge.text(1))
        assertEquals("9", Badge.text(9))
        assertEquals("9+", Badge.text(10))
        assertEquals("9+", Badge.text(500))
    }

    // ----- The middle of the screen after Fit

    /** Web Mercator in dp, the map's own: 512 to the world at zoom 0. */
    private fun worldY(
        lat: Double,
        zoom: Double,
    ): Double {
        val s = kotlin.math.sin(Math.toRadians(lat))
        return 512 * Math.pow(2.0, zoom) * (0.5 - kotlin.math.ln((1 + s) / (1 - s)) / (4 * Math.PI))
    }

    @Test
    fun `what is framed between a low top pane and a high bottom pane leaves the screen's middle below it`() {
        val framed = LatLon(61.63, 8.3)
        val centre = Fit.screenCentre(framed, zoom = 14.0, FrameMargins(48.0, 96.0, 48.0, 260.0))

        assertEquals(8.3, centre.lon, 0.0)
        assertTrue("south of what is framed", centre.lat < framed.lat)
        assertEquals(82.0, worldY(centre.lat, 14.0) - worldY(framed.lat, 14.0), 0.01)
    }

    @Test
    fun `with as much above as below, the middle of the screen is what is framed`() {
        val framed = LatLon(-33.0, 151.0)
        assertEquals(framed.lat, Fit.screenCentre(framed, 9.0, FrameMargins(0.0, 100.0, 0.0, 100.0)).lat, 1e-9)
    }

    @Test
    fun `beside a column what is framed stands to its right, with the screen's middle to the west of it`() {
        val framed = LatLon(61.63, 8.3)
        val centre = Fit.screenCentre(framed, zoom = 10.0, FrameMargins(440.0, 100.0, 48.0, 100.0))

        // (440 - 48) / 2 = 196 dp, of a world 512 * 2^10 dp wide.
        assertEquals(8.3 - 196.0 / (512 * 1024) * 360, centre.lon, 1e-9)
        assertEquals(framed.lat, centre.lat, 1e-9)
    }

    @Test
    fun `beside a column a route is framed right of it and under the header, with no panel's room at the foot`() {
        // A phone on its side, 411 dp high: the column, and a header that reaches further down than a map with nothing over it keeps.
        val margins = Fit.margins(coveredDp = 0.0, besideDp = 444.0, headDp = 108.0, footDp = 24.0, leastTopDp = 96.0, heightDp = 411.0)

        assertEquals(FrameMargins(left = 492.0, top = 144.0, right = 72.0, bottom = 72.0), margins)
        assertTrue("there is room to frame in", 411 - margins.top - margins.bottom > 190)
    }

    @Test
    fun `over a panel a route is framed under the header, beside the tools and over the words at the foot`() {
        // A phone of 411 x 890 dp with a 52 dp status bar and a header of 52, and the finder over 57 % of it.
        val margins = Fit.margins(coveredDp = 507.0, besideDp = 0.0, headDp = 104.0, footDp = 24.0, leastTopDp = 96.0, heightDp = 890.0)

        assertEquals(FrameMargins(left = 48.0, top = 140.0, right = 72.0, bottom = 571.0), margins)
        assertEquals("with no panel", FrameMargins(48.0, 140.0, 72.0, 260.0), Fit.margins(0.0, 0.0, 104.0, 24.0, 96.0, 890.0))
        assertEquals("a low header", 96.0, Fit.margins(0.0, 0.0, 52.0, 24.0, 96.0, 890.0).top, 0.0)
    }

    @Test
    fun `on a low screen the air round a framed route gives way before the route does`() {
        // 568 dp high: 169 dp of map between the header and the panel.
        val margins = Fit.margins(coveredDp = 323.0, besideDp = 0.0, headDp = 76.0, footDp = 0.0, leastTopDp = 96.0, heightDp = 568.0)
        val seen = 568 - 76 - 323.0

        assertTrue("$margins", margins.top >= 76 + 12 && margins.bottom >= 323 + 36)
        assertTrue("$margins leaves too little of $seen", 568 - margins.top - margins.bottom > seen * 0.55)
    }

    @Test
    fun `a trip that is trimmed is framed under the review's card`() {
        // The card stands 12 dp under the header and is 64 dp high.
        val head = Fit.topTaken(headDp = 76.0, trimming = true)
        val margins = Fit.margins(coveredDp = 300.0, besideDp = 0.0, headDp = head, footDp = 24.0, leastTopDp = 96.0, heightDp = 890.0)

        assertTrue("$margins", margins.top >= 76 + 12 + 64 + 12)
        assertEquals("with no card", 76.0, Fit.topTaken(headDp = 76.0, trimming = false), 0.0)
    }

    // ----- How the saved tracks are drawn (R41)

    @Test
    fun `over a photograph a saved track is stronger and has an outline, and still gives way to a chosen route`() {
        val outdoor = TrackPaint.over(satellite = false)
        val satellite = TrackPaint.over(satellite = true)

        assertTrue("the outdoor dashes have a light edge", outdoor.outlineWidth > outdoor.width && outdoor.outlineOpacity > 0f)
        assertTrue(satellite.width > outdoor.width && satellite.outlineWidth > satellite.width)
        assertTrue("a chosen route is 5 wide, outlined with 8", satellite.width < 5f && satellite.outlineWidth < 8f)
    }

    // ----- The finder's search (R39)

    @Test
    fun `an empty search matches every row`() {
        assertTrue(FinderSearch.matches("", "Askjem"))
        assertTrue(FinderSearch.matches("   ", "Askjem"))
    }

    @Test
    fun `search ignores case and accents, and an o-slash finds an o`() {
        assertTrue(FinderSearch.matches("ørn", "Ørnåsen"))
        assertTrue(FinderSearch.matches("orn", "Ørnåsen"))
        assertTrue(FinderSearch.matches("ORNASEN", "Ørnåsen"))
        assertTrue(FinderSearch.matches("cafe", "Café Nord"))
        assertTrue(FinderSearch.matches("aeroy", "Ærøy"))
    }

    @Test
    fun `every word must be in the row, in any order`() {
        assertTrue(FinderSearch.matches("askjem 3", "Askjem, 3 km"))
        assertTrue(FinderSearch.matches("3 askjem", "Askjem, 3 km"))
        assertFalse(FinderSearch.matches("askjem 7", "Askjem, 3 km"))
    }
}
