package no.turlink.app.map

import android.view.Surface
import no.turlink.app.map.MapTurn.Pose
import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The turned map (D49): when it straightens itself, and which way a phone faces however it is held. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapTurnTest {
    // ----- Straightening

    @Test
    fun `an angle is measured from north, the short way round`() {
        assertEquals(-10.0, MapTurn.offNorth(350.0), 1e-9)
        assertEquals(10.0, MapTurn.offNorth(370.0), 1e-9)
        assertEquals(180.0, MapTurn.offNorth(180.0), 1e-9)
        assertEquals(-170.0, MapTurn.offNorth(-170.0), 1e-9)
    }

    @Test
    fun `a map let go of near north points north, on both sides of it`() {
        assertEquals(Pose(0.0, 0.0), MapTurn.settled(6.0, 0.0))
        assertEquals(Pose(0.0, 0.0), MapTurn.settled(354.0, 0.0))
        assertNull("eight degrees is meant", MapTurn.settled(8.0, 0.0))
        assertNull(MapTurn.settled(180.0, 0.0))
    }

    @Test
    fun `a slip of a tilt lies flat again and a real one stays, each apart from the turn`() {
        assertEquals(Pose(90.0, 0.0), MapTurn.settled(90.0, 3.0))
        assertEquals(Pose(0.0, 40.0), MapTurn.settled(3.0, 40.0))
        assertNull(MapTurn.settled(90.0, 40.0))
    }

    @Test
    fun `a map that is north up and flat is not turned and is not moved`() {
        assertFalse(MapTurn.turned(0.0, 0.0))
        assertFalse("the camera's own rounding", MapTurn.turned(359.9999, 0.0))
        assertNull(MapTurn.settled(0.0, 0.0))
        assertNull(MapTurn.settled(359.9999, 0.0))
        assertTrue(MapTurn.turned(20.0, 0.0))
        assertTrue(MapTurn.turned(0.0, 20.0))
    }

    // ----- Which way the phone faces

    /**
     * The platform's matrix (phone to world, rows east, north, up) of a phone whose holder faces [facing] degrees and has raised its top by
     * [raised] degrees from flat, in the screen rotation [screen].
     */
    private fun held(
        facing: Double,
        raised: Double,
        screen: Int = Surface.ROTATION_0,
    ): FloatArray {
        val f = Math.toRadians(facing)
        val t = Math.toRadians(raised)
        val right = doubleArrayOf(cos(f), -sin(f), 0.0)
        val top = doubleArrayOf(sin(f) * cos(t), cos(f) * cos(t), sin(t))
        val out = doubleArrayOf(-sin(f) * sin(t), -cos(f) * sin(t), cos(t))

        fun minus(v: DoubleArray) = DoubleArray(3) { -v[it] }
        // The screen's right and top, as the phone's own x and y.
        val (x, y) =
            when (screen) {
                Surface.ROTATION_90 -> top to minus(right)
                Surface.ROTATION_180 -> minus(right) to minus(top)
                Surface.ROTATION_270 -> minus(top) to right
                else -> right to top
            }
        return FloatArray(9) { i -> listOf(x, y, out)[i % 3][i / 3].toFloat() }
    }

    private fun near(
        want: Double,
        got: Double?,
    ) {
        assertNotNull(got)
        assertTrue("wanted $want, got $got", abs(MapTurn.offNorth(got!! - want)) < 0.01)
    }

    @Test
    fun `the way is the same however steep the phone is held`() {
        for (facing in listOf(0.0, 45.0, 137.0, 270.0, 359.0)) {
            for (raised in listOf(0.0, 30.0, 60.0, 90.0, 110.0)) near(facing, Heading.of(held(facing, raised), Surface.ROTATION_0))
        }
    }

    @Test
    fun `a screen on its side or upside down says the way its own top points`() {
        for (screen in listOf(Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)) {
            for (raised in listOf(0.0, 50.0, 90.0)) near(200.0, Heading.of(held(200.0, raised, screen), screen))
        }
    }

    @Test
    fun `a matrix that points nowhere is no direction`() {
        assertNull(Heading.of(FloatArray(9), Surface.ROTATION_0))
        assertNull(Heading.of(FloatArray(9) { Float.NaN }, Surface.ROTATION_0))
        assertNull(Heading.of(FloatArray(3), Surface.ROTATION_0))
    }

    @Test
    fun `magnetic north is some degrees east of the map's in Norway`() {
        val now = 1_797_900_000_000L
        assertTrue(Heading.declination(LatLon(61.62, 8.28), now) in 2.0..7.0)
        assertTrue(Heading.declination(LatLon(70.4, 31.1), now) in 12.0..22.0)
    }

    // ----- The shake

    @Test
    fun `the first reading is taken as it is and a hand that shakes moves nothing`() {
        val smoother = HeadingSmoother()
        assertEquals(100.0, smoother.next(100.0)!!, 1e-6)
        listOf(101.0, 99.0, 102.0, 98.5, 100.5).forEach { assertNull(smoother.next(it)) }
    }

    @Test
    fun `a turn is followed to its end, and over north the short way`() {
        val smoother = HeadingSmoother()
        smoother.next(350.0)
        val shown = List(60) { smoother.next(20.0) }.filterNotNull()
        assertTrue("$shown", shown.all { it >= 350.0 || it <= 20.0 })
        assertTrue("$shown", abs(MapTurn.offNorth(shown.last() - 20.0)) <= HeadingSmoother.STEP)
    }
}
