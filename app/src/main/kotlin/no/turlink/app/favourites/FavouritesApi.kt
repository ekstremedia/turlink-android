package no.turlink.app.favourites

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject

/**
 * The requests of an account's favourite routes (`docs/app-api.md`, "Favourite routes"). All of them carry the account's token: unlike
 * the catalogue, the server learns which routes an account likes. A guest asks none of them.
 */
interface FavouritesApi {
    /** `GET favourites`. */
    suspend fun list(token: String): Reply

    /** `PUT favourites/{id}`. */
    suspend fun save(
        token: String,
        id: String,
    ): Reply

    /** `DELETE favourites/{id}`. */
    suspend fun remove(
        token: String,
        id: String,
    ): Reply

    /** `POST favourites`: many at once, the newest first. */
    suspend fun move(
        token: String,
        ids: List<String>,
    ): Reply
}

/** A [FavouritesApi] with no network. What a graph has before a real one is given. */
object OfflineFavouritesApi : FavouritesApi {
    override suspend fun list(token: String) = Reply(0)

    override suspend fun save(
        token: String,
        id: String,
    ) = Reply(0)

    override suspend fun remove(
        token: String,
        id: String,
    ) = Reply(0)

    override suspend fun move(
        token: String,
        ids: List<String>,
    ) = Reply(0)
}

/** [FavouritesApi] over HTTP, on the app's one client. Nothing here logs: a path and a body say what somebody likes. */
class HttpFavouritesApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : FavouritesApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun list(token: String): Reply = caller.call("GET", "/favourites", token, maxBytes = LIST_BYTES)

    override suspend fun save(
        token: String,
        id: String,
    ): Reply = one("PUT", token, id)

    override suspend fun remove(
        token: String,
        id: String,
    ): Reply = one("DELETE", token, id)

    override suspend fun move(
        token: String,
        ids: List<String>,
    ): Reply = caller.call("POST", "/favourites", token, body = JSONObject().put("ids", JSONArray(ids)), maxBytes = LIST_BYTES)

    /** An id is a public UUID; anything else is not put in an address at all, and is the server's `404`. */
    private suspend fun one(
        method: String,
        token: String,
        id: String,
    ): Reply = if (UUID.matches(id)) caller.call(method, "/favourites/$id", token, maxBytes = ONE_BYTES) else Reply(404)

    private companion object {
        val UUID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

        /** A list of 500 was measured at 337 kB; an account's may hold a few more (`docs/app-api.md`). */
        const val LIST_BYTES = 4L shl 20
        const val ONE_BYTES = 64L shl 10
    }
}
