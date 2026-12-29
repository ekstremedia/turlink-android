package no.turlink.app.recording

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The ruler: great-circle metres by the haversine formula on the sphere `turlink-core` measures on
 * (`crates/turlink-core/src/geo.rs`, mean earth radius 6,371,008.8 m), so that the distance of the walk's bar, the cut of a hidden
 * zone and the server's total are measured with one ruler.
 *
 * A Kotlin port, not a binding (decision 6: no UniFFI yet). `GeodesyTest` pins it against known distances.
 */
object Geodesy : Metres {
    /** Mean earth radius in metres (IUGG), as the core has it. */
    const val EARTH_RADIUS_M = 6_371_008.8

    /** Metres in a degree of latitude on that sphere. */
    const val METRES_PER_DEGREE = PI / 180.0 * EARTH_RADIUS_M

    override fun between(
        from: LatLon,
        to: LatLon,
    ): Double {
        val rad = PI / 180.0
        val sinLat = sin((to.lat - from.lat) * rad / 2)
        val sinLon = sin((to.lon - from.lon) * rad / 2)
        // Rounding can push the sum a hair past [0, 1], which would make a square root NaN. The core's own form (atan2 of the two
        // roots, not asin) keeps its precision near the antipodes, where asin loses digits.
        val h = (sinLat * sinLat + cos(from.lat * rad) * cos(to.lat * rad) * sinLon * sinLon).coerceIn(0.0, 1.0)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1.0 - h))
    }
}
