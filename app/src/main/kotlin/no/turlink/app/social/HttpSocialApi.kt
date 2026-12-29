package no.turlink.app.social

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject

/**
 * [SocialApi] over HTTP on the app's one client ([ApiCaller]): the real verbs, JSON bodies and `Authorization: Bearer`, exactly what
 * `docs/app-api.md` describes. A username goes in a JSON body and never in an address, and an id (a trip's, a share's) is put in a path
 * only when it is plainly one. Nothing here logs: a header holds the token.
 */
class HttpSocialApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : SocialApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun friends(token: String): Reply = caller.call("GET", "/friends", token)

    override suspend fun ask(
        token: String,
        username: String,
    ): Reply = caller.call("POST", "/friends", token, JSONObject().put("username", username))

    override suspend fun accept(
        token: String,
        id: Int,
    ): Reply = caller.call("POST", "/friends/$id/accept", token)

    override suspend fun endFriendship(
        token: String,
        id: Int,
    ): Reply = caller.call("DELETE", "/friends/$id", token)

    override suspend fun blocks(token: String): Reply = caller.call("GET", "/blocks", token)

    override suspend fun block(
        token: String,
        username: String,
    ): Reply = caller.call("POST", "/blocks", token, JSONObject().put("username", username))

    override suspend fun unblock(
        token: String,
        id: Int,
    ): Reply = caller.call("DELETE", "/blocks/$id", token)

    override suspend fun me(token: String): Reply = caller.call("GET", "/me", token)

    override suspend fun shares(
        token: String,
        uuid: String,
    ): Reply = onTrip(uuid) { caller.call("GET", "/trips/$it/shares", token) }

    override suspend fun makeShare(
        token: String,
        uuid: String,
        request: ShareRequest,
    ): Reply = onTrip(uuid) { caller.call("POST", "/trips/$it/shares", token, body(request)) }

    override suspend fun changeShare(
        token: String,
        uuid: String,
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ): Reply =
        onShare(uuid, id) { trip, share ->
            // The expiry is not sent: a change of the ends and the file leaves the link's life as it is.
            caller.call("PATCH", "/trips/$trip/shares/$share", token, JSONObject().put("hide_ends_m", hideEndsM).put("gpx", gpx))
        }

    override suspend fun withdrawShare(
        token: String,
        uuid: String,
        id: String,
    ): Reply = onShare(uuid, id) { trip, share -> caller.call("DELETE", "/trips/$trip/shares/$share", token) }

    override suspend fun viewCode(
        token: String,
        uuid: String,
    ): Reply = onTrip(uuid) { caller.call("POST", "/trips/$it/view", token) }

    override suspend fun activity(
        token: String,
        before: Long?,
    ): Reply =
        caller.call(
            "GET",
            "/activity",
            token,
            query = if (before == null) emptyMap() else mapOf("before" to before.toString()),
            maxBytes = ACTIVITY_BYTES,
        )

    override suspend fun readActivity(
        token: String,
        id: Long,
    ): Reply = caller.call("POST", "/activity/$id/read", token)

    private fun body(request: ShareRequest): JSONObject =
        when (request) {
            // `null` is "never", said outright: a missing key would mean the account's own default.
            is ShareRequest.Link ->
                JSONObject()
                    .put("kind", "link")
                    .put("hide_ends_m", request.hideEndsM)
                    .put("gpx", request.gpx)
                    .put("expires_in_days", request.expiresInDays ?: JSONObject.NULL)
            is ShareRequest.Friends ->
                JSONObject()
                    .put("kind", "friend")
                    .put("friends", JSONArray(request.friendships))
                    .put("hide_ends_m", request.hideEndsM)
                    .put("gpx", request.gpx)
            is ShareRequest.AllFriends ->
                JSONObject().put("kind", "all_friends").put("hide_ends_m", request.hideEndsM).put("gpx", request.gpx)
        }

    private inline fun onTrip(
        uuid: String,
        send: (String) -> Reply,
    ): Reply = if (PLAIN_ID.matches(uuid)) send(uuid) else Reply(404)

    private inline fun onShare(
        uuid: String,
        id: String,
        send: (String, String) -> Reply,
    ): Reply = if (PLAIN_ID.matches(uuid) && PLAIN_ID.matches(id)) send(uuid, id) else Reply(404)

    private companion object {
        /** Far more than twenty entries take; an answer beyond it is dropped unread. */
        const val ACTIVITY_BYTES = 64L * 1024

        /** What a trip's uuid and a share's id look like. Anything else (`..`, a slash, a query) is not put in an address. */
        val PLAIN_ID = Regex("\\A[A-Za-z0-9_-]{1,64}\\z")
    }
}
