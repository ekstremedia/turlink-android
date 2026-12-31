package no.turlink.app.contributions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.recording.Owner
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import org.json.JSONObject

/** No private data from an error response goes to a UI message or log. */
internal class ContributionFailure(
    val status: Int,
) : Exception()

private val caller by lazy { ApiCaller(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME, Dispatchers.IO) }

private fun Reply.json(): JSONObject {
    if (status == 204) return JSONObject()
    if (status !in 200..299) throw ContributionFailure(status)
    return body ?: throw ContributionFailure(0)
}

private suspend fun photo(
    id: String,
    thumbnail: Boolean,
    token: String?,
    prefix: String = if (token == null) "routes/photos" else "route-photos",
): ByteArray {
    val size = if (thumbnail) "thumbnail" else "image"
    require(id.matches(Regex("[a-zA-Z0-9-]+")))
    return caller.file("/$prefix/$id/$size", "image/avif,image/jpeg", if (thumbnail) 1024L * 1024 else 12L * 1024 * 1024, token)
        ?: throw ContributionFailure(0)
}

/** Guests and signed-in walkers see the same approved gallery. Do not attach account credentials. */
internal object PublicPhotos {
    /** Only published report photos can be read. No gallery URL or account credential is valid here. */
    suspend fun reportImage(
        id: String,
        thumbnail: Boolean,
    ) = photo(id, thumbnail, null, "routes/report-photos")

    suspend fun list(
        id: String,
        revision: String,
    ): JSONObject = caller.call("GET", "/routes/$id/photos", null, query = mapOf("revision" to revision), maxBytes = 512L * 1024).json()

    suspend fun image(
        id: String,
        thumbnail: Boolean,
    ) = photo(id, thumbnail, null)
}

/** Each private request is bound to the owner who opened the screen. */
internal interface ContributionApi {
    suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
    ): JSONObject

    suspend fun zones(): List<Zone>

    suspend fun image(
        id: String,
        thumbnail: Boolean,
    ): ByteArray
}

/** Keep large answers, image reads, and JSON encoding off the main thread. */
internal class WalkAccount(
    private val graph: RecordingGraph,
    private val owner: Owner,
) : ContributionApi {
    private suspend fun token() =
        withContext(graph.io) {
            graph.login
                .current()
                ?.takeIf { it.owner == owner }
                ?.token ?: throw ContributionFailure(401)
        }

    override suspend fun request(
        method: String,
        path: String,
        body: JSONObject?,
    ): JSONObject {
        val key = token()
        val reply = caller.call(method, "/${path.trimStart('/')}", key, body, maxBytes = 32L * 1024 * 1024)
        val json = graph.heard(key, reply).json()
        token()
        return json
    }

    override suspend fun zones(): List<Zone> =
        withContext(graph.io) {
            token()
            graph.walks.zones().also { if (!Zones.usable(it)) throw HiddenLocation() }
        }

    override suspend fun image(
        id: String,
        thumbnail: Boolean,
    ) = photo(id, thumbnail, token()).also { token() }

    suspend fun needsUpload(id: String): Boolean =
        withContext(graph.io) {
            token()
            val local = graph.walks.walk(id) ?: return@withContext false
            require(local.owner == owner && !local.running)
            local.needsContributionUpload()
        }

    suspend fun upload(id: String) =
        withContext(graph.io) {
            graph.uploader.uploadOnce(owner, id)
            if (needsUpload(id)) throw ContributionFailure(0)
        }

    suspend fun load(id: String) =
        withContext(Dispatchers.Default) {
            savedWalk(id, request("GET", "trips/$id/corrections?editor=1"), request("GET", "route-photos/for/trip/$id"))
        }
}

/** Only offer an upload the uploader can actually attempt. */
internal fun Walk.needsContributionUpload(): Boolean {
    if (failed != null || (endSent && !created)) throw UnavailableWalk(failed == UploadFailure.GONE)
    return !endSent
}

/** A terminal upload decision cannot be changed by asking the uploader to run again. */
internal class UnavailableWalk(
    val gone: Boolean,
) : Exception()
