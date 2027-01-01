package no.turlink.app.ui.map

import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** R30. Compare the actual blended strokes over the land cover and road colours from the outdoor style. */
class HeatColoursTest {
    @Test
    fun `each heat stop is distinct from roads and routes on the outdoor map`() {
        val land = listOf(0xd3e4c0, 0xe3edd3, 0xf0ebd2, 0xd6e9e0, 0xdedbd3, 0xf1e6c1, 0xf6fbfd, 0xf3f1ea)
        val roads = listOf(0xffffff, 0xfbe39a, 0xf5b88a)
        val heat = HEAT_STOPS.map { lab(it.colour) }
        assertEquals(0xff8a2f6b.toInt(), MapColours.Found.toArgb())
        assertEquals(0xff552044.toInt(), HEAT_ROUTE)
        assertEquals(0.9f, NAMED_STRENGTH)
        assertEquals(0.78f, PLAIN_STRENGTH)

        val routes = land.flatMap { ground -> listOf(NAMED_STRENGTH, PLAIN_STRENGTH).map { over(HEAT_ROUTE, ground, it) } }

        fun closest(paints: List<Int>) = paints.minOf { rgb -> heat.minOf { delta(lab(rgb), it) } }
        val route = closest(routes)
        val road = closest(roads)
        assertTrue("Closest route: $route", route >= 14)
        assertTrue("Closest road: $road", road >= 12)
    }

    @Test
    fun `the colour calculation matches the first CIEDE2000 reference pair`() {
        val result = delta(Lab(50.0, 2.6772, -79.7751), Lab(50.0, 0.0, -82.7485))
        assertEquals(2.0425, result, 0.00005)
    }

    private fun over(
        foreground: Int,
        ground: Int,
        alpha: Float,
    ): Int {
        fun channel(shift: Int): Int {
            val front = (foreground shr shift) and 255
            val back = (ground shr shift) and 255
            return (front * alpha + back * (1 - alpha)).roundToInt() shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    private data class Lab(
        val l: Double,
        val a: Double,
        val b: Double,
    )

    private fun lab(rgb: Int): Lab {
        val out = DoubleArray(3)
        ColorUtils.RGBToLAB((rgb shr 16) and 255, (rgb shr 8) and 255, rgb and 255, out)
        return Lab(out[0], out[1], out[2])
    }

    /** CIEDE2000, unit weights. Use the shorter arc for hue differences across zero degrees. */
    private fun delta(
        first: Lab,
        second: Lab,
    ): Double {
        fun chroma(c: Double) = sqrt(c.pow(7) / (c.pow(7) + 25.0.pow(7)))
        val radians = PI / 180.0
        val mean = (hypot(first.a, first.b) + hypot(second.a, second.b)) / 2
        val adjust = 1.5 - 0.5 * chroma(mean)

        fun hue(x: Lab) = (atan2(x.b, x.a * adjust) / radians + 360) % 360
        val c1 = hypot(first.a * adjust, first.b)
        val c2 = hypot(second.a * adjust, second.b)
        val h1 = hue(first)
        val h2 = hue(second)
        val crosses = abs(h1 - h2) > 180
        val dh =
            h2 - h1 +
                when {
                    !crosses -> 0.0
                    h2 > h1 -> -360.0
                    else -> 360.0
                }
        val h =
            when {
                c1 * c2 == 0.0 -> h1 + h2
                !crosses -> (h1 + h2) / 2
                h1 + h2 >= 360 -> (h1 + h2 - 360) / 2
                else -> (h1 + h2 + 360) / 2
            }

        fun wave(angle: Double) = cos(angle * radians)
        val t = 1 - 0.17 * wave(h - 30) + 0.24 * wave(2 * h) + 0.32 * wave(3 * h + 6) - 0.20 * wave(4 * h - 63)
        val c = (c1 + c2) / 2
        val light = ((first.l + second.l) / 2 - 50).pow(2)
        val dl = (second.l - first.l) / (1 + 0.015 * light / sqrt(20 + light))
        val dc = (c2 - c1) / (1 + 0.045 * c)
        val dHue = 2 * sqrt(c1 * c2) * sin(dh * radians / 2) / (1 + 0.015 * c * t)
        val rotation = -2 * chroma(c) * sin(60 * radians * exp(-((h - 275) / 25).pow(2)))
        return sqrt(dl * dl + dc * dc + dHue * dHue + rotation * dc * dHue)
    }
}
