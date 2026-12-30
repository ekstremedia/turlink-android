package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.follow.Along
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.OneWay
import no.turlink.app.follow.Whereabouts
import no.turlink.app.radar.OfflineRadarApi
import no.turlink.app.radar.RadarApi
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.Zone
import no.turlink.app.routes.OfflineReportsApi
import no.turlink.app.routes.OfflineRoutesApi
import no.turlink.app.routes.ReportsApi
import no.turlink.app.routes.RoutesApi
import no.turlink.app.sync.Connection
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.BrowseApi
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.NoTripsCache
import no.turlink.app.trips.OfflineBrowseApi
import no.turlink.app.trips.Review
import no.turlink.app.trips.ReviewStatus
import no.turlink.app.trips.ReviewTrip
import no.turlink.app.trips.Sample
import no.turlink.app.trips.ServerTrack
import no.turlink.app.trips.TripsCache
import no.turlink.app.trips.TripsState
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.weather.OfflineWeatherApi
import no.turlink.app.weather.Oslo
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import java.time.Instant
import java.time.temporal.ChronoUnit

/** A made-up answer for the weather as of now: the chip and the panel read the phone's clock. */
internal fun weatherAnswer(): JSONObject {
    val hour = Instant.now().truncatedTo(ChronoUnit.HOURS)

    fun at(hours: Long) = hour.plus(hours, ChronoUnit.HOURS).toString()

    fun step(hours: Long) =
        JSONObject()
            .put("time", at(hours))
            .put("sym", "lightrainshowers_day")
            .put("t", 3 + hours % 5)
            .put("rain", 0.4)
            .put("wind", 4)
            .put("gust", 9)
            .put("dir", 315)
    val today = hour.atZone(Oslo).toLocalDate()
    val days =
        (0L..6L).map {
            JSONObject()
                .put("date", today.plusDays(it).toString())
                .put("sym", "partlycloudy_day")
                .put("tmin", -2)
                .put("tmax", 6)
                .put("rain", 1.2)
                .put("wind", 6)
        }
    return JSONObject()
        .put("updated", at(-1))
        .put("fetched", at(0))
        .put("expires", at(2))
        .put("height", 1117)
        .put("now", step(0))
        .put("hours", JSONArray((1L..48L).map(::step)))
        .put("days", JSONArray(days))
        .put("sun", JSONObject().put("date", today.toString()).put("state", "midnight_sun"))
}

/**
 * A made-up nowcast that begins [agoMin] minutes ago and is current for a while: [rates] are mm an hour, five minutes
 * apart. A [radar] other than `ok` has no steps.
 */
internal fun rainAnswer(
    rates: List<Double> = List(23) { 0.0 },
    radar: String = "ok",
    kind: String = "rain",
    agoMin: Long = 1,
): JSONObject {
    val from = Instant.now().minus(agoMin, ChronoUnit.MINUTES)
    val answer = JSONObject().put("radar", radar).put("expires", from.plus(1, ChronoUnit.HOURS).toString()).put("kind", kind)
    if (radar != "ok") return answer
    return answer.put("from", from.toString()).put("rates", JSONArray(rates.mapIndexed { i, mm -> JSONArray(listOf(i * 5, mm)) }))
}

/**
 * The real panes over the map and the real model, without the map under them: what the tests of full screen and of the panes' coming
 * and going share. The recorder's state, the following and the review are the test's to set.
 */
abstract class MapPaneHarness {
    /** The phone's animator duration scale, as the window's recomposer hands it on: 0 is "Remove animations". */
    protected class Scale : MotionDurationScale {
        override var scaleFactor = 1f
    }

