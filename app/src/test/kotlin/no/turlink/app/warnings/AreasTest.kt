package no.turlink.app.warnings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Whether a place is in a warned area and a line runs into one (map-screen R52): the web's cases, on the same squares. */
class AreasTest {
    private val area = square(10.0, 60.0)
    private val holed = areaOf(ringJson(10.0, 60.0), ringJson(10.25, 60.25, 0.5))

    private fun meets(
        vararg points: Pair<Double, Double>,
        of: Area = area,
    ) = of.crossedBy(warnedLine(*points))

    @Test
    fun `a place is inside the outer ring and in no hole`() {
        assertTrue(area.contains(10.5, 60.5))
        assertFalse(area.contains(8.0, 60.5))
        assertFalse(holed.contains(10.5, 60.5))
        assertTrue(holed.contains(10.1, 60.1))
        assertEquals(3028, regionAt(regions(), 12.5, 60.5)?.number)
        assertEquals(null, regionAt(regions(), 11.5, 60.5))
    }

    @Test
    fun `R52 a line runs into an area it crosses between two points that both lie outside`() {
        assertTrue(meets(9.5 to 60.5, 11.5 to 60.5))
        // Across one corner alone, and past it: within the area's bounds, and outside it.
        assertFalse(meets(9.9 to 60.05, 10.05 to 59.9))
        assertTrue(meets(9.9 to 60.3, 10.3 to 59.9))
    }

    @Test
    fun `R52 a line that only touches runs into it`() {
        assertTrue(meets(9.5 to 60.5, 10.0 to 60.5, 9.5 to 60.7))
        assertTrue(meets(9.5 to 60.5, 10.5 to 59.5))
        assertTrue(meets(10.2 to 59.0, 10.2 to 60.0))
        assertTrue(meets(9.5 to 61.0, 11.5 to 61.0))
    }

    @Test
    fun `a line that stays outside does not, also close by`() {
        assertFalse(meets(9.0 to 59.0, 9.9 to 60.5, 9.0 to 61.5))
        assertFalse(meets(9.5 to 61.0001, 11.5 to 61.0001))
        // In line with an edge, beyond its end.
        assertFalse(meets(11.2 to 61.0, 12.0 to 61.0))
        assertFalse(meets())
    }

    @Test
    fun `a line wholly inside does, and one wholly in a hole does not`() {
        assertTrue(meets(10.4 to 60.4, 10.6 to 60.6))
        assertTrue(meets(10.5 to 60.5))
        assertFalse(meets(10.4 to 60.4, 10.6 to 60.6, of = holed))
        assertTrue(meets(10.5 to 60.5, 10.9 to 60.5, of = holed))
        assertTrue(meets(10.5 to 60.5, 10.75 to 60.5, of = holed))
    }

    @Test
    fun `the one segment of a long line that does is found, wherever in it that is`() {
        val outside = List(200) { 9.0 to 59 + it / 1000.0 }
        assertFalse(meets(*outside.toTypedArray()))
        for (at in listOf(1, 32, 33, 64, 150, 199)) {
            val line = outside.mapIndexed { i, point -> if (i == at) 10.5 to 60.5 else point }
            assertTrue("point $at", meets(*line.toTypedArray()))
        }
    }

    @Test
    fun `any one edge of a long ring is found, its holes' too`() {
        fun circle(radius: Double) =
            List(201) {
                val angle = 2 * PI * (it % 200) / 200
                10 + radius * cos(angle) to 60 + radius * sin(angle)
            }
        val round = areaOf(lineJson(*circle(0.5).toTypedArray()), lineJson(*circle(0.25).toTypedArray()))

        /** A short line along the radius at the middle of edge [at]. */
        fun across(
            at: Int,
            from: Double,
            to: Double,
        ) = listOf(from, to).map { radius ->
            val angle = 2 * PI * (at + 0.5) / 200
            10 + radius * cos(angle) to 60 + radius * sin(angle)
        }
        for (at in 0 until 200) {
            assertTrue("ring $at", meets(*across(at, 0.49, 0.51).toTypedArray(), of = round))
            assertTrue("hole $at", meets(*across(at, 0.24, 0.26).toTypedArray(), of = round))
            assertFalse("outside $at", meets(*across(at, 0.51, 0.53).toTypedArray(), of = round))
            assertFalse("in the hole $at", meets(*across(at, 0.22, 0.24).toTypedArray(), of = round))
        }
        // Long lines that meet no edge: between the two rings, in the hole, and outside.
        val around = listOf(0.4, 0.1, 0.7).map { meets(*circle(it).take(150).toTypedArray(), of = round) }
        assertEquals(listOf(true, false, false), around)
    }

    @Test
    fun `every polygon of the area is looked at, and a ring that is not closed is`() {
        val two =
            WarningRead.outlines(
                collection(feature(1, multiPolygon(array(ringJson(10.0, 60.0)), array(ringJson(14.0, 60.0))))),
            )!!["1"]!!
        assertTrue(two.crossedBy(warnedLine(14.5 to 60.5)))
        assertFalse(two.crossedBy(warnedLine(12.5 to 60.5)))

        // The closing edge, along longitude 10, is crossed from the west.
        val open = areaOf(lineJson(10.0 to 60.0, 11.0 to 60.0, 11.0 to 61.0, 10.0 to 61.0))
        assertTrue(open.crossedBy(warnedLine(9.5 to 60.5, 10.5 to 60.5)))
    }
}
