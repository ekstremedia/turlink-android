package no.turlink.app.trips

import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.random.Random

/**
 * The boxes a request may carry (R19, R30; the web's `geometry.ts` and `boxForServer` of `record/zones.ts`): nothing that says where a
 * hidden zone is, the heat held to 64 tiles, and the drawings of a row.
 */
class BoxesTest {
    // A zone at 60.0 N 10.0 E, 300 m, with the shift the contract's range allows. Its cut circle is 390 to 480 m wide.
    private val home = Zone(id = 1, lat = 60.0, lon = 10.0, radius = 300.0, shiftBearing = 90.0, shiftFraction = 0.3)

    @Test
    fun `a small box the cut circle does not reach is sent as it is`() {
        val box = Box(10.5, 60.5, 10.6, 60.6)
        assertEquals(box, BoxPrivacy.forServer(listOf(home), box))
        assertEquals(box, BoxPrivacy.forServer(emptyList(), box))
    }

    @Test
    fun `a small box that a zone reaches is not sent at all`() {
        // 2 km round the zone's own place: a street, the zone's place.
        val street = Box(9.99, 59.99, 10.01, 60.01)
        assertNull(BoxPrivacy.forServer(listOf(home), street))
        // 25 km on the shorter side is still a place (the contract's limit), 0.2 degree of latitude is 22 km.
        val district = Box(9.0, 59.9, 11.0, 60.1)
        assertNull(BoxPrivacy.forServer(listOf(home), district))
    }

    @Test
    fun `what is sent with zones is exactly what is sent without them, or nothing, for any view`() {
        val random = Random(306)
        var same = 0
        var withheld = 0
        var rounded = 0
        repeat(5000) {
            val zones =
                List(1 + random.nextInt(3)) { id ->
                    Zone(
                        id = id.toLong(),
                        lat = 59.5 + random.nextDouble(),
                        // One zone in twenty is damaged on the device: it reaches every box.
                        lon = if (random.nextDouble() < 0.05) Double.NaN else 9 + random.nextDouble() * 2,
                        radius = 100 + random.nextDouble() * 900,
                        shiftBearing = random.nextDouble() * 360,
                        shiftFraction = 0.3 + random.nextDouble() * 0.3,
                    )
                }
            // From a street to half the country, each side by itself: strips too.
            val width = 0.002 * 4000.0.pow(random.nextDouble())
            val height = 0.001 * 4000.0.pow(random.nextDouble())
            val west = 9 + random.nextDouble() * 2 - width * random.nextDouble()
            val south = 59.5 + random.nextDouble() - height * random.nextDouble()
            val view = Box(west, south, west + width, south + height)

            val without = checkNotNull(BoxPrivacy.forServer(emptyList(), view))
            val sent = BoxPrivacy.forServer(zones, view)
            if (sent == null) {
                withheld++
            } else {
                assertEquals("$zones $view", without, sent)
                same++
                if (without != view) rounded++
            }
        }
        // The property was tried on all three outcomes, not met by sending nothing.
        listOf(same, withheld, rounded).forEach { assertTrue("$same $withheld $rounded", it > 200) }
    }

    @Test
    fun `a large box is widened outward to the 0,25 degree grid, near a zone or not, and its middle is the grid's`() {
        val region = Box(8.1, 58.9, 12.3, 61.2)
        val sent = checkNotNull(BoxPrivacy.forServer(listOf(home), region))
        assertEquals(sent, BoxPrivacy.forServer(emptyList(), region))
        assertEquals(Box(8.0, 58.75, 12.5, 61.25), sent)
        // Every edge of what is sent is on the grid, so it says a region and never the zone's place.
        listOf(sent.west, sent.south, sent.east, sent.north).forEach { assertEquals(0.0, (it / 0.25) - Math.rint(it / 0.25), 1e-9) }
    }

    @Test
    fun `a zone that lost its place or radius reaches every box and fails closed`() {
        val damaged = home.copy(lat = Double.NaN)
        assertNull(BoxPrivacy.forServer(listOf(damaged), Box(10.5, 60.5, 10.6, 60.6)))
        val broken = home.copy(radius = 0.0)
        assertNull(BoxPrivacy.forServer(listOf(broken), Box(10.5, 60.5, 10.6, 60.6)))
    }

