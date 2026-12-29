package no.turlink.app.social

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import no.turlink.app.sync.Reply
import no.turlink.app.sync.Uploader
import org.json.JSONArray
import org.json.JSONObject

/*
 * Friends and blocks as the app asks for them (`docs/app-api.md`, "Friends and blocks"; the web's `trips/friends.ts`, which this ports).
 *
 * One lookup, one refusal. Asking for a friend and blocking are the same lookup by exact username. Every name that cannot be asked
 * (unknown, one's own, one that blocked this account, one this account blocked, one that accepts no requests) answers the one `422`
 * `api.error.friend_unavailable`, and the screen shows that key's text as it is. Nothing here tells the reasons apart, and nothing here
 * may: a `201` or a `200` is the only thing that says a name exists, and the server limits asking.
 */

enum class FriendshipState { PENDING, ACCEPTED }

enum class Direction { INCOMING, OUTGOING }

/** A friendship as the screen draws it: `INCOMING` is a request this account was asked, `OUTGOING` one it made (or, accepted, who asked first). */
data class Friendship(
    val id: Int,
    val state: FriendshipState,
    val direction: Direction,
    val name: String,
    val username: String,
)

/** An account this one has blocked. */
data class Blocked(
    val id: Int,
    val name: String,
    val username: String,
)

enum class FriendsNoticeKind { REQUEST_SENT, NOW_FRIENDS, ALREADY, DECLINED, CANCELLED, REMOVED, BLOCKED, UNBLOCKED }

/** What was just done, for the status line: which text and about whom, or that it did not go, or the server's own refusal key. */
sealed interface FriendsNotice {
    data class Done(
        val kind: FriendsNoticeKind,
        val name: String,
    ) : FriendsNotice

    data object Failed : FriendsNotice

    /** No clear answer came, and the list was read again: what it shows is how it is, and the person looks there. */
    data object Uncertain : FriendsNotice

    /** A press on a row that the server refused with a text key (the count, the lookup's one answer): said on the status line. */
    data class Refused(
        val key: String,
    ) : FriendsNotice
}

enum class FriendsStatus { LOADING, READY, FAILED }

data class FriendsState(
    val status: FriendsStatus = FriendsStatus.LOADING,
    val friendships: List<Friendship> = emptyList(),
    val blocks: List<Blocked> = emptyList(),
    /** A request is on its way: the buttons wait, so a double press is one request. */
    val working: Boolean = false,
    val notice: FriendsNotice? = null,
    /** The key of the text the last ask was refused with (`api.error.friend_unavailable`, `account.error.*`), or null. */
    val error: String? = null,
) {
    /** Requests that came and wait for an answer: the menu's count. */
    val requestsWaiting: Int get() = friendships.count { it.state == FriendshipState.PENDING && it.direction == Direction.INCOMING }
}

/**
 * What a press ended in, for the screen's focus: [REFUSED] is the add form's own refusal (the field says it, and has the focus);
 * [FAILED] is anything else that did not go through, a row's refusal included (the status line says it); [SIGNED_OUT] is a `401`,
 * which sends the person to sign in; [BUSY] is a press while another is out, which is not sent.
 */
enum class Outcome { DONE, REFUSED, FAILED, SIGNED_OUT, BUSY }

/** Where the focus goes after a press: the add field (its refusal is said there), the status line, or nowhere new. */
enum class FriendsFocus { ADD_FIELD, NOTICE, NONE }

/**
 * The mapping of a press's [Outcome] to the focus: the add form's own refusal is said at the field, which gets the focus back; a press
 * that went through or failed says so on the status line; one that was not sent, or sent the person to sign in, moves nothing.
 */
object FriendsFocusRules {
    fun after(outcome: Outcome): FriendsFocus =
        when (outcome) {
            Outcome.REFUSED -> FriendsFocus.ADD_FIELD
            Outcome.DONE, Outcome.FAILED -> FriendsFocus.NOTICE
            Outcome.BUSY, Outcome.SIGNED_OUT -> FriendsFocus.NONE
        }
}

enum class FriendAction { ACCEPT, DECLINE, CANCEL, REMOVE, BLOCK }

