package no.turlink.app.trips

import no.turlink.app.recording.Cut
import no.turlink.app.recording.Fix
import no.turlink.app.recording.Original
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A trip of the device as the map and the review draw it (R19, R41): the originals **outside the hidden zones**, with a break where
 * a stretch was left out or the walk was paused, so that a line is never drawn across a zone and never reveals the way in.
 */
class DeviceTracksTest {
    private fun original(
        n: Int,
        hidden: Boolean = false,
        gap: Boolean = false,
    ): Original {
        val fix = Fix(t = n * 1000L, lat = 60.0 + n * 0.001, lon = 10.0, ele = 100.0 + n)
        return Original(n, fix, hidden, gap)
    }

    @Test
    fun `the fixes inside a hidden zone are left out`() {
        val points =
            DeviceTracks.points(
                listOf(original(0), original(1, hidden = true), original(2, hidden = true), original(3), original(4)),
            )
        assertEquals(listOf(60.0, 60.003, 60.004), points.map { it.lat })
    }

    @Test
    fun `a stretch left out is a break in the line, and so is a pause`() {
        val points =
            DeviceTracks.points(
                listOf(original(0), original(1), original(2, hidden = true), original(3), original(4, gap = true), original(5)),
            )
        assertEquals(listOf(false, false, true, true, false), points.map { it.newSegment })
    }

    @Test
    fun `the first point after nothing is not a break, and a walk wholly in a zone has no line`() {
        assertFalse(DeviceTracks.points(listOf(original(0))).single().newSegment)
        assertTrue(DeviceTracks.points(listOf(original(0, hidden = true), original(1, hidden = true))).isEmpty())
        assertTrue(DeviceTracks.points(emptyList()).isEmpty())
    }

    @Test
    fun `a height and a place come through as they were`() {
        val point = DeviceTracks.points(listOf(original(7))).single()
        assertEquals(10.0, point.lon, 0.0)
        assertEquals(107.0, point.ele!!, 0.0)
        // The time goes along: the height is smoothed by it (R44).
        assertEquals(7_000L, point.timeMs)
    }

    @Test
    fun `what was cut off a trip is not drawn, and is still among the originals`() {
        val originals = List(6) { original(it) }

        fun kept(
            from: Int?,
            to: Int?,
        ) = DeviceTracks.points(originals, Cut(from, to, 0, 0)).map { it.timeMs }
        assertEquals(listOf(2_000L, 3_000L, 4_000L), kept(2, 4))
        assertEquals(listOf(0L, 1_000L), kept(null, 1))
        assertEquals(listOf(4_000L, 5_000L), kept(4, null))
    }

    @Test
    fun `the end of a walk is judged on what the server is given, with a break where a stretch was hidden`() {
        val sent = DeviceTracks.sent(listOf(original(0), original(1, hidden = true), original(2), original(3), original(4, gap = true)))
        assertEquals(listOf(0L, 2_000L, 3_000L, 4_000L), sent.map { it.t })
        assertEquals(listOf(false, true, false, true), sent.map { it.gap })
    }
}