    @Test
    fun `unusable zones hide small boxes and places, and valid zones reach across the date line`() {
        val street = Box(10.5, 60.5, 10.6, 60.6)
        for (broken in listOf(
            home.copy(lat = 91.0),
            home.copy(lon = 181.0),
            home.copy(radius = 99.0),
            home.copy(radius = 1001.0),
            home.copy(shiftBearing = Double.MAX_VALUE),
        )) {
            assertNull(BoxPrivacy.forServer(listOf(broken), street))
            assertTrue(BoxPrivacy.hides(listOf(broken), LonLatPoint(10.6, 60.6)))
        }
        val edge = home.copy(lon = 179.9999)
        assertNull(BoxPrivacy.forServer(listOf(edge), Box(-179.9999, 59.99, -179.999, 60.01)))
        assertFalse(BoxPrivacy.hides(listOf(edge), LonLatPoint(-179.9, 60.0)))
    }

    @Test
    fun `the safety margin counts the box as reached a little before the circle touches it`() {
        // The cut circle is 390 m wide; a box 440 m east of its centre is outside it and inside the margin (5 % and 50 m: 459.5 m).
        val cut = Zones.cutCircle(home)
        val metresPerLon = 111_195 * Math.cos(Math.toRadians(cut.centre.lat))
        val near = cut.centre.lon + 440.0 / metresPerLon
        assertNull("within radius * 1.05 + 50 m of the centre", BoxPrivacy.forServer(listOf(home), Box(near, 59.95, near + 0.005, 60.05)))
        val far = cut.centre.lon + 470.0 / metresPerLon
        val sent = Box(far, 59.95, far + 0.005, 60.05)
        assertEquals("beyond the margin the box goes as it is", sent, BoxPrivacy.forServer(listOf(home), sent))
    }

    @Test
    fun `the finder's nearby box is on a 0,05 degree grid, never the person's own place`() {
        val place = LonLatPoint(lon = 10.123456, lat = 60.234567)
        val box = BoxPrivacy.nearby(place, 10_000.0)
        listOf(box.west, box.south, box.east, box.north).forEach { assertEquals(0.0, (it / 0.05) - Math.rint(it / 0.05), 1e-9) }
        assertTrue(box.west <= place.lon && box.east >= place.lon && box.south <= place.lat && box.north >= place.lat)
        // 10 km each way and the 2 % to spare, in degrees of latitude.
        assertTrue(box.north - box.south >= 2 * 10_000.0 * 1.02 / 111_319.0)
    }

    @Test
    fun `snapping outward widens and is held to the world`() {
        assertEquals(Box(-180.0, -90.0, 180.0, 90.0), Boxes.snapOut(Box(-180.0, -90.0, 180.0, 90.0), 0.25))
        assertEquals(Box(10.0, 60.0, 10.5, 60.25), Boxes.snapOut(Box(10.01, 60.01, 10.4, 60.2), 0.25))
    }

    @Test
    fun `widening grows by a share on every side and is held to the world`() {
        assertEquals(Box(9.0, 59.0, 13.0, 63.0), Boxes.widen(Box(10.0, 60.0, 12.0, 62.0), 0.5))
        assertEquals(Box(-180.0, -90.0, 180.0, 90.0), Boxes.widen(Box(-179.0, -89.0, 179.0, 89.0), 0.5))
    }

    @Test
    fun `the box text is four numbers of five decimals held to the world's edge`() {
        assertEquals("10.00000,60.00000,10.50000,60.30000", Boxes.text(Box(10.0, 60.0, 10.5, 60.3)))
        assertEquals("-180.00000,-90.00000,180.00000,90.00000", Boxes.text(Box(-200.0, -95.0, 200.0, 95.0)))
    }

    @Test
    fun `the heat box is held to 64 tiles a side at the zoom and a box that fits is left alone`() {
        val small = Box(10.0, 60.0, 10.1, 60.05)
        // Through the plane and back, so equal to a few billionths of a degree.
        val same = Boxes.heatBox(small, 12)
        listOf(same.west to small.west, same.south to small.south, same.east to small.east, same.north to small.north)
            .forEach { (got, expected) -> assertEquals(expected, got, 1e-9) }
        assertTrue(Boxes.heatFits(small, 12))
        // At zoom 13 a tile is 0.0439 degree wide: 64 tiles are 2.8 degrees (the contract's number).
        val wide = Boxes.heatBox(Box(0.0, 50.0, 20.0, 70.0), 13)
        assertTrue(
            "held to 2.8 degrees: ${wide.east - wide.west}",
            wide.east - wide.west <= 64 * 360.0 / 8192 && wide.east - wide.west > 2.5,
        )
        assertTrue(Boxes.heatFits(wide, 13))
        assertTrue(!Boxes.heatFits(Box(0.0, 50.0, 20.0, 70.0), 13))
        // At zoom 5 and below it is the world (64 tiles of 11,25 degrees are wider than the globe); at 6 the 1 % margin trims it.
        val world = Boxes.heatBox(Boxes.WORLD, 5)
        assertEquals(-180.0, world.west, 1e-9)
        assertEquals(180.0, world.east, 1e-9)
    }

