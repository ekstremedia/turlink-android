package no.turlink.app.favourites

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.routes.RouteNotice
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RouteSummary
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Boxes
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Why a press or a read did not go through. */
enum class FavouriteTrouble {
    /** The list has its 500. */
    FULL,
    FAILED,

    /** The catalogue is closed or cannot be read, which says nothing of what is gone. */
    UNAVAILABLE,

    /** A walk is recorded, so nothing was asked and nothing is known to be unreadable. */
    HELD,

    /** "Remove everything" has run since the move was asked for: nothing of it is to be written, and there is nobody to tell. */
    WIPED,

    /** The login that asked was refused, and that has been passed on ([FavouritesDeps.refused]): the press has nothing to add. */
    REFUSED,
}

/** What [Favourites] reads of the app. */
interface FavouritesDeps {
    val api: FavouritesApi
    val store: GuestFavouritesStore

    /** The stored login, or null. */
    suspend fun login(): Login?

    /** Whether a walk is recorded, paused or waiting to be taken up again; null when that cannot be told. */
    suspend fun recording(): Boolean?

    /** A request with [owner]'s token was answered `401`. */
    fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    )

    /** The time of day in milliseconds. */
    fun now(): Long
}

/** A press of the star that has not been answered: what it was for. Told apart by identity. */
class Press(
    val on: Boolean,
)

/** An account's list, held in memory alone and with whose it is. */
data class AccountFavourites(
    val owner: Owner,
    val list: List<Favourite>,
    val notice: RouteNotice?,
)

/** What the screens read of the favourites. */
data class FavouritesState(
    /** Whose the app is; null while that is not known. */
    val owner: Owner? = null,
    /** The phone's own, once read. */
    val guest: List<Favourite>? = null,
    val account: AccountFavourites? = null,
    /** Why the account's list could not be read the last time. */
    val unread: FavouriteTrouble? = null,
    /** The latest press of each kept id that has not been answered. */
    val pressed: Map<String, Press> = emptyMap(),
) {
    /** The favourites of whoever the app is of now, the newest first; null while they are not known. */
    val list: List<Favourite>?
        get() =
            when (owner) {
                null -> null
                Owners.GUEST -> guest
                else -> account?.takeIf { it.owner == owner }?.list
            }

    private val ids: Set<String> by lazy { list.orEmpty().flatMap { listOfNotNull(it.id, it.result?.id) }.toSet() }

    /** Whether [summary] is a favourite, as the last press says it where one is on its way. */
    fun has(summary: RouteSummary): Boolean {
        val key = keptId(summary)
        return pressed[key]?.on ?: (key in ids || summary.id in ids)
    }

    /** Whether the route or outing under [id] is one: of a choice that no list tells anything else of. */
    fun has(id: String): Boolean = pressed[id]?.on ?: (id in ids)

    /** The catalogue's credit, where any row is of it. A walker's row says itself whose it is. */
    val notice: RouteNotice?
        get() =
            when (owner) {
                null -> null
                Owners.GUEST -> guest?.firstNotNullOfOrNull { entry -> entry.notice?.takeUnless { it.byWalker } }
                // One for all of them, which is nobody's where nothing national is published.
                else ->
                    account
                        ?.takeIf { held -> held.owner == owner && held.list.any { it.ofCatalogue } }
                        ?.notice
                        ?.takeUnless { it.byWalker }
            }
}

/**
 * The guest's favourites of [kept] (the store's text) that were saved after [sinceMs] and can still be opened: what a sign-in asks
 * about. It touches nothing but its arguments, so it may be called on any thread.
 */
fun askableFavourites(
    kept: String?,
    sinceMs: Long?,
): AskedFavourites? {
    val fresh = FavouritesJson.read(kept).filter { !it.gone && (sinceMs == null || it.savedAtMs > sinceMs) }
    if (fresh.isEmpty()) return null
    return AskedFavourites(fresh.take(MOST_FAVOURITES).map { it.id }, fresh.maxOf { it.savedAtMs })
}

/**
 * The favourite marked routes (`docs/map-screen.md` R51, `docs/app-api.md` "Favourite routes"): what the star and the rows read and
 * change. A port of the web's `routes/favourites.ts`. An account's list is held in memory and asked of the server; a guest's is this
 * phone's own, and leaves it only when it is moved to an account at a sign-in.
 *
 * **One request at a time, in the order asked**, so that a list on its way does not undo a press, nor a removal its save. None while a
 * walk is recorded, and none for another account than the one that asked; an answer that comes after the account has changed is dropped.
 * A reply that was lost says nothing of what the server did, so its list is read before anything is told.
 *
 * Every member is used on the main thread: the counters and the state are not guarded against another. Reading and writing a list of
 * 500 takes hundreds of milliseconds, so the reading and the making of the text are done on `reading`. Nothing here logs.
 */
