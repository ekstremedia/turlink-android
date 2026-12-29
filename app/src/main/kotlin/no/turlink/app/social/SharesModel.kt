package no.turlink.app.social

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import no.turlink.app.stats.Values
import no.turlink.app.sync.Reply
import no.turlink.app.sync.Uploader
import no.turlink.app.trips.ownerStats
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/*
 * The share sheet's state: the shares of one trip as the server lists them, a link made with what the form says, shares made with
 * friends, changed and withdrawn (`docs/app-api.md`, "Sharing"; the web's `trips/shares.ts`, which this ports).
 *
 * A link works for anyone with the address and no account, hides the first and last `hide_ends_m` metres of the trip (the server cuts
 * them, the app never sees them), may allow the GPX, and may end on its own. Withdrawing one kills it at once (the server asks the share
 * table on every read). A share with friends has the same two settings and no end: it is made for chosen friends (`friend`, one share
 * each, which sharing again replaces) or for every friend, now and later (`all_friends`, one per trip). The friends to choose from are the
 * accepted friendships of `GET friends`; one that has since ended is the server's `422` `api.error.not_friends`, which the sheet says in
 * its own words.
 */

enum class ShareKind { LINK, FRIEND, ALL_FRIENDS }

/** A friend a share is addressed to, with the **friendship's** number. */
data class ShareFriend(
    val id: Int,
    val name: String,
    val username: String,
)

/** A share as `docs/app-api.md` lists it ("A share"). A link has [code] and [url]; a share that never expires has no [expiresAt]. */
data class Share(
    val id: String,
    val kind: ShareKind,
    val code: String?,
    val url: String?,
    val hideEndsM: Int,
    val gpx: Boolean,
    val createdAt: String,
    val expiresAt: String?,
    val friend: ShareFriend?,
)

/** What the form starts from: the account's settings. [days] is null for "never". */
data class ShareDefaults(
    val hideEndsM: Int,
    val gpx: Boolean,
    val days: Int?,
)

/** What the person chose for friends: every friend now and later, or the friendships in [friends]. */
data class FriendsForm(
    val every: Boolean,
    val friends: List<Int>,
    val hideEndsM: Int,
    val gpx: Boolean,
)

/** What the sheet tells the person after something was done: the text is the sheet's. The friend part has words of its own. */
enum class ShareNotice {
    MADE,
    WITHDRAWN,
    FAILED,
    TOO_MANY,
    RUNNING,
    FRIENDS_MADE,
    CHANGED,
    NOT_FRIENDS,
    FRIEND_WITHDRAWN,
    FRIEND_NOT_MADE,
    FRIEND_NOT_CHANGED,
    FRIEND_NOT_WITHDRAWN,

    /** A link that could not be withdrawn (not "could not be made"). */
    NOT_WITHDRAWN,

    /** The answer was lost, or was none: the server may have done it all the same, and the lists say what there is now. */
    UNCERTAIN,
}

/** Whom a share with friends is for, by its **kind**: a share whose friend could not be read is neither named nor "all friends". */
sealed interface ShareWhom {
    data object Everyone : ShareWhom

    data object Unnamed : ShareWhom

    data class Named(
        val friend: ShareFriend,
    ) : ShareWhom
}

/** Whom this share is for, by its kind: only an `all_friends` share is "all friends"; a `friend` share whose friend is unreadable is [ShareWhom.Unnamed]. */
fun Share.whom(): ShareWhom =
    when {
        kind == ShareKind.ALL_FRIENDS -> ShareWhom.Everyone
        friend != null -> ShareWhom.Named(friend)
        else -> ShareWhom.Unnamed
    }

/** Where the focus goes when what had it is gone or disabled: it must never drop to nothing. */
sealed interface ShareFocus {
    data object LinksTitle : ShareFocus

    data object FriendsTitle : ShareFocus

    data object FriendsMake : ShareFocus

    data object LinkMake : ShareFocus

    data class Change(
        val id: String,
    ) : ShareFocus

