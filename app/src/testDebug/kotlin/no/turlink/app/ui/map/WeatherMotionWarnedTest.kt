package no.turlink.app.ui.map

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The chip and its panel as one thing (R43) where the map looks at a warned place (R52). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class WeatherMotionWarnedTest : WarningPanesHarness() {
    private fun open() {
        warningsServed()
        weatherServed()
        screen()
        rest()
        change { model.openWeather(alone = true) }
        idle(1000)
    }

    private fun press(at: Offset) {
        compose.onRoot().performTouchInput { click(at) }
    }

    private fun close(ms: Long) {
        compose.mainClock.autoAdvance = false
        now { model.closeWeather() }
        compose.mainClock.advanceTimeBy(ms)
    }

    @Test
    fun `R43 the closing sheet takes no press where it has travelled, and leaves what is under its old place`() {
        open()
        val stood = grow.panel

        close(64)
        val ground = requireNotNull(grow.ground())
        val row =
            compose
                .onAllNodesWithTag("map-weather-warning", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .first()
                .boundsInRoot
        // Just over the old top, and as far over it as the row has gone.
        for (y in listOf(stood.top - 8f, row.top + 4f)) {
            val above = Offset(row.center.x, y)
            assertTrue("$above is not on the row $row above the sheet's old top ${stood.top}", row.contains(above) && y < stood.top)
            press(above)
            compose.mainClock.advanceTimeByFrame()
            assertNull("a warning was opened from a sheet on its way out", model.warnings.sheet.view)
        }

        val left = requireNotNull(grow.ground())
        val below = Offset(stood.center.x, (left.bottom + stood.bottom) / 2)
        assertTrue("$below is not left by $ground", stood.contains(below) && !left.contains(below))
        val pressed = mapPresses
        press(below)
        compose.mainClock.advanceTimeBy(500)
        assertEquals("the map the ground has left cannot be pressed", pressed + 1, mapPresses)
    }

    /** How many pixels of the screen within [tag]'s bounds differ from its first. */
    private fun drawnAt(at: androidx.compose.ui.geometry.Rect): Int {
        val image: Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val ground = image.getPixel(at.left.toInt() + 1, at.top.toInt() + 1)
        var count = 0
        for (x in at.left.toInt() until at.right.toInt()) {
            for (y in at.top.toInt() until at.bottom.toInt()) if (image.getPixel(x, y) != ground) count++
        }
        return count
    }

    @Test
    fun `R43 the warning sign alone is seen as it comes while the panel leaves as any pane`() {
        ground = true
        open()

        // With storage unreadable the weather goes and only the sign stays.
        zonesUnreadable = true
        compose.mainClock.autoAdvance = false
        now { model.weather.zonesChanged() }
        var frames = 0
        while (model.ui.value.weather && frames++ < 200) {
            idle(5)
            Thread.sleep(2)
            compose.mainClock.advanceTimeByFrame()
        }
        // Most of the way of a pane, with the sign slid in.
        repeat(12) { compose.mainClock.advanceTimeByFrame() }

        assertTrue("the panel has already gone", grow.arrival != null)
        val sign = requireNotNull(grow.chip)
        val seen = drawnAt(sign)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        idle(1000)
        val there = drawnAt(requireNotNull(grow.chip))
        assertFalse("the weather is still there", model.ui.value.weather)
        assertTrue("$there pixels of the sign", there > 100)
        assertTrue("nothing of the sign is seen: $seen of $there pixels", seen > there / 2)
    }
}
