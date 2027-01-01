package no.turlink.app.ui.map

import androidx.compose.ui.unit.IntSize
import no.turlink.app.map.Fit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The walk must stay visible even when the same review card fits both ways round. */
class ReviewRoomTest {
    private val room =
        ReviewRoom().apply {
            header = 108
            card = 128
            foot = IntSize(400, 184)
        }

    @Test
    fun `rotation keeps the measured card but moves playback out of the bottom margin`() {
        val upright = room.frame(IntSize(411, 923), running = false, base = 76)!!
        assertEquals(260, upright.bottom)
        assertNull(upright.column)

        val side = room.frame(IntSize(923, 411), running = false, base = 52, left = 54, right = 54)!!
        val column = side.column!!
        assertEquals(52, side.bottom)
        assertEquals(54, column.beside)
        assertEquals(454, column.playback)
        assertEquals(upright.top, side.top)

        // In dp at density 1. The old framing counted 184 more below, leaving no map.
        val margins =
            Fit.margins(
                coveredDp = side.bottom.toDouble(),
                besideDp = column.beside.toDouble(),
                headDp = side.top.toDouble(),
                footDp = column.foot.toDouble(),
                leastTopDp = 96.0,
                heightDp = side.window.height.toDouble(),
                playbackDp = column.playback.toDouble(),
            )
        assertTrue(margins.left > 54 && margins.right > 454)
        assertTrue(margins.top > 236 && margins.bottom > 52)
        assertTrue(411 - margins.top - margins.bottom > 70)
        assertTrue(923 - margins.left - margins.right > 300)
    }

    @Test
    fun `a resized window requests a new fit even if neither pane reports a size change`() {
        val first = room.frame(IntSize(923, 411), running = false, base = 52, right = 54)
        val next = room.frame(IntSize(890, 411), running = false, base = 52, right = 54)
        assertNotEquals(first, next)
        assertEquals(next, room.frame(IntSize(890, 411), running = false, base = 52, right = 54))
    }

    @Test
    fun `only a completed walk waits for the controller and reserves its width`() {
        val size = IntSize(923, 411)
        room.foot = IntSize.Zero
        assertNull(room.frame(size, running = false, base = 52, right = 86))
        assertEquals(86, room.frame(size, running = true, base = 52, right = 86)!!.column!!.playback)
        room.foot = IntSize(400, 184)
        assertEquals(86, room.frame(size, running = true, base = 52, right = 86)!!.column!!.playback)
    }
}
