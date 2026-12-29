package no.turlink.app.weather

import no.turlink.app.recording.Zone
import no.turlink.app.trips.Box
import no.turlink.app.trips.BoxPrivacy
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.floor

/*
 * Which place the server may be told about, for the weather where the map looks (R46): a port of
 * `resources/js/weather/place.ts`. This is the one way to a request: whatever is sent went through here.
 *
 * Our server gets the same two-decimal map cell, about a kilometre, inside and outside saved zones. An outing can start
 * somewhere else and Yr is another recipient. Both require the whole cell to clear every zone, including the margin.
 */

/**
 * Where the map has stopped: its middle and its zoom. [camera] is the cell of the camera's own target, where a rest told of
 * it: it says whether the app took the map there itself ([WeatherMemory.holds]).
 */
data class Looked(
    val lat: Double,
    val lon: Double,
    val zoom: Double,
    val camera: String? = null,
)

/** A place as it is sent: two decimals each. */
data class WeatherCell(
    val lat: String,
    val lon: String,
)

/** The least zoom there is a "here" at. */
const val WEATHER_MIN_ZOOM = 8.0

/** A degree of the cell's grid, in hundredths, as the web rounds (`Math.round`: half up, also under zero). */
private fun hundredths(degrees: Double): Long = floor(degrees * 100 + 0.5).toLong()

/** The cell the map looks at, as a name to compare by: whether it has moved to another one. */
fun cellOf(at: Looked): String = "${hundredths(at.lat)},${hundredths(at.lon)}"

/** The map's forecast and rain still require readable zone storage, coverage and a close enough zoom. */
fun mapWeatherCell(
    at: Looked,
    zones: List<Zone>?,
): WeatherCell? {
    if (zones == null || !(at.zoom >= WEATHER_MIN_ZOOM) || !Norway.contains(at.lon, at.lat)) return null
    return WeatherCell(decimals(hundredths(at.lat)), decimals(hundredths(at.lon)))
}

/** An outing's start and links to Yr test the entire cell because rounding can move a point outside a zone. */
internal fun WeatherCell.clearOf(zones: List<Zone>?): Boolean {
    if (zones == null) return false
    val north = hundredths(lat.toDouble())
    val east = hundredths(lon.toDouble())
    val cell = Box((east - 0.5) / 100, (north - 0.5) / 100, (east + 0.5) / 100, (north + 0.5) / 100)
    // A box this small is never narrowed away from a zone.
    return BoxPrivacy.forServer(zones, cell) != null
}

/** `toFixed(2)` of a number of hundredths, with no locale: a comma would be a different request. */
private fun decimals(hundredths: Long): String = BigDecimal.valueOf(hundredths, 2).setScale(2, RoundingMode.UNNECESSARY).toPlainString()

/** The map's own coverage (`resources/js/map/coverage.ts`): where there is weather at all. */
object Norway {
    /** The mainland, a simple outline with a wide margin, as `lon to lat`. */
    private val MAINLAND =
        listOf(
            4.3 to 57.9,
            8.0 to 57.7,
            11.6 to 58.7,
            12.8 to 60.0,
            12.9 to 61.5,
            12.3 to 63.3,
            14.0 to 64.3,
            14.4 to 65.2,
            15.4 to 66.4,
            17.6 to 68.0,
            19.8 to 68.6,
            21.0 to 69.0,
            25.0 to 68.7,
            28.5 to 68.7,
            31.3 to 69.3,
            31.3 to 70.6,
            31.0 to 71.4,
            25.8 to 71.4,
            19.0 to 71.1,
            14.0 to 69.5,
            11.5 to 67.2,
            9.5 to 65.0,
            7.0 to 63.4,
            4.4 to 62.3,
            4.3 to 61.0,
        )

    /** Svalbard with Bjørnøya, and Jan Mayen, as boxes `west, south, east, north`. */
    private val ISLANDS = listOf(Box(9.0, 73.9, 35.0, 81.0), Box(-10.0, 70.7, -7.0, 71.3))

    fun contains(
        lon: Double,
        lat: Double,
    ): Boolean = ISLANDS.any { lon >= it.west && lon <= it.east && lat >= it.south && lat <= it.north } || inside(MAINLAND, lon, lat)

    /** Ray casting. */
    private fun inside(
        ring: List<Pair<Double, Double>>,
        lon: Double,
        lat: Double,
    ): Boolean {
        var within = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val (xi, yi) = ring[i]
            val (xj, yj) = ring[j]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) within = !within
            j = i
        }
        return within
    }
}
