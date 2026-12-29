package no.turlink.app.ui.map

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.gestures.AndroidGesturesManager
import org.maplibre.android.maps.UiSettings
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

/** Two fingers on the map (D49), as real touches through MapLibre's own detectors: how calm a movement may be and still be obeyed. */
@RunWith(RobolectricTestRunner::class)
// The detectors leave out touches outside the screen, so it has room for the fingers.
@Config(sdk = [34], qualifiers = "w1200dp-h1200dp-mdpi")
class MapFingersTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private inner class FakeMap(
        override val turnable: Boolean = true,
    ) : Turnable {
        val manager = AndroidGesturesManager(app, false)
        override var bearing = 0.0
        val turns = mutableListOf<Double>()
        var taken = 0
        var left = 0

        /** Pinched by the detector's own rule, as on the real map: seven dp between the fingers. */
        override var pinching = false

        override fun taken() {
            taken++
        }

        override fun turn(
            bearing: Double,
            x: Float,
            y: Float,
        ) {
            this.bearing = bearing
            turns += bearing
        }

        override fun left() {
            left++
        }

        init {
            manager.rotateGestureDetector.angleThreshold = 3f
            manager.setRotateGestureListener(TurnGesture(this))
        }
    }

    /** Two fingers opposite each other turn by [degrees] in [ms], a touch every 16 ms. */
    private fun FakeMap.twist(
        degrees: Double,
        ms: Int,
    ) {
        val steps = ms / STEP_MS
        for (i in 0..steps) {
            val t = Math.toRadians(degrees * i / steps)
            val dx = (RADIUS * cos(t)).toFloat()
            val dy = (RADIUS * sin(t)).toFloat()
            val at = listOf(MIDDLE - dx to MIDDLE - dy, MIDDLE + dx to MIDDLE + dy)
            val time = 1_000L + i * STEP_MS
            if (i == 0) {
                touch(MotionEvent.ACTION_DOWN, time, at.take(1))
                touch(MotionEvent.ACTION_POINTER_DOWN or SECOND, time, at)
            } else {
                touch(MotionEvent.ACTION_MOVE, time, at)
            }
            if (i == steps) {
                touch(MotionEvent.ACTION_POINTER_UP or SECOND, time + STEP_MS, at)
                touch(MotionEvent.ACTION_UP, time + STEP_MS, at.take(1))
            }
        }
    }

    private fun FakeMap.touch(
        action: Int,
        time: Long,
        at: List<Pair<Float, Float>>,
    ) {
        val who = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val where =
            Array(at.size) { i ->
                MotionEvent.PointerCoords().apply {
                    x = at[i].first
                    y = at[i].second
                    pressure = 1f
                }
            }
        val source = InputDevice.SOURCE_TOUCHSCREEN
        manager.onTouchEvent(MotionEvent.obtain(1_000L, time, action, at.size, who, where, 0, 0, 1f, 1f, 0, 0, source, 0))
    }

    @Test
    fun `a turn is obeyed however slow it is`() {
        for (ms in listOf(250, 600, 1_200, 4_000)) {
            val map = FakeMap()
            map.twist(-40.0, ms)
            // The first degrees say that it is a turn, and the map does not jump to make up for them.
            assertEquals("40 degrees in $ms ms", 37.0, map.bearing, 3.0)
            assertEquals(1, map.taken)
            assertEquals(1, map.left)
            assertTrue("no jump: ${map.turns.first()}", map.turns.first() < 6.0)
        }
    }

    @Test
    fun `the map turns with the fingers and from where it was`() {
        val map = FakeMap()
        map.bearing = 90.0
        map.twist(40.0, 600)
        assertEquals("clockwise fingers turn the map clockwise, so another way is up", 53.0, map.bearing, 3.0)
    }

    @Test
    fun `a pinch that is not quite straight leaves the map straight, and one with a real twist turns it`() {
        val askew = FakeMap().apply { pinching = true }
        askew.twist(8.0, 500)
        assertTrue("${askew.turns}", askew.turns.isEmpty())

        val both = FakeMap().apply { pinching = true }
        both.twist(-40.0, 500)
        assertEquals(30.0, both.bearing, 3.0)
    }

    @Test
    fun `while a zone is placed the map does not turn`() {
        val map = FakeMap(turnable = false)
        map.twist(40.0, 600)
        assertTrue(map.turns.isEmpty())
        assertEquals(0, map.taken)
    }

    /** The app's own values win over the library's when the resources are merged; a new MapLibre that renames them would undo that. */
    @Test
    fun `a pinch has no lowest speed`() {
        assertEquals(0f, app.resources.getDimension(org.maplibre.android.R.dimen.maplibre_minimum_scale_speed), 0f)
        assertEquals(0f, app.resources.getDimension(org.maplibre.android.R.dimen.maplibre_minimum_angled_scale_speed), 0f)
    }

    /** MapLibre lets a pinch and a turn shut each other out; people do both in one movement. */
    @Test
    fun `two fingers turn, tilt and pinch together, and a zone being placed holds the map flat`() {
        val made =
            UiSettings::class.java.declaredConstructors
                .single()
                .apply { isAccessible = true }
        val settings = made.newInstance(null, null, 1f, null) as UiSettings

        MapGestures.apply(settings, turnable = true)
        assertTrue(settings.isRotateGesturesEnabled)
        assertTrue(settings.isTiltGesturesEnabled)
        assertFalse(settings.isDisableRotateWhenScaling)
        assertFalse(settings.isIncreaseScaleThresholdWhenRotating)
        assertTrue("the double tap and its drag", settings.isDoubleTapGesturesEnabled && settings.isQuickZoomGesturesEnabled)

        MapGestures.apply(settings, turnable = false)
        assertFalse(settings.isRotateGesturesEnabled)
        assertFalse(settings.isTiltGesturesEnabled)
        assertTrue("a zone is still found by dragging and pinching", settings.isScrollGesturesEnabled && settings.isZoomGesturesEnabled)
    }

    private companion object {
        const val STEP_MS = 16
        const val RADIUS = 300.0
        const val MIDDLE = 600f
        const val SECOND = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    }
}