class Favourites(
    private val deps: FavouritesDeps,
    private val scope: CoroutineScope,
    /** Where lists are read, and the phone's is made into text. */
    private val reading: CoroutineContext = EmptyCoroutineContext,
) {
    private val mutable = MutableStateFlow(FavouritesState())
    val state: StateFlow<FavouritesState> = mutable.asStateFlow()

    private val turn = Mutex()

    /**
     * The phone's own list once read: what was last decided, which the file has a moment later. It is the same whoever the app is
     * of, so a change of owner keeps it, and only "Remove everything" drops it.
     */
    private var phone: List<Favourite>? = null
    private val phoneRead = Mutex()

    /** Counts the changes of the phone's list: only the last one is written. */
    private var changes = 0

    /** Counts the changes of whose the app is: what was asked for before one is not taken. */
    private var generation = 0

    /** Counts "Remove everything": nothing that was on its way then is written to the phone. */
    private var wipes = 0

    /** A press whose reply was lost could not be settled: the list is read again when there is a chance to. */
    private var stale = false

    /** The read that is on its way, and the generation that asked for it. */
    private var loading: Pair<Int, CompletableDeferred<FavouriteTrouble?>>? = null

    /** Whose the app is now. Another's list leaves the memory at once. */
    fun setOwner(owner: Owner) {
        if (mutable.value.owner == owner) return
        generation++
        stale = false
        mutable.value = FavouritesState(owner, guest = phone)
    }

    /** "Remove everything" has begun: all that is held goes, and nothing is written until somebody is told of again. */
    fun wipe() {
        generation++
        wipes++
        stale = false
        phone = null
        mutable.value = FavouritesState()
    }

    /** Reads the list: the phone's at once, an account's from the server. */
    suspend fun load(): FavouriteTrouble? {
        val who = mutable.value.owner ?: return null
        if (who == Owners.GUEST) {
            guest()
            return null
        }
        val at = generation
        loading?.takeIf { it.first == at }?.let { return it.second.await() }
        val result = CompletableDeferred<FavouriteTrouble?>()
        loading = at to result
        var why: FavouriteTrouble? = null
        try {
            why = inTurn(who, at) { login -> fetch(who, at, login) }
            if (at == generation) mutable.update { it.copy(unread = why.takeUnless { trouble -> trouble == FavouriteTrouble.HELD }) }
        } finally {
            if (loading?.second === result) loading = null
            result.complete(why)
        }
        return why
    }

    /** The network is back, or something was opened: a list that was not read, or may not be the server's any more, is asked for. */
    suspend fun loadIfNeeded() {
        val held = mutable.value
        if (held.list == null || held.unread != null || stale) load()
    }

    /** Saves or removes what is previewed. Shown at once; taken back where it did not go through. */
    suspend fun set(
        preview: RoutePreview,
        on: Boolean,
    ): FavouriteTrouble? {
        val who = mutable.value.owner ?: return null
        val summary = preview.summary
        val key = keptId(summary)
        val ids = listOf(key, summary.id)
        if (!on) {
            return drop(key) { list ->
                list
                    .filter { it.isOf(ids) }
                    .map { it.id }
                    .ifEmpty { listOf(key) }
            }
        }
        if (who == Owners.GUEST) {
            val kept = guest() ?: return null
            return when {
                kept.any { it.isOf(ids) } -> null
                kept.size >= MOST_FAVOURITES -> FavouriteTrouble.FULL
                else -> {
                    keep(listOf(row(preview, key, deps.now())) + kept)
                    null
                }
            }
        }
        return press(key, true) { at, login ->
            val reply = ask(who, at, login) { save(login.token, summary.id) }
            if (at != generation) return@press null
            if (reply.status == 0) return@press settle(who, at, login) { list -> list.any { it.isOf(ids) } }
            val saved =
                reply.takeIf { it.status == OK || it.status == CREATED }?.let { FavouritesJson.saved(it.body) }
                    ?: return@press trouble(reply)
            change(who, saved.notice) { list ->
                if (list.any { it.id == saved.favourite.id }) {
                    list.map { if (it.id == saved.favourite.id) saved.favourite else it }
                } else {
                    listOf(saved.favourite) + list
                }
            }
            null
        }
    }

    /** Removes by the listed id: what a favourite that is gone has, and no preview. */
    suspend fun remove(id: String): FavouriteTrouble? = drop(id) { listOf(id) }

    /**
     * The catalogue has nothing under [id], which a preview asked for. Where [id] is what showed a favourite that is kept under another
     * (an outing that has lapsed), answers that one. Else a guest's favourite, of which no list tells, is marked as gone. An account's
     * list is read anew either way.
     */
    suspend fun lost(id: String): String? {
        val who = mutable.value.owner ?: return null
        val list = (if (who == Owners.GUEST) guest() else mutable.value.list) ?: return null
        val entry = list.firstOrNull { it.isOf(listOf(id)) } ?: return null
        val under = entry.id.takeIf { it != id }
        if (who != Owners.GUEST) {
            reload()
        } else if (under == null && entry.result != null) {
            keep(list.map { if (it.id == id) goneOf(it) else it })
        }
        return under
    }

    /**
     * An outing whose review has run out by date still has a preview, which says that it covers its route no longer. Where it is what
     * shows a favourite of that route, answers the route, and an account's list is read anew.
     */
    suspend fun outlived(summary: RouteSummary): String? {
        val route = summary.routeId
        // A walker's route is its own: there is no other to show in its place.
        if (!summary.outing || summary.coversRoute || route == null || route == summary.id) return null
        val who = mutable.value.owner ?: return null
        val list = (if (who == Owners.GUEST) guest() else mutable.value.list) ?: return null
        val under =
            list
                .firstOrNull { it.id == route && it.result?.id == summary.id }
                ?.id
        if (under != null && who != Owners.GUEST) reload()
        return under
    }

    /** A guest's row of what is previewed is made anew from the preview. An account's rows are the server's. */
    suspend fun renew(preview: RoutePreview) {
        if (mutable.value.owner != Owners.GUEST) return
        val summary = preview.summary
        val key = keptId(summary)
        val kept = guest() ?: return
        // By the listed id alone: an outing whose review has lapsed leaves the favourite to its route.
        val held = kept.filter { it.id == key || it.id == summary.id }
        val oldest = held.lastOrNull() ?: return
        // A route that an outing covers is listed as that outing: its row stays, unless it was marked gone, or the outing it shows is
        // none of those that cover the route any more.
        val covering = preview.outings.filter { it.coversRoute }
        val shown = oldest.result?.takeIf { it.outing }?.id
        if (!oldest.gone && covering.isNotEmpty() && (shown == null || covering.any { it.id == shown })) return
        val renewed = row(preview, key, oldest.savedAtMs)
        val next =
            kept.mapNotNull { entry ->
                when {
                    entry === oldest -> renewed
                    held.any { it === entry } -> null
                    else -> entry
                }
            }
        if (next != kept) keep(next)
    }

    /**
     * Moves the guest's favourites under [ids] to [owner], whose person said yes. One leaves the phone only once the server has answered
     * that it has it; those it shows nothing of stay, marked as gone. A second send of the same ids changes nothing on the server, so
     * an answer that was lost is made up for by asking again. Answers why nothing was moved, or null once it is done, and
     * [FavouriteTrouble.WIPED] wherever "Remove everything" has run meanwhile, whatever the server answered.
     */
    suspend fun move(
        owner: Owner,
        ids: List<String>,
    ): FavouriteTrouble? {
        if (mutable.value.owner != owner) return FavouriteTrouble.FAILED
        var done = false
        val wiped = wipes
        val at = generation
        val why =
            inTurn(owner, at) { login ->
                val sent = guest()?.filter { !it.gone && it.id in ids }?.map { it.id }.orEmpty()
                if (sent.isNotEmpty()) {
                    val reply = ask(owner, at, login) { move(login.token, sent) }
                    val lost = reply.takeIf { it.status == OK }?.let { FavouritesJson.gone(it.body) } ?: return@inTurn trouble(reply)
                    // The server has them for the account that said yes, whoever is signed in by now. "Remove everything" meanwhile
                    // has taken the phone's list, which is not to be written again.
                    val kept = phone
                    if (wiped == wipes && kept != null) {
                        keep(
                            kept.mapNotNull { entry ->
                                when (entry.id) {
                                    !in sent -> entry
                                    !in lost -> null
                                    else -> goneOf(entry)
                                }
                            },
                        )
                    }
                }
                done = true
                null
            }
        if (wiped != wipes) return FavouriteTrouble.WIPED
        if (!done) return why ?: FavouriteTrouble.FAILED
        // A list that was read before the move does not have them.
        if (mutable.value.account != null) reload()
        return null
    }

    private fun reload() {
        scope.launch { load() }
    }

    /** The phone's list, read once; null where "Remove everything" began while it was read. */
    private suspend fun guest(): List<Favourite>? {
        phone?.let { return it }
        // Taken before the wait: a wipe while another reads is this one's too.
        val wiped = wipes
        return phoneRead.withLock {
            if (wiped != wipes) return@withLock null
            phone ?: run {
                // Asked for here: what gives the store may make the app's graph, which is not for the reading thread.
                val store = deps.store
                val (read, list) =
                    withContext(reading) {
                        val read = FavouritesJson.read(store.read())
                        // What an older app kept of a walker's route that was taken back goes too.
                        read to read.map { if (it.gone && it.byWalker) goneOf(it) else it }
                    }
                if (wiped != wipes) return@run null
                phone = list
                mutable.update { it.copy(guest = list) }
                if (list != read) keep(list)
                list
            }
        }
    }

    /**
     * The phone's list is [favourites] from now. The text is made away from the caller's thread and written when it is there, unless a
     * later change writes its own or "Remove everything" has begun. Nobody's cancel stops it: what was shown as kept is to be kept.
     */
    private fun keep(favourites: List<Favourite>) {
        phone = favourites
        mutable.update { it.copy(guest = favourites) }
        val mine = ++changes
        val wiped = wipes
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val text = withContext(reading) { FavouritesJson.write(favourites) }
                if (mine == changes && wiped == wipes) deps.store.write(text)
            }
        }
    }

    private suspend fun drop(
        key: String,
        /** The listed ids to remove, out of the list as it then is. */
        wanted: (List<Favourite>) -> List<String>,
    ): FavouriteTrouble? {
        val who = mutable.value.owner ?: return null
        if (who == Owners.GUEST) {
            val kept = guest() ?: return null
            val ids = wanted(kept)
            keep(kept.filterNot { it.isOf(ids) })
            return null
        }
        return press(key, false) { at, login ->
            // Read when the turn has come: a save before this one has put its row in the list by then.
            for (id in wanted(mutable.value.list.orEmpty())) {
                val reply = ask(who, at, login) { remove(login.token, id) }
                if (at != generation) return@press null
                if (reply.status == 0) {
                    val why = settle(who, at, login) { list -> list.none { it.id == id } }
                    // Another account's by now: the ids that are left are not its to remove.
                    if (why != null || at != generation) return@press why
                    continue
                }
                if (reply.status != NO_CONTENT) return@press trouble(reply)
                change(who) { list -> list.filterNot { it.id == id } }
            }
            null
        }
    }

    /** A press of an account's: shown at once, and over when its request is. */
    private suspend fun press(
        key: String,
        on: Boolean,
        send: suspend (at: Int, login: Login) -> FavouriteTrouble?,
    ): FavouriteTrouble? {
        val who = mutable.value.owner ?: return null
        val at = generation
        val mine = Press(on)
        mutable.update { it.copy(pressed = it.pressed + (key to mine)) }
        try {
            val why = inTurn(who, at) { login -> send(at, login) }
            // A later press speaks for itself.
            return why.takeIf { mutable.value.pressed[key] === mine }
        } finally {
            mutable.update { if (it.pressed[key] === mine) it.copy(pressed = it.pressed - key) else it }
        }
    }

    /** Runs [run] when its turn comes, for [who] as [at] said it was; null, and nothing sent, when that no longer holds. */
    private suspend fun inTurn(
        who: Owner,
        at: Int,
        run: suspend (Login) -> FavouriteTrouble?,
    ): FavouriteTrouble? =
        turn.withLock {
            if (at != generation) return@withLock null
            val recording = deps.recording()
            val login = if (recording == false) deps.login() else null
            when {
                at != generation -> null
                recording == true -> FavouriteTrouble.HELD
                recording == null -> FavouriteTrouble.FAILED
                // Another account's login by now: what was asked for is not its to send.
                login == null || login.owner != who -> null
                else -> run(login)
            }
        }

    /** `GET favourites`, kept as the account's list where what asked for it still stands. */
    private suspend fun fetch(
        who: Owner,
        at: Int,
        login: Login,
    ): FavouriteTrouble? {
        val reply = ask(who, at, login) { list(login.token) }
        if (at != generation) return null
        val listed = reply.takeIf { it.status == OK }?.let { withContext(reading) { FavouritesJson.list(it.body) } }
        if (at != generation) return null
        if (listed == null) return trouble(reply)
        stale = false
        mutable.update { it.copy(account = AccountFavourites(who, listed.favourites, listed.notice), unread = null) }
        return null
    }

    /**
     * A reply that was lost says nothing of what the server did, so its list is read, in the turn of the press: [FavouriteTrouble.FAILED]
     * only where the list cannot be read, or does not show what was pressed for; [FavouriteTrouble.REFUSED] where reading it was.
     */
    private suspend fun settle(
        who: Owner,
        at: Int,
        login: Login,
        done: (List<Favourite>) -> Boolean,
    ): FavouriteTrouble? {
        if (deps.recording() != false) {
            stale = true
            return FavouriteTrouble.FAILED
        }
        if (at != generation) return null
        val why = fetch(who, at, login)
        if (at != generation) return null
        if (why != null) stale = true
        if (why == FavouriteTrouble.REFUSED) return why
        return FavouriteTrouble.FAILED.takeIf { why != null || !done(mutable.value.list.orEmpty()) }
    }

    private fun change(
        who: Owner,
        notice: RouteNotice? = null,
        to: (List<Favourite>) -> List<Favourite>,
    ) = mutable.update { held ->
        val account = held.account?.takeIf { it.owner == who } ?: return@update held
        held.copy(account = account.copy(list = to(account.list), notice = notice ?: account.notice))
    }

    /**
     * Sends with [login]'s token. A refusal of it is said only while the login is still the one that asked: after a log out it
     * says nothing of whoever is there now, and after the same person's next log in it would end a session that holds. A refusal
     * that was passed on answers as [TOLD].
     */
    private suspend fun ask(
        who: Owner,
        at: Int,
        login: Login,
        send: suspend FavouritesApi.() -> Reply,
    ): Reply {
        val reply = withTimeoutOrNull(DEADLINE_MS) { deps.api.send() } ?: Reply(0)
        // The generation is looked at before the login is read (after a wipe, reading it would make the app's graph anew) and
        // again after, so that a change while it was read counts too.
        if (reply.status == UNAUTHORIZED && at == generation && deps.login()?.token == login.token && at == generation) {
            deps.refused(who, reply.message == ACCOUNT_DELETED)
            return Reply(TOLD)
        }
        return reply
    }

    private fun trouble(reply: Reply): FavouriteTrouble =
        when {
            reply.status == TOLD -> FavouriteTrouble.REFUSED
            reply.status == INVALID && reply.message == FULL_MESSAGE -> FavouriteTrouble.FULL
            reply.status == UNAVAILABLE -> FavouriteTrouble.UNAVAILABLE
            else -> FavouriteTrouble.FAILED
        }

    private companion object {
        const val DEADLINE_MS = 15_000L

        /** No status of HTTP's: the refused login has been passed on ([FavouritesDeps.refused]). */
        const val TOLD = -1
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val UNAUTHORIZED = 401
        const val INVALID = 422
        const val UNAVAILABLE = 503
        const val FULL_MESSAGE = "api.error.favourites_full"
        const val ACCOUNT_DELETED = "api.error.account_deleted"

        /** The square a row's picture is drawn in, and how near a point may be to the last: 5 of 240 is a pixel of a row. */
        const val DRAWING = 240.0
        const val NEAR = 5

        /** A guest's row of what is previewed: what a list says, without what only a preview does. */
        fun row(
            preview: RoutePreview,
            key: String,
            savedAtMs: Long,
        ) = Favourite(
            id = key,
            savedAtMs = savedAtMs,
            result = preview.summary.copy(end = null),
            drawing = drawing(preview),
            notice = preview.notice,
        )

        fun drawing(preview: RoutePreview): List<List<Double>> =
            Boxes.routeDrawing(preview.lines, DRAWING, 0.0).map { line ->
                val points = line.map { it.x.roundToInt() to it.y.roundToInt() }
                var last = points.first()
                val kept = mutableListOf(last)
                for (at in 1 until points.size) {
                    val point = points[at]
                    if (abs(point.first - last.first) + abs(point.second - last.second) >= NEAR || at == points.lastIndex) {
                        kept += point
                        last = point
                    }
                }
                kept.flatMap { listOf(it.first.toDouble(), it.second.toDouble()) }
            }

        /**
         * A guest's favourite that the catalogue shows nothing of, with what it was called. The row stays in the entry, unused while it
         * is gone: one answer must not delete what a later preview can bring back. Of a walker's only the id stays: they have taken it
         * back, and neither what it was called nor who made it is this phone's to keep.
         */
        fun goneOf(favourite: Favourite) =
            if (favourite.byWalker) {
                Favourite(favourite.id, favourite.savedAtMs, gone = true)
            } else {
                favourite.copy(gone = true, name = favourite.result?.name, number = favourite.result?.number)
            }
    }
}
