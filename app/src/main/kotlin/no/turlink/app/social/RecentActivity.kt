package no.turlink.app.social

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply

/** The most pages a read from the newest goes back over, as the web's. */
internal const val ACTIVITY_REREAD_PAGES = 4

/** The most pages that can be asked for: 200 entries. */
internal const val ACTIVITY_MAX_PAGES = 10

private const val DELETED = "api.error.account_deleted"

/** What the model asks of the app around it. */
interface ActivityDeps {
    val api: SocialApi

    suspend fun login(): Login?

    /** A request with [owner]'s token was answered `401`. */
    fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    )
}

/** The newest of the unread entries a read was the first to list, and how many came with it: said once to a screen reader. */
data class Announced(
    val item: ActivityItem,
    val count: Int,
)

/** What the friends screen shows of recent activity. Held in memory alone (D73). */
data class ActivityState(
    val items: List<ActivityItem> = emptyList(),
    /** The cursor of the older entries, or null when none are offered. */
    val older: Long? = null,
    /** The last read or mark did not go: nothing is listed, and the screen offers to read again. */
    val failed: Boolean = false,
    val announced: Announced? = null,
    /** How many times everything has had to go at once; the screen fades nothing out over a change of it. */
    val cuts: Int = 0,
)

/**
 * Recent activity as the web's Friends panel reads and shows it (`components/RecentActivity.vue`; `docs/map-screen.md`, "As built on
 * Android (recent activity)").
 *
 * What it promises:
 * - it asks only while [use] says the friends screen is in front and an account is signed in, and never on a timer;
 * - one request is out at a time;
 * - a read or a mark that fails takes the list away, so that nothing stays that the server may no longer show;
 * - leaving the screen drops what is listed at once, and keeps only how far was read and what was said;
 * - [forget] and a `401` drop everything, and no answer on its way brings it back.
 *
 * Everything runs on [scope]'s thread. Nothing here logs.
 */
