package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import no.turlink.app.recording.LatLon
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** The chip and its panel with made-up weather, for the tests of how the one becomes the other (R43). */
abstract class WeatherMotionHarness : MapPaneHarness() {
    /** Added to the made-up temperatures, so that a later answer is told from the first. */
    protected var warmer = 0

    /** Where the radar's made-up rain is answered from; no network where null. */
    protected var rainSteps: List<Double>? = null

    /** Counted up to make the screen anew, as a turned phone does. */
    private var screens by mutableIntStateOf(0)

    protected fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    protected fun rest(lat: Double = 61.62) {
        change { model.cameraRested(Rest(LatLon(lat, 8.28), 12.0, Box(8.2, lat - 0.05, 8.36, lat + 0.05))) }
        repeat(20) {
            idle(100)
            Thread.sleep(5)
        }
    }

    /** The map screen with the chip on it, at rest. */
    protected fun chip() {
        ground = true
        weather =
            object : WeatherApi {
                override suspend fun forecast(cell: WeatherCell): Reply {
                    val body = weatherAnswer()
                    body.getJSONObject("now").put("t", body.getJSONObject("now").getInt("t") + warmer)
                    return Reply(200, body)
                }

                override suspend fun rain(cell: WeatherCell): Reply = rainSteps?.let { Reply(200, rainAnswer(it)) } ?: Reply(0)
            }
        compose.setContent { key(screens) { Panes() } }
        rest()
        idle(1000)
    }

    /** The screen is made anew around the model, which keeps what is open: nothing of the chip has been laid out yet. */
    protected fun madeAnew() {
        change {
            grow = WeatherGrow()
            screens++
        }
        idle(1000)
    }

    /** The clock stands, and [change] is made and composed: the frame in which the movement sets out. */
    protected fun setOut(change: () -> Unit) {
        compose.mainClock.autoAdvance = false
        now(change)
    }

    protected fun open() = setOut { model.openWeather(alone = true) }

    protected fun close() = setOut { model.closeWeather() }

    /** [ms] go by on the stopped clock. */
    protected fun pass(ms: Long) = compose.mainClock.advanceTimeBy(ms)

    protected fun frame() = compose.mainClock.advanceTimeByFrame()

    /** Lets the clock run to the end of whatever moves. */
    protected fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        idle(1000)
    }

    protected fun picture(tag: String): Bitmap = drawn(tag).captureToImage().asAndroidBitmap()
}