    protected val scale = Scale()

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effectContext = scale)

    protected val app: Application = ApplicationProvider.getApplicationContext()
    internal val stores = MemoryStores()
    private val settings = MemorySettingsStore()

    /** Who the device's graph says is signed in: nobody, until a test says otherwise. */
    internal var login: Login? = null
    internal val clock = TestClock()
    internal val server = FakeServer()

    /** The network as the graph tells the model of it: none, until a test says otherwise. */
    internal val connection = MutableStateFlow(Connection.NONE)

    /** What answers for the weather (R46): no network, until a test says otherwise. */
    internal var weather: WeatherApi = OfflineWeatherApi

    /** What answers for the warnings (R52): the site has them off, until a test says otherwise. */
    internal var warnings: WarningsApi =
        object : WarningsApi by OfflineWarningsApi {
            override suspend fun list(etag: String?) = Reply(404)
        }

    /** What answers for the precipitation radar (R54): the site has none, until a test says otherwise. */
    internal var radar: RadarApi =
        object : RadarApi by OfflineRadarApi {
            override suspend fun list(etag: String?) = Reply(404)
        }

    /** A ground of the theme's own under the panes, for pictures of them. */
    protected var ground by mutableStateOf(false)

    /** What a zone waits for on its way into the database: nothing, until a test holds it. */
    internal var beforeZoneSaved: suspend () -> Unit = {}

    /** The database cannot give the zones just now. */
    internal var zonesUnreadable = false

    /** What a read of the kept walks waits for: nothing, until a test makes the storage slow. */
    internal var beforeWalksRead: () -> Unit = {}

    /** What reads a share's code (R28): no network, until a test says otherwise. */
    internal var sharedReply: ((String) -> Reply)? = null
    internal lateinit var model: MapScreenModel

    internal var state by mutableStateOf(RecorderState())
    internal var following by mutableStateOf<FollowState?>(null)
    internal var browse by mutableStateOf(TripsState())

    /** A trip is late, whatever the model says: for the tests of the panes' coming and going. */
    protected var lateShown by mutableStateOf(false)
    protected var tilesFallback by mutableStateOf(false)
    protected var records = 0

    /** Presses that reached what lies under the panes, where the map is. */
    protected var mapPresses = 0
    protected var fontScale by mutableFloatStateOf(1f)
    protected var dark by mutableStateOf(false)

    /** How far ahead of the phone's clock the weather's words read it. */
    protected var clockAheadMs by mutableLongStateOf(0L)

    /** What answers for the route catalogue: no network, unless a test says otherwise. */
    protected open fun routesApi(): RoutesApi = OfflineRoutesApi

    /** What takes a walker's report of a route: no network, unless a test says otherwise. */
    protected open fun reportsApi(): ReportsApi = OfflineReportsApi

    /** Where a route that is followed is kept: nowhere, unless a test says otherwise. */
    protected open fun tripsCache(): TripsCache = NoTripsCache

    /** What answers for the danger warnings (R52): [warnings], whatever it is by then. */
    internal open fun warningsApi(): WarningsApi =
        object : WarningsApi {
            override suspend fun list(etag: String?) = warnings.list(etag)

            override suspend fun shapes(hash: String) = warnings.shapes(hash)

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ) = warnings.texts(source, language, etag)
        }

    /** How the weather chip and its panel are one thing (R43), for the tests of that. */
    internal var grow = WeatherGrow()

    /** What the screen made of the warnings for the map in its last composition. */
    internal var warnedMap: WarnedMap? = null

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks =
                    object : WalkStore by stores.walks {
                        override suspend fun putZone(zone: Zone): Zone {
                            beforeZoneSaved()
                            return stores.walks.putZone(zone)
                        }

                        override suspend fun allWalks(): List<Walk> {
                            beforeWalksRead()
                            return stores.walks.allWalks()
                        }

                        override suspend fun zones(): List<Zone> {
                            check(!zonesUnreadable) { "the zones cannot be read" }
                            return stores.walks.zones()
                        }
                    },
                queue = stores.queue,
                originals = stores.originals,
                settings = settings,
                login = { login },
                api = server,
                clock = clock,
                io = Dispatchers.Unconfined,
                connection = connection,
                routes = routesApi(),
                reports = reportsApi(),
                tripsCache = tripsCache(),
                warningsApi = warningsApi(),
                radarApi =
                    object : RadarApi {
                        override suspend fun list(etag: String?) = radar.list(etag)

                        override suspend fun picture(file: String) = radar.picture(file)
                    },
                weather =
                    object : WeatherApi {
                        override suspend fun forecast(cell: WeatherCell) = weather.forecast(cell)

                        override suspend fun rain(cell: WeatherCell) = weather.rain(cell)
                    },
                browse =
                    object : BrowseApi by OfflineBrowseApi {
                        override suspend fun shared(
                            code: String,
                            maxPoints: Int,
                        ): Reply = sharedReply?.invoke(code) ?: OfflineBrowseApi.shared(code, maxPoints)
                    },
            ),
        )
        model = MapScreenModel(app)
        // The scale bar is drawn once the map has told where it looks.
        model.cameraMoved(CameraInfo(LatLon(61.6, 8.3), 14.0, 5.0))
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        RecordingGraph.install(null)
    }

    @Composable
    protected fun Panes() {
        val ui by model.ui.collectAsState()
        val late by model.uploadLate.collectAsState()
        val trimming by model.trimmer.state.collectAsState()
        val chosen by model.settings.collectAsState()
        val density = Density(LocalDensity.current.density, fontScale)
        CompositionLocalProvider(LocalDensity provides density) {
            TurLinkForestTheme(darkTheme = dark) {
                val under = if (ground) Modifier.background(MaterialTheme.colorScheme.background) else Modifier
                // As the map screen's own surface gives the words their colour.
                val ink = if (ground) MaterialTheme.colorScheme.onBackground else LocalContentColor.current
                CompositionLocalProvider(LocalContentColor provides ink) {
                    val taps = remember { TapOutside() }
                    Box(Modifier.fillMaxSize().then(under).closingTaps(taps, model)) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .touchedAs(TouchedPart.MAP, taps)
                                .pointerInput(Unit) {
                                    detectTapGestures {
                                        mapPresses++
                                        // As the map's own click listener does.
                                        model.mapTapped()
                                    }
                                }
                                // A drag and a pinch are the map's, and no tap.
                                .pointerInput(Unit) { detectTransformGestures { _, _, _, _ -> } },
                        )
                        // As the map screen wires them.
                        WarningsInUse(model.warnings, inFront = true)
                        val warned = rememberWarnedMap(model.warnings, chosen, inFront = true)
                        warnedMap = warned
                        SayQuietDay(warned, inFront = true) { words, tag -> model.say(words, tag = tag) }
                        val away = radarAway(ui, browse, recording = state.phase != Phase.IDLE)
                        RadarInUse(model.radar, inFront = true, away, ui.weather, chosen.layer == MapLayer.SATELLITE)
                        MapPaneLayer(
                            model = model,
                            ui = ui,
                            state = state,
                            following = following,
                            browse = browse,
                            trimming = trimming,
                            onTrimHeight = {},
                            signedIn = login != null,
                            accountOwner = login?.owner ?: Owners.GUEST,
                            uploadLate = lateShown || (late != null && late == login?.owner),
                            tilesFallback = tilesFallback,
                            now = 60_000,
                            actions = PaneActions({}, { records++ }, {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }),
                            weatherClock = { System.currentTimeMillis() + clockAheadMs },
                            warnings = warned,
                            weatherGrow = grow,
                            taps = taps,
                        )
                    }
                }
            }
        }
    }

    protected fun screen() = compose.setContent { Panes() }

    /** The upload gets no answer until [FakeServer.clearFailures]: the map sends what waits by itself, and here it stays waiting. */
    internal fun nothingGoesUp() = listOf("put", "points", "end").forEach { server.fail(it, Reply(0), times = 1_000) }

    protected fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    protected fun bounds(tag: String): DpRect = drawn(tag).getUnclippedBoundsInRoot()

    protected fun here(vararg tags: String) = tags.forEach { drawn(it).assertIsDisplayed() }

    /** Not for a finger or a screen reader, and not drawn. */
    protected fun gone(vararg tags: String) =
        tags.forEach { tag ->
            compose.onNodeWithTag(tag).assertDoesNotExist()
            val placed = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }
            placed.forEach { node ->
                val at = node.boundsInRoot
                assertTrue("$tag is drawn at $at", at.width == 0f || at.height == 0f)
            }
        }

    /** On its way out: still drawn, and not for a screen reader. */
    protected fun leaving(vararg tags: String) =
        tags.forEach {
            drawn(it).assertExists()
            compose.onNodeWithTag(it).assertDoesNotExist()
        }

    protected fun press(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    protected fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    protected fun change(what: () -> Unit) {
        compose.runOnUiThread(what)
        compose.waitForIdle()
    }

    /** A change while the clock stands still, as far as the screen. */
    protected fun now(change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    /** A finger on the middle of where [tag] is drawn now: it goes to whatever takes it there. */
    protected fun touch(tag: String) {
        val at =
            drawn(tag)
                .fetchSemanticsNode()
                .boundsInRoot.center
        compose.onRoot().performTouchInput { click(Offset(at.x, at.y)) }
    }

    internal fun recording(
        phase: Phase = Phase.RECORDING,
        fixes: Int = 3,
    ) = RecorderState(phase = phase, walk = Walk(uuid = "w1", owner = Owners.GUEST, startedAtMs = 0, nextN = fixes))

    internal fun reviewing(): TripsState {
        val samples = List(3) { i -> Sample(LonLatPoint(8.28 + i / 1000.0, 61.62), 1120.0 + i, i * 60.0) }
        val trip =
            ReviewTrip(
                uuid = "t1",
                name = "Tur",
                startedAtMs = 0,
                utcOffsetS = 0,
                distanceM = 120.0,
                ascentM = null,
                durationS = 60.0,
                segments = listOf(samples.map { it.at }),
                samples = samples,
                onDevice = true,
                onServer = false,
                track = ServerTrack(samples.map { it.at.lon }, samples.map { it.at.lat }, samples.map { it.ele }, listOf(0)),
            )
        return TripsState(review = Review("t1", ReviewStatus.READY, trip))
    }

    /** A route that is followed, from half way along it, or 85 m beside that. [tell]: they asked to be told when they leave it. */
    internal fun walking(
        offRoute: Boolean = false,
        tell: Boolean = false,
        goal: Guide.ToGoal? = null,
        name: String = "Rute",
    ) = FollowState(
        uuid = "f1",
        name = name,
        segments = listOf(listOf(LonLatPoint(8.28, 61.62), LonLatPoint(8.29, 61.62))),
        way = OneWay(1000.0),
        seen = Whereabouts(if (offRoute) 85.0 else 4.0, LonLatPoint(8.285, 61.62), offRoute, Along(500.0, 500.0, 500.0)),
        aim = FollowAim(goal?.let { Guide.Goal.At(it.atM) }, tell),
        toGoal = goal,
    )
}
