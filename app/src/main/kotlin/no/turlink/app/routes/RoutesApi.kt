package no.turlink.app.routes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import org.json.JSONArray
import org.json.JSONObject

/** What a search asks, once [RouteGate] has said which box may be sent. */
data class RouteQuery(
    val box: Box,
    val text: String?,
    val activities: List<RouteActivity>,
    val limit: Int,
    val cursor: String? = null,
    /** Include unnamed paths when the server supports them. Omit this field on older servers. */
    val paths: Boolean = true,
)

/**
 * The requests of the route catalogue (`docs/app-api.md`, "The route catalogue"). **None of them has a token**, so a guest and an account
 * ask and are answered alike, and nothing says who asked. This is the wire and decides nothing: [RouteClient] is the only caller.
 */
interface RoutesApi {
    suspend fun search(query: RouteQuery): Reply

    suspend fun preview(
        id: String,
        revision: String?,
        part: Int?,
    ): Reply

    suspend fun whole(
        id: String,
        revision: String,
    ): Reply

    /** Every point of the source, to follow; with [section] of that part of a route in parts. */
    suspend fun geometry(
        id: String,
        revision: String,
        section: Int?,
    ): Reply

    suspend fun map(): Reply

    /** What walkers have written about the route in this revision, once it has been looked over. */
    suspend fun reports(
        id: String,
        revision: String,
    ): Reply
}

/** A [RoutesApi] with no network. What a graph has before a real one is given. */
object OfflineRoutesApi : RoutesApi {
    override suspend fun search(query: RouteQuery) = Reply(0)

    override suspend fun preview(
        id: String,
        revision: String?,
        part: Int?,
    ) = Reply(0)

    override suspend fun whole(
        id: String,
        revision: String,
    ) = Reply(0)

    override suspend fun geometry(
        id: String,
        revision: String,
        section: Int?,
    ) = Reply(0)

    override suspend fun map() = Reply(0)

    override suspend fun reports(
        id: String,
        revision: String,
    ) = Reply(0)
}

/** [RoutesApi] over HTTP, on the app's one client. Nothing here logs: a body has the area and the name that were asked for. */
class HttpRoutesApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : RoutesApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun search(query: RouteQuery): Reply {
        val (west, south, east, north) = query.box
        val body =
            JSONObject()
                .put("box", JSONArray(listOf(west, south, east, north)))
                .put("activities", JSONArray(query.activities.map { it.code }))
                // Walkers' own too, which the server leaves out unless it is asked for them.
                .put("source", "all")
                .put("limit", query.limit)
        if (query.paths) body.put("paths", true)
        query.text?.let { body.put("text", it) }
        query.cursor?.let { body.put("cursor", it) }
        return caller.call("POST", "/routes/search", token = null, body = body, maxBytes = SEARCH_BYTES)
    }

    override suspend fun preview(
        id: String,
        revision: String?,
        part: Int?,
    ): Reply {
        val query =
            buildMap {
                revision?.let { put("revision", it) }
                // A part's number means something only within its revision.
                if (revision != null) part?.let { put("part", it.toString()) }
            }
        return one(id, "", query, PREVIEW_BYTES)
    }

    override suspend fun whole(
        id: String,
        revision: String,
    ): Reply = one(id, "/line", mapOf("revision" to revision), WHOLE_BYTES)

    override suspend fun geometry(
        id: String,
        revision: String,
        section: Int?,
    ): Reply {
        val query =
            buildMap {
                put("revision", revision)
                section?.let { put("section", it.toString()) }
            }
        return one(id, "/geometry", query, LINE_BYTES)
    }

    override suspend fun map(): Reply = caller.call("GET", "/routes/map", token = null, maxBytes = MAP_BYTES)

    override suspend fun reports(
        id: String,
        revision: String,
    ): Reply = one(id, "/reports", mapOf("revision" to revision), REPORTS_BYTES)

    /** An id is a public UUID; anything else is not put in an address at all, and is the server's `404`. */
    private suspend fun one(
        id: String,
        rest: String,
        query: Map<String, String>,
        maxBytes: Long,
    ): Reply =
        if (UUID.matches(id)) caller.call("GET", "/routes/$id$rest", token = null, query = query, maxBytes = maxBytes) else Reply(404)

    private companion object {
        val UUID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

        /** The most that is read of an answer, decoded: what the server promises, with room for one row over it in a search. */
        const val SEARCH_BYTES = (1L shl 20) + (64L shl 10)
        const val PREVIEW_BYTES = 64L shl 10
        const val WHOLE_BYTES = 2L shl 20
        const val LINE_BYTES = 1L shl 20
        const val MAP_BYTES = 4L shl 10

        /** Fifty messages of at most 2,000 characters. */
        const val REPORTS_BYTES = 512L shl 10
    }
}
