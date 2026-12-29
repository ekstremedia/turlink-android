package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The hidden zone's cut (map-screen R19 to R21). The two tables are the contract's: the first is `docs/map-screen.md` R20 (the cut
 * circle from the TRUE centre, worked out by hand), the second is the web's `CUT_TABLE` in `tests/unit/zones.test.ts`. The web
 * repo has no JSON for them (only `ascent.json` and `follow.json` are shared files), so they are written out here with their
 * source, and a change to one side is a change to the other.
 */
class ZonesTest {
    /** A zone at 60 N, 10 E with a shift fixed by hand (`length` metres, kept as the fraction of the radius it is). */
    private fun zone(
        radius: Double,
        bearing: Double,
        length: Double,
    ) = Zone(1, 60.0, 10.0, radius, null, bearing, length / radius)

    /** The place [metres] from [from] in the direction [bearing], by the flat step the web's tests use at these sizes. */
    private fun at(
        from: LatLon,
        bearing: Double,
        metres: Double,
    ): LatLon {
        val rad = bearing * PI / 180
        return LatLon(from.lat + metres * cos(rad) / 111_195.0, from.lon + metres * sin(rad) / (111_195.0 * cos(from.lat * PI / 180)))
    }

    private fun draws(vararg values: Double): () -> Double {
        var at = 0
        return { values[at++ % values.size] }
    }

    @Test
    fun `a new zone has a direction over 360 degrees and a length between 0_3 and 0_6 of its radius`() {
        val low = Zones.create(1, LatLon(60.0, 10.0), 200.0, random = draws(0.0, 0.0))
        assertEquals(0.0, low.shiftBearing, 0.0)
        assertEquals(0.3, low.shiftFraction, 1e-12)

        val high = Zones.create(2, LatLon(60.0, 10.0), 200.0, random = draws(0.999999, 0.999999))
        assertEquals(360.0, high.shiftBearing, 0.001)
        assertTrue(high.shiftBearing < 360.0)
        assertEquals(0.6, high.shiftFraction, 1e-5)

        val middle = Zones.create(3, LatLon(60.0, 10.0), 1000.0, random = draws(0.25, 0.5))
        assertEquals(90.0, middle.shiftBearing, 0.0)
        assertEquals(0.45, middle.shiftFraction, 1e-9)
    }

    @Test
    fun `the radius is kept between 100 m and 1 km`() {
        assertEquals(100, Zones.MIN_RADIUS_M)
        assertEquals(1000, Zones.MAX_RADIUS_M)
        assertEquals(100, Zones.clampRadius(40.0))
        assertEquals(1000, Zones.clampRadius(5000.0))
        assertEquals(333, Zones.clampRadius(333.4))
        assertEquals(1000.0, Zones.create(1, LatLon(60.0, 10.0), 50_000.0, random = draws(0.0, 0.0)).radius, 0.0)
    }

    @Test
    fun `the cut circle always contains the circle that was drawn`() {
        for (bearing in listOf(0.0, 45.0, 90.0, 180.0, 270.0, 359.0)) {
            val made = zone(300.0, bearing, 150.0)
            val cut = Zones.cutCircle(made)
            assertEquals(450.0, cut.radius, 1e-9)
            assertEquals(150.0, Geodesy.between(LatLon(made.lat, made.lon), cut.centre), 0.5)
            for (around in 0 until 360 step 30) {
                val edge = at(LatLon(made.lat, made.lon), around.toDouble(), 300.0)
                assertTrue(Geodesy.between(cut.centre, edge) <= cut.radius + 0.5)
            }
        }
    }

    @Test
    fun `the cut centre moves east for 90 degrees and north for 0`() {
        val east = Zones.cutCircle(zone(200.0, 90.0, 100.0))
        assertEquals(60.0, east.centre.lat, 1e-6)
        assertEquals(10 + 100 / (111_195.08 * 0.5), east.centre.lon, 1e-5)

        val north = Zones.cutCircle(zone(200.0, 0.0, 100.0))
        assertEquals(10.0, north.centre.lon, 1e-6)
        assertEquals(60 + 100 / 111_195.08, north.centre.lat, 1e-5)
    }

