package no.turlink.app.radar

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply

/**
 * The two routes of the precipitation radar (`docs/app-api.md`, "The radar"). They have **no token**, nothing that says who asks, and
 * **no request names a place**: every picture is the whole of mainland Norway. This is the wire and decides nothing: [RadarClient] is
 * the only caller.
 */
interface RadarApi {
    /** `GET radar`; [etag] is of the list still held. */
    suspend fun list(etag: String?): Reply

    /** `GET radar/{file}`, a file the list named ([radarFile]); null where it cannot be had. */
    suspend fun picture(file: String): ByteArray?
}

/** A [RadarApi] with no network. What a graph has before a real one is given. */
object OfflineRadarApi : RadarApi {
    override suspend fun list(etag: String?) = Reply(0)

    override suspend fun picture(file: String): ByteArray? = null
}

private val ADDRESS = Regex("/api/radar/(\\d{8}T\\d{6}Z\\.png)")

/**
 * The file that [url] of the list names, or null where it is not one of the server's own form. An address is never followed as it
 * stands: only the file's name is taken from it, and asked of our own server.
 */
fun radarFile(url: String): String? = ADDRESS.matchEntire(url)?.groupValues?.get(1)

/** [RadarApi] over HTTP, on the app's one client: no cache on disk and no cookie. */
class HttpRadarApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : RadarApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun list(etag: String?): Reply = caller.call("GET", "/radar", token = null, maxBytes = LIST_BYTES, etag = etag)

    override suspend fun picture(file: String): ByteArray? = caller.file("/radar/$file", "image/png", PICTURE_BYTES)

    private companion object {
        /** A list is about 1 kB, and a picture 45 kB, under 130 with much of the country wet. More is not read. */
        const val LIST_BYTES = 64L shl 10
        const val PICTURE_BYTES = 1L shl 20
    }
}