/** The buttons a row has, by what it is: Block is on a request that came and on a friend, never on a request that went (web 7c). */
object FriendActions {
    fun of(friendship: Friendship): List<FriendAction> =
        when {
            friendship.state == FriendshipState.ACCEPTED -> listOf(FriendAction.REMOVE, FriendAction.BLOCK)
            friendship.direction == Direction.INCOMING -> listOf(FriendAction.ACCEPT, FriendAction.DECLINE, FriendAction.BLOCK)
            else -> listOf(FriendAction.CANCEL)
        }
}

/** The friendships and blocks of the server's answers: what cannot be read is left out, and an answer that is not a list is null. */
object SocialJson {
    /** One friendship of `GET friends`, or null for a thing that is not one. */
    fun friendship(raw: Any?): Friendship? {
        val item = raw as? JSONObject ?: return null
        val user = item.opt("user") as? JSONObject ?: return null
        val id = (item.opt("id") as? Number)?.toInt() ?: return null
        val username = (user.opt("username") as? String)?.takeIf { it.isNotEmpty() } ?: return null
        val name = user.opt("name") as? String ?: return null
        val state =
            when (item.opt("state")) {
                "pending" -> FriendshipState.PENDING
                "accepted" -> FriendshipState.ACCEPTED
                else -> return null
            }
        val direction =
            when (item.opt("direction")) {
                "incoming" -> Direction.INCOMING
                "outgoing" -> Direction.OUTGOING
                else -> return null
            }
        return Friendship(id, state, direction, name, username)
    }

    private fun block(raw: Any?): Blocked? {
        val item = raw as? JSONObject ?: return null
        val user = item.opt("user") as? JSONObject ?: return null
        val id = (item.opt("id") as? Number)?.toInt() ?: return null
        val username = (user.opt("username") as? String)?.takeIf { it.isNotEmpty() } ?: return null
        val name = user.opt("name") as? String ?: return null
        return Blocked(id, name, username)
    }

    private fun <T : Any> list(
        body: JSONObject?,
        key: String,
        item: (Any?) -> T?,
    ): List<T>? {
        val array = body?.opt(key) as? JSONArray ?: return null
        return (0 until array.length()).mapNotNull { item(array.opt(it)) }
    }

    /** The friendships of an answer of `GET friends`, or null when it is not one. */
    fun friendships(reply: Reply): List<Friendship>? = if (reply.status == 200) list(reply.body, "friendships", ::friendship) else null

    /** The blocks of an answer of `GET blocks`, or null when it is not one. */
    fun blocks(reply: Reply): List<Blocked>? = if (reply.status == 200) list(reply.body, "blocks", ::block) else null

    /** The made block of an answer of `POST blocks`, or null. */
    fun madeBlock(reply: Reply): Blocked? = if (reply.status == 200 || reply.status == 201) block(reply.body?.opt("block")) else null

    /** The accepted friends of an answer of `GET friends`, for the share sheet's picker: null when the answer is not one. */
    fun accepted(reply: Reply): List<Friendship>? = friendships(reply)?.filter { it.state == FriendshipState.ACCEPTED }

    /** The first text key of a refusal on `username`, else the answer's `message`. */
    fun refusalKey(reply: Reply): String? {
        val body = reply.body
        val first = ((body?.opt("errors") as? JSONObject)?.opt("username") as? JSONArray)?.opt(0) as? String
        return first ?: (body?.opt("message") as? String)
    }
}

/**
 * The friends screen's state and the rules of its presses. The requests are handed in ([SocialApi]) so that a test drives every outcome
 * with a fake; nothing here knows the screen. One press is out at a time: a second one is [Outcome.BUSY] and is not sent.
 */
