package no.turlink.app.weather

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply

/**
 * The requests for the weather of a cell (`docs/app-api.md`, "Weather" and "Rain in the next two hours"). They have **no
 * token** and nothing that says who asks. This is the wire and decides nothing: [WeatherClient] is the only caller.
 */
fun interface WeatherApi {
    suspend fun forecast(cell: WeatherCell): Reply

    /** The radar's next two hours for [cell]; no network where an implementation answers none. */
    suspend fun rain(cell: WeatherCell): Reply = Reply(0)
}

/** A [WeatherApi] with no network. What a graph has before a real one is given. */
object OfflineWeatherApi : WeatherApi {
    override suspend fun forecast(cell: WeatherCell) = Reply(0)
}

/**
 * [WeatherApi] over HTTP, on the app's one client: no cache on disk, so that no address with a cell is ever written down, and
 * no cookie. Nothing here logs: the address says where the map looks.
 */
class HttpWeatherApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : WeatherApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun forecast(cell: WeatherCell): Reply = get("/weather", cell)

    override suspend fun rain(cell: WeatherCell): Reply = get("/weather/rain", cell)

    private suspend fun get(
        path: String,
        cell: WeatherCell,
    ): Reply =
        caller.call(
            "GET",
            path,
            token = null,
            query = mapOf("lat" to cell.lat, "lon" to cell.lon),
            maxBytes = MAX_BYTES,
        )

    private companion object {
        /** A full forecast is some 11.5 kB and a nowcast under 400 B; this is far over either. */
        const val MAX_BYTES = 256L shl 10
    }
}
