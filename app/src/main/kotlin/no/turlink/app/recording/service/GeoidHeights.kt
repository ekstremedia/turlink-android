package no.turlink.app.recording.service

import android.content.Context
import android.location.Location
import androidx.annotation.WorkerThread
import androidx.core.location.LocationCompat
import androidx.core.location.altitude.AltitudeConverterCompat
import no.turlink.app.recording.SeaLevelHeights

/**
 * [SeaLevelHeights] by AndroidX's converter: the system's own from Android 14, the library's tables (a file in the app) before. Neither
 * asks the network, and the place given to it goes nowhere else. Throws what the converter throws; `FixLine` reads that as no height.
 */
class GeoidHeights(
    context: Context,
) : SeaLevelHeights {
    private val app = context.applicationContext

    @WorkerThread
    override fun fromEllipsoid(
        lat: Double,
        lon: Double,
        ellipsoidM: Double,
    ): Double? {
        // A location of its own: only the place and the height are needed, and the provider's object is not changed.
        val location =
            Location("geoid").apply {
                latitude = lat
                longitude = lon
                altitude = ellipsoidM
            }
        AltitudeConverterCompat.addMslAltitudeToLocation(app, location)
        return if (LocationCompat.hasMslAltitude(location)) LocationCompat.getMslAltitudeMeters(location) else null
    }
}
