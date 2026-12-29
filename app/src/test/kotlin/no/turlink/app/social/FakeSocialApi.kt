package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** The server's answers as `docs/app-api.md` writes them, for the tests of the friends and the shares. */
object Wire {
    fun friendship(
        id: Int,
        username: String,
        name: String = username.replaceFirstChar { it.uppercase() },
        state: String = "accepted",
        direction: String = "incoming",
    ): JSONObject =
        JSONObject()
            .put("id", id)
            .put("state", state)
            .put("direction", direction)
            .put("user", JSONObject().put("name", name).put("username", username))
            .put("created_at", "2026-12-18T09:00:00.000Z")

    fun friendsBody(vararg items: JSONObject): JSONObject = JSONObject().put("friendships", JSONArray(items.toList()))

    fun blockBody(
        id: Int,
        username: String,
        name: String = username,
    ): JSONObject =
        JSONObject().put(
            "block",
            JSONObject().put("id", id).put("user", JSONObject().put("name", name).put("username", username)),
        )

    fun blocksBody(vararg items: Pair<Int, String>): JSONObject =
        JSONObject().put(
            "blocks",
            JSONArray(
                items.map { (id, username) ->
                    JSONObject().put("id", id).put("user", JSONObject().put("name", username).put("username", username))
                },
            ),
        )

    /** The one refusal of a lookup. */
    fun unavailable(): Reply =
        Reply(
            422,
            JSONObject()
                .put("message", "api.error.friend_unavailable")
                .put("errors", JSONObject().put("username", JSONArray(listOf("api.error.friend_unavailable")))),
        )

    fun share(
        id: String,
        kind: String,
        hide: Int = 200,
        gpx: Boolean = false,
        code: String? = null,
        friend: Triple<Int, String, String>? = null,
        expires: String? = null,
    ): JSONObject =
        JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("hide_ends_m", hide)
            .put("gpx", gpx)
            .put("created_at", "2026-12-18T09:00:00.000Z")
            .apply {
                if (code != null) put("code", code).put("url", "https://turlink.no/t/$code")
                if (expires != null) put("expires_at", expires)
                if (friend != null) {
                    put("friend", JSONObject().put("id", friend.first).put("name", friend.second).put("username", friend.third))
                }
            }

    fun sharesBody(vararg items: JSONObject): JSONObject = JSONObject().put("shares", JSONArray(items.toList()))

    fun activityItem(
        id: Long,
        kind: String = "request",
        name: String = "Kari Eksempel $id",
        username: String = "kari$id",
        read: Boolean = false,
    ): JSONObject =
        JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("name", name)
            .put("username", username)
            .put("read", read)

    fun activityBody(
        vararg items: JSONObject,
        next: Long? = null,
    ): JSONObject = JSONObject().put("items", JSONArray(items.toList())).put("next", next ?: JSONObject.NULL)

    fun me(
        hide: Int = 500,
        gpx: Boolean = true,
        days: Int? = 7,
        requests: Int = 0,
        shared: Int = 0,
    ): JSONObject =
        JSONObject()
            .put("user", JSONObject().put("id", 1).put("name", "A").put("username", "a1"))
            .put(
                "settings",
                JSONObject()
                    .put("share_hide_ends_m", hide)
                    .put("share_gpx", gpx)
                    .put("accept_friend_requests", true)
                    .apply { if (days != null) put("share_link_days", days) },
            ).put("badges", JSONObject().put("friend_requests", requests).put("shared_trips", shared))
}

/** A [SocialApi] that answers what a test scripts and records what it was asked, in order. */
class FakeSocialApi : SocialApi {
    // Written by the requests' threads while a test reads them, as [made] is.
    val calls: MutableList<String> = CopyOnWriteArrayList()
    val tokens: MutableList<String> = CopyOnWriteArrayList()