    data class EditSave(
        val id: String,
    ) : ShareFocus

    /** A withdrawal that failed: the share is still there, and its button has the focus back. */
    data class Withdraw(
        val id: String,
    ) : ShareFocus

    /** The lists could not be read after a lost answer: every button but "Try again" is gone. */
    data object Retry : ShareFocus
}

enum class SharesStatus { IDLE, LOADING, READY, FAILED }

data class SharesState(
    val status: SharesStatus = SharesStatus.IDLE,
    /** The links, newest first. */
    val links: List<Share> = emptyList(),
    /** The shares with friends, newest first. */
    val friends: List<Share> = emptyList(),
    /** The accepted friends to choose from; null when they could not be read (the form is then not offered). */
    val candidates: List<Friendship>? = null,
    val defaults: ShareDefaults = SharesModel.CONTRACT_DEFAULTS,
    /** A share is being made, changed or withdrawn: the buttons wait. */
    val working: Boolean = false,
    val notice: ShareNotice? = null,
    /** The link made last, for the address, Share and Copy. */
    val made: Share? = null,
    val focus: ShareFocus? = null,
    /** Private walking totals for the owner's sheet only, never included in a share request. */
    val walk: Values? = null,
)

/**
 * The share sheet of one trip. The requests are handed in ([SocialApi]) so that a test drives each outcome with a fake. One request is
 * out at a time, and an answer that arrives after [reset] (the sheet was closed) writes nothing to the sheet; a `401` is still passed
 * on to [onRefused], for the login is refused whether or not the sheet is open.
 *
 * After an answer that was lost nobody knows whether the server did what was asked. The shares are then read again before the buttons
 * are free, as on the web: a link that was made is in the list, and a second press does not make another beside it.
 */
