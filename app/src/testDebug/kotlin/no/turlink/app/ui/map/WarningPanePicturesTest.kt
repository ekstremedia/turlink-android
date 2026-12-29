package no.turlink.app.ui.map

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import no.turlink.app.recording.LatLon
import no.turlink.app.sync.Reply
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.WarningsApi
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The sign on the chip and the warnings in the forecast panel, drawn for eyes (D62): in light and dark, on a narrow phone at
 * normal and double text, on its side and on a tablet. The pictures are left in `app/build/warnings-pictures/panes-*`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class WarningPanePicturesTest : WarningPanesHarness() {
    private fun pictures(name: String) {
        val folder = File("build/warnings-pictures").apply { mkdirs() }
        for (night in listOf(false, true)) {
            change { dark = night }
            idle(1000)
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val theme = if (night) "dark" else "light"
            File(folder, "panes-$name-$theme.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        change { dark = false }
    }

    private fun openPanel() {
        press("map-weather")
        settle()
        idle(1000)
    }

    /** Not by the cross: the panel may have been scrolled, and its cross with it. */
    private fun close() {
        change { model.closeWeather() }
        idle(1000)
    }

    /**
     * The chip with weather and sign, then the panel with three, one and no warnings, and the panel's foot. At [size], with
     * the weather answering.
     */
    private fun everyCount(size: String) {
        ground = true
        warningsServed()
        weatherServed()
        screen()
        rest()
        idle(1000)
        pictures("$size-chip")
        openPanel()
        pictures("$size-three")
        drawn("map-weather-updated").performScrollTo()
        pictures("$size-three-foot")
        close()

        rest(east)
        openPanel()
        pictures("$size-two")
        close()

        // Inside Norway, and in none of the made-up regions.
        rest(LatLon(61.62, 8.28))
        openPanel()
        pictures("$size-none")
    }

    private fun alone(size: String) {
        ground = true
        warningsServed()
        screen()
        rest()
        idle(1000)
        pictures("$size-alone")
        rest(east)
        idle(1000)
        pictures("$size-alone-one")
    }

    @Test
    fun `on a narrow phone`() = everyCount("phone")

    @Test
    fun `the sign alone on a narrow phone`() = alone("phone")

    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `with double text`() {
        fontScale = 2f
        everyCount("large")
    }

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp-land-xhdpi")
    fun `on its side`() = everyCount("side")

    @Test
    @Config(qualifiers = "nb-w840dp-h1200dp-xhdpi")
    fun `on a tablet`() = everyCount("tablet")

    @Test
    @Config(qualifiers = "es-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `the sign alone in Spanish with double text`() {
        fontScale = 2f
        alone("spanish")
    }

    @Test
    fun `one warning on a narrow phone`() {
        ground = true
        // Without the landslide warning only avalanche 2 is left in the eastern region: a row, and no sign.
        made.landslide = emptyList()
        warningsServed()
        weatherServed()
        screen()
        rest(east)
        idle(1000)
        openPanel()
        pictures("phone-one")
    }

    @Test
    fun `not available and old`() {
        ground = true
        var down = false
        warningsServed(
            object : WarningsApi by made {
                override suspend fun list(etag: String?): Reply = if (down) Reply(503) else made.list(etag)
            },
        )
        weatherServed()
        screen()
        rest()
        idle(1000)
        // The list cannot be read again: what is shown of it is old.
        down = true
        clock.ms += 6 * 60_000L
        idle(61_000)
        settle()
        openPanel()
        pictures("phone-old")
    }

    @Test
    fun `nothing to be had`() {
        ground = true
        warningsServed(
            object : WarningsApi by OfflineWarningsApi {
                override suspend fun list(etag: String?) = Reply(503)
            },
        )
        weatherServed()
        screen()
        rest()
        idle(1000)
        openPanel()
        pictures("phone-unavailable")
    }

    @Test
    fun `a yellow of an unknown colour, and five at once`() {
        ground = true
        made.change = { list ->
            list.getJSONArray("weather").getJSONObject(0).put("level", 0)
            list.getJSONArray("avalanche").getJSONObject(0).put("levels", JSONObject().put("3003", 5))
        }
        warningsServed()
        weatherServed()
        screen()
        rest()
        idle(1000)
        pictures("phone-five-chip")
        openPanel()
        pictures("phone-five")
    }

    @Test
    fun `the weather's sentence and the sign on one narrow chip`() {
        ground = true
        warningsServed()
        weather =
            object : no.turlink.app.weather.WeatherApi {
                override suspend fun forecast(cell: no.turlink.app.weather.WeatherCell) = Reply(200, weatherAnswer())

                override suspend fun rain(cell: no.turlink.app.weather.WeatherCell) =
                    Reply(200, rainAnswer(List(20) { 0.0 } + List(3) { 1.0 }, kind = "precipitation"))
            }
        screen()
        rest()
        settle()
        idle(1000)
        pictures("narrow-rain-chip")
    }
}