    var friendsReply: () -> Reply = { Reply(200, Wire.friendsBody()) }
    var askReply: (String) -> Reply = { Reply(404) }
    var acceptReply: (Int) -> Reply = { Reply(404) }
    var endReply: (Int) -> Reply = { Reply(204) }
    var blocksReply: () -> Reply = { Reply(200, Wire.blocksBody()) }
    var blockReply: (String) -> Reply = { Reply(404) }
    var unblockReply: (Int) -> Reply = { Reply(204) }
    var meReply: () -> Reply = { Reply(200, Wire.me()) }
    var sharesReply: () -> Reply = { Reply(200, Wire.sharesBody()) }
    var makeReply: (ShareRequest) -> Reply = { Reply(500) }
    var changeReply: (String) -> Reply = { Reply(500) }
    var withdrawReply: (String) -> Reply = { Reply(204) }
    var viewReply: () -> Reply = { Reply(500) }
    var activityReply: (Long?) -> Reply = { Reply(200, Wire.activityBody()) }
    var readReply: (Long) -> Reply = { Reply(204) }

    /** When set, [friends] waits for it: lists that are still on their way. */
    var holdFriends: CompletableDeferred<Unit>? = null

    /** When set, the activity calls wait for it after they are noted. */
    var holdActivity: CompletableDeferred<Unit>? = null
    var holdRead: CompletableDeferred<Unit>? = null

    /** When set, [end] waits for it: a request that is still on its way. */
    var holdEnd: CompletableDeferred<Unit>? = null
    var holdAccept: CompletableDeferred<Unit>? = null
    var holdMake: CompletableDeferred<Unit>? = null

    /** When set, a trip's shares wait for it: a list that is still on its way. */
    var holdShares: CompletableDeferred<Unit>? = null

    val made: MutableList<ShareRequest> = CopyOnWriteArrayList()

    private fun note(
        call: String,
        token: String,
    ) {
        calls += call
        tokens += token
    }

    override suspend fun friends(token: String): Reply {
        note("friends", token)
        holdFriends?.await()
        return friendsReply()
    }

    override suspend fun ask(
        token: String,
        username: String,
    ): Reply {
        note("ask $username", token)
        return askReply(username)
    }

    override suspend fun accept(
        token: String,
        id: Int,
    ): Reply {
        note("accept $id", token)
        val reply = acceptReply(id)
        holdAccept?.await()
        return reply
    }

    override suspend fun endFriendship(
        token: String,
        id: Int,
    ): Reply {
        note("end $id", token)
        holdEnd?.await()
        return endReply(id)
    }

    override suspend fun blocks(token: String): Reply {
        note("blocks", token)
        return blocksReply()
    }

    override suspend fun block(
        token: String,
        username: String,
    ): Reply {
        note("block $username", token)
        return blockReply(username)
    }

    override suspend fun unblock(
        token: String,
        id: Int,
    ): Reply {
        note("unblock $id", token)
        return unblockReply(id)
    }

    override suspend fun me(token: String): Reply {
        note("me", token)
        return meReply()
    }

    override suspend fun shares(
        token: String,
        uuid: String,
    ): Reply {
        note("shares $uuid", token)
        holdShares?.await()
        return sharesReply()
    }

    override suspend fun makeShare(
        token: String,
        uuid: String,
        request: ShareRequest,
    ): Reply {
        note("make $uuid", token)
        made += request
        holdMake?.await()
        return makeReply(request)
    }

    override suspend fun changeShare(
        token: String,
        uuid: String,
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ): Reply {
        note("change $id $hideEndsM $gpx", token)
        return changeReply(id)
    }

    override suspend fun withdrawShare(
        token: String,
        uuid: String,
        id: String,
    ): Reply {
        note("withdraw $id", token)
        return withdrawReply(id)
    }

    override suspend fun viewCode(
        token: String,
        uuid: String,
    ): Reply {
        note("view $uuid", token)
        return viewReply()
    }

    override suspend fun activity(
        token: String,
        before: Long?,
    ): Reply {
        note(if (before == null) "activity" else "activity $before", token)
        // What the server had when it was asked, however long the answer takes.
        val reply = activityReply(before)
        holdActivity?.await()
        return reply
    }

    override suspend fun readActivity(
        token: String,
        id: Long,
    ): Reply {
        note("read $id", token)
        val reply = readReply(id)
        holdRead?.await()
        return reply
    }
}
