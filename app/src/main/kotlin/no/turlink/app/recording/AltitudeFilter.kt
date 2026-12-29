package no.turlink.app.recording

import kotlin.math.pow

/**
 * Height above **mean** sea level for a fix, smoothed by the barometer where the phone has one (decision 12; `docs/app-api.md`,
 * "One point": `ele` is always above mean sea level, an ellipsoid height is converted first or left out).
 *
 * The satellites give a height with tens of metres of noise; the barometer gives changes of a metre or two, but drifts with the
 * weather and does not know where sea level is. So the filter anchors the barometer to the satellites' sea level height and lets the
 * anchor follow slowly ([ALPHA] of the disagreement at each fix, a time constant of about four minutes at five seconds a fix): a
 * climb is the barometer's, the level is the satellites'.
 *
 * **The height the satellites give is used only when it is above mean sea level**: Android 14's `Location.getMslAltitudeMeters()` where
 * the provider fills it, else the ellipsoid's height converted on the device ([FixLine], D45). The raw `getAltitude()` is up to 48 m off
 * in Norway and is never used for `ele`. A phone with a barometer that has never had a sea level height has no height, which the
 * contract allows.
 */
class AltitudeFilter {
    /** What to add to the barometer's altitude to get sea level; null until the first fix that had both. */
    private var offset: Double? = null

    /** The height of the fix, or null when there is none to give. [msl] is above mean sea level; [pressureHpa] is the air pressure. */
    fun next(
        msl: Double?,
        pressureHpa: Double?,
    ): Double? {
        val known = msl?.takeIf { it.isFinite() }
        val baro = pressureHpa?.takeIf { it.isFinite() && it in PRESSURE_RANGE }?.let(::baroAltitude)
        if (baro == null) {
            // Without a barometer there is nothing to carry the offset across: the next barometer anchors afresh.
            offset = null
            return known
        }
        val current = offset
        if (known != null) {
            val gap = known - baro
            offset = if (current == null) gap else current + ALPHA * (gap - current)
        }
        return offset?.let { baro + it }
    }

    companion object {
        /** Air pressures a phone can honestly report in hPa, the contract's range for `pressure`. */
        private val PRESSURE_RANGE = 300.0..1100.0

        /** How much of the disagreement the anchor follows at each fix. */
        private const val ALPHA = 0.02

        private const val SEA_LEVEL_HPA = 1013.25

        /** The international barometric formula, the standard atmosphere: metres above where the pressure is 1013.25 hPa. */
        fun baroAltitude(hpa: Double): Double = 44_330.0 * (1.0 - (hpa / SEA_LEVEL_HPA).pow(1.0 / 5.255))
    }
}
