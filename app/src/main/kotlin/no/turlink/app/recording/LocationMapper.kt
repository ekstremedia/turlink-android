package no.turlink.app.recording

/**
 * What the phone's location provider gave, as plain numbers: [LocationMapper]'s input, so that the mapping is tested on the JVM
 * and the one class that touches `android.location.Location` ([no.turlink.app.recording.service.FusedLocationFeed]) stays thin.
 * Every optional value is null when the provider did not give it.
 */
data class RawLocation(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    /** Metres above mean sea level: the platform's (Android 14's `getMslAltitudeMeters`), or what [FixLine] made of the ellipsoid's. */
    val mslAltitudeM: Double? = null,
    /** Metres above the WGS 84 ellipsoid: **never** a fix's `ele` (up to 40 m from sea level in Norway). Kept to say so in a test. */
    val altitudeEllipsoidM: Double? = null,
    val accuracyM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val speedMps: Double? = null,
    val bearingDeg: Double? = null,
)

/**
 * A [RawLocation] as the contract's [Fix] (`docs/app-api.md`, "One point"): ranges kept, a value that does not fit is **left out and
 * never clamped**, the height is the [AltitudeFilter]'s. A place that is not on the earth is no fix at all.
 *
 * One mapper serves one recording: its filter carries the height's anchor from fix to fix.
 */
class LocationMapper(
    private val altitude: AltitudeFilter,
) {
    /** [pressureHpa] is the barometer's reading at this fix, or null when the phone has none, it is switched off, or it is stale. */
    fun fix(
        raw: RawLocation,
        pressureHpa: Double? = null,
    ): Fix? {
        if (!raw.lat.isFinite() || raw.lat !in -90.0..90.0 || !raw.lon.isFinite() || raw.lon !in -180.0..180.0) return null
        return Fix(
            t = raw.timeMs,
            lat = raw.lat,
            lon = raw.lon,
            ele = altitude.next(raw.mslAltitudeM, pressureHpa),
            hAcc = raw.accuracyM.nonNegative(),
            vAcc = raw.verticalAccuracyM.nonNegative(),
            speed = raw.speedMps.nonNegative(),
            bearing = raw.bearingDeg.compass(),
        )
    }

    private fun Double?.nonNegative(): Double? = this?.takeIf { it.isFinite() && it >= 0 }

    /** 0 up to but not 360: exactly 360 is north, anything outside the circle is not a bearing. */
    private fun Double?.compass(): Double? {
        val value = this?.takeIf { it.isFinite() && it >= 0 && it <= FULL_TURN } ?: return null
        return if (value == FULL_TURN) 0.0 else value
    }

    private companion object {
        const val FULL_TURN = 360.0
    }
}
