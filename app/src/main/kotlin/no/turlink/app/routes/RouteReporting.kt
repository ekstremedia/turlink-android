package no.turlink.app.routes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Login
import no.turlink.app.trips.BoxPrivacy
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.weather.Oslo
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** One version of a route: what a walker writes is about the route as it was on their screen. */
data class RouteVersion(
    val id: String,
    val revision: String,
)

val RoutePreview.version get() = RouteVersion(summary.id, revision)

/** What a report is about, in the order they are chosen among. [PRIVACY] is never shown to anyone but those who look into it. */
enum class ReportKind(
    val code: String,
) {
    INFO("info"),
    DANGER("danger"),
    OBSTRUCTION("obstruction"),
    CORRECTION("correction"),
    PRIVACY("privacy"),
}

/** Why a report was not sent. */
enum class ReportTrouble {
    /** Its place is in a hidden zone, or the zones cannot be read. */
    HIDDEN,

    /** The route has changed or is gone. */
    CHANGED,

    PHOTO,
    LIMIT,
    FAILED,
}

internal const val MAX_REPORT_PHOTOS = 3

/** Locally re-encoded pixels. The camera point is used only for the hidden-zone check. */
class ReportPhoto internal constructor(
    internal val jpeg: ByteArray,
    internal val camera: LonLatPoint?,
) {
    internal var reservation: String? = null
}

/** A report being written. It is in memory alone, and goes with the account that wrote it. */
data class ReportDraft(
    val of: RouteVersion,
    val seenOn: LocalDate,
    val kind: ReportKind = ReportKind.INFO,
    val text: String = "",
    /** The next press on the map marks the place. */
    val picking: Boolean = false,
    val pin: LonLatPoint? = null,
    val privateOnly: Boolean = false,
    val photos: List<ReportPhoto> = emptyList(),
    val open: Boolean = true,
    val preparing: Boolean = false,
    val sending: Boolean = false,
    val trouble: ReportTrouble? = null,
) {
    val busy get() = preparing || sending
    val forTeam get() = privateOnly || kind == ReportKind.PRIVACY
    val ready get() = !busy && !picking && text.isNotBlank()
}

/** What the row of messages reads of the reports. */
data class ReportingState(
    val draft: ReportDraft? = null,
    /** The version whose report has been received: the thanks stands until its panel is opened again, or another is begun. */
    val thanked: RouteVersion? = null,
)

/** A place marked for the report of a route. */
data class ReportPin(
    val of: RouteVersion,
    val at: LonLatPoint,
)

/** What [RouteReporting] reads of the app. */
interface ReportingDeps {
    val api: ReportsApi

    /** The stored login, or null. */
    suspend fun login(): Login?

    /** Whether a walk is recorded, paused or waiting to be taken up again; null when that cannot be told. */
    suspend fun recording(): Boolean?

    /** The hidden zones; null where they cannot be read. */
    suspend fun zones(): List<Zone>?

    /** A request with [owner]'s token was answered `401`. */
    fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    )

    /** The language the report is taken to be written in. */
    fun language(): String

    /** [RouteReporting.today], or a test's own. */
    fun today(): LocalDate = RouteReporting.today()
}

/**
 * A walker's report of a route (`docs/map-screen.md`, "The preview"; the web's `RouteMessages.vue`): what is being written, the place that
 * may be marked for it, and the sending. **What is written stays until it is sent, given up, or another route is written about**, so that
 * a step back does not lose it, nor a newer version of the same route; it is never kept on the phone.
 *
 * Who is logged in is read again at the write, and the zones at the last moment before a place leaves the phone. Every member is used on
 * the main thread. Nothing here logs.
 */
