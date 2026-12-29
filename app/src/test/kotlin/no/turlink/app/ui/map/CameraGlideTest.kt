package no.turlink.app.ui.map

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import no.turlink.app.map.MapTurn
import no.turlink.app.recording.LatLon
import no.turlink.app.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/** The moves of the camera that the app starts (R43), frame by frame, on a camera that is only a value. */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraGlideTest {
    private val place = LatLon(61.60, 8.30)
    private val turned = CameraInfo(place, zoom = 14.0, metresPerPixel = 5.0, bearing = 300.0, tilt = 40.0)
    private var camera = turned
    private val seen = mutableListOf<CameraInfo>()
    private var rested = 0
    private val turn =
        CameraGlide(
            now = { camera },
            move = {
                camera = it
                seen += it
            },
            rest = { rested++ },
        )

    /** Frames of the screen on the test's own time, with the phone's animator duration scale at [scale]. */
    private fun frames(
        scale: Float = 1f,
        test: suspend TestScope.(CoroutineScope) -> Unit,
    ) = runTest {
        val setting =
            object : MotionDurationScale {
                override val scaleFactor = scale
            }
        withContext(Frames(testScheduler) + setting) { test(this) }
    }

    /** A screen's frames, one every [FRAME_MS] of the test's own time. */
    private class Frames(
        private val time: TestCoroutineScheduler,
    ) : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(FRAME_MS)
            return onFrame(time.currentTime * NANOS_PER_MS)
        }
    }

    private fun TestScope.later(millis: Long) {
        testScheduler.advanceTimeBy(millis)
        testScheduler.runCurrent()
    }

    private fun assertNorthUpAndFlat() {
        assertEquals(0.0, camera.bearing, 1e-9)
        assertEquals(0.0, camera.tilt, 1e-9)
    }

    @Test
    fun `it turns north up and flat the short way, starting and landing softly, in the screen's length (R43)`() =
        frames { scope ->
            turn.north(scope, MoveBy.INHERIT)
            assertTrue(turn.running)
            later(Motion.SCREEN_MS - 2 * FRAME_MS)
            assertTrue(turn.running)
            later(4 * FRAME_MS)
            assertFalse(turn.running)
            assertEquals(1, rested)

            assertNorthUpAndFlat()
            assertEquals(place, camera.centre)
            assertEquals(14.0, camera.zoom, 1e-9)
            // From 60 degrees to the west of north up to north, never the long way through the south.
            val off = listOf(-60.0) + seen.map { MapTurn.offNorth(it.bearing) }
            val steps = off.zipWithNext { from, to -> to - from }
            assertTrue("$off", steps.all { it >= 0.0 } && off.all { it in -60.0..0.0 })
            val largest = steps.max()
            val moving = steps.filter { it > 0.0 }
            assertTrue("$steps", moving.first() < largest / 3 && moving.last() < largest / 3)
        }

    @Test
    fun `with animations off it is there in the first frame (R43)`() =
        frames(scale = 0f) { scope ->
            turn.north(scope, MoveBy.INHERIT)
            later(2 * FRAME_MS)

            assertNorthUpAndFlat()
            assertFalse(turn.running)
            assertEquals(1, rested)
        }

    @Test
    fun `a second press in the middle of it does not start it over`() =
        frames { scope ->
            turn.north(scope, MoveBy.INHERIT)
            later(Motion.SCREEN_MS / 2L)
            val half = camera
            turn.north(scope, MoveBy.INHERIT)
            later(FRAME_MS)
            // Not slowed down to the soft start of a new turn.
            assertTrue("$half $camera", abs(MapTurn.offNorth(half.bearing) - MapTurn.offNorth(camera.bearing)) > 2.0)

            later(Motion.SCREEN_MS / 2L + FRAME_MS)
            assertNorthUpAndFlat()
            assertEquals(1, rested)
        }

    @Test
    fun `a new position in the middle of it is where it goes on to, with no jump`() =
        frames { scope ->
            val person = LatLon(61.61, 8.32)
            turn.north(scope, MoveBy.INHERIT)
            later(Motion.SCREEN_MS / 3L)
            assertEquals(place, camera.centre)
            turn.north(scope, MoveBy.APP, person, toZoom = 15.0)
            later(FRAME_MS)
            assertTrue("$camera", camera.centre.lat > place.lat && camera.centre.lat < (place.lat + person.lat) / 2)

            later(Motion.SCREEN_MS.toLong())
            assertNorthUpAndFlat()
            assertEquals(person.lat, camera.centre.lat, 1e-9)
            assertEquals(person.lon, camera.centre.lon, 1e-9)
            assertEquals(15.0, camera.zoom, 1e-9)
            assertEquals(1, rested)
        }

    @Test
    fun `a finger stops it where it is, and that is where the camera rests`() =
        frames { scope ->
            turn.north(scope, MoveBy.INHERIT)
            later(Motion.SCREEN_MS / 2L)
            turn.stop()
            val left = camera
            turn.stop()
            later(Motion.SCREEN_MS.toLong())

            assertFalse(turn.running)
            assertEquals(left, camera)
            assertTrue("$left", left.turned && left.bearing != turned.bearing)
            assertEquals(1, rested)
        }

    @Test
    fun `another move of the app takes the camera over, and the next press turns it from there`() =
        frames { scope ->
            turn.north(scope, MoveBy.INHERIT)
            later(Motion.SCREEN_MS / 2L)
            turn.cancel()
            val taken = camera.copy(zoom = 12.0)
            camera = taken
            later(Motion.SCREEN_MS.toLong())
            assertEquals(taken, camera)
            assertEquals(0, rested)

            turn.north(scope, MoveBy.INHERIT)
            later(Motion.SCREEN_MS + 2 * FRAME_MS)
            assertNorthUpAndFlat()
            assertEquals(12.0, camera.zoom, 1e-9)
            assertEquals(1, rested)
        }

    @Test
    fun `a move eases from where the camera is to where it is headed, in the length asked for`() =
        frames { scope ->
            camera = CameraInfo(place, zoom = 14.0, metresPerPixel = 5.0)
            turn.go(scope, MoveBy.INHERIT, CameraAim(zoom = 15.0), Motion.pane())
            later(2 * FRAME_MS)
            assertTrue("$camera", camera.zoom > 14.0 && camera.zoom < 14.1)

            later(Motion.PANE_MS.toLong())
            assertEquals(15.0, camera.zoom, 1e-9)
            assertEquals(place, camera.centre)
            assertFalse(turn.running)
            assertEquals(1, rested)
        }

    @Test
    fun `a second press of zoom goes on from where the camera is, to two levels in`() =
        frames { scope ->
            camera = CameraInfo(place, zoom = 14.0, metresPerPixel = 5.0)
            turn.go(scope, MoveBy.INHERIT, CameraAim(zoom = 15.0))
            later(Motion.SCREEN_MS / 2L)
            val half = camera.zoom
            assertEquals(15.0, turn.aim?.zoom ?: 0.0, 0.0)
            turn.go(scope, MoveBy.INHERIT, CameraAim(zoom = turn.aim!!.zoom!! + 1))
            later(FRAME_MS)
            assertTrue("$half ${camera.zoom}", camera.zoom >= half && camera.zoom < half + 0.3)

            later(Motion.SCREEN_MS + FRAME_MS)
            assertEquals(16.0, camera.zoom, 1e-9)
            assertEquals(null, turn.aim)
        }

    @Test
    fun `while it zooms in on another place, that place goes straight to the middle`() =
        frames { scope ->
            val to = LatLon(61.61, 8.30)
            camera = CameraInfo(place, zoom = 10.0, metresPerPixel = 80.0)
            turn.go(scope, MoveBy.INHERIT, CameraAim(centre = to, zoom = 16.0))
            // How far from the middle the place is, on the screen: its distance in degrees at the zoom of that frame.
            val away = mutableListOf<Double>()
            repeat(Motion.SCREEN_MS / FRAME_MS.toInt() + 2) {
                later(FRAME_MS)
                away += (to.lat - camera.centre.lat) * 2.0.pow(camera.zoom)
            }

            assertTrue("$away", away.zipWithNext().all { (was, now) -> now <= was + 1e-9 })
            assertEquals(to.lat, camera.centre.lat, 1e-9)
            assertEquals(16.0, camera.zoom, 1e-9)
        }

    @Test
    fun `with animations off a move is there in the first frame`() =
        frames(scale = 0f) { scope ->
            val to = LatLon(61.61, 8.32)
            turn.go(scope, MoveBy.INHERIT, CameraAim(to, 16.0, 0.0, 0.0))
            later(2 * FRAME_MS)

            assertFalse(turn.running)
            assertEquals(to, camera.centre)
            assertEquals(16.0, camera.zoom, 1e-9)
            assertNorthUpAndFlat()
        }

    // ---- Following and the zoom (D87)

    private val person = LatLon(61.61, 8.32)

    @Test
    fun `a position in the middle of the way to street level does not leave the map half-way`() =
        frames { scope ->
            camera = turned.copy(zoom = 9.0)
            turn.go(scope, MoveBy.PERSON, CameraAim(place, turn.followZoom(closer = true)))
            later(Motion.SCREEN_MS / 2L)
            assertTrue("part-way", camera.zoom > 9.0 && camera.zoom < 15.0)

            assertEquals(15.0, turn.followZoom(closer = false)!!, 0.0)
            turn.go(scope, MoveBy.PERSON, CameraAim(person, turn.followZoom(closer = false)))
            later(Motion.SCREEN_MS + 2 * FRAME_MS)

            assertEquals(15.0, camera.zoom, 1e-9)
            assertEquals(person.lat, camera.centre.lat, 1e-9)
        }

    @Test
    fun `following comes closer only where it may and the map is far out, or is on its way there`() =
        frames { scope ->
            camera = turned.copy(zoom = 12.0)
            assertEquals(null, turn.followZoom(closer = false))
            assertEquals(15.0, turn.followZoom(closer = true)!!, 0.0)
            camera = turned.copy(zoom = 14.0)
            assertEquals(null, turn.followZoom(closer = true))
            turn.go(scope, MoveBy.INHERIT, CameraAim(zoom = 13.0), Motion.pane())
            later(FRAME_MS)
            assertEquals("a zoom out that is going on", 15.0, turn.followZoom(closer = true)!!, 0.0)
            assertEquals(13.0, turn.followZoom(closer = false)!!, 0.0)
            turn.cancel()
        }

    @Test
    fun `the compass that takes the camera over many times a second does not stop a zoom, nor lose where the next press counts from`() =
        frames { scope ->
            turn.go(scope, MoveBy.INHERIT, CameraAim(zoom = 13.0), Motion.pane())
            later(3 * FRAME_MS)
            assertTrue("part-way", camera.zoom > 13.0)
            repeat(3) {
                val zoom = turn.followZoom(closer = false)
                assertEquals(13.0, zoom!!, 0.0)
                turn.handOver(MoveBy.PERSON, person, zoom)
            }
            assertFalse(turn.running)
            assertEquals("the next press", 13.0, turn.zoomAim!!, 0.0)

            turn.fingers()
            assertEquals("the fingers have it now", null, turn.zoomAim)
            turn.handOver(MoveBy.PERSON, person, 13.0)
            turn.stop()
            assertEquals("a finger stops it", null, turn.zoomAim)
        }

    @Test
    fun `R46 each way the camera is moved says whose it is, and where it was broken off`() =
        frames { scope ->
            val brokenOff = mutableListOf<LatLon>()
            val cause = CameraCause { brokenOff += it }
            val glide = CameraGlide(now = { camera }, move = { camera = it }, rest = {}, cause = cause)
            val home = LatLon(61.62, 8.28)
            val east = LatLon(61.70, 8.50)
            camera = CameraInfo(LatLon(64.5, 12.0), zoom = 14.0, metresPerPixel = 5.0)

            glide.go(scope, MoveBy.PERSON, CameraAim(centre = home))
            later(Motion.SCREEN_MS / 4L)
            assertFalse("part-way", cause.isPersons(camera.centre))
            val left = camera.centre
            // MapLibre's own move for the compass, and the frame without a camera for Fit.
            glide.handOver(MoveBy.APP, east)
            assertEquals(listOf(left), brokenOff)
            assertFalse(cause.isPersons(east))
            assertFalse(glide.running)

            glide.handOver(MoveBy.PERSON, east)
            assertTrue(cause.isPersons(east))

            glide.go(scope, MoveBy.APP, CameraAim(centre = home))
            later(Motion.SCREEN_MS / 4L)
            glide.fingers()
            assertTrue(cause.isPersons(camera.centre))
            assertFalse(glide.running)

            // North up retargets a turn that runs already, and the app's new place with it.
            camera = turned
            glide.north(scope, MoveBy.INHERIT)
            later(FRAME_MS)
            glide.north(scope, MoveBy.APP, home)
            assertFalse(cause.isPersons(home))
            glide.cancel()
        }

    private companion object {
        const val FRAME_MS = 16L
        const val NANOS_PER_MS = 1_000_000L
    }
}
