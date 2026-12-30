package no.turlink.app.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.network.ApiHttp
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import okhttp3.Request
import kotlin.math.cos

/**
 * The scale bar's length (R38 "map-scale"): MapLibre Native has no scale bar of its own, so the screen draws one. The longest round
 * length (1, 2 or 5 times a power of ten metres) that fits in [maxPx] pixels at [metresPerPixel].
 */
object ScaleSteps {
    private val ROUND = listOf(1.0, 2.0, 5.0)

    data class Bar(
        val metres: Int,
        val widthPx: Float,
    )

    fun choose(
        metresPerPixel: Double,
        maxPx: Float,
    ): Bar? {
        if (!metresPerPixel.isFinite() || metresPerPixel <= 0 || maxPx <= 0) return null
        val limit = metresPerPixel * maxPx
        var best = 0.0
        var power = 1.0
        while (power <= MAX_METRES) {
            ROUND.forEach { step -> if (step * power <= limit && step * power > best) best = step * power }
            power *= TEN
        }
        if (best <= 0.0) return null
        return Bar(best.toInt(), (best / metresPerPixel).toFloat())
    }

    /** `500 m` or `2 km`: the unit is metric in all four languages. */
    fun label(metres: Int): String = if (metres >= KILOMETRE) "${metres / KILOMETRE} km" else "$metres m"

    private const val TEN = 10.0
    private const val KILOMETRE = 1000
    private const val MAX_METRES = 10_000_000.0
}

/** The ground a circle of [radiusM] covers, as a polygon of points on the earth around [centre]: the accuracy ring and the zone being placed. */
object Circles {
    private const val METRES_PER_DEGREE = Geodesy.METRES_PER_DEGREE

    fun around(
        centre: LatLon,
        radiusM: Double,
        points: Int = 48,
    ): List<LatLon> {
        val latRad = Math.toRadians(centre.lat)
        val lonScale = maxOf(cos(latRad), MIN_COS)
        return (0..points).map { i ->
            val angle = 2 * Math.PI * i / points
            LatLon(
                centre.lat + radiusM * kotlin.math.sin(angle) / METRES_PER_DEGREE,
                centre.lon + radiusM * cos(angle) / (METRES_PER_DEGREE * lonScale),
            )
        }
    }

    private const val MIN_COS = 0.01
}

/**
 * The server's styles, fetched with the app's own client (no cookies, no redirects) and kept in memory for the process, or until the
 * archive they name is [gone].
 */
object StyleLoader {
    private val cache = mutableMapOf<String, String>()
    private val goneArchives = mutableSetOf<String>()
    private val mutableEdition = MutableStateFlow(0)

    /** Moves when the styles held are to be read again, since they name a map that is not there any more. */
    val edition: StateFlow<Int> = mutableEdition.asStateFlow()

    /**
     * The map file at [archive] answered `404`: a new edition of the map has taken its place, and the styles held are of the old one.
     * Once for each file: should the server go on naming one that it does not have, it is not asked over and over.
     */
    fun gone(archive: String) {
        synchronized(cache) {
            if (!goneArchives.add(archive)) return
            cache.clear()
        }
        mutableEdition.update { it + 1 }
    }

    /** The style of [layer] with every address made absolute, or null when it could not be read. Satellite is fetched only when asked for. */
    suspend fun load(
        apiBaseUrl: String,
        layer: MapLayer,
    ): String? =
        withContext(Dispatchers.IO) {
            val root = ApiEndpoint.siteRoot(apiBaseUrl)
            val name = if (layer == MapLayer.SATELLITE) "satellite" else "outdoor"
            val key = "$root/$name"
            synchronized(cache) { cache[key] }?.let { return@withContext it }
            runCatching {
                ApiHttp.calls().newCall(Request.Builder().url("$root/map/$name.json").build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    StyleAddress.absolute(response.body?.string().orEmpty(), root, layer)
                }
            }.getOrNull()?.also { synchronized(cache) { cache[key] = it } }
        }
}