class RouteReporting(
    private val deps: ReportingDeps,
    private val scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow(ReportingState())
    val state: StateFlow<ReportingState> = mutable.asStateFlow()

    /** The place that is marked, by itself: the words beside it change at every key, and the map is not to be told of that. */
    val pin: Flow<ReportPin?> =
        state.map { now -> now.draft?.let { draft -> draft.pin?.let { ReportPin(draft.of, it) } } }.distinctUntilChanged()

    /** Let a tap anywhere on the map reach the location picker, even over an interactive photo. */
    val picking: Flow<Boolean> = state.map { it.draft?.picking == true }.distinctUntilChanged()

    private var owner: Owner? = null

    /** The version whose panel is on show. */
    private var shown: RouteVersion? = null

    /** Counts what is written and who writes: the answer to an earlier one changes nothing of what is on the screen by then. */
    private var generation = 0

    /** Whose the app is now. What another account wrote leaves the memory at once. */
    fun setOwner(owner: Owner) {
        if (this.owner == owner) return
        wipe()
        this.owner = owner
    }

    /** "Remove everything" has begun: what is written goes. */
    fun wipe() {
        generation++
        owner = null
        mutable.value = ReportingState()
    }

    /** The panel of [version] is on show, or none is: a press on the map marks nothing for a panel that is not there. */
    fun look(version: RouteVersion?) {
        shown = version
        mutable.update { now ->
            now.copy(
                draft = now.draft?.let { if (it.of == version) it else (carried(it, version) ?: it.copy(picking = false)) },
                // Not when the panel goes: it is still to be seen on its way out.
                thanked = now.thanked?.takeUnless { it == version },
            )
        }
    }

    /** Begins a report of [version], or goes on with the one there is. */
    fun write(version: RouteVersion) {
        val draft = mutable.value.draft
        if (draft?.of == version) {
            edit { it.copy(open = true) }
            return
        }
        generation++
        mutable.value = ReportingState(draft?.let { carried(it, version) } ?: ReportDraft(version, deps.today()))
    }

    /**
     * What is written of an older version of the same route, as a report of [version]: "This route has changed. Open it again" is not to
     * cost them their words. Null where it is another route, or on its way, since its answer is of what was sent.
     */
    private fun carried(
        draft: ReportDraft,
        version: RouteVersion?,
    ): ReportDraft? = version?.takeIf { it.id == draft.of.id && !draft.busy }?.let { draft.copy(of = it, picking = false, trouble = null) }

    fun cancel() {
        if (mutable.value.draft?.sending == true) return
        generation++
        mutable.update { it.copy(draft = null) }
    }

    /** Dismissing the dialog keeps the draft in memory for the current preview. */
    fun close() = edit { it.copy(open = false, picking = false) }

    /** A privacy report is always private, irrespective of the earlier choice. */
    fun privateOnly(value: Boolean) = edit { it.copy(privateOnly = value) }

    /** Load one photo at a time. A late picker result cannot attach to a different draft or account. */
    internal fun attach(
        draft: ReportDraft,
        count: Int,
        read: suspend (Int) -> ReportPhoto,
    ) {
        if (draft !== mutable.value.draft || draft.busy || count <= 0) return
        if (count > MAX_REPORT_PHOTOS - draft.photos.size) {
            edit { it.copy(trouble = ReportTrouble.LIMIT) }
            return
        }
        val at = ++generation
        mutable.update { it.copy(draft = draft.copy(preparing = true, trouble = null)) }
        scope.launch {
            val photos = mutableListOf<ReportPhoto>()
            var trouble: ReportTrouble? = null
            try {
                for (i in 0 until count) {
                    val picture = read(i)
                    if (generation != at) return@launch
                    if (picture.camera != null && deps.zones()?.let { BoxPrivacy.hides(it, picture.camera) } != false) {
                        trouble = ReportTrouble.HIDDEN
                        break
                    }
                    photos.add(picture)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                trouble = ReportTrouble.PHOTO
            }
            if (at == generation) {
                mutable.update { now ->
                    now.copy(draft = now.draft?.copy(preparing = false, trouble = trouble, photos = draft.photos + photos))
                }
            }
        }
    }

    /** Remove the local preview. Unused private uploads expire on the server. */
    internal fun remove(photo: ReportPhoto) = edit { it.copy(photos = it.photos - photo, trouble = null) }

    fun choose(kind: ReportKind) = edit { it.copy(kind = kind) }

    fun type(text: String) = edit { it.copy(text = limited(text)) }

    fun seen(day: LocalDate) = edit { it.copy(seenOn = day.coerceIn(FIRST_DAY, deps.today())) }

    /** Whether the next press on the map marks the place. */
    fun pick(on: Boolean) = edit { it.copy(picking = on) }

    /** Back: ends the wait for a press on the map. False where nothing waited, and Back is then for what comes next. */
    fun stopPicking(): Boolean {
        val waited = mutable.value.draft?.picking == true
        if (waited) pick(false)
        return waited
    }

    /** The last day that something can have been seen. */
    fun today(): LocalDate = deps.today()

    /** The map was pressed at [at]. True where that marked the place, and the press is then nothing else. */
    fun place(at: LonLatPoint): Boolean {
        val draft = mutable.value.draft?.takeIf { it.picking && it.of == shown } ?: return false
        edit { draft.copy(pin = at, picking = false, trouble = null) }
        return true
    }

    fun unpin() = edit { it.copy(pin = null, trouble = null) }

    /** Sends what is written, also where the person goes on to another route meanwhile; its answer then has nothing to change. */
    fun send() {
        val draft = mutable.value.draft?.takeIf { it.ready } ?: return
        val at = ++generation
        mutable.update { it.copy(draft = draft.copy(sending = true, trouble = null)) }
        scope.launch {
            val trouble = deliver(draft, at)
            if (at != generation) return@launch
            mutable.update { now ->
                if (trouble == null) {
                    ReportingState(thanked = draft.of.takeIf { it == shown })
                } else {
                    now.copy(draft = draft.copy(trouble = trouble))
                }
            }
        }
    }

    private suspend fun deliver(
        draft: ReportDraft,
        at: Int,
    ): ReportTrouble? {
        val who = owner?.takeUnless { it == Owners.GUEST } ?: return ReportTrouble.FAILED
        val login = deps.login()?.takeIf { it.owner == who } ?: return ReportTrouble.FAILED
        val points = listOfNotNull(draft.pin) + draft.photos.mapNotNull { it.camera }

        suspend fun blocked(): ReportTrouble? {
            if (points.isNotEmpty()) {
                val zones = deps.zones() ?: return ReportTrouble.HIDDEN
                if (points.any { BoxPrivacy.hides(zones, it) }) return ReportTrouble.HIDDEN
            }
            if (deps.recording() != false || !current(login) || at != generation || owner != who) return ReportTrouble.FAILED
            return null
        }

        for (photo in draft.photos) {
            if (photo.reservation != null) continue
            blocked()?.let { return it }
            val upload = deps.api.upload(login.token, photo.jpeg)
            if (upload.status == REFUSED) refused(login, upload.message)
            if (upload.status != 201) return ReportTrouble.FAILED
            val id = upload.body?.optString("id")?.takeIf { RoutesJson.PHOTO_ID.matches(it) } ?: return ReportTrouble.FAILED
            if (draft.photos.any { it.reservation == id }) return ReportTrouble.FAILED
            photo.reservation = id
        }
        blocked()?.let { return it }
        val reply = deps.api.send(login.token, bodyOf(draft))
        // A manual retry can reserve the same local pictures again after the one-hour deadline.
        if (reply.status == 422) draft.photos.forEach { it.reservation = null }
        return when (reply.status) {
            in RECEIVED -> null
            in CHANGED -> ReportTrouble.CHANGED
            REFUSED -> {
                refused(login, reply.message)
                ReportTrouble.FAILED
            }
            else -> ReportTrouble.FAILED
        }
    }

    private suspend fun current(login: Login): Boolean = deps.login()?.let { it.owner == login.owner && it.token == login.token } == true

    private suspend fun refused(
        login: Login,
        message: String?,
    ) {
        if (current(login) && owner == login.owner) deps.refused(login.owner, message == ACCOUNT_DELETED)
    }

    private fun bodyOf(draft: ReportDraft): JSONObject {
        val body =
            JSONObject()
                .put("route_id", draft.of.id)
                .put("revision", draft.of.revision)
                .put("category", draft.kind.code)
                .put("message", draft.text.trim())
                .put("observed_on", draft.seenOn.toString())
                .put("locale", deps.language())
        body.put("audience", if (draft.forTeam) "turlink" else "walkers")
        if (draft.photos.isNotEmpty()) body.put("photo_ids", JSONArray(draft.photos.map { checkNotNull(it.reservation) }))
        draft.pin?.let { body.put("lon", it.lon).put("lat", it.lat) }
        return body
    }

    /** Nothing is changed while it is on its way: the answer is of what was sent. */
    private fun edit(change: (ReportDraft) -> ReportDraft) =
        mutable.update { now -> now.copy(draft = now.draft?.let { if (it.busy) it else change(it) }) }

    companion object {
        /** The most characters of a report, as the server counts them. */
        const val MOST_TEXT = 2000

        /** The first day the server takes. */
        val FIRST_DAY: LocalDate = LocalDate.of(1900, 1, 1)

        /** The day it is in Norway: the server takes none after it. */
        fun today(): LocalDate = LocalDate.now(Oslo)

        private val RECEIVED = setOf(200, 201)

        /** Gone, another version by now, or a version that is asked for in vain. */
        private val CHANGED = setOf(404, 409, 412)
        private const val REFUSED = 401
        private const val ACCOUNT_DELETED = "api.error.account_deleted"

        /** [text], but no longer than the server takes. */
        fun limited(text: String): String {
            if (text.codePointCount(0, text.length) <= MOST_TEXT) return text
            return text.substring(0, text.offsetByCodePoints(0, MOST_TEXT))
        }
    }
}