    /** R20's table: name, radius, bearing, fraction, cut lat, cut lon, cut radius. True centre 60 N, 10 E. */
    private class Row(
        val name: String,
        val radius: Double,
        val bearing: Double,
        val fraction: Double,
        val cutLat: Double,
        val cutLon: Double,
        val cutRadius: Double,
    )

    @Test
    fun `the cut circle from the true centre is the table of R20`() {
        val rows =
            listOf(
                Row("north, half a radius", 200.0, 0.0, 0.5, 60.0008993, 10.0, 300.0),
                Row("east, half a radius", 200.0, 90.0, 0.5, 60.0, 10.0017986, 300.0),
                Row("south, the shortest shift of the smallest zone", 100.0, 180.0, 0.3, 59.9997302, 10.0, 130.0),
                Row("west, the longest shift of the largest zone", 1000.0, 270.0, 0.6, 60.0, 9.9892082, 1600.0),
                Row("north-east, in the middle of the range", 400.0, 45.0, 0.45, 60.0011446, 10.0022893, 580.0),
                Row("the same zone resized to 100 m", 100.0, 45.0, 0.45, 60.0002862, 10.0005723, 145.0),
                Row("the same zone resized to 1 km", 1000.0, 45.0, 0.45, 60.0028616, 10.0057232, 1450.0),
            )
        for (row in rows) {
            val cut = Zones.cutCircle(Zone(1, 60.0, 10.0, row.radius, null, row.bearing, row.fraction))
            // The table's seven decimals are the precision: half a unit in the seventh place is about 6 mm.
            assertEquals(row.name, row.cutLat, cut.centre.lat, 5.1e-8)
            assertEquals(row.name, row.cutLon, cut.centre.lon, 5.1e-8)
            assertEquals(row.name, row.cutRadius, cut.radius, 1e-9)
        }
    }

    @Test
    fun `which fix is cut is the CUT_TABLE of the web`() {
        // name, radius, shift bearing, shift length, fix distance from the cut centre, fix bearing, cut?
        class Case(
            val name: String,
            val radius: Double,
            val bearing: Double,
            val length: Double,
            val distance: Double,
            val fixBearing: Double,
            val cut: Boolean,
        )
        val table =
            listOf(
                Case("at the cut centre", 200.0, 90.0, 100.0, 0.0, 0.0, true),
                Case("well inside", 200.0, 90.0, 100.0, 150.0, 45.0, true),
                Case("just inside the cut edge (300 m)", 200.0, 90.0, 100.0, 299.0, 180.0, true),
                Case("just outside the cut edge", 200.0, 90.0, 100.0, 301.0, 180.0, false),
                Case("far outside", 200.0, 90.0, 100.0, 5000.0, 270.0, false),
                Case("the smallest zone, inside its widest cut", 100.0, 0.0, 60.0, 159.0, 10.0, true),
                Case("the smallest zone, outside its widest cut", 100.0, 0.0, 60.0, 161.0, 10.0, false),
                Case("the largest zone, inside its widest cut", 1000.0, 135.0, 600.0, 1599.0, 300.0, true),
                Case("the largest zone, outside its widest cut", 1000.0, 135.0, 600.0, 1601.0, 300.0, false),
            )
        for (case in table) {
            val made = zone(case.radius, case.bearing, case.length)
            val fix = at(Zones.cutCircle(made).centre, case.fixBearing, case.distance)
            assertEquals(case.name, case.cut, Zones.insideCut(made, fix, Geodesy))
        }
    }

    @Test
    fun `a fix exactly on the edge is cut, inside or on`() {
        val made = zone(200.0, 90.0, 100.0)
        assertTrue(Zones.insideCut(made, LatLon(1.0, 1.0)) { _, _ -> 300.0 })
        assertFalse(Zones.insideCut(made, LatLon(1.0, 1.0)) { _, _ -> 300.0000001 })
    }

    @Test
    fun `the edge of the shifted circle cuts and not the circle that was drawn`() {
        val made = zone(200.0, 90.0, 100.0)
        val origin = LatLon(made.lat, made.lon)
        assertFalse(Zones.insideCut(made, at(origin, 270.0, 250.0), Geodesy))
        assertTrue(Zones.insideCut(made, at(origin, 90.0, 250.0), Geodesy))
    }

