package no.turlink.app.ui.social

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import no.turlink.app.links.SiteLink
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.social.FriendsModel
import no.turlink.app.social.SharesModel
import no.turlink.app.social.SocialApi
import no.turlink.app.social.ViewCodeKeeper
import no.turlink.app.trips.SharedLoad
import no.turlink.app.trips.SharedTripLoader

/**
 * Holds the friends screen's and the share sheets' models for the activity, so that a rotation does not lose what was typed or read.
 * The models are plain classes with the requests handed in ([FriendsModel], [SharesModel]); this only wires them to the process's
 * graph and to the signed-in token. A share sheet's model is forgotten when its screen is left ([forget]), so the next one starts clean.
 */
class SocialViewModel(
    private val app: Application,
) : AndroidViewModel(app) {
    private val graph: RecordingGraph get() = RecordingGraph.get(app)

    private suspend fun token(): String? = graph.login.current()?.token

    /** The requests of the account, from the graph the process holds now (it is made again after "Remove everything"). */
    val api: SocialApi get() = graph.social

    /**
     * What the map does when the person ends a friendship themself: the map's model forgets what it kept of friends' trips (D35). Set by
     * the app's root, which holds both models; read when a press goes through, so a model made before it was set still uses it.
     */
    var onFriendGone: suspend () -> Unit = {}

    private fun newFriends() = FriendsModel(DelegatingApi { graph.social }, ::token, { onFriendGone() }, ::refused)

    /** A `401` to [token] goes to the login's one writer (D14, D15), unless another login has taken its place meanwhile. */
    private suspend fun refused(
        token: String,
        accountDeleted: Boolean,
    ) = graph.tokenRefused(token, accountDeleted)

    /** The friends and blocks screen. */
    var friends: FriendsModel = newFriends()
        private set

    /** The screen is opened: it starts clean, so that nothing of another account's friends, notices or errors is on it. */
    fun freshFriends() {
        friends = newFriends()
    }

    private val sheets = HashMap<Pair<Owner, String>, SharesModel>()

    /** Reuse a sheet only for this recording and owner. A late press cannot borrow another account's token. */
    fun shares(target: ShareTarget): SharesModel =
        sheets.getOrPut(target.owner to target.uuid) {
            SharesModel(
                DelegatingApi { graph.social },
                {
                    graph.login
                        .current()
                        ?.takeIf { it.owner == target.owner }
                        ?.token
                },
                target.uuid,
                ::refused,
            ) { token, id -> graph.api.summary(token, id) }
        }

    /** The sheet was left: its model and what it held are dropped. */
    fun forget(target: ShareTarget) {
        sheets.remove(target.owner to target.uuid)?.reset()
    }

    /** Share was left by any way (Back, Friends, a link or loss of the owning session). */
    fun leaveShare() {
        shareTarget?.let(::forget)
        shareTarget = null
    }

    /** A refused or deleted login must retire both the links and the private walking totals. */
    fun retainShareFor(owner: Owner?) {
        val target = shareTarget ?: return
        if (target.forOwner(owner) == null) leaveShare()
    }

    /** A link of the site opened the app: whatever Share held is dropped, and the shared trip is read anew. */
    fun openLink(code: String) {
        leaveShare()
        read = null
        sharedCode = code
    }

    private var read: Pair<String, SharedLoad>? = null

    /**
     * The shared trip's page was left by any way (Back, "Walk the same trip", another link): its code and the trip read for it go
     * with it. A code is held only while a screen needs it.
     */
    fun leaveShared() {
        sharedCode = null
        read = null
    }

    /** A link of the site opened the app, over whatever screen was in front: what that screen held is dropped, as Back drops it. */
    fun takeSiteLink(link: SiteLink) {
        closeFlyover()
        when (link) {
            is SiteLink.Trip -> openLink(link.code)
            is SiteLink.View -> {
                leaveShare()
                leaveShared()
            }
        }
    }

    /** The shared trip read for [code], if it was: a rotation shows it again without asking the server again. */
    fun sharedRead(code: String): SharedLoad? = read?.takeIf { it.first == code }?.second

    /**
     * Keeps what was read for [code]; a failure is not kept, so that Retry reads again. Nor is an answer for a page that has been
     * left meanwhile: it can come before the screen has stopped its read, and would take the code up again.
     */
    fun keepSharedRead(
        code: String,
        load: SharedLoad,
    ) {
        if (code != sharedCode) return
        read = if (load == SharedLoad.Failed) null else code to load
    }

    private val viewCodes = ViewCodeKeeper(System::currentTimeMillis) { uuid -> mintViewCode(uuid) }

    /**
     * A ten-minute code for the flyover of an own trip, or null when none could be made. Kept **in memory** for a rotation (not in saved
     * state: it is a secret) until the flyover is closed; [fresh] (Retry) asks for a new one.
     */
    suspend fun viewCode(
        uuid: String,
        fresh: Boolean = false,
    ): String? = viewCodes.get(uuid, fresh)

    /** The flyover was closed: its code and its target are dropped. */
    fun closeFlyover() {
        flyover = null
        viewCodes.clear()
    }

    /**
     * What the open screen is about. Held here and not in the screen's saved state: a share code is a secret that opens a trip, and
     * saved state can outlive the process. A process that died has none of it, and the screen then goes back to the map.
     */
    var shareTarget: ShareTarget? = null

    /** The code of the link whose trip is shown (never saved, never logged). */
    var sharedCode: String? = null

    /** The trip the flyover shows. */
    var flyover: FlyoverTarget? = null

    /** The owner travels with the target even in a slide kept after Back. */
    data class ShareTarget(
        val uuid: String,
        val title: String,
        val owner: Owner,
    ) {
        /** The same gate for the current sheet and a departing slide, before any cleanup effect runs. */
        fun forOwner(current: Owner?): ShareTarget? = takeIf { current == owner && owner != Owners.GUEST }
    }

    /** The reader of a link's trip, with no account (`GET /api/shared/{code}`). */
    fun sharedTrips(): SharedTripLoader = SharedTripLoader(graph.browse)

    private suspend fun mintViewCode(uuid: String): String? {
        val login = token() ?: return null
        val reply = graph.heard(login, graph.social.viewCode(login, uuid))
        return if (reply.status == 200 || reply.status == 201) reply.body?.opt("code") as? String else null
    }
}

