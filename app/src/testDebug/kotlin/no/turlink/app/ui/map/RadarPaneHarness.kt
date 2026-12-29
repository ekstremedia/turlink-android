package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.os.Looper
import no.turlink.app.radar.RadarApi
import no.turlink.app.radar.Sky
import no.turlink.app.radar.radarPng
import no.turlink.app.recording.LatLon
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.weather.Rest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The real panes with a made-up radar whose pictures of the last hour can be had. */
abstract class RadarPaneHarness : MapPaneHarness() {
    /** Nothing plays by itself in these: what is looked at stands still. */
    internal fun calm() {
        scale.scaleFactor = 0f
    }

    internal fun settle(ms: Long = 400) {
        compose.mainClock.advanceTimeBy(ms)
        // The hold's own waits run on the main thread's clock.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** What is cut and read beside the main thread has come back. */
    internal fun until(what: () -> Boolean) {
        repeat(200) {
            if (what()) return
            settle(50)
            Thread.sleep(5)
        }
        assertTrue("it never came", what())
    }

    /** Pictures of the last hour as of [clock], which the graph's radar reads: thirteen, and the newest [newest] minutes old. */
    internal fun sees(
        sky: Sky = Sky.LIGHT,
        newest: Long = 5,
        count: Int = 13,
    ) {
        val now = Instant.ofEpochMilli(clock.now()).truncatedTo(ChronoUnit.SECONDS)
        val times = (0L until count).reversed().map { now.minus(newest + it * 5, ChronoUnit.MINUTES) }
        val list =
            JSONObject()
                .put("state", "ok")
                .put(
                    "pictures",
                    JSONArray(
                        times.map {
                            val name = it.toString().replace("-", "").replace(":", "")
                            JSONObject().put("time", it.toString()).put("url", "/api/radar/$name.png")
                        },
                    ),
                ).put("bounds", JSONArray(listOf(4.1, 57.498099, 31.516582, 71.6)))
                .put("next", now.plus(4, ChronoUnit.MINUTES).toString())
        val png = radarPng(152, 187) { _, _ -> sky }
        radar =
            object : RadarApi {
                override suspend fun list(etag: String?) = Reply(200, list)

                override suspend fun picture(file: String) = png
            }
    }

    internal fun looks(zoom: Double = 8.0) = change { model.cameraRested(Rest(LatLon(61.62, 8.28), zoom, Box(8.0, 61.3, 8.6, 61.9))) }

    /** There is no map in these tests: this is what stands in for the one the pictures are drawn on. */
    internal val surface: RadarSurface =
        object : RadarSurface {
            override fun show(
                image: Bitmap,
                box: Box,
                fadeMs: Long,
            ) = Unit

            override fun hide(fadeMs: Long) = Unit

            override fun rest() = Unit
        }

    internal fun on(zoom: Double = 8.0) {
        screen()
        looks(zoom)
        change {
            model.radar.attach(surface)
            model.radar.switch()
        }
        until { model.radar.strip?.time != null }
        settle()
    }
}
