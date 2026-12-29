package no.turlink.app.warnings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply

/**
 * The three routes of the danger warnings (`docs/app-api.md`, "Warnings"). They have **no token**, nothing that says who asks,
 * and **no request names a place**, a region or a box: the parameters here are all there is to choose. This is the wire and
 * decides nothing: [WarningsClient] is the only caller.
 */
interface WarningsApi {
    /** `GET warnings`; [etag] is of the list still held. */
    suspend fun list(etag: String?): Reply

    /** `GET warnings/shapes/{hash}`; the hash is one the list named. */
    suspend fun shapes(hash: String): Reply

    /** `GET warnings/texts/{source}/{lang}`; [etag] is of the texts still held. */
    suspend fun texts(
        source: Source,
        language: WarningLanguage,
        etag: String?,
    ): Reply
}

/** A [WarningsApi] with no network. What a graph has before a real one is given. */
object OfflineWarningsApi : WarningsApi {
    override suspend fun list(etag: String?) = Reply(0)

    override suspend fun shapes(hash: String) = Reply(0)

    override suspend fun texts(
        source: Source,
        language: WarningLanguage,
        etag: String?,
    ) = Reply(0)
}

/**
 * [WarningsApi] over HTTP, on the app's one client: no cache on disk and no cookie. What may be kept of an answer is kept by
 * [WarningsClient]: in memory, and through a walk in a [WarningStore].
 */
class HttpWarningsApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : WarningsApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun list(etag: String?): Reply = get("/warnings", LIST_BYTES, etag)

    override suspend fun shapes(hash: String): Reply = get("/warnings/shapes/$hash", SHAPES_BYTES)

    override suspend fun texts(
        source: Source,
        language: WarningLanguage,
        etag: String?,
    ): Reply = get("/warnings/texts/${source.wire}/${language.wire}", TEXTS_BYTES, etag)

    private suspend fun get(
        path: String,
        maxBytes: Long,
        etag: String? = null,
    ) = caller.call("GET", path, token = null, maxBytes = maxBytes, etag = etag)

    private companion object {
        /**
         * A full list is under 2 kB, the avalanche shapes 172 kB and its texts 418 kB; MET's shapes are not thinned. The
         * server gives up a source's body over 4 MB, so an answer made of one is not much longer: more is not read, for
         * a body is held in memory whole, several times over, in the process that records the walk.
         */
        const val LIST_BYTES = 1L shl 20
        const val SHAPES_BYTES = 6L shl 20
        const val TEXTS_BYTES = 6L shl 20
    }
}