    @Test
    fun `any zone cuts, and none cuts nothing`() {
        val home = zone(200.0, 0.0, 100.0)
        val work = Zone(2, 61.0, 11.0, 100.0, null, 0.0, 0.3)
        assertFalse(Zones.insideAny(emptyList(), LatLon(60.0, 10.0), Geodesy))
        assertTrue(Zones.insideAny(listOf(home, work), LatLon(60.0001, 10.0), Geodesy))
        assertTrue(Zones.insideAny(listOf(home, work), LatLon(61.0001, 11.0), Geodesy))
        assertFalse(Zones.insideAny(listOf(home, work), LatLon(60.5, 10.5), Geodesy))
    }

    @Test
    fun `a shift outside 0_3 to 0_6 is brought in`() {
        fun radiusWith(fraction: Double) = Zones.cutCircle(Zone(1, 60.0, 10.0, 200.0, null, 90.0, fraction)).radius
        assertEquals(260.0, radiusWith(0.05), 1e-6)
        assertEquals(320.0, radiusWith(3.0), 1e-6)
        assertEquals(260.0, radiusWith(-2.0), 1e-6)
    }

    @Test
    fun `a zone that lost its shift cuts at least what was drawn, never nothing`() {
        val place = LatLon(60.0, 10.0)
        for (
        broken in
        listOf(
            Zone(1, 60.0, 10.0, 200.0, null, Double.NaN, Double.NaN),
            Zone(1, 60.0, 10.0, 200.0, null, 90.0, Double.NaN),
            Zone(1, 60.0, 10.0, 200.0, null, Double.NaN, 0.5),
        )
        ) {
            assertTrue(Zones.cutCircle(broken).radius >= 200.0)
            assertTrue(Zones.insideCut(broken, place, Geodesy))
            assertTrue(Zones.insideCut(broken, at(place, 90.0, 150.0), Geodesy))
            assertTrue(Zones.insideCut(broken, at(place, 180.0, 150.0), Geodesy))
        }
    }

    @Test
    fun `a zone with no place or no radius cuts everything`() {
        val far = LatLon(10.0, -120.0)
        val stored = zone(200.0, 0.0, 100.0)
        for (broken in listOf(
            stored.copy(lat = 90.01),
            stored.copy(lat = -90.01),
            stored.copy(lon = 180.01),
            stored.copy(lon = -180.01),
            stored.copy(radius = 99.99),
            stored.copy(radius = 1000.01),
            stored.copy(shiftBearing = Double.MAX_VALUE),
        )) {
            assertTrue(Zones.insideCut(broken, far, Geodesy))
        }
        for (edge in listOf(
            stored.copy(lat = -90.0, lon = -180.0, radius = 100.0),
            stored.copy(lat = 90.0, lon = 180.0, radius = 1000.0),
        )) {
            assertFalse(Zones.insideCut(edge, far, Geodesy))
        }
        for (badDistance in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            assertTrue(Zones.insideCut(stored, far) { _, _ -> badDistance })
        }
        for (
        broken in
        listOf(
            Zone(1, 60.0, 10.0, Double.NaN, null, 90.0, 0.5),
            Zone(1, 60.0, 10.0, 0.0, null, 90.0, 0.5),
            Zone(1, 60.0, 10.0, -5.0, null, 90.0, 0.5),
            Zone(1, Double.NaN, 10.0, 200.0, null, 90.0, 0.5),
            Zone(1, 60.0, Double.NaN, 200.0, null, 90.0, 0.5),
        )
        ) {
            assertTrue(Zones.insideCut(broken, LatLon(60.0, 10.0), Geodesy))
            assertTrue(Zones.insideCut(broken, far, Geodesy))
            assertTrue(Zones.insideAny(listOf(broken), far, Geodesy))
        }
    }

    @Test
    fun `an unusable zone or distance cannot select stretches for deletion`() {
        val track = Zones.SeqTrack(listOf(0, 1, 2), listOf(60.0, 61.0, 62.0), listOf(10.0, 10.0, 10.0))
        val broken = Zone(1, 60.0, 10.0, Double.NaN, null, 0.0, 0.5)
        assertNull(Zones.stretchesInside(track, broken, Geodesy))
        assertNull(Zones.stretchesInside(track, zone(200.0, 0.0, 100.0)) { _, _ -> Double.NaN })
    }

