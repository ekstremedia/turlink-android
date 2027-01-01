package no.turlink.app.ui.map

import android.app.Application
import android.os.SystemClock
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.data.db.nettedScope
import no.turlink.app.favourites.AskedFavourites
import no.turlink.app.favourites.FavouriteTrouble
import no.turlink.app.favourites.Favourites
import no.turlink.app.favourites.FavouritesDeps
import no.turlink.app.favourites.askableFavourites
import no.turlink.app.follow.FollowAsk
import no.turlink.app.follow.FollowEvent
import no.turlink.app.follow.FollowHost
import no.turlink.app.i18n.AppLocale
import no.turlink.app.links.LinkedView
import no.turlink.app.links.SiteLink
import no.turlink.app.links.ViewLink
import no.turlink.app.map.Fit
import no.turlink.app.map.FitTarget
import no.turlink.app.map.Locate
import no.turlink.app.map.LocateMode
import no.turlink.app.map.MapChoices
import no.turlink.app.map.MapDetails
import no.turlink.app.map.MapRetry
import no.turlink.app.map.RestoreGate
import no.turlink.app.map.details
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.radar.DataSaver
import no.turlink.app.recording.Cleaned
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Gpx
import no.turlink.app.recording.GpxTrack
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecorderStoppedException
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.ThemeChoice
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.recording.owesServer
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.recording.service.RecordingResume
import no.turlink.app.recording.service.RecordingService
import no.turlink.app.routes.ReportingDeps
import no.turlink.app.routes.RouteClient
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RouteReporting
import no.turlink.app.routes.RouteStart
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.version
import no.turlink.app.social.ActivityDeps
import no.turlink.app.social.Badges
import no.turlink.app.social.LiveDeps
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.RecentActivity
import no.turlink.app.sync.LateUpload
import no.turlink.app.sync.Login
import no.turlink.app.sync.SharingState
import no.turlink.app.sync.SyncEvent
import no.turlink.app.sync.SyncState
import no.turlink.app.sync.Uploader
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.DeviceTracks
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.RenameResult
import no.turlink.app.trips.ReviewStatus
import no.turlink.app.trips.ReviewTrip
import no.turlink.app.trips.ServerTrack
import no.turlink.app.trips.SettledView
import no.turlink.app.trips.SharedGpx
import no.turlink.app.trips.SharedLoad
import no.turlink.app.trips.SharedTripLoader
import no.turlink.app.trips.TracksView
import no.turlink.app.trips.TrimDeps
import no.turlink.app.trips.TrimSaid
import no.turlink.app.trips.TrimTrack
import no.turlink.app.trips.Trimmer
import no.turlink.app.trips.TripsModel
import no.turlink.app.ui.social.OwnSharing
import no.turlink.app.warnings.Source
import no.turlink.app.weather.MapWeather
import no.turlink.app.weather.Rest
import no.turlink.app.weather.WeatherClient
import no.turlink.app.weather.WeatherMemory
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** A line the screen says for a while (the contract's toasts and notes): a text with its test id. Never a place or a coordinate. */
sealed interface Note {
    val tag: String

    /** A fresh number for each note: the same words said twice are two notes. */
    val key: Long

    data class Text(
        @StringRes val res: Int,
        val args: List<Any> = emptyList(),
        override val tag: String,
        override val key: Long,
    ) : Note

    data class Plural(
        @PluralsRes val res: Int,
        val count: Int,
        override val tag: String,
        override val key: Long,
    ) : Note

    /** A clean of past trips that stopped before it was through: what was cleaned, how far it came, and [why] when that is not known. */
    data class CleaningStopped(
        val done: Cleaned,
        @StringRes val why: Int?,
        override val key: Long,
    ) : Note {
        override val tag = "map-note-zone-clean-stopped"
    }

    /**
     * Full screen holds this one back until it ends (R38): it neither says that something is wrong nor answers a press. Every other
     * note comes in over full screen.
     */
    val waits: Boolean get() = tag == "map-note-welcome" || tag == "map-note-follow-back"
}

/** Which of the permission notes the screen shows (`map-permission-note`). */
enum class PermissionNote { EXPLAIN, SETTINGS }

/** A hidden zone that is being cleaned out of the trips already uploaded (R21): [looked] trips are done. [total] is null until known. */
data class CleaningZone(
    val zone: Long,
    val looked: Int = 0,
    val total: Int? = null,
)

/** A zone being placed (R20): its radius so far, and the zone it replaces when an existing one is moved (none today). */
data class Placing(
    val radiusM: Int = DEFAULT_RADIUS_M,
) {
    companion object {
        const val DEFAULT_RADIUS_M = 300
    }
}

/** The guest's oldest trip, named, for the warning before a fourth is recorded (R10a). */
data class GuestLimit(
    val oldest: Walk,
)

/** The catalogue, the person’s own and shared walks, and their saved routes. */
enum class FinderTab { PUBLIC, MINE, FAVOURITES }

/** What the screen shows and asks about, apart from the recorder's own state. */
data class MapUi(
    val menu: Boolean = false,
    val layers: Boolean = false,
    val fullscreen: Boolean = false,
    /** The person asked for the credits' box (R42). It stays until OK, over any other change of the map. */
    val credits: Boolean = false,
    val routesView: RouteView = RouteView.Map,
    /** "Mine spor", the list of the person's own trips, is open (D48); never together with the finder. */
    val mine: Boolean = false,
    /** Which list to return to. */
    val finderTab: FinderTab = FinderTab.PUBLIC,
    val finderLevel: FinderLevel = FinderLevel.HALF,
    val query: String = "",
    val finish: Boolean = false,
    val finishError: Boolean = false,
    val discardAsk: Boolean = false,
    val placing: Placing? = null,
    val guestLimit: GuestLimit? = null,
    val adopt: AdoptAsk? = null,
    val zoneOffer: Boolean = false,
    /** The delete question of a trip (the review's menu, R24): which trip and the name to ask with. */
    val deleteAsk: TripAsk? = null,
    /** The rename dialog of a trip: which trip and the name it has now. */
    val renameAsk: TripAsk? = null,
    val permission: PermissionNote? = null,
    val locate: LocateMode = LocateMode.OFF,
    val tilesFailed: Boolean = false,
    val note: Note? = null,
    /** A note that waits for full screen to end ([Note.waits]) while another one, which did not wait, has [note]. */
    val held: Note? = null,
    val cleaning: CleaningZone? = null,
    /** "Log out" was pressed while a walk exists: the leave question (R34) is open. */
    val leaveAsk: Boolean = false,
    /** The permission pane was raised because a walk is waiting to be taken up: Allow then takes it up instead of recording anew. */
    val restoreAfterPermission: Boolean = false,
    /**
     * "Walk the same trip" was pressed on a shared trip: the map asks for the location permission and then follows it. The code itself
     * is held by the model, not here, so that it is in no state that is printed or saved.
     */
    val walkAsk: Boolean = false,
    /** A view link asks to follow a shared trip and the person has not answered (`map-link-walk`). Never with its code. */
    val linkAsk: LinkWalkAsk? = null,
    /** [walkAsk] is that question's Follow, which said what the location is for: no permission pane before the system's question. */
    val walkExplained: Boolean = false,
    /** The walk just saved ends in a drive or a long standstill: the offer to trim it (R45). */
    val trimOffer: TrimOffer? = null,
    /** Only the recording just saved can receive the owner's finish reply (R45). */
    val savedWalk: SavedWalk? = null,
    /** The forecast panel is open (R46). On a phone never together with the finder or the own list. */
    val weather: Boolean = false,
    /** The half of a followed route's bar whose sheet is open (R27): never together with the forecast, a list or the layers panel. */
    val pair: PairHalf? = null,
) {
    /** Whether the panel occupies part of the map. */
    val finder: Boolean get() = routesView.panel

    /** A card or the short list is on the map. */
    val routeSelected: Boolean get() = routesView.card

    /** A route preview belongs to the tab it opened in, including a favourite over Mine and shared (R51). */
    fun showsCatalogue(favourite: Boolean): Boolean = routesView.selection || (finder && (finderTab == FinderTab.PUBLIC || favourite))
}

/** A finished or running trip of the device's own, as the lists and My tracks read it. */
data class TripRow(
    val walk: Walk,
    val recording: Boolean,
)

/** What the sign-in's question is about (R10a), and whose sign-in it is. */
data class AdoptAsk(
    val owner: Owner,
    /** The guest's finished trips that are asked about, and that a yes moves; empty when there is none it was not told no about. */
    val walks: List<String>,
    val favourites: AskedFavourites? = null,
) {
    val trips: Int get() = walks.size
}

/** A trip a dialog is about: its uuid and the name the dialog shows (the person's, the server's, or the day). */
data class TripAsk(
    val uuid: String,
    val title: String,
)

/** What the map is told to do with its camera. */
sealed interface MapCommand {
    data object ZoomIn : MapCommand

    data object ZoomOut : MapCommand

    /** Frames [target]; [own]: the app does it by itself, and nobody chose it (R46). */
    data class Fit(
        val target: FitTarget,
        val own: Boolean,
        /** A comparison page leaves a route already in the clear at its current scale and bearing. */
        val onlyIfOutside: Boolean = false,
    ) : MapCommand

    /** To [zoom] around the screen centre, or with [aboutVisible] around the ground left clear by the finder. */
    data class ZoomTo(
        val zoom: Double,
        val aboutVisible: Boolean = false,
    ) : MapCommand

    /** Back to what the map showed before. */
    data class Show(
        val view: CameraInfo,
    ) : MapCommand

    /** To the view a link names: in one step, once the panes the link opens have taken their part of the map. */
    data class Link(
        val place: LinkPlace,
    ) : MapCommand

    /** North up and flat, where the map is. */
    data object North : MapCommand

    /**
     * To the person. The map keeps its turn and its tilt, unless [bearing] turns it (D49) or [level] puts north up and lays it
     * flat. [own]: the app takes it there by itself, and nobody chose it (R46). [closer]: a map that is far out comes in to street
     * level, which only the start of following and the app's own jumps ask for. Else the zoom is the one the person chose.
     */
    data class Follow(
        val at: LatLon,
        val bearing: Double? = null,
        val level: Boolean = false,
        val own: Boolean,
        val closer: Boolean = false,
    ) : MapCommand
}

/** A GPX file waiting for the place the person chooses (the system's document picker). */
data class ExportRequest(
    val fileName: String,
    val text: String,
)

/** The one export that waits for the document picker: a newer one replaces an older, and it can be taken once. */
class PendingExport {
    private var request: ExportRequest? = null

    @Synchronized
    fun put(next: ExportRequest) {
        request = next
    }

    @Synchronized
    fun take(): ExportRequest? = request.also { request = null }
}

/**
 * Everything the map screen decides, in one place, off the composables (`docs/map-screen.md` R13 to R41): the dialogs, the notes, the
 * finder, the zones, the export, and the commands that reach the recorder. The recorder itself lives in the foreground service
 * ([RecordingHost]); a command to it here is a call on the recorder of the running service, and with no service a Record starts one.
 *
 * Positions the model holds ([position]) are for the screen's dot and Locate only: they are never written down or sent.
 */
class MapScreenModel(
    private val app: Application,
) : AndroidViewModel(app) {
    /** The scope of every job here: a full storage ends the job and never the app. */
    private val viewModelScope = nettedScope()

    private val graph: RecordingGraph get() = RecordingGraph.get(app)

    private val mutableUi = MutableStateFlow(MapUi())

    /** The dialogs and panes. */
    val ui: StateFlow<MapUi> = mutableUi.asStateFlow()

    /** The settings as they are stored: what is uploaded and recorded goes by these, never by what a link shows. */
    private val mutableSettings = MutableStateFlow(graph.settings.settings.value)

    /** The layer and details of a view link that was opened, over the stored ones while the app lives. */
    private var linkLayers = LinkLayers()

    private val mutableShown = MutableStateFlow(mutableSettings.value)

    /** The device's own settings, with the layer and details of a view link over them ([LinkLayers]). */
    val settings: StateFlow<DeviceSettings> = mutableShown.asStateFlow()
    private var settingsJob: Job? = null

    private fun showSettings() {
        mutableShown.value = linkLayers.over(mutableSettings.value)
    }

    /** What the recorder shows; the idle state while no service runs. */
    val recorder: StateFlow<RecorderState> = RecordingHost.state.stateIn(viewModelScope, SharingStarted.Eagerly, RecorderState())

    private val mutablePosition = MutableStateFlow<Position?>(null)

    /** Where the person is, while the screen is on. */
    val position: StateFlow<Position?> = mutablePosition.asStateFlow()

    private val mutableTrips = MutableStateFlow<List<TripRow>>(emptyList())

    /** The device's trips for the signed-in account or the guest, the newest first. */
    val trips: StateFlow<List<TripRow>> = mutableTrips.asStateFlow()

    private val mutableTracks = MutableStateFlow(TracksView(emptyList(), emptyList(), emptyList()))

    /** My tracks: the device's own finished trips and the account's others as lines, with the footprint at each start (R41). */
    val tracks: StateFlow<TracksView> = mutableTracks.asStateFlow()

    private val mutableVisibility = MutableStateFlow(TrackVisibility(all = true))

    /** Which of the person's own trips are on the map (D48). */
    val visibility: StateFlow<TrackVisibility> = mutableVisibility.asStateFlow()

    /** The same, read from where it is kept: right at once after a change, when the flow has not come round yet. */
    private fun visibilityNow() =
        TrackVisibility(
            mutableSettings.value.tracks,
            graph.trackChoices.choices.value[mutableOwner.value]
                .orEmpty(),
        )

    private val mutableGroups = MutableStateFlow<FinderGroups?>(null)

    /** The finder's groups (R39), worked out again whenever what they are made of changes. */
    val groups: StateFlow<FinderGroups?> = mutableGroups.asStateFlow()

    private val mutableBadges = MutableStateFlow(Badges())

    /** The two counts of the menu's button: friend requests waiting, and trips shared with the account and not yet seen (decision 7). */
    val badges: StateFlow<Badges> = mutableBadges.asStateFlow()

    /** The trips of the map that were not just recorded: ghosts, the review, following and the heatmap ([TripsModel]). */
    val browse =
        TripsModel(
            AndroidTripsDeps(
                app,
                graph = { graph },
                position = { mutablePosition.value?.at },
                walking = { recorder.value.phase != Phase.IDLE },
                settings = { mutableSettings.value },
                changed = ::refresh,
                seen = ::sharedSeen,
                visibility = ::visibilityNow,
                current = { login(graph) },
                leaving = { leaving },
            ),
            viewModelScope,
            heatPage = { uuid ->
                mutableUi.value.routesView.pages
                    .any { it is Trail.Walk && it.fromHeat && it.row.uuid == uuid }
            },
        )

    /** "Trim turen" (R44). */
    val trimmer =
        Trimmer(
            object : TrimDeps {
                override suspend fun login(): Login? = withContext(Dispatchers.IO) { login(graph) }

                override suspend fun track(
                    token: String,
                    uuid: String,
                ) = graph.heard(token, graph.api.trimTrack(token, uuid))

                override suspend fun trim(
                    token: String,
                    uuid: String,
                    fromSeq: Int?,
                    toSeq: Int?,
                ) = graph.heard(token, graph.api.trim(token, uuid, fromSeq, toSeq))

                override suspend fun walk(uuid: String): Walk? = withContext(Dispatchers.IO) { graph.walks.walk(uuid) }

                override suspend fun follow(
                    walk: Walk,
                    summary: JSONObject?,
                ) = withContext(Dispatchers.IO) { graph.library.follow(walk, summary) }

                override suspend fun changed(uuid: String) = trimmed(uuid)

                override suspend fun lookAgain() = readTripList()
            },
            viewModelScope,
            say = {
                when (it) {
                    TrimSaid.NOT_OPENED -> say(R.string.map_trips_trim_failed, tag = "map-note-trim-failed")
                    TrimSaid.SAVED -> say(R.string.trim_saved, tag = "map-note-trimmed")
                    TrimSaid.REFUSED -> say(R.string.trim_refused, tag = "map-note-trim-refused")
                    TrimSaid.UNKNOWN -> say(R.string.trim_unknown, tag = "map-note-trim-unknown")
                }
            },
        )

    /** A trip's ends were cut: what shows it is read again. */
    private suspend fun trimmed(uuid: String) {
        if (mutableUi.value.savedWalk?.uuid == uuid) dropTrimOffer()
        browse.reread(uuid)
        rereads.update { it + 1 }
        refresh()
    }

    /**
     * Follows the account's list of trips (`docs/app-api.md`, "My trips"): a trip deleted elsewhere goes from this device, unless points of
     * it were never sent, and one whose ends were cut elsewhere is cut here too.
     */
    private suspend fun readTripList() =
        readAndShow(
            read = { g -> login(g)?.owner?.let { owner -> runCatching { g.library.refreshTrips(owner) }.getOrNull() } },
        ) { read ->
            if (read == null) return@readAndShow
            val saved = mutableUi.value.savedWalk?.uuid
            if (saved != null && (saved in read.removed || saved in read.cut)) dropTrimOffer()
            read.removed.forEach { browse.goneElsewhere(it) }
            read.cut.forEach { browse.reread(it) }
            if (read.removed.isNotEmpty() || read.cut.isNotEmpty()) {
                rereads.update { it + 1 }
                refresh()
            }
        }

    private var listJob: Job? = null
    private var listReadMs = 0L

    /** The map is in front, or the account came: the list is read, though not again within [LIST_MS] of the last time. */
    fun followTrips() {
        val now = SystemClock.elapsedRealtime()
        if (erasing || mutableOwner.value == Owners.GUEST || recorder.value.phase != Phase.IDLE) return
        if (listJob?.isActive == true || (listReadMs != 0L && now - listReadMs < LIST_MS)) return
        listReadMs = now
        listJob = viewModelScope.launch { readTripList() }
    }

    /** "Trim turen" in the review's menu. */
    fun trim(uuid: String) = trimmer.open(uuid)

    /** The offer after a walk is taken: that trip's trimmer, with the end's handle where the drive or the standstill begins. */
    fun takeTrimOffer() {
        val offer = mutableUi.value.trimOffer ?: return
        dropTrimOffer()
        openReview(offer.uuid) { trimmer.open(offer.uuid, suggest = true) }
    }

    private var trimCheck: Job? = null

    /** Dismiss the post-save card. A slow check for a drive may not bring back a dismissed walk. */
    fun dropTrimOffer() {
        trimCheck?.cancel()
        trimCheck = null
        mutableUi.update { it.copy(trimOffer = null, savedWalk = null) }
    }

    /** Open any calendar recording by its UUID, including one outside the first page of My tracks. */
    fun openWalkStats(uuid: String) {
        if (mutableUi.value.savedWalk?.uuid == uuid) dropTrimOffer()
        openReview(uuid, withStats = true)
    }

    internal fun offerTrimOf(uuid: String): Job {
        trimCheck?.cancel()
        return viewModelScope.launch { offerTrim(uuid) }.also { trimCheck = it }
    }

    /**
     * Looks at a walk that has just ended for a drive or a long standstill at its end (R45), on the fixes the server is given and never a
     * hidden one (R19). Nothing waits for it, and nothing is said when it cannot be told. Not for a guest, whose walk is never sent.
     */
    private suspend fun offerTrim(uuid: String) =
        readAndShow(
            read = { g ->
                val walk = g.walks.walk(uuid)?.takeIf { !it.running && it.owner != Owners.GUEST && it.owner == login(g)?.owner }
                if (walk == null || g.settings.settings.value.upload == UploadMode.NEVER) {
                    null
                } else {
                    runCatching { TrimTrack(DeviceTracks.sent(g.originals.originals(walk.owner, uuid))).suggest().reason }.getOrNull()
                }
            },
        ) { reason -> if (reason != null) mutableUi.update { it.copy(trimOffer = TrimOffer(uuid, reason)) } }

    /** The list of what friends shared was read and marked as seen: that count goes (only the server's `204` says so). */
    private fun sharedSeen() = mutableBadges.update { it.copy(sharedTrips = 0) }

    /**
     * Reads the two counts again (`GET me`): when the menu opens, after the friends screen, and at a sign in. A guest has none, and an
     * answer that is not one leaves the counts as they were.
     */
    fun refreshBadges() {
        viewModelScope.launch {
            readAndShow(
                read = { g -> login(g)?.let { it.owner to g.heard(it.token, g.social.me(it.token)) } },
            ) { answer ->
                if (answer == null) {
                    mutableBadges.value = Badges()
                    return@readAndShow
                }
                val (owner, reply) = answer
                Badges.of(reply)?.let { mutableBadges.value = it }
                if (reply.status == HttpURLConnection.HTTP_OK) takeChoices(owner, MapChoices.of(reply.body))
            }
        }
    }

    /** The account whose map choices have been shown since it came in: one time each, as the web does at its page's account. */
    private var choicesOf: Owner? = null

    /**
     * The account answered: what it has chosen in the layers panel, on any device, is what this map shows (R25a), and what it has not
     * been told yet is sent.
     */
    private fun takeChoices(
        owner: Owner,
        stored: Map<String, Any>,
    ) {
        if (owner != mutableOwner.value) return
        if (choicesOf != owner) {
            choicesOf = owner
            // Past [update]: these are no press, and nothing of them is sent back.
            val choices = graph.mapChoices.adopt(owner, stored)
            graph.settings.update { MapChoices.apply(it, choices) }
        }
        sendChoices()
    }

    private fun sendChoices() {
        viewModelScope.launch { graph.mapChoices.flush() }
    }

    /** The route being followed, with how far the person has got; null when none is. */
    val following = FollowHost.state

    private val mutableZones = MutableStateFlow<List<Zone>>(emptyList())

    /** The hidden zones. They are drawn only while one is being placed, and never leave the device. */
    val zones: StateFlow<List<Zone>> = mutableZones.asStateFlow()

    private val mutableUploadLate = MutableStateFlow<Owner?>(null)

    /** The account that has a finished trip which is late to be sent (R46, [LateUpload]), or null. */
    val uploadLate: StateFlow<Owner?> = mutableUploadLate.asStateFlow()

    private var lateJob: Job? = null

    /** Reads again when a walk has been sent, from the graph [bind] found. */
    private var sentJob: Job? = null

    /** Sends what waits while the map is seen ([sendWhatWaits]), for the graph [bind] found. */
    private var sendJob: Job? = null

    /** The map is what the person sees, with the app in front. */
    private val inView = MutableStateFlow(false)

    /** Follows the sharing of the graph [bind] found; declared before `init`, which binds the first. */
    private var sharingJob: Job? = null

    /** Moves when the trips may have changed, or time has passed without the model seeing it: what is late is looked at again. */
    private val looks = MutableStateFlow(0)

    private val mutableOwner = MutableStateFlow<Owner>(Owners.GUEST)

    /** Whose trips the lists show. */
    val owner: StateFlow<Owner> = mutableOwner.asStateFlow()

    /** Whose data the model may hold: the account it was last told of, or the one whose login the device's trips were read with. */
    private var holds: Owner = Owners.GUEST

    /** The account that was left: while its login is still on its way off the disk, it counts as none ([login]). */
    @Volatile
    private var left: Owner? = null

    /** The erase of "Remove everything" was seen (it says so until the message is taken off), and it is still under way. */
    private var sawErase = false
    private var erasing = false

    /** What [setOwner] made has been emptied since: the next one does all of it again, also for the same owner. */
    private var ownerEmptied = false

    private val mutableEmptied = MutableStateFlow(0)

    /** Moves each time what the map holds of an owner is emptied: a map kept behind a screen is then thrown away. */
    val emptied: StateFlow<Int> = mutableEmptied.asStateFlow()

    /** Moves when the lines and the lists are to be worked out again although nothing they are made of has changed. */
    private val rereads = MutableStateFlow(0)

    // Conflated: the camera obeys the latest command. A map that is not ready (the first style is still coming) must not be given a
    // queue of stale ones that it then plays one after the other.
    private val commandChannel = Channel<MapCommand>(Channel.CONFLATED)

    /** The last command the map took. One that still waits for the map is not over when the map comes to rest. */
    private var taken: MapCommand? = null

    /** Camera commands for the map. */
    val commands = commandChannel.receiveAsFlow().onEach { taken = it }

    private val mutableCamera = MutableStateFlow<CameraInfo?>(null)

    /**
     * What the map shows, kept here and not in the screen: a map view that is made anew (behind the 3D page, after the activity was
     * recreated) starts where the old one was. In memory only.
     */
    val camera: StateFlow<CameraInfo?> = mutableCamera.asStateFlow()

    /** The move the camera has been told to make and has not finished: a map that goes away in the middle of it starts it again. */
    private var unfinishedMove: MapCommand? = null

    /** The last move that framed a friend: it holds their places (D70). */
    private var friendFrame: MapCommand? = null

    /** [friendFrame] was the session's first centring, or took that over from a frame that still waited. */
    private var friendFrameFirst = false

    /** A friend's frame that the map has not taken goes when everything of the friends does. */
    private fun dropFriendFrame() {
        val frame = friendFrame ?: return
        friendFrame = null
        if (unfinishedMove === frame) unfinishedMove = null
        // The channel holds one move: taken out, and put back unless it is that one.
        val waiting = commandChannel.tryReceive().getOrNull()
        if (waiting == null) return
        if (waiting !== frame) {
            commandChannel.trySend(waiting)
        } else if (friendFrameFirst) {
            // The map never went there: the first position may centre it after all.
            centredOnce = false
        }
    }

    private fun command(next: MapCommand) {
        mapTaken()
        send(next)
    }

    /** The map goes elsewhere than to a route. Where the person is known, it is not kept back for them any longer (R46). */
    private fun mapTaken() {
        routes.movedElsewhere()
        if (mutablePosition.value != null) positionHeld = false
    }

    private fun send(next: MapCommand) {
        if (next.by == MoveBy.PERSON) landing = null
        // Whatever framed a friend is superseded.
        friendFrame = null
        unfinishedMove =
            next.takeIf {
                it is MapCommand.Fit || it is MapCommand.Follow || it is MapCommand.North || it is MapCommand.Show || it is MapCommand.Link
            }
        commandChannel.trySend(next)
    }

    /** The marked routes of the finder (`docs/map-screen.md`, "As built (the web's route finder)"). */
    val routes =
        RoutesOnMap(
            scope = viewModelScope,
            client = RouteClient({ graph.routes }, ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL), Dispatchers.Default, ::walkKept),
            position = { mutablePosition.value?.let { LonLatPoint(it.at.lon, it.at.lat) } },
            follow = ::followRoute,
            followed = { Locate.following(mutableUi.value.locate) },
            words = ::routeWords,
            previewed = ::previewed,
            lost = { favourites.lost(it.id) },
            camera = { mutableCamera.value },
            move = {
                // The next position would else take the map from the route at once.
                mutableUi.update { ui -> ui.copy(locate = Locate.fit(ui.locate)) }
                send(it)
            },
            holds = ::routeTakesMap,
            letsGo = { centredOnce = false },
            clock = SystemClock::elapsedRealtime,
        )

    /** The favourite marked routes (R51): the star of a preview, and the first group of "Mine and shared". */
    val favourites =
        Favourites(
            object : FavouritesDeps {
                override val api get() = graph.favourites
                override val store get() = graph.guestFavourites

                override suspend fun login(): Login? = withContext(Dispatchers.IO) { login(graph) }

                override suspend fun recording() = walkKept()

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = graph.refused(owner, accountDeleted)

                override fun now() = System.currentTimeMillis()
            },
            viewModelScope,
            reading = Dispatchers.Default,
        )

    /** What this person writes about the route that is looked at (`route-report-*`). */
    val reports =
        RouteReporting(
            object : ReportingDeps {
                override val api get() = graph.reports

                override suspend fun login(): Login? = withContext(Dispatchers.IO) { login(graph) }

                override suspend fun recording() = walkKept()

                override suspend fun zones() = withContext(Dispatchers.IO) { zonesNow() }

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = graph.refused(owner, accountDeleted)

                override fun language() = AppLocale.of(app).tag
            },
            viewModelScope,
        )

    /** A press on the map: true where it marked the place that a report was waiting for. */
    fun placeReport(at: LatLon): Boolean = reports.place(LonLatPoint(at.lon, at.lat))

    /** Friends' walks as they are shared with this account (D70): the map's dots and the friends screen's list. */
    val live =
        LiveFriends(
            viewModelScope,
            object : LiveDeps {
                override val api get() = graph.live

                override suspend fun login(): Login? = withContext(Dispatchers.IO) { login(graph) }

                override suspend fun recording() = walkKept()

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = graph.refused(owner, accountDeleted)

                override fun releaseFollow() = mutableUi.update { it.copy(locate = Locate.fit(it.locate)) }

                // The person pressed for it, so the frame is their look (R46), as the web's `{looks: true}`.
                override fun frame(points: List<LatLon>) {
                    // It is the session's first centring, also before the first position, which is not to take the map from it.
                    val first = !centredOnce || (friendFrame != null && friendFrameFirst)
                    centredOnce = true
                    positionHeld = false
                    fitTo(points, own = false)
                    friendFrame = unfinishedMove
                    friendFrameFirst = first
                }

                override fun cut() = dropFriendFrame()
            },
            clock = SystemClock::elapsedRealtime,
        )

    /** What others did that concerns the account (D73): the friends screen's last section. */
    val activity =
        RecentActivity(
            viewModelScope,
            object : ActivityDeps {
                override val api get() = graph.social

                override suspend fun login(): Login? = withContext(Dispatchers.IO) { login(graph) }

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = graph.refused(owner, accountDeleted)
            },
        )

    private val mutableSharing = MutableStateFlow(SharingState())

    /** Where the sharing of the person's own walk stands (D72). */
    val sharing: StateFlow<SharingState> = mutableSharing

    /** The same, with what the screens can ask of it. A choice outlives the screen it was made on: it must end somewhere. */
    val ownSharing =
        OwnSharing(
            state = sharing,
            prepare = { viewModelScope.launch { graph.sharing.prepare() } },
            share = { walk, friends, all -> viewModelScope.async { graph.sharing.share(walk, friends, all) }.await() },
            shareOnline = { walk, friends -> viewModelScope.async { graph.sharing.shareOnline(walk, friends) }.await() },
            shareLink = { walk, mask, password, route ->
                viewModelScope.async { graph.sharing.shareLink(walk, mask, password, route) }.await()
            },
            countViewers = { graph.sharing.countViewers() },
            following = FollowHost.state,
            stop = { viewModelScope.launch { graph.sharing.stop() } },
            dismiss = { viewModelScope.launch { graph.sharing.dismiss() } },
        )

    /** The weather where the map looks (R46): the chip and the forecast panel. */
    val weather =
        MapWeather(
            WeatherClient(
                scope = viewModelScope,
                api = { graph.weather },
                zones = ::zonesNow,
                memory = { WeatherMemory.of(app) },
                walking = { walkKept() != false },
            ),
        )

    /** The danger warnings on the map (R52): what applies where the map looks and along a previewed route, and the dialog. */
    val warnings = MapWarnings(viewModelScope, graph.warnings, weather.place, routes.state.map { it.open?.previewed })

    /** The precipitation radar on the map (R54). Its mode belongs to this device, outside the account's map choices. */
    val radar =
        MapRadar(
            viewModelScope,
            graph.radar,
            initial = mutableSettings.value.radar,
            remember = { mode -> if (!erasing) graph.settings.update { it.copy(radar = mode) } },
            saving = { DataSaver.on(app) },
            unavailable = {
                // The switch was pressed in the layers panel, most often, and the panel lies over the note that explains why it went.
                setLayers(false)
                say(R.string.radar_unavailable, tag = "map-note-radar-unavailable")
            },
        )

    /** The zones on their way to the database: until they are in, what is stored is not all of them. */
    private val zoneWrites = AtomicInteger()

    /**
     * The hidden zones as stored, for the weather and for a place in a report; null where they cannot be read, while one is being saved, and while "Remove
     * everything" erases them, when a read would open the storage anew.
     */
    private suspend fun zonesNow(): List<Zone>? =
        if (erasing || zoneWrites.get() > 0 || WeatherMemory.of(app).erasingNow) {
            null
        } else {
            runCatching { graph.walks.zones() }.getOrNull()
        }

    /** The camera has come to rest, with what of the map no pane covers. */
    fun cameraRested(rest: Rest) {
        if (landing?.let { sameCell(it, rest.target) } == true) landing = null
        // Before the place is taken, so that what applies there is never read as "not asked for".
        warnings.rested(rest.zoom)
        radar.rested(rest)
        // The map moving to keep the trimmer's handle in view is nobody's look at a place (R46).
        if (trimmer.state.value == null) weather.rested(rest, Locate.following(mutableUi.value.locate)) else weather.passed(rest)
    }

    /** The chip was pressed. On a phone ([alone]) the panel takes the finder's and the own list's place. */
    fun openWeather(alone: Boolean) =
        mutableUi.update {
            val listed = (it.finder || it.mine) && alone
            it.copy(
                weather = true,
                pair = null,
                menu = false,
                layers = false,
                routesView = if (it.routeSelected || it.finder && alone) RouteView.Map else it.routesView,
                mine = it.mine && !alone,
                query = if (listed) "" else it.query,
            )
        }

    fun closeWeather() = mutableUi.update { if (it.weather) it.copy(weather = false) else it }

    /**
     * A press on a half of a followed route's bar (R27): its sheet opens, or closes. [alone]: on a phone, where a list has the same room. In
     * full screen the bar is in for its news alone, and a sheet is no part of that.
     */
    fun pressPair(
        half: PairHalf,
        alone: Boolean,
    ) = mutableUi.update {
        if (it.pair == half) return@update it.copy(pair = null)
        val listed = (it.finder || it.mine) && alone
        it.copy(
            pair = half,
            fullscreen = false,
            weather = false,
            menu = false,
            layers = false,
            routesView = if (it.routeSelected || it.finder && alone) RouteView.Map else it.routesView,
            mine = it.mine && !alone,
            query = if (listed) "" else it.query,
        )
    }

    fun closePair() = mutableUi.update { if (it.pair != null) it.copy(pair = null) else it }

    /** What the favourites make of a preview's answer: a guest's row anew, and what to open in place of a lapsed outing. */
    private suspend fun previewed(
        pick: RoutePick,
        preview: RoutePreview,
    ): String? {
        favourites.renew(preview)
        viewModelScope.launch { favourites.loadIfNeeded() }
        return if ((pick as? RoutePick.Unlisted)?.favourite == true) favourites.outlived(preview.summary) else null
    }

    /**
     * The favourites are asked for when the finder is open and it is known whose they are, never while a walk is recorded, and never
     * with the app's start.
     */
    private fun watchFavourites() {
        viewModelScope.launch {
            combine(favourites.state.map { it.owner }, mutableUi.map { it.finder }, recorder.map { it.phase == Phase.IDLE }) {
                owner,
                finder,
                idle,
                ->
                owner.takeIf { finder && idle }
            }.distinctUntilChanged()
                .collect { owner -> if (owner != null) launch { favourites.load() } }
        }
    }

    /** Tells the reports which route's panel is on show: a press on the map marks no place for one that is not. */
    private fun watchReports() {
        viewModelScope.launch {
            combine(mutableUi, routes.state, recorder, browse.state) { ui, found, walk, trips ->
                found.open
                    ?.takeIf { previewOnShow(ui, found, recording = walk.phase != Phase.IDLE, reviewing = trips.review != null) }
                    ?.preview
                    ?.version
            }.distinctUntilChanged().collect(reports::look)
        }
    }

    /** The star beside the ✕: saves or removes what is previewed. It shows at once, and is said where it did not go through. */
    fun star(
        preview: RoutePreview,
        on: Boolean,
    ) {
        viewModelScope.launch { favourites.set(preview, on)?.let(::unchanged) }
    }

    /** The button of a favourite that the catalogue shows nothing of. */
    fun removeFavourite(id: String) {
        viewModelScope.launch { favourites.remove(id)?.let(::unchanged) }
    }

    /** "Try again" under a list that could not be read. */
    fun retryFavourites() {
        viewModelScope.launch { favourites.load() }
    }

    /** Says why a press changed nothing, unless the login was refused: that has its own note ([onSync]). */
    private fun unchanged(why: FavouriteTrouble) {
        if (why == FavouriteTrouble.REFUSED) return
        say(
            if (why == FavouriteTrouble.FULL) R.string.routes_favourite_full else R.string.routes_favourite_failed,
            tag = "map-note-favourite",
        )
    }

    private fun routeWords(): RouteWords {
        val context = AppLocale.words(app)
        return RouteWords(NumbersFormat.style(AppLocale.of(context).tag)) { id, args -> context.getString(id, *args) }
    }

    /**
     * Whether a walk of the person's own is not ended: the one being recorded, or one the device holds as running for the owner of
     * now ([runningWalk]). To an account, another account's that a kill left behind is invisible here (R23) and holds nothing back.
     * Null when that cannot be read, which counts as one ([RouteClient]).
     */
    private suspend fun walkKept(): Boolean? {
        if (erasing) return null
        if (recorder.value.phase != Phase.IDLE) return true
        val asked = graph
        return try {
            withContext(Dispatchers.IO) {
                val owner = login(asked)?.owner ?: Owners.GUEST
                asked.runningWalk(owner) != null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private val mapInFront = MutableStateFlow(true)

    /** Whether the map is what the person sees: behind another screen the finder asks nothing. */
    fun setInFront(on: Boolean) {
        mapInFront.value = on
    }

    private fun watchRoutes() {
        viewModelScope.launch {
            combine(mutableUi, recorder, mapInFront, following) { ui, walk, front, followed ->
                val retained = ui.routesView.active && walk.phase == Phase.IDLE
                val listing =
                    retained &&
                        front &&
                        !ui.fullscreen &&
                        ui.placing == null &&
                        followed == null &&
                        ui.routesView.step == RouteView.Step.LIST &&
                        ui.finderTab == FinderTab.PUBLIC
                listing to retained
            }.distinctUntilChanged().collect { (listing, retained) -> routes.finder.show(listing, retained) }
        }
    }

    fun cameraMoved(to: CameraInfo) {
        mutableCamera.value = to
    }

    /** The window the map last stood in. */
    private var openedIn: IntSize? = null

    /**
     * The map's view has been made (anew). It starts at [camera]; with none known, the route in front of the person is framed.
     * An opened route is fitted again in another [window] alone: coming back from another screen leaves the map where it was.
     */
    fun mapOpened(window: IntSize = IntSize.Zero) {
        val resized = window != openedIn
        openedIn = window
        val waiting = unfinishedMove
        if (waiting != null) {
            taken = null
            commandChannel.trySend(waiting)
        } else if (routes.state.value.open != null) {
            if (resized) routes.refit()
        } else if (mutableCamera.value == null) {
            val route =
                browse.state.value.review
                    ?.trip
                    ?.segments ?: following.value?.segments
            val line = route.orEmpty().flatten().map { LatLon(it.lat, it.lon) }
            if (line.isNotEmpty()) fitTo(line, own = true)
        }
    }

    private val exportChannel = Channel<ExportRequest>(Channel.BUFFERED)

    /** A file ready to be written where the person says. */
    val exports = exportChannel.receiveAsFlow()

    private val pendingExport = PendingExport()

    /**
     * The file that waits for the document picker. It is held here and not in the composable, so that a rotation or any recreation
     * while the picker is open does not lose it. Null once it was taken, or when the process died meanwhile (see [ExportHost]).
     */
    fun takeExport(): ExportRequest? = pendingExport.take()

    private fun offerExport(request: ExportRequest) {
        pendingExport.put(request)
        exportChannel.trySend(request)
    }

    private val mutableSignedIn = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var noteKey = 0L

    init {
        // A new model's map is a new load, whatever an earlier one in this process had seen (R46).
        weather.newLoad()
        bind()
        watchRoutes()
        watchFavourites()
        watchReports()
        viewModelScope.launch {
            RecordingGraph.syncEvents.collect(::onSync)
        }
        // A trip that was deleted as the last process ended is still here: it goes now, and the server is told. It is told of one that only
        // the account holds too, for which that process may not have come to ask for a round. So does what a full storage put off.
        viewModelScope.launch(Dispatchers.IO) {
            val settled = graph.owed.settle()
            val went = runCatching { graph.finishDiscards() }.getOrDefault(emptyList()).isNotEmpty()
            if (went || settled || runCatching { graph.hasDiscards() }.getOrDefault(false)) graph.scheduleUpload(app)
            if (went || settled) refresh()
        }
        // Record, or a walk that was to be taken up, found no room: there is no recording to show it. The next look may try again.
        viewModelScope.launch {
            RecordingHost.noRoom.collect {
                restoreGate.failed()
                sayNoRoom()
            }
        }
        // Stop in the follow's notification is the person's, as in the bar; the app's own endings of a follow are not told here.
        viewModelScope.launch { FollowHost.personStops.collect { dropLinkWalk() } }
        // Recheck held cells, route starts and both Yr links when a zone changes (R46).
        viewModelScope.launch { mutableZones.collect { weather.zonesChanged() } }
        viewModelScope.launch {
            // The recording ended (Save, Stop, a restart's end): the lists and My tracks are read again.
            var was = Phase.IDLE
            var walked: String? = null
            recorder.collect { state ->
                // Friends are put away while a walk is recorded, as on the web.
                live.setRecording(state.phase != Phase.IDLE)
                // The next walk starts: the offer about the last one goes, and so does a link's walk that waits, which is not to be
                // followed once this one ends.
                if (was == Phase.IDLE && state.phase != Phase.IDLE) {
                    dropTrimOffer()
                    dropLinkWalk()
                }
                walked = state.walk?.uuid ?: walked
                if (was != Phase.IDLE && state.phase == Phase.IDLE) {
                    walked?.let(::offerTrimOf)
                    // The walk's originals are final now: the lines drawn from them are read once more.
                    browse.invalidateDevice()
                    refresh()
                    // Somebody signed in during a guest's walk: only now can it be asked about, and it is in no list until then (R10a).
                    val owner = mutableOwner.value
                    if (owner != Owners.GUEST) viewModelScope.launch { askAdopt(owner) }
                }
                was = state.phase
            }
        }
        viewModelScope.launch {
            // A friend is shown only on a map that is free for it, as on the web (no zone, route, review, finder or own list).
            combine(mutableUi, FollowHost.state, browse.state, recorder) { ui, route, trips, walk ->
                ui.placing == null && !ui.routesView.active && !ui.mine && route == null && trips.review == null && walk.phase == Phase.IDLE
            }.distinctUntilChanged().collect(live::setFree)
        }
        viewModelScope.launch {
            // The trimmer belongs to the review it was opened in.
            browse.state
                .map { it.review?.uuid }
                .distinctUntilChanged()
                .collect { uuid ->
                    if (uuid != trimmer.state.value?.uuid) trimmer.close()
                    // A deletion or revoked share can end the review without a press on Back or Close.
                    if (uuid == null && mutableUi.value.routesView.step == RouteView.Step.REVIEW) cards.reviewed(back = false)
                }
        }
        viewModelScope.launch {
            // What the finder's groups and My tracks are made of: they are worked out again only when one of those changes (not at each
            // step of a play or of the heat), and the device is read for them off the main thread.
            val made = browse.state.map { Made(it.ghosts, it.listed, it.pictures, it.away, it.shared) }.distinctUntilChanged()
            combine(made, mutableTrips, mutableVisibility, rereads) { parts, trips, shown, again -> listOf(parts, trips, shown, again) }
                .distinctUntilChanged()
                .collectLatest { readLines() }
        }
        viewModelScope.launch {
            // What whoever asked is told of the route: a toast for each time they leave it, and one when they are back (R27).
            var strays = 0
            var returns = 0
            FollowHost.state.collect { state ->
                val (left, back) = (state?.strays ?: 0) to (state?.returns ?: 0)
                if (left > strays) say(R.string.map_follow_off_route, tag = "map-follow-off")
                if (back > returns) say(R.string.map_follow_back_on_route, tag = "map-note-follow-back")
                strays = left
                returns = back
                // One that full screen holds back is no longer so, once they are back or off again, or follow no more.
                if (state?.seen?.off != false) drop("map-note-follow-back")
                if (state?.seen?.off != true) drop("map-follow-off")
            }
        }
        viewModelScope.launch {
            // The service could not go on (the system refused it, or the position stopped): the bar is gone, and the person is told. The
            // value there when the screen began is an old one, and the alert notification is what told them then.
            FollowHost.lastEvent.drop(1).collect {
                if (it ==
                    FollowEvent.FAILED
                ) {
                    say(R.string.map_follow_failed, tag = "map-note-follow-failed")
                }
            }
        }
    }

    /**
     * The one rule for what is read of the device or the server for the map. Nothing is read while "Remove everything" erases them (a
     * read would open the storage anew; [reload] reads when that is over), and what was asked for before an emptying ([emptied]) is
     * not shown after it. [read] runs off the main thread on the graph it was asked of; [show] runs on the main thread, where the
     * emptying happens too.
     */
    private suspend fun <T> readAndShow(
        read: suspend (RecordingGraph) -> T,
        show: suspend (T) -> Unit,
    ) {
        if (erasing) return
        val before = mutableEmptied.value
        val asked = graph
        val found = withContext(Dispatchers.IO) { read(asked) }
        if (before == mutableEmptied.value) show(found)
    }

    /** The stored login, unless it is the one of an account that was left and is still on its way off the disk. */
    private suspend fun login(of: RecordingGraph): Login? = of.login.current()?.takeIf { it.owner != left }

    /** Works out the finder's groups and My tracks. */
    private suspend fun readLines() =
        readAndShow(read = { login(it)?.owner }) { login ->
            // Noted before the lines are read: a log out while they are has this account to empty.
            if (login != null) holds = login
            // My tracks can open as soon as Save returns. Publish the rows before reading
            // the recorded fixes for the map, which can take time on a long walk.
            readAndShow(read = { browse.finderRows() }) { mutableGroups.value = it }
            readAndShow(read = { browse.tracksView() }) { mutableTracks.value = it }
        }

    /** The parts of the trips' state that the finder's groups are made of. */
    private data class Made(
        val ghosts: List<no.turlink.app.trips.Ghost>,
        val listed: List<no.turlink.app.trips.ListedTrip>,
        val pictures: Map<String, List<List<LonLatPoint>>>,
        val away: Map<String, Double>,
        val shared: List<no.turlink.app.trips.SharedListed>,
    )

    /**
     * Follows what the late note is made of (R46): the account, the upload mode, the network and the walks. It runs as long as
     * the model does, so a network that is lost while the map is not shown still starts the wait over.
     */
    private fun watchUploads() {
        lateJob?.cancel()
        val g = graph
        val late = LateUpload(g.walks, g.clock)
        val canSend =
            combine(g.settings.settings, g.connection) { kept, network ->
                kept.upload != UploadMode.NEVER && network.usable(kept.network)
            }.distinctUntilChanged()
        lateJob =
            viewModelScope.launch {
                combine(mutableOwner, canSend, g.uploader.settled, looks) { owner, can, _, _ -> owner to can }
                    .collectLatest { (owner, can) ->
                        late.watch(owner, can) { isLate -> mutableUploadLate.value = if (isLate) owner else null }
                    }
            }
        sentJob?.cancel()
        // A walk is sent: what waited for that (R44, R45) reads it again.
        sentJob =
            viewModelScope.launch {
                g.uploader.settled
                    .drop(1)
                    .collect { refresh() }
            }
        sendJob?.cancel()
        sendJob = viewModelScope.launch { inView.collectLatest { if (it) sendWhatWaits(g.uploader) } }
    }

    /** The map is in front of the person again: time the phone slept through is counted. */
    fun lookAtUploads() = looks.update { it + 1 }

    fun setInView(on: Boolean) {
        inView.value = on
    }

    /**
     * A round of the upload when the map comes into view, and one each time the pause after a failure is over (R11). The system's own
     * rounds are the net under it, and can be many minutes away when they have failed for a while.
     */
    private suspend fun sendWhatWaits(uploader: Uploader) {
        // A round that has begun is not cut off by another screen: what it is sending would only have to go again.
        suspend fun round() = viewModelScope.launch(Dispatchers.IO) { uploader.tick() }.join()
        round()
        uploader.state
            .map { state -> state.retryAtMs.takeIf { state.status == SyncState.Status.WAITING } }
            .distinctUntilChanged()
            .filterNotNull()
            .collect { until ->
                delay(until - graph.clock.now())
                round()
            }
    }

    /** What an earlier failure made wait goes at once: the network came back, or somebody signed in. */
    private fun sendAfresh() {
        val g = graph
        viewModelScope.launch(Dispatchers.IO) {
            g.uploader.sendAfresh()
            // The net under it, should the app be closed before it is through.
            runCatching { g.scheduleUpload(app) }
        }
    }

    private fun forgetLate(left: Owner) {
        val g = graph
        viewModelScope.launch { LateUpload(g.walks, g.clock).forget(left) }
    }

    /** Where the sharing of the walk at hand stands (D72), from the graph of now. */
    private fun watchSharing() {
        sharingJob?.cancel()
        val current = graph.sharing
        sharingJob =
            viewModelScope.launch {
                recorder
                    .map { it.phase to it.walk?.uuid }
                    .distinctUntilChanged()
                    .collectLatest {
                        current.refresh()
                        coroutineScope {
                            // "Sharing" on the screen ends when the server's last answer does, also while a request is out.
                            launch { current.watch() }
                            current.state.collect { mutableSharing.value = it }
                        }
                    }
            }
    }

    /** Follows the settings of the process's current graph (the graph is made again after "Remove everything"). */
    private fun bind() {
        warnings.bind(graph.warnings)
        radar.bind(graph.radar)
        watchUploads()
        watchSharing()
        settingsJob?.cancel()
        val store = graph.settings
        val choices = graph.trackChoices.choices
        settingsJob =
            viewModelScope.launch {
                launch {
                    graph.connection
                        .map { it.online }
                        .distinctUntilChanged()
                        .collect { online ->
                            live.setOnline(online)
                            activity.setOnline(online)
                            if (online) {
                                sendAfresh()
                                MapRetry.shared.networkBack()
                                routes.finder.online()
                                if (mutableUi.value.finder) launch { favourites.loadIfNeeded() }
                                // The account's choices were not to be had without a network, and what was chosen then is not sent.
                                if (mutableOwner.value != Owners.GUEST) refreshBadges()
                            }
                        }
                }
                launch {
                    combine(store.settings, choices, mutableOwner) { kept, chosen, owner ->
                        TrackVisibility(kept.tracks, chosen[owner].orEmpty())
                    }.collect { mutableVisibility.value = it }
                }
                var last: Triple<Boolean, Boolean, Boolean>? = null
                store.settings.collect {
                    mutableSettings.value = it
                    showSettings()
                    // Another switch of the map's trips: the last view is asked again at once (a heatmap just switched on has no wait).
                    val now = Triple(visibilityNow().any, it.heat, it.heatFriends)
                    if (last != null && last != now) browse.refresh()
                    last = now
                }
            }
    }

    /**
     * The person ended a friendship themself (Remove, or Block of a friend): what the device and the screen kept of friends' trips goes,
     * and the menu's count of what friends shared with it (D31, D35).
     */
    suspend fun forgetFriends() {
        // A friend who may no longer see the walk is taken from its audience, or ends the sharing, at once.
        viewModelScope.launch { graph.sharing.friendsChanged() }
        live.reload()
        browse.forgetFriends()
        mutableBadges.update { it.copy(sharedTrips = 0) }
        refresh()
    }

    /**
     * The session as it is now, told whether or not the map is in front. **Leaving an account** and **"Remove everything"** empty what
     * the map holds of the one before, at once and not only when the map is next shown: the lines, the lists, the review and the
     * following, and, when the map is covered ([mapCovered]), where it looked and where the person was. The hidden zones are the
     * device's (R23): only "Remove everything" takes them. After an erase everything is read again from the new graph.
     */
    fun sessionNow(
        account: AccountUiState,
        mapCovered: Boolean,
    ) {
        if (account is AccountUiState.Starting) return
        val signedOut = account as? AccountUiState.SignedOut
        val erased = signedOut?.message == AccountMessage.DeviceErased
        if (erased && !sawErase) {
            erasing = true
            dropAll(mapCovered)
        }
        sawErase = erased
        if (erasing) {
            if (signedOut?.busy == true) return
            erasing = false
            reload()
            favourites.setOwner(Owners.GUEST)
            reports.setOwner(Owners.GUEST)
            return
        }
        val had = holds
        val now = (account as? AccountUiState.SignedIn)?.let { Owners.account(it.user.id) } ?: Owners.GUEST
        ownedBy(now)
        holds = now
        if (now != Owners.GUEST) left = null
        // Another's favourites are never this one's (R51), nor the friends another has (D70) and what they did (D73).
        favourites.setOwner(now)
        reports.setOwner(now)
        live.setOwner(now)
        activity.setOwner(now)
        viewModelScope.launch { graph.sharing.refresh() }
        if (had != Owners.GUEST && had != now) {
            mutableUi.update { it.copy(adopt = null) }
            left = had
            choicesOf = null
            forgetLate(had)
            empty(mapCovered)
            // A read that is started from here on is of the new owner, never of the one who left.
            mutableOwner.value = now
            browse.belongTo(now)
            mutableTrips.value = emptyList()
            mutableBadges.value = Badges()
            // What was being read for the one before is dropped, so the new owner's is read here: the map may not come in front.
            refresh()
            rereads.update { it + 1 }
        }
    }

    /** Whose session it was last told to be; null until it is first known. */
    private var sessionOwner: Owner? = null

    /**
     * Another owner ends what a view link showed and asked, after a sign-in or a log out too, and also with the map in front. The
     * session becoming known at the start is no change: a link may have started the app.
     */
    private fun ownedBy(owner: Owner) {
        if (sessionOwner != null && sessionOwner != owner) {
            // A local search may contain a walk name, including while a private list stays on screen.
            mutableUi.update { it.copy(query = "") }
            dropTrimOffer()
            warnings.close()
            dropLinkLayers()
            dropLinkWalk()
        }
        sessionOwner = owner
    }

    private fun dropLinkLayers() {
        linkLayers = LinkLayers()
        showSettings()
    }

    /** "Remove everything" has begun: all that is held in memory goes at once, and nothing is read or written on the device. */
    private fun dropAll(mapCovered: Boolean) {
        lateJob?.cancel()
        sendJob?.cancel()
        // A link that still waits for the storage is not applied to the device that is made new.
        cancelLink()
        mailed?.cancel()
        letPositionGo()
        holds = Owners.GUEST
        // Nobody's from here: what a later link shows is not ended by being told so again.
        sessionOwner = Owners.GUEST
        left = null
        favourites.wipe()
        reports.wipe()
        live.forget()
        activity.forget()
        // The recording that the erase drops goes idle: that is not to reach for the storage, which [reload] binds anew.
        sharingJob?.cancel()
        mutableSharing.value = SharingState()
        // Before the zones are emptied below: an empty list would say that nothing is hidden.
        weather.forget()
        warnings.drop()
        radar.drop()
        empty(mapCovered)
        mutableOwner.value = Owners.GUEST
        mutableTrips.value = emptyList()
        mutableZones.value = emptyList()
        mutableBadges.value = Badges()
        mutableUi.value = MapUi()
        browse.drop()
    }

    private fun empty(mapCovered: Boolean) {
        ownerEmptied = true
        mutableTracks.value = TracksView(emptyList(), emptyList(), emptyList())
        mutableGroups.value = null
        mutableUploadLate.value = null
        dropWalkShared()
        trimmer.drop()
        dropTrimOffer()
        // The two questions name a trip.
        mutableUi.update { it.copy(renameAsk = null, deleteAsk = null, query = "") }
        listReadMs = 0
        // A camera that is cleared is not to be taken back by what was looked at.
        if (mapCovered) {
            routes.movedElsewhere()
            // Wait for the new owner's map before a retained public list can resume.
            routes.opening()
        }
        // What somebody typed and found is not the next one's to see.
        if (mutableUi.value.routesView.selection || mutableUi.value.routesView.step == RouteView.Step.REVIEW) setFinder(false)
        routes.finder.restart()
        // Nor what a link showed.
        dropLinkLayers()
        if (mapCovered) {
            mutablePosition.value = null
            mutableCamera.value = null
            unfinishedMove = null
            heading = null
            centredOnce = false
            weather.moveForgotten()
            // A move that waited for the map to come back would take it where the one before was.
            commandChannel.tryReceive()
        }
        mutableEmptied.update { it + 1 }
    }

    /** The device was erased or the account changed: everything is read again from the new graph. */
    fun reload() {
        linkLayers = LinkLayers()
        dropWalkShared()
        bind()
        browse.reset()
        mutableUi.update { MapUi(layers = false) }
        mutableBadges.value = Badges()
        mutableTrips.value = emptyList()
        mutableZones.value = emptyList()
        refresh()
        refreshBadges()
        viewModelScope.launch { browse.refresh() }
        rereads.update { it + 1 }
    }

    private fun onSync(event: SyncEvent) {
        when (event) {
            is SyncEvent.KeptAsNew -> say(R.string.map_trips_deleted_while_recording, tag = "map-note-kept-as-new")
            is SyncEvent.Failed -> say(R.string.map_error_upload_failed, tag = "map-note-upload-failed")
            is SyncEvent.Gone -> say(R.string.map_error_trip_gone, tag = "map-note-trip-gone")
            is SyncEvent.SignInNeeded -> say(R.string.map_error_sign_in_again, tag = "map-note-sign-in-again")
            is SyncEvent.AccountDeleted -> Unit
            is SyncEvent.Finished -> {
                if (event.owner != mutableOwner.value || mutableUi.value.savedWalk?.uuid != event.uuid) return
                mutableUi.update { it.copy(savedWalk = it.savedWalk?.finished(event)) }
            }
        }
        refresh()
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Notes

    private fun nextKey() = ++noteKey

    /** Says a line (the contract's toast). */
    fun say(
        @StringRes res: Int,
        args: List<Any> = emptyList(),
        tag: String,
    ) = post(Note.Text(res, args, tag, nextKey()))

    fun sayPlural(
        @PluralsRes res: Int,
        count: Int,
        tag: String,
    ) = post(Note.Plural(res, count, tag, nextKey()))

    /**
     * One note at a time, and the newest has the place. In full screen a note that waits has not been seen, so it does not give way for
     * good: it is [MapUi.held] while one that does not wait has the place.
     */
    private fun post(next: Note) =
        mutableUi.update { ui ->
            val shown = ui.note
            when {
                !ui.fullscreen -> ui.copy(note = next)
                !next.waits -> ui.copy(note = next, held = shown?.takeIf { it.waits } ?: ui.held)
                shown == null || shown.waits -> ui.copy(note = next)
                else -> ui.copy(held = next)
            }
        }

    fun noteSeen(key: Long) = mutableUi.update { if (it.note?.key == key) it.copy(note = it.held, held = null) else it }

    /** Takes back a note that waits and is no longer true. */
    private fun drop(tag: String) =
        mutableUi.update {
            val held = it.held?.takeIf { note -> note.tag != tag }
            if (it.note?.tag == tag) it.copy(note = held, held = null) else it.copy(held = held)
        }

    /**
     * The welcome after a sign-in (`map-note-welcome`, D41): [firstName] only, never the e-mail or the username beside a name. It never
     * replaces the note of a walk stopped because the account changed: that one is the person's to read.
     */
    fun welcome(firstName: String) {
        if (mutableUi.value.note?.tag == "map-note-account-changed") return
        say(R.string.map_note_welcome, listOf(firstName), tag = "map-note-welcome")
    }

    /** The "Not ready yet" of Draw route and Add GPX tracks (R40). */
    fun notReady() = say(R.string.map_note_not_ready, tag = "map-note-not-ready")

    // ----------------------------------------------------------------------------------------------------------------
    // The panes

    fun setMenu(open: Boolean) {
        mutableUi.update { it.copy(menu = open, layers = if (open) false else it.layers) }
        // The counts on the menu are read as it opens, so a request that came meanwhile is on it.
        if (open) refreshBadges()
    }

    /** A tap on Layers opens or closes the options. Only a choice in the panel changes the base map (R35). */
    fun toggleLayers() = setLayers(!mutableUi.value.layers)

    /** Opening the panel makes room by closing the bottom bar's sheet. */
    fun setLayers(open: Boolean) = mutableUi.update { it.copy(layers = open, pair = it.pair.takeUnless { open }) }

    /** What is open now that a tap outside it closes: the forecast (R46) and the layers panel (R35). */
    internal fun closedByTap(): Set<TapClosed> =
        mutableUi.value.let { now ->
            setOfNotNull(TapClosed.FORECAST.takeIf { now.weather }, TapClosed.LAYERS.takeIf { now.layers })
        }

    internal fun closeByTap(what: Set<TapClosed>) {
        if (TapClosed.FORECAST in what) closeWeather()
        if (TapClosed.LAYERS in what) setLayers(false)
    }

    /** The map itself was tapped. True where that closed something: the tap then opens no warned area under it (R52). */
    fun mapTapped(): Boolean = closedByTap().also(::closeByTap).isNotEmpty()

    /** The full screen button (R38). A credits box opened by hand is shut by it, and stays shut. */
    fun setFullscreen(on: Boolean) =
        mutableUi.update {
            it.copy(
                fullscreen = on,
                menu = false,
                layers = false,
                credits = it.credits && !on,
                pair = it.pair.takeUnless { on },
                routesView = if (on && it.routesView.selection) RouteView.Map else it.routesView,
            )
        }

    /** Full screen ends because the person is taken elsewhere: a trip is opened, or a link opens another screen (R38). */
    fun endFullscreen() = mutableUi.update { it.copy(fullscreen = false) }

    /** One route or trip chosen at a place. The incoming link and list entry points skip the card. */
    internal val cards = RouteCards(mutableUi, routes, ::routeWords, { openReview(it) }, { mutableCamera.value }, ::send)

    /** Close always returns to the map. Find always returns to the last list. */
    fun dismissFinder() = cards.close()

    fun setFinder(open: Boolean) {
        if (open && !mutableUi.value.finder) routes.opening()
        if (mutableUi.value.routesView.selection || !open) routes.finder.clearSpot()
        mutableUi.update {
            it.copy(
                routesView = if (open) RouteView.List else RouteView.Map,
                finderLevel = FinderLevel.HALF,
                mine = false,
                menu = false,
                query = "",
                pair = it.pair.takeUnless { open },
            )
        }
        if (open && mutableUi.value.finderTab == FinderTab.MINE && !erasing) viewModelScope.launch { browse.loadFinder() }
    }

    /** A link or About the trip has no list to search or to return to. */
    private fun openById(full: Boolean = false) {
        routes.finder.clearSpot()
        mutableUi.update {
            it.copy(
                routesView = RouteView.Map.open().height(full),
                mine = false,
                menu = false,
                pair = null,
            )
        }
    }

    /** Keep the list height while details are open, so Back finds the same rows. */
    fun finderLevel(level: FinderLevel) {
        mutableUi.update { it.copy(finderLevel = level) }
    }

    fun setFinderTab(tab: FinderTab) {
        if (mutableUi.value.finderTab == tab) return
        // A tab owns its open row. No report pick, line or pending detail survives a change of tab.
        if (mutableUi.value.routesView.selection) setFinder(true) else routes.finder.closeFavourite()
        mutableUi.update { it.copy(finderTab = tab, query = "") }
        // This view opens on what the device holds, and the server's answers are added as they come (R39).
        if (tab == FinderTab.MINE && !erasing) viewModelScope.launch { browse.loadFinder() }
    }

    /** "Mine spor" opens and closes. It opens on what the device holds, and every trip of the account is added as it comes. */
    fun setMine(open: Boolean) {
        mutableUi.update {
            it.copy(mine = open, routesView = RouteView.Map, menu = false, query = "", pair = it.pair.takeUnless { open })
        }
        if (open && !erasing) viewModelScope.launch { browse.loadFinder(everything = true) }
    }

    fun setQuery(text: String) = mutableUi.update { it.copy(query = text) }

    fun setTilesFailed(failed: Boolean) = mutableUi.update { if (it.tilesFailed == failed) it else it.copy(tilesFailed = failed) }

    fun setPermission(note: PermissionNote?) =
        mutableUi.update { it.copy(permission = note, restoreAfterPermission = it.restoreAfterPermission && note != null) }

    fun update(change: (DeviceSettings) -> DeviceSettings) {
        if (erasing) return
        // What is pressed is the person's: it leaves what a view link laid over it, by whatever row or switch it was pressed.
        val laid = linkLayers
        linkLayers = laid.without(change)
        val before = graph.settings.settings.value
        graph.settings.update(change)
        val stored = graph.settings.settings.value
        mutableSettings.value = stored
        showSettings()
        // A signed-in person's choices in the layers panel, and the settings' row for the map, follow the account (R25a). What a
        // press takes over from a link is chosen too: the device may have had that value already, and the account has not.
        val pressed = MapChoices.pressed(before, stored) + MapChoices.under(laid.goneIn(linkLayers), stored)
        if (pressed.isNotEmpty()) {
            graph.mapChoices.chose(mutableOwner.value, pressed)
            sendChoices()
        }
        // The system's rounds follow the upload mode and the network setting (R25).
        viewModelScope.launch(Dispatchers.IO) { graph.scheduleUpload(app) }
    }

    fun setLayer(layer: MapLayer) = update { it.copy(layer = layer) }

    /** A switch of the map details in the layers panel (R35): the one that was pressed is saved, not what a link shows of the others. */
    fun setDetails(details: MapDetails) {
        val shown = settings.value.details
        val paths = details.paths.takeIf { it != shown.paths }
        val contours = details.contours.takeIf { it != shown.contours }
        val huts = details.huts.takeIf { it != shown.huts }
        val peaks = details.peaks.takeIf { it != shown.peaks }
        update {
            it.copy(
                paths = paths ?: it.paths,
                contours = contours ?: it.contours,
                huts = huts ?: it.huts,
                peaks = peaks ?: it.peaks,
            )
        }
    }

    /** The menu's theme button (`map-theme`): the chosen one is kept on the device, as the settings' choice is. */
    fun setTheme(theme: ThemeChoice) = update { it.copy(theme = theme) }

    /** The credits' button and the OK of their box (R42). An OK on Satellite's is kept: they start as the button from then on. */
    fun setCredits(open: Boolean) {
        mutableUi.update { it.copy(credits = open) }
        if (!open && settings.value.layer == MapLayer.SATELLITE) update { it.copy(creditsRead = true) }
    }

    /** Every one of the person's own trips on the map, or none: what was chosen for single ones is forgotten. */
    fun setTracks(on: Boolean) {
        if (erasing) return
        graph.trackChoices.forget(mutableOwner.value)
        update { it.copy(tracks = on) }
    }

    /** One trip on the map or off it, whatever the others do. */
    fun showTrack(
        uuid: String,
        shown: Boolean,
    ) {
        val none = !visibilityNow().any
        graph.trackChoices.choose(mutableOwner.value, uuid, shown)
        // The first line anyone wants to see: the view's lines have not been asked for yet.
        if (none && shown) viewModelScope.launch { browse.refresh() }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The position and the camera

    private var centredOnce = false

    /**
     * Where the app's own jump to the person is headed, while it has not come to rest: until then a move that follows them
     * there is still that jump (R46). The fingers, something the person chooses, or a position in another cell end it.
     */
    private var landing: LatLon? = null

    fun onPosition(position: Position?) {
        mutablePosition.value = position
        val at = position?.at ?: return
        if (mutableUi.value.finder && mutableUi.value.finderTab == FinderTab.MINE) viewModelScope.launch { browse.positionChanged(at) }
        val placing = mutableUi.value.placing != null
        // The first position of the session takes the map there once (the map opens on the whole of Norway), and does not follow.
        val first = !centredOnce
        centredOnce = true
        // That jump, and the one to the position a zone was waiting to be placed at, are the app's own (R46), also where the map
        // follows.
        if (landing?.let { !sameCell(it, at) } == true) landing = null
        if (first || (placing && placingNeedsPosition)) {
            placingNeedsPosition = false
            landing = at
            command(followTo(at, own = true, level = placing, closer = true))
        }
        if (Locate.following(mutableUi.value.locate)) {
            val starts = closerWithNext
            closerWithNext = false
            command(followTo(at, own = false, closer = starts))
        }
    }

    /**
     * Following has started with no way to the person yet, so the next position brings a map that is far out closer. Read only while
     * the map follows, and said anew each time that starts.
     */
    private var closerWithNext = false

    /** A walk or a route started and is followed. A map that follows already keeps the zoom the person chose (D87). */
    private fun followPerson() {
        if (!Locate.following(mutableUi.value.locate)) closerWithNext = true
        mutableUi.update { it.copy(locate = Locate.start(it.locate)) }
    }

    /** The way the person faces (from true north), while the map turns with them. Not kept past that. */
    private var heading: Double? = null

    /**
     * The move to [at] in the mode that is on. A move that was putting north up or coming [closer] goes on doing so: the next position
     * must not stop it.
     */
    private fun followTo(
        at: LatLon,
        own: Boolean,
        level: Boolean = false,
        closer: Boolean = false,
    ): MapCommand.Follow {
        val apps = own || landing?.let { sameCell(it, at) } == true
        val waiting = unfinishedMove
        val near = closer || (waiting as? MapCommand.Follow)?.closer == true
        if (mutableUi.value.locate == LocateMode.FACING) return MapCommand.Follow(at, bearing = heading, own = apps, closer = near)
        val flat = level || waiting is MapCommand.North || (waiting as? MapCommand.Follow)?.level == true
        return MapCommand.Follow(at, level = flat, own = apps, closer = near)
    }

    /** The compass, listened to only while the map turns with the person. */
    fun onHeading(degrees: Double) {
        if (mutableUi.value.locate != LocateMode.FACING) return
        heading = degrees
        // The person asked for the map to turn with them: each turn is theirs.
        mutablePosition.value?.at?.let { command(followTo(it, own = false)) }
    }

    /** The Locate tool: with a position the camera follows it, and turns or stops turning with the person; the permission question is the screen's. */
    fun locate() {
        // Here too, not only where the permission is asked for: with the permission given the screen comes straight to this.
        dropLinkWalk()
        live.cancelShow()
        val before = mutableUi.value.locate
        heading = null
        landing = null
        mutableUi.update { it.copy(locate = Locate.press(it.locate, HeadingFeed.available(app))) }
        val at = mutablePosition.value?.at
        val starts = !Locate.following(before)
        if (at == null) {
            if (starts) closerWithNext = true
            say(R.string.map_note_no_position, tag = "map-note-no-position")
        } else {
            closerWithNext = false
            command(followTo(at, own = false, level = before == LocateMode.FACING, closer = starts))
        }
    }

    /** The compass button: north up and flat again. The map goes on following the person, and no longer turns with them. */
    fun north() {
        mutableUi.update { it.copy(locate = Locate.north(it.locate)) }
        command(MapCommand.North)
    }

    /** A pan, a pinch, a turn or a tilt by the person lets go of the position. */
    fun gesture() {
        live.cancelShow()
        landing = null
        mapTaken()
        mutableUi.update { if (Locate.following(it.locate)) it.copy(locate = Locate.gesture(it.locate)) else it }
    }

    fun zoom(inwards: Boolean) {
        command(if (inwards) MapCommand.ZoomIn else MapCommand.ZoomOut)
    }

    /** "Zoom out to see more" on the radar's strip (R54): round the middle the map has. */
    fun widenForRadar() = command(MapCommand.ZoomTo(MapRadar.WIDE))

    /** Fit (R38) keeps a review independent of nearby tracks and the current location. */
    fun fit() {
        val state = recorder.value
        val review = browse.state.value.review
        if (state.phase == Phase.IDLE && review != null) {
            review.trip?.let { frameReview(it, own = false) }
            return
        }
        val shown = tracks.value.lines.map { line -> line.map { LatLon(it.lat, it.lon) } }
        val target = Fit.target(state.line, shown, position.value?.at)
        mutableUi.update { it.copy(locate = Locate.fit(it.locate)) }
        if (target != null) command(MapCommand.Fit(target, own = false))
    }

    /** An entirely hidden walk has no bounds. A remote recording may have a single visible fix. */
    internal fun frameReview(
        trip: ReviewTrip,
        own: Boolean,
    ) {
        val line = trip.segments.flatten().map { LatLon(it.lat, it.lon) }
        if (line.isNotEmpty()) {
            fitTo(line, own)
        } else if (trip.running) {
            trip.samples
                .firstOrNull()
                ?.at
                ?.let { fitTo(listOf(LatLon(it.lat, it.lon)), own) }
        }
    }

    /** Frames [points] (a trip chosen in the finder); [own]: the app's own framing, no choice of the person's (R46). */
    fun fitTo(
        points: List<LatLon>,
        own: Boolean,
    ) {
        mutableUi.update { it.copy(locate = Locate.fit(it.locate)) }
        command(MapCommand.Fit(FitTarget(points, Fit.MAX_ZOOM), own))
    }

    /** The map is about to take itself to [centre], to keep the trimmer's handle in view: nobody's look at a place (R46). */
    fun cameraCarries(centre: LatLon) = weather.carries(centre)

    /** A link preserves the visible [centre] so the camera can move without requesting weather again (R46). */
    fun cameraKeeps(centre: LatLon) = weather.keeps(centre)

    /** A move of the camera was broken off at [centre], before it had arrived (R46). */
    fun cameraBrokeOff(centre: LatLon) = weather.brokeOff(centre)

    // ----------------------------------------------------------------------------------------------------------------
    // The device's data

    /** Whose trips are shown. Called when the signed-in account changes. */
    fun setOwner(owner: Owner) {
        // The map can come in front while "Remove everything" is still at work (Back from the settings); [reload] follows it.
        if (erasing) return
        ownedBy(owner)
        favourites.setOwner(owner)
        reports.setOwner(owner)
        live.setOwner(owner)
        activity.setOwner(owner)
        // The question was for the account that was asked.
        mutableUi.update { it.copy(adopt = it.adopt?.takeIf { asked -> asked.owner == owner }) }
        if (mutableOwner.value != owner || ownerEmptied) takeOwner(owner)
        // Only now: what waits for the account must come after the reset above, which refuses a follow on its way.
        ownerTold.value = true
    }

    private fun takeOwner(owner: Owner) {
        ownerEmptied = false
        if (owner != Owners.GUEST) {
            left = null
        } else if (holds != Owners.GUEST) {
            left = holds
        }
        if (holds != Owners.GUEST && holds != owner) forgetLate(holds)
        holds = owner
        mutableOwner.value = owner
        choicesOf = null
        // Another account: nothing of the old one's trips stays on the screen, no answer on its way may write, and what the device kept
        // for the new one is shown at once (D31). The route that this owner follows already goes on.
        browse.belongTo(owner)
        rereads.update { it + 1 }
        // The old account's counts are not the new one's.
        mutableBadges.value = Badges()
        refreshBadges()
        viewModelScope.launch { browse.activate() }
        viewModelScope.launch {
            // A walk locked to another account is not this person's: the recording stops (R23). A login that ended elsewhere is no
            // reason to stop one: it goes on, and is sent after the next login. Log out has ended it itself.
            val another = owner != Owners.GUEST && recorder.value.phase != Phase.IDLE
            if (another && RecordingHost.recorder.value?.stopIfNotOf(owner) == true) {
                say(R.string.map_note_account_changed, tag = "map-note-account-changed")
            }
            refresh()
            listReadMs = 0
            followTrips()
            if (owner != Owners.GUEST) {
                askAdopt(owner)
                sendAfresh()
            }
            mutableSignedIn.tryEmit(Unit)
        }
    }

    /**
     * The one question about what a guest left (R10a): the finished trips that the account has not said no to, and the favourites saved
     * since it was last asked, those not while a walk is recorded. It is asked at a sign-in, at a start of the app, and when a walk ends.
     */
    private suspend fun askAdopt(owner: Owner) =
        readAndShow(
            read = { g ->
                // With a database that cannot be read nothing is asked; the next sign-in asks.
                runCatching {
                    g.library.adoptable(owner) to askableFavourites(g.guestFavourites.read(), g.library.favouritesAskedUntil(owner))
                }.getOrDefault(emptyList<String>() to null)
            },
        ) { (walks, saved) ->
            val asked = saved?.takeIf { walkKept() != true }
            if ((walks.isNotEmpty() || asked != null) && owner == mutableOwner.value) {
                mutableUi.update { it.copy(adopt = AdoptAsk(owner, walks, asked)) }
            }
        }

    /** Reads the trips, the lines and the zones again, and looks at whether a trip is late to be sent. */
    fun refresh() {
        lookAtUploads()
        viewModelScope.launch {
            val owner = mutableOwner.value
            readAndShow(
                read = { g ->
                    runCatching { g.walks.walks(owner) }.getOrDefault(emptyList()) to
                        runCatching { g.walks.zones() }.getOrDefault(emptyList())
                },
            ) { (walks, zones) ->
                mutableZones.value = zones
                // Another owner meanwhile: the rest is not theirs to see.
                if (owner == mutableOwner.value) {
                    mutableTrips.value = walks.map { TripRow(it, it.running) }
                }
            }
        }
    }

    private val restoreGate = RestoreGate { System.currentTimeMillis() }

    /**
     * After a kill, a walk the device holds as running is taken up again where the app is in front (R15). Once for each start (the
     * cold start from the notification asks twice), and not without the location permission: the person is asked for it first, and
     * Allow then comes back here ([MapUi.restoreAfterPermission]).
     */
    fun restoreIfRunning() {
        viewModelScope.launch {
            readAndShow(
                read = { g ->
                    val owner = login(g)?.owner ?: Owners.GUEST
                    runCatching { g.runningWalk(owner) != null }.getOrDefault(false)
                },
            ) { running ->
                when (restoreGate.decide(RecordingService.mayRecord(app), RecordingHost.recorder.value != null, running)) {
                    RestoreGate.Step.START ->
                        if (RecordingService.restore(app)) RecordingResume.cancel(app) else restoreGate.failed()
                    RestoreGate.Step.NEEDS_PERMISSION ->
                        mutableUi.update { it.copy(permission = PermissionNote.EXPLAIN, restoreAfterPermission = true) }
                    RestoreGate.Step.SKIP -> Unit
                }
            }
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Recording

    /** Record was pressed with the permission settled: the guest's limit, the first offer of a hidden zone, then the service. */
    fun requestRecord() {
        if (leaving) return
        viewModelScope.launch {
            orNoRoom {
                readAndShow(
                    read = { g ->
                        if (mutableOwner.value == Owners.GUEST && g.library.guestLimitReached()) {
                            g.walks
                                .walks(Owners.GUEST)
                                .filter { !it.running }
                                .minByOrNull { it.startedAtMs }
                        } else {
                            null
                        }
                    },
                ) { limit ->
                    if (limit != null) {
                        mutableUi.update { it.copy(guestLimit = GuestLimit(limit)) }
                    } else {
                        offerZoneOrStart()
                    }
                }
            }
        }
    }

    /** With no room to write that the zone was offered there is none for a walk either: it says so, and nothing is started. */
    private suspend fun offerZoneOrStart() {
        orNoRoom {
            readAndShow(
                read = { g ->
                    val offer = g.walks.zones().isEmpty() && g.walks.meta(DEVICE, ZONE_OFFER) == null
                    if (offer) g.walks.putMeta(DEVICE, ZONE_OFFER, "1")
                    offer
                },
            ) { offer ->
                if (offer) mutableUi.update { it.copy(zoneOffer = true) } else startNow()
            }
        }
    }

    private fun sayNoRoom() = say(R.string.map_error_storage, tag = "map-note-storage")

    /**
     * Does what was pressed, and says so when it cannot be written (the storage is full): whatever it was, it never ends the app. False
     * when it was not done.
     */
    private suspend fun orNoRoom(work: suspend () -> Unit): Boolean =
        try {
            work()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: RecorderStoppedException) {
            // The recording ended as the press came: nothing is left to do it to, and nothing to say.
            false
        } catch (_: Exception) {
            sayNoRoom()
            false
        }

    /** [work] on the walk that is recorded, if there is one. */
    private fun onRecorder(work: suspend (Recorder) -> Unit) {
        viewModelScope.launch { RecordingHost.recorder.value?.let { orNoRoom { work(it) } } }
    }

    /**
     * Block new recordings and new routes to follow while sign-out drains the queue (up to ten seconds, R23): both would be left going
     * for an account that is gone. This also covers Record actions still waiting for a response to the hidden zone prompt, and a
     * route that is still being read ([AndroidTripsDeps]).
     */
    @Volatile
    private var leaving = false

    fun setLeaving(on: Boolean) {
        leaving = on
    }

    private fun startNow() {
        if (leaving) return
        followPerson()
        mutableUi.update {
            it.copy(
                menu = false,
                layers = false,
                routesView = RouteView.Map,
                mine = false,
                // A walk that was stopped from its notification leaves the question of how to end it unanswered. It is not this one's.
                finish = false,
                discardAsk = false,
                finishError = false,
            )
        }
        // The system refused the service (the permission is gone, or the app is not in front after all): nothing started, so the person
        // is asked for the permission again instead of being shown a recording that is not there.
        if (!RecordingService.start(app)) mutableUi.update { it.copy(permission = PermissionNote.EXPLAIN, locate = LocateMode.OFF) }
    }

    fun guestLimitContinue() {
        mutableUi.update { it.copy(guestLimit = null) }
        viewModelScope.launch {
            if (!orNoRoom { withContext(Dispatchers.IO) { graph.library.makeRoomForGuest() } }) return@launch
            refresh()
            offerZoneOrStart()
        }
    }

    fun guestLimitDismiss() = mutableUi.update { it.copy(guestLimit = null) }

    fun zoneOfferSkip() {
        mutableUi.update { it.copy(zoneOffer = false) }
        startNow()
    }

    fun zoneOfferAdd() {
        // The walk waits for the zone: it starts when the placing ends, placed or given up (the offer is not made twice).
        startAfterPlacing = true
        mutableUi.update { it.copy(zoneOffer = false) }
        startPlacing()
    }

    /** True while a zone is being placed because the first Record offered one: the placing's end starts the walk. */
    private var startAfterPlacing = false

    private fun placingEnded() {
        if (!startAfterPlacing) return
        startAfterPlacing = false
        startNow()
    }

    /** The answer to the sign-in's question, which is the account's that was asked and nobody else's. Only what was asked is answered. */
    fun adopt(yes: Boolean) {
        val asked = mutableUi.value.adopt ?: return
        mutableUi.update { it.copy(adopt = null) }
        val owner = asked.owner
        if (owner != mutableOwner.value) return
        viewModelScope.launch {
            // An answer that cannot be written is asked for again.
            orNoRoom {
                withContext(Dispatchers.IO) {
                    if (yes) graph.library.adopt(owner, asked.walks) else graph.library.declineAdopt(owner, asked.walks)
                    // A no is kept at once.
                    if (!yes) asked.favourites?.let { graph.library.markFavouritesAsked(owner, it.untilMs) }
                }
            }
            if (yes) sendAfresh()
            refresh()
            if (yes) asked.favourites?.let { moveFavourites(owner, it) }
        }
    }

    /**
     * The yes is kept only while [owner]'s login is still on the device. A deleted account's login goes before its data does, so
     * nothing of it is written again. After a plain log out it is not kept either, nor on a full storage, which costs nothing: what
     * moved has left the phone, so there is nothing to ask about again.
     */
    private suspend fun markAsked(
        owner: Owner,
        untilMs: Long,
    ) {
        val kept = RecordingGraph.current() ?: return
        withContext(Dispatchers.IO) { if (login(kept)?.owner == owner) kept.library.markFavouritesAsked(owner, untilMs) }
    }

    /** Where the move fails the answer is not kept and the question comes again; only whoever said yes is told. */
    private suspend fun moveFavourites(
        owner: Owner,
        asked: AskedFavourites,
    ) {
        val why = favourites.move(owner, asked.ids)
        // "Remove everything" has begun: nothing is written of what it takes, and reading the graph would make one anew.
        // A refused login has its own note, and nothing is marked, so the question comes again.
        if (why == FavouriteTrouble.WIPED || why == FavouriteTrouble.REFUSED || erasing) return
        if (why == null) {
            markAsked(owner, asked.untilMs)
        } else if (owner == mutableOwner.value) {
            val said = if (why == FavouriteTrouble.FULL) R.string.map_adopt_full else R.string.map_adopt_failed
            say(said, tag = "map-note-adopt-favourites")
        }
    }

    fun pause() = onRecorder { it.pause() }

    fun continueRecording() = onRecorder { it.continueAfterPause() }

    fun setFinish(open: Boolean) = mutableUi.update { it.copy(finish = open, finishError = false) }

    /**
     * Save trip: the name as typed, tidied as the rename path does (no control character, at most 120 characters; nothing left is
     * none), the walk ended, the upload asked for. The server refuses any other name with a 4xx of the very request that ends the trip.
     */
    fun save(name: String) {
        viewModelScope.launch {
            val recorder = RecordingHost.recorder.value ?: return@launch
            // The service can send the finish before stop returns to the main thread.
            val ending = recorder.state.value.walk ?: return@launch
            mutableUi.update { it.copy(savedWalk = SavedWalk(ending.uuid, ending.owner)) }
            val saved =
                try {
                    recorder.stop(NumbersFormat.tidyName(name).ifEmpty { null })
                } catch (_: Exception) {
                    // The end could not be written (storage full): the walk goes on, the dialog says so and still offers the GPX.
                    mutableUi.update { it.copy(finishError = true, savedWalk = null) }
                    return@launch
                }
            mutableUi.update {
                it.copy(
                    finish = false,
                    finishError = false,
                    savedWalk =
                        it.savedWalk?.takeIf { w ->
                            w.uuid == saved?.uuid
                        },
                )
            }
            withContext(Dispatchers.IO) { graph.scheduleUpload(app) }
            refresh()
            saySaved(saved)
        }
    }

    /** What became of a walk that ended. One whose login ended meanwhile is in no list until the person logs in again. */
    private fun saySaved(saved: Walk?) {
        val owner = mutableOwner.value
        when {
            saved == null -> Unit
            saved.owner == owner ->
                say(
                    if (owner != Owners.GUEST) R.string.map_record_saved else R.string.map_record_saved_local,
                    listOf(tripTitle(saved, AppLocale.words(app))),
                    "map-note-saved",
                )
            owner == Owners.GUEST -> say(R.string.map_error_sign_in_again, tag = "map-note-sign-in-again")
        }
    }

    fun askDiscard(ask: Boolean) = mutableUi.update { it.copy(discardAsk = ask) }

    /** Throws the walk away. When the delete cannot be written the walk is still there, and the finish dialog comes back with the reason. */
    fun discard() {
        mutableUi.update { it.copy(discardAsk = false, finish = false, finishError = false) }
        // A walk the server already holds is deleted there when the net is back: the note says so (R24's sibling, not R24).
        val queued = recorder.value.walk?.let { owesServer(it, mutableOwner.value.takeIf { by -> by != Owners.GUEST } ?: it.owner) } == true
        viewModelScope.launch(Dispatchers.IO) {
            val dropped =
                try {
                    graph.discardRecording()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    mutableUi.update { it.copy(finish = true, finishError = true) }
                    return@launch
                }
            graph.scheduleUpload(app)
            refresh()
            // Saved, or gone, while the discard waited for the upload: there was nothing to throw away.
            if (!dropped) return@launch
            if (queued) {
                say(R.string.map_note_discard_waiting, tag = "map-note-discard-waiting")
            } else {
                say(R.string.map_finish_discarded, tag = "map-note-discarded")
            }
        }
    }

    fun stillStop() {
        viewModelScope.launch(Dispatchers.IO) {
            val saved =
                try {
                    graph.stopWhereStill()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // The end could not be written (storage full): the walk goes on, and the question is open again.
                    return@launch sayNoRoom()
                }
            graph.scheduleUpload(app)
            refresh()
            saySaved(saved)
        }
    }

    fun stillContinue() {
        RecordingHost.recorder.value?.stillContinue()
    }

    fun resumeContinue() = onRecorder { it.resumeAfterGap() }

    fun resumeStop() =
        onRecorder {
            it.stopFromResume()
            withContext(Dispatchers.IO) { graph.scheduleUpload(app) }
            refresh()
        }

    fun reminderContinue() =
        onRecorder {
            it.dismissReminder()
            it.continueAfterPause()
        }

    /** Back or a tap outside the 30-minute pause reminder (R13): it changes nothing by itself, the walk stays paused. */
    fun reminderDismiss() = onRecorder { it.dismissReminder() }

    /** The notification's Finish: the finish dialog opens, and the reminder that asked for it is closed so that the two are not stacked. */
    fun finishFromNotification() {
        viewModelScope.launch {
            RecordingHost.recorder.value?.dismissReminder()
            setFinish(true)
        }
    }

    /** Log out was pressed: with a walk the leave question comes first (R34), without one the caller logs out at once. */
    fun setLeaveAsk(open: Boolean) = mutableUi.update { it.copy(leaveAsk = open) }

    fun reminderFinish() {
        viewModelScope.launch {
            RecordingHost.recorder.value?.dismissReminder()
            setFinish(true)
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Trips

    fun askDelete(trip: TripAsk?) = mutableUi.update { it.copy(deleteAsk = trip, menu = false) }

    /**
     * Deletes a trip everywhere it is (the review's menu, R24): the device, the account's server, the review and the kept copies. With
     * no room to write it down the trip is still there, and the press says so.
     */
    fun deleteTrip(trip: TripAsk) {
        if (mutableUi.value.savedWalk?.uuid == trip.uuid) dropTrimOffer()
        mutableUi.update { it.copy(deleteAsk = null) }
        // On the main thread, as every other change of the trips' model (D35): `AndroidTripsDeps.deleteSaved` moves to the disk itself.
        // Not given up with the screen: the delete can wait for a request of the upload, and the kept copies go after it.
        viewModelScope.launch { withContext(NonCancellable) { orNoRoom { browse.remove(trip.uuid) } } }
    }

    fun askRename(trip: TripAsk?) = mutableUi.update { it.copy(renameAsk = trip) }

    /**
     * Gives a trip the name typed. A name that is empty once tidied keeps the dialog open; a refusal says so and keeps it too, and so
     * does a name the server took and the device has no room for: the same press then does the rest.
     */
    fun renameTrip(
        trip: TripAsk,
        typed: String,
    ) {
        viewModelScope.launch {
            orNoRoom {
                when (browse.rename(trip.uuid, typed)) {
                    RenameResult.OK -> {
                        mutableUi.update { it.copy(renameAsk = null) }
                        refresh()
                    }
                    RenameResult.INVALID -> Unit
                    RenameResult.GONE -> {
                        mutableUi.update { it.copy(renameAsk = null) }
                        say(R.string.map_error_trip_gone, tag = "map-note-trip-gone")
                    }
                    RenameResult.FAILED -> say(R.string.map_trips_rename_failed, tag = "map-note-rename-failed")
                    // The name was not sent: the walk's sharing has to stop first (D72).
                    RenameResult.SHARED -> say(R.string.map_trips_rename_shared, tag = "map-note-rename-failed")
                }
            }
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The review and following (R27, R41)

    /** Opens a trip's review (a ghost, a marker or a row was pressed) and frames it; the lists close. What is on the map stays as it is. */
    fun openReview(
        uuid: String,
        withStats: Boolean = false,
        opened: () -> Unit = {},
    ) {
        if (recorder.value.phase != Phase.IDLE) return
        endFullscreen()
        cards.reviewing()
        mutableUi.update { it.copy(layers = false) }
        viewModelScope.launch {
            browse.openReview(uuid, withStats)
            val review =
                browse.state.value.review
                    ?.takeIf { it.uuid == uuid } ?: return@launch
            val trip = review.trip
            if (review.status == ReviewStatus.FAILED || trip == null) {
                say(R.string.map_review_failed, tag = "map-note-review-failed")
                backReview()
            } else {
                frameReview(trip, own = false)
                opened()
            }
        }
    }

    /** Offer the other lines at a press without leaving a review active underneath the chooser. */
    internal fun reviewChoices() {
        if (!mutableUi.value.routesView.hasAlternatives) return
        cards.reviewed(back = false, alternatives = true)
        browse.closeReview()
    }

    fun closeReview() {
        cards.reviewed(back = false)
        browse.closeReview()
    }

    fun backReview() {
        cards.reviewed(back = true)
        browse.closeReview()
    }

    /** Follow was pressed in the review: the route is kept on the device and the service starts (the permissions are the screen's). */
    fun startFollow(uuid: String) {
        viewModelScope.launch {
            if (browse.startFollow(uuid)) {
                cards.close()
                followPerson()
            } else {
                say(R.string.map_follow_failed, tag = "map-note-follow-failed")
            }
        }
    }

    /** Stop in the route's sheet. A walk goes on. */
    fun stopFollow() {
        closePair()
        dropLinkWalk()
        browse.stopFollow()
    }

    /** The line of a route of the catalogue is here, or its lines: it is kept on the device and followed, and the finder closes. */
    private suspend fun followRoute(start: RouteStart) {
        val lines = start.line.lines
        val points = lines.flatten()
        val starts = lines.runningFold(0) { at, line -> at + line.size }.dropLast(1)
        val route =
            CachedRoute(
                uuid = start.marked.key,
                name = routeWords().title(start.summary),
                startedAtMs = 0,
                // All the lines of a route that branches together are no distance anybody walks.
                distanceM = start.line.totalM.takeUnless { start.marked.ways },
                ascentM = null,
                durationS = null,
                track = ServerTrack(points.map { it.lon }, points.map { it.lat }, emptyList(), starts),
                access = "route",
                marked = start.marked,
            )
        if (browse.startFollowRoute(route)) {
            setFinder(false)
            followPerson()
        } else {
            say(R.string.map_follow_failed, tag = "map-note-follow-failed")
        }
    }

    /** What the person wants of the route they follow (R27): a goal, or to be told when they leave it. */
    fun askFollow(ask: FollowAsk) = FollowHost.ask(ask)

    /** "Show the whole route": it is framed, and the sheet gives the map its room back. */
    fun showWholeRoute() {
        closePair()
        val line =
            following.value
                ?.segments
                ?.flatten()
                ?.map { LatLon(it.lat, it.lon) }
                .orEmpty()
        if (line.isNotEmpty()) fitTo(line, own = false)
    }

    /** "About the trip": what the route was chosen in, its preview in the finder or the trip's review. Not for a link's ([FollowState.link]). */
    fun aboutFollowed() {
        val now = following.value ?: return
        closePair()
        val marked = now.marked ?: return openReview(now.uuid)
        openById(full = true)
        routes.preview(marked.id, marked)
    }

    // ----------------------------------------------------------------------------------------------------------------
    // View links: `docs/map-screen.md`, "As built (the map's view in a short address)"

    /** The link that is being applied: a newer one takes its place. */
    private var linkJob: Job? = null

    /**
     * A link of the site opened the app (R28), and this is the map's part of it. A map link is applied ([openLink]). A shared
     * trip's screen comes over the map instead: full screen ends, and an earlier link's walk that still waits goes, as the newer
     * link replaces it.
     */
    fun takeSiteLink(link: SiteLink) {
        when (link) {
            is SiteLink.Trip -> {
                dropLinkWalk()
                endFullscreen()
            }
            is SiteLink.View -> openLink(link.link)
        }
    }

    /**
     * A `/map#…` link that opened the app. **Anyone can send one:** it does nothing while a hidden zone is placed (R20: nothing moves
     * the map under the circle) or the device is being erased; while a walk is recorded or paused it opens no finder and its `walk=` is
     * ignored, so that nothing changes what is followed in the middle of a walk. A `walk=` **follows nothing by itself**: the person
     * is asked, with the walk named ([MapUi.linkAsk]), and the location permission only after "Follow" ([followLinkWalk]). A route that
     * a mail names ([ViewLink.route]) has the map to itself as a view has, and is looked at and never followed.
     */
    fun openLink(link: ViewLink) {
        if (erasing || mutableUi.value.placing != null) return
        cancelLink()
        // A link takes the map itself: a friend's walk that is still on its way does not take it back.
        live.cancelShow()
        val view = link.view
        // At once, before the storage is asked: the first position is not to take the map from the link.
        if ((view != null || link.route != null) && !centredOnce) {
            centredOnce = true
            positionHeld = true
        }
        // Its walk is pending from now, so that all that drops a walk finds it, also while the link waits for the storage.
        val walk = link.walk?.let { PendingWalk(it, fromLink = true, keepView = view != null) }
        if (walk != null) {
            dropWalkShared()
            pendingWalk = walk
        }
        linkJob = viewModelScope.launch { applyLink(link, walk) }
    }

    /** The link's view holds the first position back and is not on the map yet. */
    private var positionHeld = false

    /**
     * An older link goes: what of it still waits is not applied, its walk is not followed and the first position is let go. A mail's
     * route that is open already stays, and what it holds with it.
     */
    private fun cancelLink() {
        linkJob?.cancel()
        if (mailed?.isActive != true) letPositionGo()
        dropLinkWalk()
    }

    /** What held the first position back is not shown after all. */
    private fun letPositionGo() {
        if (positionHeld) centredOnce = false
        positionHeld = false
    }

    private suspend fun applyLink(
        link: ViewLink,
        walk: PendingWalk?,
    ) {
        val view = link.view
        val route = view?.route ?: link.route
        // What a walk that is kept rules out; one that cannot be told of counts as kept.
        val free = (walk != null || route != null || link.find) && walkKept() == false
        // The storage was asked: the screen may have moved on meanwhile.
        if (erasing || mutableUi.value.placing != null) return cancelLink()
        val finds = free && link.walk == null && (route != null || link.find)
        // The finder is to be seen, and one that full screen has put away is not to take a part of the map unseen.
        if (finds || (view != null && mutableUi.value.finder)) endFullscreen()
        if (finds) {
            // A review and the finder are never both there, as when a trip is opened from the finder.
            browse.closeReview()
            if (route != null) {
                openById()
            } else if (view != null || (mailed?.isActive != true && mutableUi.value.routesView.step != RouteView.Step.LIST)) {
                // A bare finder link has no camera or route to replace a mail's pending or open preview.
                setFinder(true)
            }
        }
        if (view != null) showLinked(view)
        if (route != null && finds) {
            if (view == null) showMailed(route) else routes.preview(route)
        } else if (link.route != null) {
            // The press did nothing else that can be seen.
            letPositionGo()
            say(R.string.routes_state_recording, tag = "map-note-link-route")
        }
        if (walk != null && walk === pendingWalk) {
            // Its own job, so that all that drops the walk also breaks off the reading of its name.
            if (free) walk.following = viewModelScope.launch { askAbout(walk) } else dropWalkShared()
        }
    }

    /**
     * A link's walk is put to the person before anything is followed, since anyone can send a link. The trip is read by its code for
     * the name the question shows; one that cannot be read, or has nothing to walk along, says what a failed follow says.
     */
    private suspend fun askAbout(walk: PendingWalk) {
        // The one that is followed already: there is nothing to answer, and following it anew would start it over.
        if (following.value?.uuid == browse.routeIdOf(walk.code)) return dropWalkShared()
        val trip = (SharedTripLoader(graph.browse).load(walk.code) as? SharedLoad.Ready)?.trip
        if (pendingWalk !== walk) return
        if (trip?.walkable != true) {
            dropWalkShared()
            say(R.string.map_follow_failed, tag = "map-note-follow-failed")
        } else {
            mutableUi.update { it.copy(linkAsk = LinkWalkAsk(askedText(trip.name), askedText(trip.ownerName))) }
        }
    }

    /** "Follow" on a link's question (`map-link-walk-follow`): from here it goes as "Walk the same trip" does. */
    fun followLinkWalk() {
        if (mutableUi.value.linkAsk != null) askForWalk(explained = true)
    }

    /** Follows a mail's route for as long as it is open. */
    private var mailed: Job? = null

    /**
     * The map is the route's once the preview has come, which says where it goes ([routeTakesMap]). Until then the first position is
     * held back, and let go where there is no answer: the map would else stand still over the whole of Norway.
     */
    private fun showMailed(route: String) {
        mutableUi.update { it.copy(locate = Locate.gesture(it.locate)) }
        mailed?.cancel()
        routes.previewFramed(route)
        mailed =
            viewModelScope.launch {
                routes.state.map { it.open }.distinctUntilChanged().first { open ->
                    if (open?.loading != true && open?.bounds == null) letPositionGo()
                    open == null
                }
            }
    }

    /** The map goes to a route. The one a mail names has it before the first position: true where that has not had it yet. */
    private fun routeTakesMap(): Boolean {
        if (mailed?.isActive != true) return false
        val first = positionHeld || !centredOnce
        centredOnce = true
        positionHeld = false
        return first
    }

    private fun showLinked(view: LinkedView) {
        mailed?.cancel()
        positionHeld = false
        linkLayers = LinkLayers.of(view)
        showSettings()
        mutableUi.update { it.copy(locate = Locate.gesture(it.locate)) }
        command(MapCommand.Link(LinkPlace(LatLon(view.lat, view.lon), view.zoom, view.bearing)))
        if (view.route == null) {
            if (mutableUi.value.routesView.selection) {
                setFinder(false)
            } else if (mutableUi.value.finder) {
                routes.closePreview()
            }
        }
    }

    /**
     * The address of what is on show, for Share this view. [seen] is the middle of what of the map no pane covers, as the map draws it
     * ([VisibleMiddle], also tilted); null where nothing covers it, and then the camera's own. Null before there is a map. It names a
     * place, the layers and a public route, and nothing else ([ViewLink.write]); it is not checked against the hidden zones, which rule
     * what of a walk is sent (R19) and not where the map may look.
     */
    fun viewLink(seen: LatLon?): String? {
        val camera = mutableCamera.value ?: return null
        val shown = settings.value
        val middle = seen ?: camera.centre
        val view =
            LinkedView(
                camera.zoom,
                middle.lat,
                middle.lon,
                camera.bearing,
                shown.layer == MapLayer.SATELLITE,
                shown.details,
                linkedRoute(),
            )
        return ApiEndpoint.mapUrl(BuildConfig.API_BASE_URL, AppLocale.of(AppLocale.words(app)).tag, ViewLink.write(view))
    }

    /** `r=`: the preview on show, else the route of the catalogue that is followed. A trip, one's own or a shared one, never. */
    private fun linkedRoute(): String? {
        val ui = mutableUi.value
        val shown = routes.state.value
        val open = (shown.open ?: shown.card)?.takeIf { ui.showsCatalogue(it.favourite) }
        return open?.pick?.id ?: following.value?.marked?.id
    }

    /**
     * A walk of a shared trip that is not yet written as the followed route: **one at a time**, from the link's arrival or the press
     * until then. Its code is held here alone (never in [MapUi], never saved, never logged).
     */
    private class PendingWalk(
        val code: String,
        /** It came with a link: a newer link and a walk that is kept drop it too. */
        val fromLink: Boolean,
        /** The link names a view: the map stays on it. */
        val keepView: Boolean,
    ) {
        /** The reading of the code: for a link's question, and again to follow once the permission is given. */
        var following: Job? = null
    }

    private var pendingWalk: PendingWalk? = null

    /** [setOwner] has run: before that the account is not known, and the reset it makes would refuse a follow on its way. */
    private val ownerTold = MutableStateFlow(false)

    /** "Walk the same trip" from a shared trip: the map is shown, asks for the permission as Follow does, then [followShared]. */
    fun askWalkShared(code: String) {
        dropWalkShared()
        pendingWalk = PendingWalk(code, fromLink = false, keepView = false)
        askForWalk()
    }

    private fun askForWalk(explained: Boolean = false) =
        mutableUi.update {
            it.copy(walkAsk = true, walkExplained = explained, linkAsk = null, routesView = RouteView.Map, mine = false, menu = false)
        }

    /** The permission was given: the trip the code reads, cut as the share says, is followed. */
    fun followShared() {
        val walk = pendingWalk?.takeIf { mutableUi.value.walkAsk } ?: return
        mutableUi.update { it.copy(walkAsk = false, walkExplained = false) }
        walk.following = viewModelScope.launch { follow(walk) }
    }

    private suspend fun follow(walk: PendingWalk) {
        if (walk.fromLink) ownerTold.first { it }
        var ruledOut = false
        // A link does not change what is followed in the middle of a walk: asked before the server is, and again before the write.
        val mayStart: suspend () -> Boolean = { (!walk.fromLink || walkKept() == false).also { ruledOut = !it } }
        val followed = mayStart() && browse.startFollowShared(walk.code, mayStart)
        // One that was dropped meanwhile says nothing and leaves the map to what dropped it.
        if (pendingWalk !== walk) return
        pendingWalk = null
        if (followed) {
            if (!walk.keepView) followPerson()
        } else if (!ruledOut) {
            say(R.string.map_follow_failed, tag = "map-note-follow-failed")
        }
    }

    /** The pending walk goes, however it came: its code is forgotten, and what is not written yet of its follow is broken off. */
    fun dropWalkShared() {
        pendingWalk?.following?.cancel()
        pendingWalk = null
        mutableUi.update { it.copy(walkAsk = false, walkExplained = false, linkAsk = null) }
    }

    /**
     * A link's walk goes, and the person's own stays: by "Not now" or Back on its question, by what the person does after the link
     * (Record, Locate, Stop, placing a hidden zone), by a recording that starts, and by what drops links. A Follow of the person's
     * own, and the permission pane's Close, end either walk ([dropWalkShared]).
     */
    fun dropLinkWalk() {
        if (pendingWalk?.fromLink == true) dropWalkShared()
    }

    /** The person closed the permission pane: the walk that waited behind it, a link's or their own, is not kept for later. */
    fun closePermission() {
        if (mutableUi.value.walkAsk) dropWalkShared()
        setPermission(null)
    }

    /** The GPX of a shared trip, where its share allows it: through the same picker as every other file; no token goes with a code. */
    fun exportSharedGpx(
        code: String,
        name: String?,
        startedAtMs: Long,
        utcOffsetS: Int,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            when (val file = SharedTripLoader(graph.browse).gpx(code)) {
                is SharedGpx.File ->
                    offerExport(ExportRequest(Gpx.fileName(name, Gpx.isoDay(startedAtMs, utcOffsetS)), file.text))
                SharedGpx.NotAllowed -> say(R.string.api_error_share_no_gpx, tag = "map-error-export")
                else -> say(R.string.map_error_export_failed, tag = "map-error-export")
            }
        }
    }

    fun setHeat(on: Boolean) = update { it.copy(heat = on) }

    fun setHeatFriends(on: Boolean) = update { it.copy(heatFriends = on) }

    /** A switch of the layers panel's warnings (R52). */
    fun switchWarnings(source: Source) =
        update {
            when (source) {
                Source.AVALANCHE -> it.copy(avalanche = !it.avalanche)
                Source.FLOOD -> it.copy(flood = !it.flood)
                Source.LANDSLIDE -> it.copy(landslide = !it.landslide)
                // MET's are said in words and have no switch.
                Source.WEATHER -> it
            }
        }

    /** The map has settled on a view (the camera's idle): the ghosts and the heat of it are asked for after a wait ([TripsModel.SETTLE_MS]). */
    fun viewSettled(view: SettledView) {
        if (taken === unfinishedMove) unfinishedMove = null
        friendFrame = null
        // The lines and the heat of the view are asked for of the server, on the word of the storage: during an erase [reload] asks.
        if (erasing) browse.keepView(view) else browse.viewSettled(view)
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Hidden zones

    /**
     * Starts placing a zone: the map goes to where the person is, so that a circle of a few hundred metres can be seen. North is put up
     * and the map laid flat: the circle on the screen is the zone only for a map seen straight from above (R20).
     */
    fun startPlacing() {
        // Nothing moves the map under the circle (R20): a link's walk that waits would.
        dropLinkWalk()
        // The next camera move is private. No hidden list should learn that area.
        if (mutableUi.value.routesView.selection || mutableUi.value.finder) cards.close()
        mutableUi.update { it.copy(placing = Placing(), menu = false, locate = Locate.north(it.locate)) }
        val at = mutablePosition.value?.at
        // Without a position yet (the permission was just given) the first one that arrives takes the map there.
        placingNeedsPosition = at == null
        command(if (at == null) MapCommand.North else followTo(at, own = true, level = true, closer = true))
    }

    private var placingNeedsPosition = false

    fun setPlacingRadius(metres: Int) =
        mutableUi.update { state ->
            state.placing?.let { state.copy(placing = it.copy(radiusM = metres)) } ?: state
        }

    fun cancelPlacing() {
        mutableUi.update { it.copy(placing = null) }
        placingEnded()
    }

    /** Makes the zone where the crosshair is (R20): its shift is drawn now and kept; the unsent queue is cut by it. */
    fun confirmPlacing(at: LatLon) {
        val radius = mutableUi.value.placing?.radiusM ?: return
        // Counted before the controls go: the map is in use again from then, and the zone is not in the database yet.
        zoneWrites.incrementAndGet()
        mutableUi.update { it.copy(placing = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val zone = Zones.create(id = 0, at = at, radius = radius.toDouble(), random = Random::nextDouble)
            val saved = orNoRoom { saveZone(zone) }
            refresh()
            withContext(Dispatchers.Main) {
                // A walk that waited for the zone is not recorded without it.
                if (saved) placingEnded() else startAfterPlacing = false
            }
        }
    }

    /** Saves a zone already counted in [zoneWrites]. */
    private suspend fun saveZone(zone: Zone) {
        try {
            graph.library.saveZone(zone)
            WeatherMemory.of(app).zoneEdited()
        } finally {
            zoneWrites.decrementAndGet()
        }
    }

    fun resizeZone(
        zone: Zone,
        radiusM: Int,
    ) {
        zoneWrites.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            orNoRoom { saveZone(zone.copy(radius = Zones.clampRadius(radiusM.toDouble()).toDouble())) }
            refresh()
        }
    }

    fun deleteZone(zone: Zone) {
        viewModelScope.launch(Dispatchers.IO) {
            orNoRoom {
                graph.library.deleteZone(zone.id)
                WeatherMemory.of(app).zoneEdited()
            }
            refresh()
        }
    }

    /** "Remove this area from trips already uploaded": the zone never leaves the device, only the numbers of the stretches. */
    fun cleanZone(zone: Zone) {
        // One at a time: it can take minutes, and two would share what the server takes of requests.
        if (mutableUi.value.cleaning != null) return
        mutableUi.update { it.copy(cleaning = CleaningZone(zone.id)) }
        viewModelScope.launch(Dispatchers.IO) {
            val owner = graph.login.current()?.owner
            val result =
                try {
                    owner?.let { by ->
                        graph.library.cleanZone(by, zone) { looked, total ->
                            mutableUi.update { it.copy(cleaning = CleaningZone(zone.id, looked, total)) }
                        }
                    }
                } finally {
                    mutableUi.update { it.copy(cleaning = null) }
                }
            sayCleaned(result ?: Cleaned(0, 0, Cleaned.Stopped.SIGN_IN))
        }
    }

    /** Only a clean that got through says no more than what was cleaned: one that stopped says how far it came, and why. */
    private fun sayCleaned(result: Cleaned) {
        val (why, tag) =
            when (result.stopped) {
                null -> return sayPlural(R.plurals.map_zone_clean_done, result.cleaned, "map-note-zone-cleaned")
                Cleaned.Stopped.SIGN_IN -> R.string.map_error_sign_in_again to "map-note-sign-in-again"
                Cleaned.Stopped.RATE_LIMITED -> R.string.map_error_rate_limited to "map-note-rate-limited"
                Cleaned.Stopped.FAILED -> R.string.map_error_server to "map-note-server-error"
                // The person removed or resized the zone, and knows.
                Cleaned.Stopped.CHANGED -> null to ""
            }
        when {
            result.total > 0 -> post(Note.CleaningStopped(result, why, nextKey()))
            why != null -> say(why, tag = tag)
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Export (the person's own GPX, from the originals)

    /** The GPX of one trip, for the document picker. Hidden fixes are in it: it is the person's own file and goes only where they put it. */
    fun exportTrip(walk: Walk) {
        viewModelScope.launch(Dispatchers.IO) {
            val request = runCatching { requestFor(listOf(walk), single = true) }.getOrNull()
            if (request == null) say(R.string.map_error_export_failed, tag = "map-error-export") else offerExport(request)
        }
    }

    /**
     * The GPX of a trip in review: the device's own file where it holds the trip (originals, hidden fixes in it), else the server's
     * `trips/{uuid}/gpx` (an own trip only: another account's answers 404, which is said as "could not export").
     */
    fun exportReviewed(trip: ReviewTrip) {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = graph.login.current()?.owner ?: Owners.GUEST
            val held =
                runCatching { if (trip.onDevice) graph.walks.walk(trip.uuid) else null }
                    // The server's file is not the same: it has no hidden fixes in it.
                    .getOrElse { return@launch say(R.string.map_error_export_failed, tag = "map-error-export") }
            if (held != null) return@launch exportTrip(held)
            val token = graph.login.current()?.token
            val body = token?.let { graph.heard(it, graph.browse.gpx(it, trip.uuid)) }?.takeIf { it.status == 200 }?.text
            if (body == null || owner == Owners.GUEST) {
                say(R.string.map_error_export_failed, tag = "map-error-export")
            } else {
                offerExport(ExportRequest(Gpx.fileName(trip.name, Gpx.isoDay(trip.startedAtMs, trip.utcOffsetS)), body))
            }
        }
    }

    /** Every trip of this owner as one file (before an account is deleted, R24). */
    fun exportAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = graph.login.current()?.owner ?: Owners.GUEST
            val walks = runCatching { graph.walks.walks(owner).filter { !it.running } }.getOrNull()
            if (walks?.isEmpty() == true) {
                say(R.string.map_export_none, tag = "map-note-export-none")
                return@launch
            }
            val request = walks?.let { runCatching { requestFor(it, single = false) }.getOrNull() }
            if (request == null) say(R.string.map_error_export_failed, tag = "map-error-export") else offerExport(request)
        }
    }

    private suspend fun requestFor(
        walks: List<Walk>,
        single: Boolean,
    ): ExportRequest {
        val tracks =
            walks.map { walk ->
                GpxTrack(walk.typedName ?: walk.name, graph.originals.originals(walk.owner, walk.uuid))
            }
        val first = walks.first()
        val day = Gpx.isoDay(first.startedAtMs, first.utcOffsetS)
        return ExportRequest(Gpx.fileName(if (single) first.typedName ?: first.name else null, day), Gpx.write(tracks))
    }

    /** The finish dialog's "Download GPX" for the walk being recorded. */
    fun exportRunning() {
        val walk = recorder.value.walk ?: return
        exportTrip(walk)
    }

    fun exported(ok: Boolean) {
        if (ok) {
            say(R.string.map_export_done, tag = "map-note-exported")
        } else {
            say(R.string.map_error_export_failed, tag = "map-error-export")
        }
    }

    /** Sign-in reached the screen: callers can wait for it. */
    val signedIn: SharedFlow<Unit> = mutableSignedIn

    private companion object {
        const val DEVICE: Owner = "device"
        const val ZONE_OFFER = "zone-offered"

        /** How long the account's list of trips is good for while the person goes in and out of the map. */
        const val LIST_MS = 60_000L
    }
}

/** Whether a route's preview is before the person: the finder is open on the tab it was opened from, and nothing has taken its place. */
internal fun previewOnShow(
    ui: MapUi,
    found: RouteFinderState,
    recording: Boolean,
    reviewing: Boolean,
): Boolean =
    ui.finder &&
        (ui.routesView.step == RouteView.Step.OPEN || (ui.finderTab == FinderTab.FAVOURITES) == (found.open?.favourite == true)) &&
        !ui.fullscreen &&
        ui.placing == null &&
        !recording &&
        !reviewing
