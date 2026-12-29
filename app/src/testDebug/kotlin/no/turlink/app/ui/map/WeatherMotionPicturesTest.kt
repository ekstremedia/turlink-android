package no.turlink.app.ui.map

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import no.turlink.app.recording.LatLon
import no.turlink.app.sync.Reply
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The chip on its way into the forecast panel and back (R43), drawn for eyes (D62) at a few moments: in light and dark, on a
 * narrow phone at normal and double text, and on its side, with the radar's rain and with and without warnings. The pictures
 * are left in `app/build/weather-motion-pictures`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class WeatherMotionPicturesTest : WarningPanesHarness() {
    private fun picture(name: String) {
        val folder = File("build/weather-motion-pictures").apply { mkdirs() }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    private fun run() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        idle(1000)
    }

    /** The clock stands, [change] sets a movement out, and a picture is taken at each of [moments] milliseconds into it. */
    private fun moments(
        name: String,
        moments: List<Long>,
        change: () -> Unit,
    ) {
        compose.mainClock.autoAdvance = false
        now(change)
        var at = 0L
        for (moment in moments) {
            if (moment > at) {
                // The first frame is where the movement starts to count.
                if (at == 0L) frame()
                compose.mainClock.advanceTimeBy(moment - at)
                at = moment
            }
            picture("$name-${moment.toString().padStart(3, '0')}")
        }
        run()
    }

    private fun movements(
        size: String,
        at: LatLon,
    ) {
        ground = true
        warningsServed()
        weather =
            object : WeatherApi {
                override suspend fun forecast(cell: WeatherCell) = Reply(200, weatherAnswer())

                override suspend fun rain(cell: WeatherCell) = Reply(200, rainAnswer(List(4) { 0.0 } + List(19) { 1.0 }))
            }
        screen()
        rest(at)
        idle(1000)
        for (night in listOf(false, true)) {
            change { dark = night }
            idle(1000)
            val theme = if (night) "dark" else "light"
            picture("$size-$theme-chip")
            moments("$size-$theme-opening", listOf(0, 80, 160, 240)) { model.openWeather(alone = true) }
            picture("$size-$theme-open")
            moments("$size-$theme-closing", listOf(96, 224)) { model.closeWeather() }
        }
        change { dark = false }
    }

    /** Where no region warns. */
    private val quiet = LatLon(61.62, 8.28)

    @Test
    fun `on a narrow phone`() = movements("phone", quiet)

    @Test
    fun `with warnings`() = movements("warned", west)

    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `with double text`() {
        fontScale = 2f
        movements("large", quiet)
    }

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp-land-xhdpi")
    fun `on its side`() = movements("side", quiet)
}