    @Test
    fun `a whole zone is not widened beyond its circle`() {
        val whole = Zone(1, 60.0, 10.0, 200.0, null, 0.0, 0.5)
        assertFalse(Zones.insideCut(whole, LatLon(61.0, 10.0), Geodesy))
    }

    @Test
    fun `the stretches inside are runs in seq, which is not the index after an earlier delete`() {
        val made = zone(200.0, 0.0, 100.0)
        val inside = at(Zones.cutCircle(made).centre, 0.0, 10.0)
        val outside = LatLon(61.0, 10.0)
        // seq 5, 6 (the third and fourth points) are inside, and so is the last point (seq 11).
        val track =
            Zones.SeqTrack(
                seq = listOf(0, 1, 5, 6, 9, 11),
                lat = listOf(outside.lat, outside.lat, inside.lat, inside.lat, outside.lat, inside.lat),
                lon = listOf(outside.lon, outside.lon, inside.lon, inside.lon, outside.lon, inside.lon),
            )
        assertEquals(listOf(SeqRange(5, 6), SeqRange(11, 11)), Zones.stretchesInside(track, made, Geodesy))
    }

    @Test
    fun `a zone beside the antimeridian cuts across it, as the web does`() {
        // 100 m, shifted 50 m east, so its cut circle (150 m) is centred past 180 E: lon 180.0008 as the web's flat step moves it.
        val made = Zone(1, 60.0, 179.9999, 100.0, null, 90.0, 0.5)
        val centre = Zones.cutCircle(made).centre
        assertTrue(centre.lon > 180.0)
        // 16.7 m and 66.7 m past the shifted centre, on the other side of the line: cut. 510 m: not.
        assertTrue(Zones.insideCut(made, LatLon(60.0, -179.9995), Geodesy))
        assertTrue(Zones.insideCut(made, LatLon(60.0, -179.998), Geodesy))
        assertFalse(Zones.insideCut(made, LatLon(60.0, -179.99), Geodesy))
        // And the same place written the other way round.
        assertTrue(Zones.insideCut(made, LatLon(60.0, 180.0005), Geodesy))
    }

    @Test
    fun `a zone at the pole cuts across the pole, and a centre shifted past it stays finite`() {
        // Cut circle: 160 m round a centre 60 m north of 89.999 N, which is 0.00046 degrees short of the pole.
        val made = Zone(1, 89.999, 0.0, 100.0, null, 0.0, 0.6)
        assertTrue(Zones.insideCut(made, LatLon(89.9995, 180.0), Geodesy))
        assertFalse(Zones.insideCut(made, LatLon(89.9985, 180.0), Geodesy))
        assertTrue(Zones.insideCut(made, LatLon(89.999, 0.0), Geodesy))

        // Shifted beyond the pole (lat > 90): the maths does not turn into NaN, which would cut nothing.
        val past = Zone(2, 89.9997, 0.0, 100.0, null, 0.0, 0.6)
        assertTrue(Zones.cutCircle(past).centre.lat > 90.0)
        assertTrue(Zones.insideCut(past, LatLon(89.9997, 180.0), Geodesy))
        assertFalse(Zones.insideCut(past, LatLon(89.99, 0.0), Geodesy))
    }

    @Test
    fun `a radius that is not a number makes a zone that cuts everything, as the web's newZone does`() {
        val made = Zones.create(1, LatLon(60.0, 10.0), Double.NaN, random = { 0.5 })
        assertTrue(made.radius.isNaN())
        assertTrue(Zones.insideCut(made, LatLon(0.0, 0.0), Geodesy))
        assertEquals(Zones.MAX_RADIUS_M, Zones.clampRadius(Double.NaN))
        assertEquals(Zones.MAX_RADIUS_M, Zones.clampRadius(Double.POSITIVE_INFINITY))
        assertEquals(Zones.MIN_RADIUS_M, Zones.clampRadius(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `a track with nothing inside has nothing to delete`() {
        val made = zone(200.0, 0.0, 100.0)
        val track = Zones.SeqTrack(listOf(0, 1), listOf(61.0, 61.1), listOf(10.0, 10.0))
        assertEquals(emptyList<SeqRange>(), Zones.stretchesInside(track, made, Geodesy))
    }
}