    @Test
    fun `a box's middle is in the middle half of a box that was asked`() {
        val asked = Box(0.0, 0.0, 4.0, 4.0)
        assertTrue(Boxes.inMiddle(Box(1.5, 1.5, 2.5, 2.5), asked))
        assertTrue(!Boxes.inMiddle(Box(0.0, 0.0, 0.5, 0.5), asked))
        assertTrue(Boxes.within(Box(1.0, 1.0, 2.0, 2.0), asked))
        assertTrue(!Boxes.within(Box(-1.0, 1.0, 2.0, 2.0), asked))
    }

    @Test
    fun `the heat squares are the corners of the cell on the plane, round the centre the server gave`() {
        val squares = Boxes.heatSquares(HeatCells(cellM = 100.0, lon = listOf(10.0), lat = listOf(60.0), n = listOf(3)))
        assertEquals(1, squares.size)
        val square = squares.single()
        assertEquals(3, square.n)
        assertEquals(5, square.ring.size)
        assertEquals(square.ring.first(), square.ring.last())
        // 100 m wide on the plane is 0.000898 degree of longitude, and 50 m each way is half of it.
        val width = square.ring.maxOf { it.lon } - square.ring.minOf { it.lon }
        assertEquals(100.0 / 6_378_137.0 * 180 / Math.PI, width, 1e-9)
        assertNotEquals(0.0, square.ring.maxOf { it.lat } - square.ring.minOf { it.lat }, 0.0)
    }

    @Test
    fun `route bounds include every segment and ignore empty ones`() {
        val first = listOf(LonLatPoint(-5.0, 4.0), LonLatPoint(2.0, -3.0))
        val last = listOf(LonLatPoint(8.0, 1.0), LonLatPoint(1.0, 7.0))
        assertEquals(Box(-5.0, -3.0, 8.0, 7.0), Boxes.boundsOf(listOf(emptyList(), first, emptyList(), last)))
        assertEquals(Box(-5.0, 4.0, -5.0, 4.0), Boxes.boundsOf(listOf(first.take(1))))
        assertNull(Boxes.boundsOf(listOf(emptyList(), emptyList())))
        assertNull(Boxes.boundsOf(emptyList()))
    }

    @Test
    fun `isolated points set the drawing scale but never become lines`() {
        val lines =
            listOf(
                listOf(LonLatPoint(0.0, 0.0)),
                emptyList(),
                listOf(LonLatPoint(1.0, 0.0), LonLatPoint(2.0, 0.0)),
            )
        val drawing = Boxes.routeDrawing(lines, size = 48.0, pad = 4.0)
        assertEquals(listOf(listOf(DrawPoint(24.0, 24.0), DrawPoint(44.0, 24.0))), drawing)
    }

    @Test
    fun `a route drawn small keeps its shape, one move for each segment`() {
        val path =
            Boxes.routeDrawing(
                listOf(
                    listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.0, 60.01)),
                    listOf(LonLatPoint(10.0, 60.02), LonLatPoint(10.02, 60.02)),
                ),
                size = 48.0,
                pad = 5.0,
            )
        assertEquals(2, path.size)
        path.flatten().forEach { assertTrue("${it.x} ${it.y}", it.x in 0.0..48.0 && it.y in 0.0..48.0) }
        assertTrue(Boxes.routeDrawing(emptyList(), 48.0, 5.0).isEmpty())
        assertTrue(Boxes.routeDrawing(listOf(listOf(LonLatPoint(10.0, 60.0))), 48.0, 5.0).isEmpty())
    }

    @Test
    fun `a place that a zone reaches is hidden, its margin with it`() {
        assertTrue(BoxPrivacy.hides(listOf(home), LonLatPoint(home.lon, home.lat)))
        // A hair outside the circle itself: still in the margin. Two kilometres off: free.
        val edge = home.lat + (home.radius + 20) / 111_195.0
        assertTrue(BoxPrivacy.hides(listOf(home), LonLatPoint(home.lon, edge)))
        assertFalse(BoxPrivacy.hides(listOf(home), LonLatPoint(home.lon, home.lat + (home.radius + 2_000) / 111_195.0)))
        assertFalse(BoxPrivacy.hides(emptyList(), LonLatPoint(home.lon, home.lat)))
        val broken = home.copy(radius = Double.NaN)
        assertTrue("a zone that cannot be read hides everything", BoxPrivacy.hides(listOf(broken), LonLatPoint(0.0, 0.0)))
    }
}
