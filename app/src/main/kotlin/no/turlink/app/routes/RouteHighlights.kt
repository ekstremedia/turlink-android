package no.turlink.app.routes

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.trips.LonLatPoint
import kotlin.math.min

/** A public place on a walker's route. Its kind and exact coordinates identify the attached photos for this revision. */
data class WalkerPlace(
    val kind: String,
    val at: LonLatPoint,
    val name: String?,
    val note: String?,
)

/** A photo in the public route gallery. An ordinary pin never becomes a place attachment just by being nearby. */
internal data class RoutePhoto(
    val id: String,
    val at: LonLatPoint?,
    val kind: String?,
    val photographer: String?,
    val takenAtMs: Long?,
) {
    fun belongsTo(place: WalkerPlace): Boolean = kind == place.kind && at == place.at
}

/** A measured level, in metres along and above sea level. The first and last sample may be inside the route. */
data class HeightSample(
    val distance: Double,
    val height: Double,
)

/** Reads between unevenly spaced samples. Only a validated, increasing profile from [RoutesJson] reaches this point. */
internal fun List<HeightSample>.reading(fraction: Double): HeightSample {
    val distance = first().distance + (last().distance - first().distance) * fraction.coerceIn(0.0, 1.0)
    val right = indexOfFirst { it.distance >= distance }.let { if (it < 0) lastIndex else maxOf(1, it) }
    val a = get(right - 1)
    val b = get(right)
    val t = (distance - a.distance) / (b.distance - a.distance)
    return HeightSample(distance, a.height + t * (b.height - a.height))
}

/** Index the published route once off the UI thread so that a drag costs only a binary search per frame. */
internal class ProfileLine(
    private val line: List<LonLatPoint>,
) {
    private val distances = DoubleArray(line.size)

    init {
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            distances[i] = distances[i - 1] + Geodesy.between(LatLon(a.lat, a.lon), LatLon(b.lat, b.lon))
        }
    }

    /** Length of the drawn line, counted once on an out-and-back. */
    val length: Double get() = distances.lastOrNull() ?: 0.0

    fun point(
        progress: Double,
        returns: Boolean,
    ): LonLatPoint? {
        if (line.size < 2 || distances.last() <= 0) return null
        val done = progress.coerceIn(0.0, 1.0)
        val distance = distances.last() * if (returns) 2 * min(done, 1 - done) else done
        val index = distances.binarySearch(distance)
        if (index >= 0) return line[index]
        val right = -index - 1
        val a = line[right - 1]
        val b = line[right]
        val t = (distance - distances[right - 1]) / (distances[right] - distances[right - 1])
        val turn = (b.lon - a.lon + 540.0) % 360.0 - 180.0
        return LonLatPoint((a.lon + turn * t + 540.0) % 360.0 - 180.0, a.lat + (b.lat - a.lat) * t)
    }
}
