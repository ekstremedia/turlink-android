package no.turlink.app.ui.map

import android.os.Looper
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.ui.warnings.MadeUpWarnings
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * The panes with a made-up server for the warnings (R52), and the weather where a test wants it. The regions are squares of a
 * degree at 10 to 11 (level 3) and 12 to 13 (level 2) degrees east, 60 to 61 north; the flood's area and MET's warning of
 * today are on the western one, the landslide's on the eastern.
 */
abstract class WarningPanesHarness : MapPaneHarness() {
    /** Where three warnings hold: avalanche 3, flood 2 and MET's yellow one. */
    protected val west = LatLon(60.5, 10.5)

    /** Where avalanche is at level 2 and a landslide warning at level 4. */
    protected val east = LatLon(60.5, 12.5)

    internal val made = MadeUpWarnings()

    /** Every request for the warnings, in the order it left. */
    protected val requests = mutableListOf<String>()

    protected val forecasts = mutableListOf<WeatherCell>()

    /** The server answers, and the graph's clock reads the day of its warnings. */
    internal fun warningsServed(api: WarningsApi = made) {
        clock.ms = NOW
        warnings =
            object : WarningsApi {
                override suspend fun list(etag: String?): Reply {
                    requests += "list"
                    return api.list(etag)
                }

                override suspend fun shapes(hash: String): Reply {
                    requests += "shapes $hash"
                    return api.shapes(hash)
                }

                override suspend fun texts(
                    source: Source,
                    language: WarningLanguage,
                    etag: String?,
                ): Reply {
                    requests += "texts ${source.wire}"
                    return api.texts(source, language, etag)
                }
            }
    }

    protected fun weatherServed() {
        weather =
            WeatherApi { cell ->
                forecasts += cell
                Reply(200, weatherAnswer())
            }
    }

    protected fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** Time goes by, for the requests' waits and their answers, which are read off the main thread. */
    protected fun settle() =
        repeat(20) {
            idle(100)
            Thread.sleep(5)
        }

    /** The map comes to rest at a made-up place. */
    protected fun rest(
        at: LatLon = west,
        zoom: Double = 12.0,
    ) {
        change { model.cameraRested(Rest(at, zoom, Box(at.lon - 0.08, at.lat - 0.05, at.lon + 0.08, at.lat + 0.05))) }
        settle()
    }

    protected fun hide(at: LatLon) {
        runBlocking { stores.walks.putZone(Zone(0, at.lat, at.lon, 200.0, null, 90.0, 0.4)) }
    }
}