class FriendsModel(
    private val api: SocialApi,
    private val token: suspend () -> String?,
    /**
     * Called after the person's own press ended a friendship that had been accepted (Remove, or Block of a friend) and the server
     * said so: what the device kept of friends' trips must not outlive it (D31, D35). Not for a declined or cancelled request.
     */
    private val onFriendGone: suspend () -> Unit = {},
    /** Called when a request made with `token` was answered `401`, for the app to deal with as it does every `401`. */
    private val onRefused: suspend (token: String, accountDeleted: Boolean) -> Unit = { _, _ -> },
) {
    private val mutable = MutableStateFlow(FriendsState())
    val state: StateFlow<FriendsState> = mutable.asStateFlow()

    /** Reads the friendships and the blocks. Either one failing is a failure with a retry: half a screen would hide a block. */
    suspend fun load() {
        mutable.update { it.copy(status = FriendsStatus.LOADING) }
        val login = token()
        if (login == null) {
            mutable.update { it.copy(status = FriendsStatus.FAILED) }
            return
        }
        val friendsReply = api.friends(login)
        val blocksReply = api.blocks(login)
        listOf(friendsReply, blocksReply).firstOrNull { it.status == 401 }?.let { refused(login, it) }
        val friendships = SocialJson.friendships(friendsReply)
        val blocks = SocialJson.blocks(blocksReply)
        mutable.update {
            if (friendships == null || blocks == null) {
                it.copy(status = FriendsStatus.FAILED)
            } else {
                it.copy(status = FriendsStatus.READY, friendships = friendships, blocks = blocks)
            }
        }
    }

    suspend fun ask(username: String): Outcome {
        val name = username.trim()
        if (mutable.value.working) return Outcome.BUSY
        if (name.isEmpty()) {
            mutable.update { it.copy(notice = null, error = "account.error.username_required") }
            return Outcome.REFUSED
        }
        return run { login ->
            val reply = api.ask(login, name)
            val friendship = if (reply.status == 200 || reply.status == 201) SocialJson.friendship(reply.body?.opt("friendship")) else null
            if (friendship == null) return@run failure(login, reply, field = true)
            // Asking someone who had asked this account makes them friends at once (`201`, accepted); one that was there already is a `200`.
            val kind =
                when {
                    friendship.state != FriendshipState.ACCEPTED -> FriendsNoticeKind.REQUEST_SENT
                    reply.status == 201 -> FriendsNoticeKind.NOW_FRIENDS
                    else -> FriendsNoticeKind.ALREADY
                }
            mutable.update {
                it.copy(
                    friendships = listOf(friendship) + it.friendships.filter { one -> one.id != friendship.id },
                    notice = FriendsNotice.Done(kind, friendship.name),
                )
            }
            Outcome.DONE
        }
    }

    suspend fun accept(friendship: Friendship): Outcome =
        run { login ->
            val reply = api.accept(login, friendship.id)
            val accepted = if (reply.status == 200) SocialJson.friendship(reply.body?.opt("friendship")) else null
            if (accepted == null) return@run notAccepted(login, friendship, reply)
            mutable.update {
                it.copy(
                    friendships = it.friendships.map { one -> if (one.id == accepted.id) accepted else one },
                    notice = FriendsNotice.Done(FriendsNoticeKind.NOW_FRIENDS, accepted.name),
                )
            }
            Outcome.DONE
        }

    /**
     * An Accept that was not answered with the friendship. A lost answer may hide one that was made, and so may the `404` of a request
     * that waits no more: the list is read again, without a word and before the next press, and shows which of the two it is.
     */
    private suspend fun notAccepted(
        login: String,
        friendship: Friendship,
        reply: Reply,
    ): Outcome {
        val gone = reply.status == 404
        if (!gone && reply.status != 0 && reply.status < 500 && reply.status !in 200..299) return failure(login, reply)
        val list = if (token() == login) api.friends(login) else null
        if (list?.status == 401) return failure(login, list)
        val now = list?.let(SocialJson::friendships)
        mutable.update {
            it.copy(
                // Without a list the request that is gone is at least not offered again.
                friendships = now ?: it.friendships.filter { one -> !gone || one.id != friendship.id },
                notice = if (now == null) FriendsNotice.Failed else FriendsNotice.Uncertain,
            )
        }
        return Outcome.FAILED
    }

    /** Declines, cancels or removes: the one verb, named by what the friendship is. */
    suspend fun end(friendship: Friendship): Outcome =
        run { login ->
            val reply = api.endFriendship(login, friendship.id)
            // A `404` is a friendship that is gone already, which is what was asked for.
            if (reply.status != 204 && reply.status != 404) return@run failure(login, reply)
            val kind =
                when {
                    friendship.state == FriendshipState.ACCEPTED -> FriendsNoticeKind.REMOVED
                    friendship.direction == Direction.INCOMING -> FriendsNoticeKind.DECLINED
                    else -> FriendsNoticeKind.CANCELLED
                }
            mutable.update {
                it.copy(
                    friendships = it.friendships.filter { one -> one.id != friendship.id },
                    notice = FriendsNotice.Done(kind, friendship.name),
                )
            }
            if (friendship.state == FriendshipState.ACCEPTED) forgetFriendsData()
            Outcome.DONE
        }

    /** Blocks the account of a row (a friend or a request): the username is the row's, so the lookup is the same one. */
    suspend fun block(friendship: Friendship): Outcome =
        run { login ->
            val reply = api.block(login, friendship.username)
            val made = SocialJson.madeBlock(reply) ?: return@run failure(login, reply)
            // The block ended the friendship and the requests between the two, both ways: they are not here any more.
            mutable.update {
                it.copy(
                    friendships = it.friendships.filter { one -> one.username != made.username },
                    blocks = listOf(made) + it.blocks.filter { one -> one.id != made.id },
                    notice = FriendsNotice.Done(FriendsNoticeKind.BLOCKED, made.name),
                )
            }
            if (friendship.state == FriendshipState.ACCEPTED) forgetFriendsData()
            Outcome.DONE
        }

    /**
     * What the device kept of friends' trips goes with the friendship (D31, D35). A failure of it never turns a press that the server
     * did into a failure: the friendship is ended either way, and the copies are dropped at the next read the server refuses.
     */
    private suspend fun forgetFriendsData() {
        try {
            onFriendGone()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Said in D35: a copy that outlives the friendship until the server says 404 on it.
        }
    }

    suspend fun unblock(block: Blocked): Outcome =
        run { login ->
            val reply = api.unblock(login, block.id)
            if (reply.status != 204 && reply.status != 404) return@run failure(login, reply)
            mutable.update {
                it.copy(
                    blocks = it.blocks.filter { one -> one.id != block.id },
                    notice = FriendsNotice.Done(FriendsNoticeKind.UNBLOCKED, block.name),
                )
            }
            Outcome.DONE
        }

    /** Runs one request: the buttons wait meanwhile, and nothing from a request still on its way is begun twice. */
    private suspend fun run(request: suspend (String) -> Outcome): Outcome {
        if (mutable.value.working) return Outcome.BUSY
        val login = token() ?: return Outcome.SIGNED_OUT
        mutable.update { it.copy(working = true, notice = null, error = null) }
        return try {
            request(login)
        } finally {
            mutable.update { it.copy(working = false) }
        }
    }

    private suspend fun refused(
        token: String,
        reply: Reply,
    ) = onRefused(token, reply.message == Uploader.ACCOUNT_DELETED)

    /**
     * What a refusal or a failure means for the state, and the outcome for the screen. Only the server's own refusals carry a text key the
     * screen can show: the lookup's one answer, the username's shape and the hourly count. Anything else is a failure in the screen's own
     * words. **The field's error is the add form's alone** ([field]): a refusal of a press on a row is said on the status line, so the
     * field is not marked invalid for something it did not do.
     */
    private suspend fun failure(
        token: String,
        reply: Reply,
        field: Boolean = false,
    ): Outcome {
        if (reply.status == 401) {
            refused(token, reply)
            return Outcome.SIGNED_OUT
        }
        val key = if (reply.status == 422 || reply.status == 429) SocialJson.refusalKey(reply) else null
        if (key != null && field) {
            mutable.update { it.copy(error = key) }
            return Outcome.REFUSED
        }
        mutable.update { it.copy(notice = if (key != null) FriendsNotice.Refused(key) else FriendsNotice.Failed) }
        return Outcome.FAILED
    }
}