class RecentActivity(
    private val scope: CoroutineScope,
    private val deps: ActivityDeps,
) {
    private val mutable = MutableStateFlow(ActivityState())
    val state: StateFlow<ActivityState> = mutable.asStateFlow()

    private var used = false
    private var online = true
    private var owner: Owner = Owners.GUEST
    private var reading: Job? = null
    private var marking: Job? = null

    /** A read was asked for while a mark was out: it follows the mark. */
    private var again = false

    /** The network came back while a request was out: should that one fail, the list is read once more. */
    private var returned = false

    /** How many pages are listed. */
    private var pages = 1

    /** A token the server refused: nothing more is asked with it. */
    private var refusedToken: String? = null

    /** The entries this account has had listed, and where the last read was cut off (0 at the end), for the announcement. */
    private val listed = HashSet<Long>()
    private var floor: Long? = null

    private val busy: Boolean get() = reading?.isActive == true || marking?.isActive == true

    /**
     * Whether the friends screen is in front. Each time it comes there, the list is read from the newest, as far as it had been.
     * Leaving drops what is listed at once: a login refused while the app is away must leave no names to draw on the way back.
     */
    fun use(on: Boolean) {
        if (on == used) return
        used = on
        // A mark that is out is left to go through: the person asked for it, and its `401` is still to be heard.
        if (on) reload() else drop()
    }

    fun setOnline(on: Boolean) {
        val back = on && !online
        online = on
        if (!back) return
        if (busy) {
            returned = true
        } else if (mutable.value.failed) {
            reload()
        }
    }

    /** Whose session it is now. Another account forgets everything of the one before. */
    fun setOwner(next: Owner) {
        if (next == owner) return
        forget()
        owner = next
        reload()
    }

    /** Everything goes: another account, a log out, "Remove everything". */
    fun forget() {
        marking?.cancel()
        marking = null
        owner = Owners.GUEST
        refusedToken = null
        listed.clear()
        floor = null
        clear()
    }

    /** The friends screen is opened anew: it starts with nothing listed. */
    fun fresh() {
        clear()
        reload()
    }

    /** Stops a read that is out and takes away what is listed. */
    private fun drop() {
        reading?.cancel()
        reading = null
        again = false
        returned = false
        mutable.value = ActivityState(cuts = mutable.value.cuts + 1)
    }

    /** [drop], and the next read starts from one page. */
    private fun clear() {
        drop()
        pages = 1
    }

    /** Reads from the newest, as many pages as are listed, at most [ACTIVITY_REREAD_PAGES]. */
    fun reload() {
        if (!used || owner == Owners.GUEST) return
        if (marking?.isActive == true) {
            again = true
            return
        }
        reading?.cancel()
        returned = false
        reading =
            scope.launch {
                read(pages.coerceIn(1, ACTIVITY_REREAD_PAGES))
                settle()
            }
    }

    /** A press on "Try again". */
    fun retry() {
        if (!busy) reload()
    }

    /** A press on "Show older activity": one more page, after the ones listed. */
    fun more() {
        val before = mutable.value.older ?: return
        if (!used || busy) return
        reading =
            scope.launch {
                older(before)
                settle()
            }
    }

    /** A press on "Mark as read". */
    fun mark(id: Long) {
        if (!used || busy) return
        if (mutable.value.items.none { it.id == id && !it.read }) return
        marking =
            scope.launch {
                send(id)
                marking = null
                settle()
            }
    }

    /** A request is done: what was asked for meanwhile is read now, and so is what failed while the network came back. */
    private fun settle() {
        val follow = again || (returned && mutable.value.failed)
        again = false
        returned = false
        if (follow) reload()
    }

    private suspend fun older(before: Long) {
        val login = current() ?: return
        val reply = deps.api.activity(login.token, before)
        currentCoroutineContext().ensureActive()
        if (reply.status == 401) return refused(login, reply)
        val page = ActivityJson.page(reply) ?: return failed()
        if (current()?.token != login.token) return
        pages++
        publish(mutable.value.items + page.items, page.next)
    }

    private suspend fun send(id: Long) {
        val login = current() ?: return
        val reply = deps.api.readActivity(login.token, id)
        currentCoroutineContext().ensureActive()
        when (reply.status) {
            401 -> refused(login, reply)
            204 ->
                mutable.update {
                    it.copy(
                        items = it.items.map { one -> if (one.id == id) one.copy(read = true) else one },
                        announced = it.announced?.takeIf { said -> said.item.id != id },
                    )
                }
            // Retired, or not this account's any more: the list is read again.
            404 -> again = true
            else -> failed()
        }
    }

    /** The login a request of this account is made with, or null where none may be. */
    private suspend fun current(): Login? = deps.login()?.takeIf { it.owner == owner && it.token != refusedToken }

    private suspend fun read(depth: Int) {
        val login = current() ?: return
        val rows = ArrayList<ActivityItem>()
        var cursor: Long? = null
        var fetched = 0
        do {
            val reply = deps.api.activity(login.token, cursor)
            currentCoroutineContext().ensureActive()
            if (reply.status == 401) return refused(login, reply)
            val page = ActivityJson.page(reply) ?: return failed()
            fetched++
            rows.addAll(page.items)
            cursor = page.next
        } while (cursor != null && fetched < depth)
        // A login that is over may not yet have been told: its answer is nobody's.
        if (current()?.token != login.token) return
        pages = fetched
        publish(rows, cursor)
    }

    private fun publish(
        rows: List<ActivityItem>,
        next: Long?,
    ) {
        val items = rows.distinctBy { it.id }
        // Ids are handed out before their rows commit, so one never listed above the last cut has arrived, whatever its number.
        // One below it is older history that a removal brought onto the page.
        val cut = floor
        val arrived = items.filter { !it.read && it.id !in listed && (cut == null || it.id > cut) }
        items.forEach { listed.add(it.id) }
        val reached = next ?: 0
        floor = reached
        listed.retainAll { it >= reached }
        mutable.update {
            it.copy(
                items = items,
                older = next?.takeIf { pages < ACTIVITY_MAX_PAGES },
                failed = false,
                announced =
                    arrived.firstOrNull()?.let { newest -> Announced(newest, arrived.size) }
                        // Retired or read since: it is no longer said.
                        ?: it.announced?.takeIf { said -> items.any { one -> one.id == said.item.id && !one.read } },
            )
        }
    }

    private fun failed() {
        // A mark that fails after the screen was left has nothing to say it on; coming back reads anew.
        if (used) mutable.update { ActivityState(failed = true, cuts = it.cuts) }
    }

    /** `401`: everything goes, and the login is dealt with where every other `401` is. */
    private suspend fun refused(
        login: Login,
        reply: Reply,
    ) {
        refusedToken = login.token
        again = false
        pages = 1
        listed.clear()
        floor = null
        mutable.value = ActivityState(cuts = mutable.value.cuts + 1)
        // A late answer about a login that is over says nothing about the one there is now.
        if (deps.login()?.token == login.token) deps.refused(login.owner, reply.message == DELETED)
    }
}
