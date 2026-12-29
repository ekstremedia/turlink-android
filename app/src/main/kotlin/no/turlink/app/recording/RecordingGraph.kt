package no.turlink.app.recording

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.BuildConfig
import no.turlink.app.account.KeystoreSessionStore
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomOriginals
import no.turlink.app.data.db.roomTripsCache
import no.turlink.app.data.db.roomUploadQueue
import no.turlink.app.data.db.roomWalkStore
import no.turlink.app.favourites.FavouritesApi
import no.turlink.app.favourites.GuestFavouritesStore
import no.turlink.app.favourites.HttpFavouritesApi
import no.turlink.app.favourites.MemoryGuestFavourites
import no.turlink.app.favourites.OfflineFavouritesApi
import no.turlink.app.favourites.PreferencesGuestFavourites
import no.turlink.app.i18n.AppLocale
import no.turlink.app.map.MapChoiceSync
import no.turlink.app.map.MemoryUnsentChoices
import no.turlink.app.map.PreferencesUnsentChoices
import no.turlink.app.map.UnsentChoices
import no.turlink.app.map.httpMapChoices
import no.turlink.app.radar.HttpRadarApi
import no.turlink.app.radar.OfflineRadarApi
import no.turlink.app.radar.RadarApi
import no.turlink.app.radar.RadarClient
import no.turlink.app.routes.HttpReportsApi
import no.turlink.app.routes.HttpRoutesApi
import no.turlink.app.routes.OfflineReportsApi
import no.turlink.app.routes.OfflineRoutesApi
import no.turlink.app.routes.ReportsApi
import no.turlink.app.routes.RoutesApi
import no.turlink.app.social.HttpLiveApi
import no.turlink.app.social.HttpSocialApi
import no.turlink.app.social.LiveApi
import no.turlink.app.social.OfflineLiveApi
import no.turlink.app.social.OfflineSocialApi
import no.turlink.app.social.SocialApi
import no.turlink.app.stats.StatsFiles
import no.turlink.app.stats.statsReader
import no.turlink.app.sync.Connection
import no.turlink.app.sync.HttpTripApi
import no.turlink.app.sync.LiveOwnerApi
import no.turlink.app.sync.LiveSharing
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.NetworkGate
import no.turlink.app.sync.OfflineLiveOwnerApi
import no.turlink.app.sync.Reply
import no.turlink.app.sync.SessionLoginSource
import no.turlink.app.sync.SharingDeps
import no.turlink.app.sync.SyncEvent
import no.turlink.app.sync.TripApi
import no.turlink.app.sync.UploadScheduler
import no.turlink.app.sync.Uploader
import no.turlink.app.sync.UploaderDeps
import no.turlink.app.trips.BrowseApi
import no.turlink.app.trips.NoTripsCache
import no.turlink.app.trips.OfflineBrowseApi
import no.turlink.app.trips.TripsCache
import no.turlink.app.warnings.HttpWarningsApi
import no.turlink.app.warnings.NoWarningStore
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningStore
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.deviceWarningStore
import no.turlink.app.weather.HttpWeatherApi
import no.turlink.app.weather.OfflineWeatherApi
import no.turlink.app.weather.WeatherApi
import java.io.File
import java.net.HttpURLConnection
import java.util.TimeZone
import java.util.UUID

/**
 * The recording and the upload, wired together: **the one place** that decides who is handed what. The foreground service and the
 * screens of 9b ask it for a [Recorder] ([newRecorder]) and the [uploader], the [library] and the [settings]; the worker asks it for
 * the uploader.
 *
 * The rule of map-screen R19 is visible here: [Uploader] and [Library] are built from [walks], [queue] and the API and are never
 * given [originals]; only [newRecorder] and the person's own export are.
 */