/** A [SocialApi] that asks the graph's current one on every call, so a model kept by the view model never holds a dead graph's. */
private class DelegatingApi(
    private val current: () -> SocialApi,
) : SocialApi {
    override suspend fun friends(token: String) = current().friends(token)

    override suspend fun ask(
        token: String,
        username: String,
    ) = current().ask(token, username)

    override suspend fun accept(
        token: String,
        id: Int,
    ) = current().accept(token, id)

    override suspend fun endFriendship(
        token: String,
        id: Int,
    ) = current().endFriendship(token, id)

    override suspend fun blocks(token: String) = current().blocks(token)

    override suspend fun block(
        token: String,
        username: String,
    ) = current().block(token, username)

    override suspend fun unblock(
        token: String,
        id: Int,
    ) = current().unblock(token, id)

    override suspend fun me(token: String) = current().me(token)

    override suspend fun shares(
        token: String,
        uuid: String,
    ) = current().shares(token, uuid)

    override suspend fun makeShare(
        token: String,
        uuid: String,
        request: no.turlink.app.social.ShareRequest,
    ) = current().makeShare(token, uuid, request)

    override suspend fun changeShare(
        token: String,
        uuid: String,
        id: String,
        hideEndsM: Int,
        gpx: Boolean,
    ) = current().changeShare(token, uuid, id, hideEndsM, gpx)

    override suspend fun withdrawShare(
        token: String,
        uuid: String,
        id: String,
    ) = current().withdrawShare(token, uuid, id)

    override suspend fun viewCode(
        token: String,
        uuid: String,
    ) = current().viewCode(token, uuid)

    override suspend fun activity(
        token: String,
        before: Long?,
    ) = current().activity(token, before)

    override suspend fun readActivity(
        token: String,
        id: Long,
    ) = current().readActivity(token, id)
}