class SharesModel(
    private val api: SocialApi,
    private val token: suspend () -> String?,
    private val uuid: String,
    private val onRefused: suspend (token: String, accountDeleted: Boolean) -> Unit = { _, _ -> },
    private val summary: (suspend (token: String, uuid: String) -> Reply)? = null,
) {
    private val mutable = MutableStateFlow(SharesState())
    val state: StateFlow<SharesState> = mutable.asStateFlow()

    /** Moves on with [reset]: an answer that arrives after it is about a sheet that was closed. */
    private var epoch = 0

    /** Independent of the sharing requests, so a slow or absent summary never holds up making a link. */
    suspend fun loadWalk() {
        val read = summary ?: return
        if (mutable.value.walk != null) return
        val mine = epoch
        val login = token() ?: return
        val totals = heard(login, read(login, uuid)).ownerStats(uuid)?.totals ?: return
        if (token() == login && mine == epoch) mutable.update { it.copy(walk = totals) }
    }

    suspend fun load() {
        val mine = epoch
        val login = token()
        if (login == null) {
            mutable.update { it.copy(status = SharesStatus.FAILED) }
            return
        }
        mutable.update { it.copy(status = SharesStatus.LOADING, notice = null) }
        val (list, account, friends) =
            coroutineScope {
                val shares = async { api.shares(login, uuid) }
                val me = async { api.me(login) }
                val friendships = async { api.friends(login) }
                Triple(shares.await(), me.await(), friendships.await())
            }
        // Said once: the three were asked with the same token.
        listOf(list, account, friends).firstOrNull { it.status == HttpURLConnection.HTTP_UNAUTHORIZED }?.let { heard(login, it) }
        if (mine != epoch) return
        val shares = listed(list)
        if (shares == null) {
            mutable.update { it.copy(status = SharesStatus.FAILED) }
            return
        }
        mutable.update {
            it.with(shares).copy(status = SharesStatus.READY, defaults = defaultsOf(account), candidates = SocialJson.accepted(friends))
        }
    }

    /** The lists as [shares] has them. The link made last is offered only while it is there. */
    private fun SharesState.with(shares: List<Share>): SharesState =
        copy(
            links = shares.filter { it.kind == ShareKind.LINK },
            friends = shares.filter { it.kind != ShareKind.LINK },
            made = made?.takeIf { link -> shares.any { it.id == link.id } },
        )

    /** Makes a link; the link, or null when none was made (the notice says why, and a second call while one is on its way asks nothing). */
    suspend fun make(form: ShareDefaults): Share? =
        work(null) { login, mine ->
            val reply = heard(login, api.makeShare(login, uuid, ShareRequest.Link(form.hideEndsM, form.gpx, form.days)))
            if (mine != epoch) return@work null
            val made = if (reply.status == 201) parse(reply).firstOrNull { it.kind == ShareKind.LINK } else null
            if (made == null) {
                notDone(login, mine, reply, ShareNotice.FAILED) { ShareFocus.LinkMake }
                return@work null
            }
            // "Make link" is another button from now on, a framed one: whoever pressed it with a key or a switch goes on from there.
            mutable.update {
                it.copy(links = listOf(made) + it.links, notice = ShareNotice.MADE, made = made, focus = ShareFocus.LinkMake)
            }
            made
        }

    /** Shares with chosen friends or with every friend: whether it was made (the notice says why not). Sharing again replaces a share. */
    suspend fun makeForFriends(form: FriendsForm): Boolean =
        work(false) { login, mine ->
            val request =
                if (form.every) {
                    ShareRequest.AllFriends(form.hideEndsM, form.gpx)
                } else {
                    ShareRequest.Friends(form.friends, form.hideEndsM, form.gpx)
                }
            val reply = heard(login, api.makeShare(login, uuid, request))
            if (mine != epoch) return@work false
            val made = if (reply.status == 201) parse(reply).filter { it.kind != ShareKind.LINK } else emptyList()
            if (made.isEmpty()) {
                notDone(login, mine, reply, ShareNotice.FRIEND_NOT_MADE) { ShareFocus.FriendsMake }
                return@work false
            }
            mutable.update {
                // A share that was there is replaced where it stands (the same id); the new ones come first.
                val byId = made.associateBy { share -> share.id }
                val known = it.friends.map { share -> share.id }.toSet()
                it.copy(
                    friends = made.filter { share -> share.id !in known } + it.friends.map { share -> byId[share.id] ?: share },
                    notice = ShareNotice.FRIENDS_MADE,
                    focus = ShareFocus.FriendsTitle,
                )
            }
            true
        }

    /** Changes a share's hidden ends and GPX: whether it was changed. A share keeps its id (and a link its code). */
    suspend fun change(
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ): Boolean =
        work(false) { login, mine ->
            val reply = heard(login, api.changeShare(login, uuid, id, hideEndsM, gpx))
            if (mine != epoch) return@work false
            val changed = if (reply.status == 200) parseOne(reply.body?.opt("share")) else null
            if (changed == null) {
                notDone(login, mine, reply, ShareNotice.FRIEND_NOT_CHANGED) {
                    if (it.has(id)) ShareFocus.EditSave(id) else ShareFocus.FriendsTitle
                }
                return@work false
            }
            mutable.update {
                it.copy(
                    friends = it.friends.map { share -> if (share.id == changed.id) changed else share },
                    links = it.links.map { share -> if (share.id == changed.id) changed else share },
                    notice = ShareNotice.CHANGED,
                    focus = ShareFocus.Change(changed.id),
                )
            }
            true
        }

    /** Withdraws a link or a share with friends. A share that is not in the lists is none of this sheet's: nothing is asked. */
    suspend fun withdraw(id: String) {
        if (!mutable.value.has(id)) return
        work(Unit) { login, mine ->
            // Which words: a link's or a friend share's, by what the share is (before the lists change).
            val ofFriends = mutable.value.friends.any { it.id == id }
            // The button that had the focus is gone with its row: the focus goes to the list's heading.
            val heading = if (ofFriends) ShareFocus.FriendsTitle else ShareFocus.LinksTitle
            val reply = heard(login, api.withdrawShare(login, uuid, id))
            if (mine != epoch) return@work
            // A `404` is a share that is already gone, which is what was asked for.
            if (reply.status == 204 || reply.status == 404) {
                mutable.update {
                    it.copy(
                        links = it.links.filter { share -> share.id != id },
                        friends = it.friends.filter { share -> share.id != id },
                        // The link that was just made may be the one withdrawn: it is not offered to be sent any more.
                        made = it.made?.takeIf { share -> share.id != id },
                        notice = if (ofFriends) ShareNotice.FRIEND_WITHDRAWN else ShareNotice.WITHDRAWN,
                        focus = heading,
                    )
                }
            } else {
                notDone(login, mine, reply, if (ofFriends) ShareNotice.FRIEND_NOT_WITHDRAWN else ShareNotice.NOT_WITHDRAWN) {
                    // The button of a share that is still there has the focus back (one that waits may have lost it).
                    if (it.has(id)) ShareFocus.Withdraw(id) else heading
                }
            }
        }
    }

    private fun SharesState.has(id: String): Boolean = links.any { it.id == id } || friends.any { it.id == id }

    /**
     * Says what became of a request that did not end as it should: [refused] by the server, or without a clear answer, which may have been
     * done all the same. The shares are then read again without a word, and where that fails too the sheet offers only to try the reading
     * again: a press on a list that may be wrong could make a second link. [focus] is told what the lists are now.
     */
    private suspend fun notDone(
        login: String,
        mine: Int,
        reply: Reply,
        failed: ShareNotice,
        focus: (SharesState) -> ShareFocus,
    ) {
        val unclear = reply.status == 0 || reply.status >= 500 || reply.status in 200..299
        if (!unclear) {
            mutable.update { it.copy(notice = refused(reply, failed), focus = focus(it)) }
            return
        }
        val shares = sharesNow(login)
        if (mine != epoch) return
        mutable.update {
            if (shares == null) {
                it.copy(status = SharesStatus.FAILED, notice = ShareNotice.UNCERTAIN, focus = ShareFocus.Retry)
            } else {
                val now = it.with(shares)
                now.copy(notice = ShareNotice.UNCERTAIN, focus = focus(now))
            }
        }
    }

    /** The trip's shares as the server has them now, or null when they cannot be read or [login] is not this sheet's any more. */
    private suspend fun sharesNow(login: String): List<Share>? {
        if (token() != login) return null
        return listed(heard(login, api.shares(login, uuid)))
    }

    /** The shares of an answer to `GET shares`, or null when it is none: one that cannot be read is not a trip without a link. */
    private fun listed(reply: Reply): List<Share>? =
        if (reply.status == 200 && reply.body?.opt("shares") is JSONArray) parse(reply) else null

    /** [reply] to a request made with [login]: a `401` in it goes to [onRefused]. */
    private suspend fun heard(
        login: String,
        reply: Reply,
    ): Reply {
        if (reply.status == HttpURLConnection.HTTP_UNAUTHORIZED) onRefused(login, reply.message == Uploader.ACCOUNT_DELETED)
        return reply
    }

    /** The screen moved the focus where [SharesState.focus] said: it is not asked for again. */
    fun focusHandled() {
        mutable.update { it.copy(focus = null) }
    }

    /** Forgets everything, for a sheet that is opened again. */
    fun reset() {
        epoch++
        mutable.value = SharesState()
    }

    /** Runs one request that changes the shares: the buttons wait, and an answer for a sheet that was closed is dropped. */
    private suspend fun <T> work(
        idle: T,
        run: suspend (String, Int) -> T,
    ): T {
        if (mutable.value.working) return idle
        val login = token() ?: return idle
        val mine = epoch
        mutable.update { it.copy(working = true, notice = null, focus = null) }
        return try {
            run(login, mine)
        } finally {
            if (mine == epoch) mutable.update { it.copy(working = false) }
        }
    }

    /**
     * What a refused or failed request says: a trip still being recorded, a friend who is none any more, the count, or else [failed]
     * (the words of the thing that was being done: a link, or a share with friends).
     */
    private fun refused(
        reply: Reply,
        failed: ShareNotice,
    ): ShareNotice {
        val message = reply.body?.opt("message") as? String
        val errors = reply.body?.opt("errors") as? JSONObject
        if (reply.status == 422 && message == "api.error.trip_running") return ShareNotice.RUNNING
        // `friends.0` and the like: a friendship that is not an accepted one (ended since the sheet was opened).
        if (reply.status == 422 && errors != null && errors.keys().asSequence().any { hasKey(errors.opt(it), "api.error.not_friends") }) {
            return ShareNotice.NOT_FRIENDS
        }
        return if (reply.status == 429) ShareNotice.TOO_MANY else failed
    }

    private fun hasKey(
        keys: Any?,
        key: String,
    ): Boolean = keys is JSONArray && (0 until keys.length()).any { keys.opt(it) == key }

    private fun defaultsOf(reply: Reply): ShareDefaults {
        val settings = if (reply.status == 200) reply.body?.opt("settings") as? JSONObject else null
        if (settings == null) return CONTRACT_DEFAULTS
        return ShareDefaults(
            hideEndsM = (settings.opt("share_hide_ends_m") as? Number)?.toInt() ?: CONTRACT_DEFAULTS.hideEndsM,
            gpx = settings.opt("share_gpx") as? Boolean ?: CONTRACT_DEFAULTS.gpx,
            // Absent in an answer is "never" (`docs/app-api.md`, "The user, settings and badges").
            days = (settings.opt("share_link_days") as? Number)?.toInt(),
        )
    }

    companion object {
        /** The contract's own defaults, for an account whose settings cannot be read. */
        val CONTRACT_DEFAULTS = ShareDefaults(hideEndsM = 200, gpx = false, days = 30)

        /** The shares of a list or a make, as the sheet uses them: one that cannot be used (no id, no address for a link) is left out. */
        fun parse(reply: Reply): List<Share> {
            val list = reply.body?.opt("shares") as? JSONArray ?: return emptyList()
            return (0 until list.length()).mapNotNull { parseOne(list.opt(it)) }
        }

        private fun parseOne(raw: Any?): Share? {
            val item = raw as? JSONObject ?: return null
            val id = (item.opt("id") as? String)?.takeIf { it.isNotEmpty() } ?: return null
            val hide = (item.opt("hide_ends_m") as? Number)?.toInt() ?: return null
            val gpx = item.opt("gpx") as? Boolean ?: return null
            val kind =
                when (item.opt("kind")) {
                    "link" -> ShareKind.LINK
                    "friend" -> ShareKind.FRIEND
                    "all_friends" -> ShareKind.ALL_FRIENDS
                    else -> return null
                }
            val code = (item.opt("code") as? String)?.takeIf { it.isNotEmpty() }
            val url = (item.opt("url") as? String)?.takeIf { it.isNotEmpty() }
            if (kind == ShareKind.LINK && (code == null || url == null)) return null
            val friend =
                (item.opt("friend") as? JSONObject)?.let {
                    val friendId = (it.opt("id") as? Number)?.toInt()
                    val name = (it.opt("name") as? String)?.takeIf { text -> text.isNotEmpty() }
                    val username = (it.opt("username") as? String)?.takeIf { text -> text.isNotEmpty() }
                    if (friendId != null && name != null && username != null) ShareFriend(friendId, name, username) else null
                }
            return Share(
                id = id,
                kind = kind,
                code = if (kind == ShareKind.LINK) code else null,
                url = if (kind == ShareKind.LINK) url else null,
                hideEndsM = hide,
                gpx = gpx,
                createdAt = (item.opt("created_at") as? String).orEmpty(),
                expiresAt = (item.opt("expires_at") as? String)?.takeIf { it.isNotEmpty() },
                friend = if (kind == ShareKind.FRIEND) friend else null,
            )
        }
    }
}