class RecordingGraph(
    val walks: WalkStore,
    val queue: UploadQueue,
    val originals: OriginalsStore,
    val settings: DeviceSettingsStore,
    val login: LoginSource,
    val api: TripApi,
    val clock: Clock = Clock { System.currentTimeMillis() },
    uuid: () -> String = { UUID.randomUUID().toString() },
    private val lang: () -> String = { AppLocale.NB.tag },
    network: () -> Boolean = { true },
    val io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    /** Browsing other trips defaults to an offline implementation. */
    val browse: BrowseApi = OfflineBrowseApi,
    /** What the device keeps of other trips and of the route being followed (D31); nothing until a store is given. */
    val tripsCache: TripsCache = NoTripsCache,
    /** Friends, blocks and shares use the network only when a client is supplied. */
    val social: SocialApi = OfflineSocialApi,
    /** Friends' walks as they are shared (D70); no network until a real one is given. */
    val live: LiveApi = OfflineLiveApi,
    /** Which single trips each owner shows or hides on the map (D48). */
    val trackChoices: TrackChoicesStore = MemoryTrackChoices(),
    /** The route catalogue, for everyone and without a login; no network until a real one is given. */
    val routes: RoutesApi = OfflineRoutesApi,
    /** An account's favourite routes (R51); no network until a real one is given. */
    val favourites: FavouritesApi = OfflineFavouritesApi,
    /** Where an account's report of a route goes; no network until a real one is given. */
    val reports: ReportsApi = OfflineReportsApi,
    /** The weather of a cell, for everyone and without a login (R46); no network until a real one is given. */
    val weather: WeatherApi = OfflineWeatherApi,
    /** A guest's favourite routes, kept on the phone (R51). */
    val guestFavourites: GuestFavouritesStore = MemoryGuestFavourites(),
    /** The phone's network as it changes, for the late note (R46); no network until a real one is given. */
    val connection: Flow<Connection> = flowOf(Connection.NONE),
    /** The layers panel's choices that an account has not been told of yet (R25a). */
    unsentChoices: UnsentChoices = MemoryUnsentChoices(),
    /** `PATCH me` with the choices; no network until a real one is given. */
    saveMapChoices: suspend (token: String, choices: Map<String, Any>) -> Reply = { _, _ -> Reply(0) },
    /** The owner's side of live sharing (D72); no network until a real one is given. */
    liveOwner: LiveOwnerApi = OfflineLiveOwnerApi,
    /** A clock that never jumps and counts sleep, for the leases of live sharing and the age of the warnings. */
    private val elapsed: () -> Long = { clock.now() },
    /** The phone is online on a network the person does not let uploads use (decision 25). */
    barred: () -> Boolean = { false },
    /** A Stop of a live sharing is owed: asks the system for a round ([UploadScheduler.kickStop]). */
    stopOwed: () -> Unit = {},
    /** The danger warnings, for everyone and without a login (R52); no network until a real one is given. */
    private val warningsApi: WarningsApi = OfflineWarningsApi,
    /** Where the warnings are kept through a walk (R52); nothing until a store is given. */
    private val warningStore: WarningStore = NoWarningStore,
    /** The precipitation radar, for everyone and without a login (R54); no network until a real one is given. */
    private val radarApi: RadarApi = OfflineRadarApi,
    /** Where it is written down what a full storage put off. */
    owedStore: OwedStore = MemoryOwed(),
    private val statsDirectory: () -> File? = { null },
) {
    private val newUuid = uuid
    private val statsFiles = StatsFiles(statsDirectory)

    /** A confirmed edit changed a private total. A later offline visit cannot offer the old values. */
    internal suspend fun forgetStatistics(owner: Owner) {
        if (owner != Owners.GUEST) withContext(io) { statsFiles.forget(owner) }
    }

    /** One owner-scoped calendar reader for this graph, made on the first visit. */
    internal val statistics by lazy { statsReader(login, statsFiles, ::heard) }

    /**
     * The warnings' one client and its scope, on the main thread as the screens are. **Made at the first use** (the map screen's
     * model, or a walk's service), and it asks nothing until that use has said it needs them ([WarningsClient.need]) and is in
     * front, or has a walk on ([WarningsClient.walk]).
     * A walk is recorded in this process: a failure in the warnings must never end it, so none gets out of the scope.
     */
    private val warningsMade =
        lazy {
            val scope = quietScope()
            val client =
                WarningsClient(
                    scope = scope,
                    api = warningsApi,
                    online = connection.map { it.online },
                    now = clock::now,
                    elapsed = elapsed,
                    store = warningStore,
                    language = { WarningLanguage.of(lang()) },
                )
            // Let go while it was made: [retire] found no client to cancel then.
            if (retired) scope.cancel()
            scope to client
        }

    /** The danger warnings as the screens read them and the walk's services keep them, for as long as this graph is the process's. */
    val warnings: WarningsClient get() = warningsMade.value.second

    /** The radar's one client and its scope, made at the first use as the warnings' is. It asks nothing until the map wants it. */
    private val radarMade =
        lazy {
            val scope = quietScope()
            val client =
                RadarClient(scope = scope, api = radarApi, online = connection.map { it.online }, now = clock::now, elapsed = elapsed)
            if (retired) scope.cancel()
            scope to client
        }

    /** The precipitation radar's pictures (R54), for as long as this graph is the process's. */
    val radar: RadarClient get() = radarMade.value.second

    /**
     * A scope on the main thread that no failure gets out of. A service on its way down after "Remove everything" gets one that does
     * nothing.
     */
    private fun quietScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, _ -> })
            .also { if (retired) it.cancel() }

    /** What a signed-in person chooses in the layers panel follows the account (R25a). */
    val mapChoices = MapChoiceSync(unsentChoices, login) { token, choices -> heard(token, saveMapChoices(token, choices)).status }

    /**
     * The recorder in progress, so that the upload can move its walk to another uuid and stop it when the account is deleted (R24).
     * Cleared when its scope ends: a recorder whose scope is over answers nothing, and the upload must not wait for it.
     */
    @Volatile
    var recorder: Recorder? = null

    /**
     * The process has let this graph go ([install]: "Remove everything"). What still holds it, a recording service on its way down,
     * asks the system for no more rounds.
     */
    @Volatile
    private var retired = false

    /** What a full storage put off, and does later. */
    val owed = Owed(owedStore, walks, tripsCache, login, clock, io)

    /** Asks the recorder in progress, if there is a live one: null when there is none or its scope ended meanwhile. */
    private suspend fun <T> withRecorder(block: suspend (Recorder) -> T): T? {
        val current = recorder ?: return null
        return try {
            block(current)
        } catch (_: RecorderStoppedException) {
            if (recorder === current) recorder = null
            null
        }
    }

    val uploader: Uploader =
        Uploader(
            UploaderDeps(
                walks = walks,
                queue = queue,
                api = api,
                login = login,
                clock = clock,
                uuid = newUuid,
                settings = { settings.settings.value },
                // A zone store that cannot be read says null, and then nothing is sent: a point that cannot be checked is not sent.
                zones = { runCatching { walks.zones() }.getOrNull() },
                network = network,
                rekey = { from, to -> if (withRecorder { it.rekey(from, to) } == null) walks.rekey(from, to) },
                beforeDelete = { owner -> withRecorder { it.dropFor(owner) } },
                onEvent = { events.tryEmit(it) },
                io = io,
                sharing = { sharing.state.value.standing },
                stops = { sharing.stopHeld() },
                stopped = { sharing.holdsStop(it) },
            ),
        )

    /** Sharing the walk being recorded live with chosen friends (D72). It works under the upload's lock. */
    val sharing: LiveSharing =
        LiveSharing(
            SharingDeps(
                walks = walks,
                queue = queue,
                api = liveOwner,
                login = login,
                clock = clock,
                elapsed = elapsed,
                settings = { settings.settings.value },
                barred = barred,
                zones = { runCatching { walks.zones() }.getOrNull() },
                uuid = newUuid,
                refused = ::refused,
                stopOwed = stopOwed,
                io = io,
            ),
            uploader,
        )

    /** The reads of other trips and the rename of one's own, which for the walk being recorded waits its turn ([LiveSharing]). */
    val tripsApi: BrowseApi =
        object : BrowseApi by browse {
            override suspend fun rename(
                token: String,
                uuid: String,
                name: String,
            ) = sharing.renaming(uuid) { browse.rename(token, uuid, name) }
        }

    /** Marks what was cut off a sent walk (R44). It reads the originals, which the library is not given. */
    private val cuts = CutFollower(walks, originals)

    /** The library of walks (guest limit, adoption, trip list, zone work); it holds the upload off through [Uploader.exclusive]. */
    val library: Library =
        Library(
            walks = walks,
            queue = queue,
            api = api,
            login = login,
            exclusive = { work -> uploader.exclusive { work() } },
            settle = { withRecorder { it.idle() } },
            followCut = cuts::follow,
            heard = { token, reply -> heard(token, reply) },
        )

    /**
     * Discard of the walk being recorded (R13): the upload is held off, the delete for the server is written down in the same step as
     * the walk goes (when the server may hold the trip), and the recorder is left idle. Says whether there was a walk. One call for
     * the screen, so that its order cannot be got wrong.
     *
     * A round of the upload can hold this up for as long as a request may take. **Nothing more is recorded meanwhile**
     * ([Recorder.askDiscard]), and it is not given up with the screen that asked: the recording's service lives on after the app is
     * swiped away, and would go on with a walk that the person threw away. What they do with the walk meanwhile counts: one that was
     * saved or continued stays, and so does the next one.
     */
    suspend fun discardRecording(): Boolean =
        withContext(NonCancellable) {
            withRecorder { recorder -> runCatching { recorder.askDiscard() } }
            // A shared walk is stopped before it goes (D72): at once when the network is there, and by the trip's delete and the
            // lease when it is not.
            withTimeoutOrNull(STOP_BOUND_MS) { sharing.stop() }
            // With the login gone during the walk the delete is the walk's own account's, and waits for its next sign-in.
            val signedInAs = login.current()?.owner
            library.discardRecording {
                withRecorder {
                    it.discardWalk(
                        signedInAs ?: it.state.value.walk
                            ?.owner,
                    )
                }
            }
        }

    /**
     * "Stop" to "Still recording?" (R14): the question goes at the press, since the round of the upload that is waited for can take
     * as long as a request, and a Continue pressed meanwhile would not be heard. Gives the walk that was saved: none when it was
     * ended or continued in another way meanwhile, and the next one is left alone. When the stop cannot be written the question is
     * open again, and the failure is the caller's to say.
     */
    suspend fun stopWhereStill(): Walk? =
        withContext(NonCancellable) {
            withRecorder { recorder ->
                recorder.askStillStop()
                try {
                    uploader.exclusive { recorder.stillStop() }
                } finally {
                    recorder.stillUnanswered()
                }
            }
        }

    /**
     * Log out ends the account's walk and keeps it, locked to that account (R23): the one being recorded, and one that an ended process
     * left running and that was not taken up again. A guest's walk is nobody's to end. A login that ends by itself does not come
     * here: that walk goes on. A full storage does not hold it back ([Recorder.stopIfNotOf], [Owed.endWalks]).
     */
    suspend fun endAccountWalk() {
        withRecorder { it.stopIfNotOf(Owners.GUEST) }
        login.current()?.let { owed.endWalks(it.owner) }
        // One that was taken up again between the two.
        withRecorder { it.stopIfNotOf(Owners.GUEST) }
    }

    /** The walk to take up again for [owner] ([WalkStore.runningWalk]). One that is over though that is not written yet is not. */
    suspend fun runningWalk(owner: Owner): Walk? {
        owed.settle()
        return walks.runningWalk(owner, login.ended(), owed::isOver)
    }

    /**
     * Does the deletes of saved trips that an ended process left undone ([Library.discard]), the copies of them included. Gives
     * the trips that went.
     */
    suspend fun finishDiscards(): List<String> =
        library.finishDiscards().map { walk ->
            owed.forgetTrip(walk.owner, walk.uuid)
            trackChoices.forgetTrip(walk.owner, walk.uuid)
            forgetStatistics(walk.owner)
            walk.uuid
        }

    /**
     * Removes what the device holds for [owner] (a deleted account, R24): the recording in progress is stopped and thrown away first
     * (a fix written after the removal would make the walk again), then the walks, originals, queues, discards and answers go. False
     * when a full storage did not let the database delete them: they go when there is room ([Owed]).
     */
    suspend fun removeOwner(owner: Owner): Boolean {
        withRecorder { it.dropFor(owner) }
        val gone = owed.removeOwner(owner)
        trackChoices.forget(owner)
        mapChoices.forget(owner)
        statsFiles.forget(owner)
        return gone
    }

    /**
     * A request outside the upload was told that [owner]'s token no longer holds. It is said as the upload says it, so that the login is
     * dealt with in the one place (D14, D15).
     */
    fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    ) {
        events.tryEmit(if (accountDeleted) SyncEvent.AccountDeleted(owner) else SyncEvent.SignInNeeded(owner))
    }

    /** A request made with [token] was told that it no longer holds: said for its owner, only while it is still the login's token. */
    suspend fun tokenRefused(
        token: String,
        accountDeleted: Boolean,
    ) {
        val current = login.current() ?: return
        if (current.token == token) refused(current.owner, accountDeleted)
    }

    /** [reply], the answer to a request made with [token]: a `401` in it goes to [tokenRefused]. */
    suspend fun heard(
        token: String,
        reply: Reply,
    ): Reply {
        if (reply.status == HttpURLConnection.HTTP_UNAUTHORIZED) tokenRefused(token, reply.message == Uploader.ACCOUNT_DELETED)
        return reply
    }

    private fun retire() {
        retired = true
        if (warningsMade.isInitialized()) warningsMade.value.first.cancel()
        if (radarMade.isInitialized()) radarMade.value.first.cancel()
        // After the client: a write of its that is on its way is waited for, and then removed with the copy.
        warningStore.shut()
        statsFiles.shut()
    }

    /** Stops and throws away the recording in progress, whoever's it is ("Remove everything": nothing may be written to the new, empty device). */
    suspend fun dropRecording() {
        withRecorder { it.dropAny() }
    }

    /**
     * Whether the signed-in account has a delete to tell the server (the scheduler asks, [UploadScheduler.drains]), one that is
     * still to be done on this device included ([finishDiscards]).
     */
    suspend fun hasDiscards(): Boolean {
        val owner = login.current()?.owner ?: return false
        return walks.pendingDiscards(owner).isNotEmpty() || walks.walks(owner).any { it.failed == UploadFailure.DISCARDED }
    }

    /** Whether any account's walk still has something to send, or the signed-in account a delete: whether a round is worth asking for. */
    suspend fun needsRounds(): Boolean =
        hasDiscards() ||
            sharing.owesStop() ||
            walks.allWalks().any { it.owner != Owners.GUEST && it.failed == null && (!it.endSent || queue.length(it.uuid) > it.nextSeq) }

    /**
     * Brings the system's rounds in line with the settings and what is waiting: the safety net only when it has something to do
     * (not in "never" mode without a delete or a Stop to send), and one round now when either is waiting; a Stop of a live sharing
     * also gets one on any network. Call it when the upload mode or the network setting changes, after a walk ends and after a
     * discard. A database that cannot be read may hold something, so a round is asked for: never a failure of what was pressed.
     */
    suspend fun scheduleUpload(context: Context) {
        val current = settings.settings.value
        val stop = sharing.owesStop()
        val owed = runCatching { hasDiscards() }.getOrDefault(true) || stop
        val send = owed || (current.upload != UploadMode.NEVER && runCatching { needsRounds() }.getOrDefault(true))
        // Looked at after the reads above, which suspend: an erase may have taken the graph meanwhile.
        if (retired) return
        UploadScheduler.apply(context, current, owed)
        if (stop) UploadScheduler.kickStop(context)
        if (send) UploadScheduler.kick(context, current.network)
    }

    /** The recorder's surroundings; [feed] and [sensors] are the service's (the location provider and the sensor readings). */
    fun recorderDeps(
        feed: LocationFeed,
        sensors: () -> SensorSample = { SensorSample.None },
    ) = RecorderDeps(
        walks = walks,
        originals = originals,
        queue = queue,
        feed = feed,
        clock = clock,
        uuid = newUuid,
        settings = { settings.settings.value },
        sensors = sensors,
        zones = { walks.zones() },
        // Read on the login source's own dispatcher (the Keystore blocks), whichever thread the recorder's scope is on.
        owner = { login.current()?.owner ?: Owners.GUEST },
        utcOffsetS = { TimeZone.getDefault().getOffset(clock.now()) / MILLIS_PER_SECOND },
        lang = lang,
        running = ::runningWalk,
        oweEnd = owed::endWalk,
    )

    /** A recorder over this graph's stores, which the upload then follows ([Uploader]'s rekey and account-deleted stop). */
    fun newRecorder(
        feed: LocationFeed,
        scope: CoroutineScope,
        sensors: () -> SensorSample = { SensorSample.None },
    ): Recorder {
        val made = Recorder(recorderDeps(feed, sensors), scope)
        recorder = made
        // The service ended and took its scope along: the graph, which outlives it, must not keep a recorder nobody can ask.
        scope.coroutineContext[Job]?.invokeOnCompletion { if (recorder === made) recorder = null }
        return made
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1000

        /** The longest a Discard waits for the Stop of a live sharing. */
        private const val STOP_BOUND_MS = 4_000L

        /** Events the upload has made and nobody has taken yet: a round makes a handful. */
        private const val EVENT_BUFFER = 64

        private val events = MutableSharedFlow<SyncEvent>(extraBufferCapacity = EVENT_BUFFER)

        /**
         * What the upload found out (a plain `401`, a deleted account, a trip kept as new, rejected or gone), **of every graph the
         * process makes**: "Remove everything" drops the graph and the next one speaks into the same flow, so a collector started
         * once keeps hearing. `TurLinkApp` collects it into `AccountViewModel` ([no.turlink.app.sync.forwardVerdicts]: a refused token
         * signs out, a deleted account erases, D14 and D15), and 9b's screens and notification collect it for their notes. A round
         * with nobody collecting loses the event, and that is safe: a refused token is refused again at the next start.
         */
        val syncEvents: SharedFlow<SyncEvent> = events.asSharedFlow()
        private const val SETTINGS_PREFS = PreferencesSettingsStore.PREFS_NAME

        @Volatile
        private var instance: RecordingGraph? = null

        /** The process's graph on the device's own storage and the real API. */
        fun get(context: Context): RecordingGraph =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        /** The process's graph if one was made, without making it: "Remove everything" and a deleted account only touch what exists. */
        fun current(): RecordingGraph? = instance

        /** Makes [graph] the process's (a test's, and null for "Remove everything"); the one it replaces is let go for good. */
        fun install(graph: RecordingGraph?) {
            synchronized(this) {
                instance?.takeIf { it !== graph }?.retire()
                instance = graph
            }
        }

        /**
         * Runs [erase] ("Remove everything") with the making of a graph shut: a [get] on another thread that finds none waits until
         * the erase is over, and only then makes the new one. So nothing, the upload's worker or a service that starts, opens the
         * database or the preferences while they are being deleted. [erase] must not wait for a thread that may be inside [get]
         * once the graph is taken.
         */
        fun <T> whileErasing(erase: () -> T): T = synchronized(this) { erase() }

        private fun create(app: Context): RecordingGraph {
            val db = TurLinkDatabase.getInstance(app)
            val settings = PreferencesSettingsStore(app.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE))
            val http = HttpTripApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME)
            return RecordingGraph(
                walks = roomWalkStore(db),
                queue = roomUploadQueue(db),
                originals = roomOriginals(db),
                settings = settings,
                login = SessionLoginSource(KeystoreSessionStore(app)),
                api = http,
                lang = { AppLocale.of(app).tag },
                network = { NetworkGate.allows(app, settings.settings.value.network) },
                connection = NetworkGate.watch(app),
                browse = http,
                tripsCache = roomTripsCache(db),
                social = HttpSocialApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                live = HttpLiveApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                routes = HttpRoutesApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                favourites = HttpFavouritesApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                reports = HttpReportsApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                weather = HttpWeatherApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                guestFavourites =
                    PreferencesGuestFavourites { app.getSharedPreferences(PreferencesGuestFavourites.PREFS_NAME, Context.MODE_PRIVATE) },
                trackChoices = PreferencesTrackChoices(app.getSharedPreferences(PreferencesTrackChoices.PREFS_NAME, Context.MODE_PRIVATE)),
                unsentChoices =
                    PreferencesUnsentChoices(app.getSharedPreferences(PreferencesUnsentChoices.PREFS_NAME, Context.MODE_PRIVATE)),
                saveMapChoices = httpMapChoices(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                liveOwner = http,
                elapsed = SystemClock::elapsedRealtime,
                barred = { NetworkGate.barred(app, settings.settings.value.network) },
                stopOwed = { UploadScheduler.kickStop(app) },
                warningsApi = HttpWarningsApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
                warningStore = deviceWarningStore(app),
                owedStore = PreferencesOwed(app.getSharedPreferences(PreferencesOwed.PREFS_NAME, Context.MODE_PRIVATE)),
                statsDirectory = { File(app.noBackupFilesDir, "statistics") },
                radarApi = HttpRadarApi(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME),
            )
        }
    }
}
