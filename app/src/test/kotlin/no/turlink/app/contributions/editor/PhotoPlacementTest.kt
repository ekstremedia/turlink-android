package no.turlink.app.contributions.editor

import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A map tap is deliberate, including far from the walk and at either side of a pause. */
class PhotoPlacementTest {
    private val points =
        listOf(
            WalkPoint(LatLon(0.0, 0.0), 0, null, true),
            WalkPoint(LatLon(0.0, 0.01), 1, null, false),
            WalkPoint(LatLon(0.0, 0.1), 2, null, true),
            WalkPoint(LatLon(0.0, 0.11), 3, null, false),
        )
    private val line = requireNotNull(photoLine(points))

    @Test
    fun tapSnapsToTheWalkEvenOutsideTheCameraMatchingRadius() {
        val tap = LatLon(0.01, 0.005)
        assertNull(guessPin(line, tap, true))
        val pin = line.photoPinAt(tap)
        assertEquals("manual", pin.method)
        assertTrue(Geodesy.between(pin.at, LatLon(0.0, 0.005)) < 0.01)
        assertEquals(line.lengthM / 4, requireNotNull(pin.along), 0.01)
    }

    @Test
    fun tappingAcrossAPauseSelectsTheCloserEndpointWithoutCountingTheGap() {
        val before = line.photoPinAt(LatLon(0.0, 0.03))
        val after = line.photoPinAt(LatLon(0.0, 0.09))
        assertEquals(points[1].at, before.at)
        assertEquals(points[2].at, after.at)
        assertEquals(line.lengthM / 2, requireNotNull(before.along), 0.01)
        assertEquals(before.along, after.along)
    }
}
