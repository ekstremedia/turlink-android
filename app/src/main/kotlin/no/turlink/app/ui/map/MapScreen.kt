package no.turlink.app.ui.map

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.follow.FollowAsk
import no.turlink.app.follow.FollowState
import no.turlink.app.i18n.AppLocale
import no.turlink.app.links.openIfAvailable
import no.turlink.app.links.openInBrowser
import no.turlink.app.map.Appearance
import no.turlink.app.map.Heading
import no.turlink.app.map.LocateMode
import no.turlink.app.map.MapDetails
import no.turlink.app.map.OwnPosition
import no.turlink.app.map.PatientCalls
import no.turlink.app.map.Questions
import no.turlink.app.map.StyleLoader
import no.turlink.app.map.ZoneDrawing
import no.turlink.app.map.details
import no.turlink.app.map.offlineTileCache
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.ThemeChoice
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.owesServer
import no.turlink.app.recording.service.PositionSource
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.routes.CourseMark
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RoutePress
import no.turlink.app.routes.RouteProblem
import no.turlink.app.routes.RouteStory
import no.turlink.app.routes.RouteWords
import no.turlink.app.sync.SharePhase
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.FinderStatus
import no.turlink.app.trips.HeatStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.ReviewMenu
import no.turlink.app.trips.ReviewStatus
import no.turlink.app.trips.TracksView
import no.turlink.app.trips.Trimming
import no.turlink.app.trips.TripsState
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.LocalVeiled
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.collectHere
import no.turlink.app.ui.social.LiveSharingSign
import no.turlink.app.ui.social.ShareBar
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.wordsAtStart
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.ui.warnings.WarningDialog
import no.turlink.app.ui.warnings.along
import no.turlink.app.ui.warnings.here
import no.turlink.app.ui.warnings.rememberWarningWords
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.dayDate
import no.turlink.app.weather.Radar
import no.turlink.app.weather.Shown
import no.turlink.app.weather.startWait
import kotlin.math.floor
import kotlin.math.roundToInt

/** The few things the notifications ask of the screen (the Finish button, the Resume tap), handed over by the activity. */
object LaunchRequests {
    // Conflated: a request made before the screen is composed (a cold start from a notification) waits for it.
    private val channel = Channel<Request>(Channel.CONFLATED)

    /** What the notification asked for, in the order it came. */
    val requests = channel.receiveAsFlow()

    data class Request(
        val finish: Boolean,
        val resume: Boolean,
    )

    fun offer(
        finish: Boolean,
        resume: Boolean,
    ) {
        if (finish || resume) channel.trySend(Request(finish, resume))
    }
}

private const val NOTE_MS = 5_000L

/**
 * The map: the app's first screen (decisions 34 to 41, R7 to R41), laid out as the web's `/map`. The map fills the screen under the header
 * and the bar; what is shown follows the recorder (idle: the three actions; recording or paused: the walk's numbers and buttons) and the
 * [MapScreenModel]'s dialogs. The menu leads to the account and the settings.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MapScreen(
    model: MapScreenModel,
    account: AccountUiState,
    onOpenAccount: () -> Unit,
    onOpenSettings: () -> Unit,
    onLogout: () -> Unit,
    onOpenFriends: () -> Unit,
    onOpenStats: () -> Unit,
    onContribution: (trip: String?, edit: Boolean) -> Unit,
    onShareTrip: (uuid: String, title: String) -> Unit,
    onOpenPage: (uuid: String, title: String) -> Unit,
    onDrawn: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    // False while another screen is over the map (R43): the map is then kept, stopped, and everything below does what it did when the
    // map was thrown away there. Whatever follows the lifecycle stops by itself ([no.turlink.app.ui.Behind]).
    val inFront = LocalInFront.current
    val ui by model.ui.collectHere()
    val settings by model.settings.collectHere()
    val state by model.recorder.collectHere()
    val position by model.position.collectHere()
    val tracks by model.tracks.collectHere()
    val browse by model.browse.state.collectHere()
    val following by model.following.collectHere()
    val emptied by model.emptied.collectHere()
    val late by model.uploadLate.collectHere()
    val owner = (account as? AccountUiState.SignedIn)?.let { Owners.account(it.user.id) } ?: Owners.GUEST
    val signedIn = account is AccountUiState.SignedIn
    // A finished trip of this account is late to be sent (R46).
    val uploadLate = signedIn && late == owner
    val configuration = LocalConfiguration.current
    val language = AppLocale.of(configuration).tag
    val shareTitle = stringResource(R.string.map_tools_share)
    // The canvas has the projection and says how to read it; Share this view asks.
    val visibleMiddle = remember { VisibleMiddle() }
    val recording = state.phase != Phase.IDLE
    val camera by model.camera.collectHere()
    var reload by remember { mutableIntStateOf(0) }
    // No clock behind a screen.
    val now = key(inFront) { rememberNow(running = inFront) }

    val dark = Appearance.dark(settings.theme, androidx.compose.foundation.isSystemInDarkTheme())
    val zones by model.zones.collectHere()

    // ---- Who is looking, and what came with the activity's intent: each time the map comes in front
    LaunchedEffect(account, inFront) {
        if (!inFront) return@LaunchedEffect
        model.setLeaving((account as? AccountUiState.SignedIn)?.leaving == true)
        if (account !is AccountUiState.Starting) model.setOwner(owner)
    }
    LaunchedEffect(inFront) {
        if (inFront) {
            model.refresh()
            model.followTrips()
        }
    }
    LaunchedEffect(inFront, LocalWindowInfo.current.containerSize) { if (inFront) model.mapOpened() }
    LaunchedEffect(inFront) {
        // A request made over another screen waits for the map.
        if (!inFront) return@LaunchedEffect
        LaunchRequests.requests.collect { request ->
            if (request.resume) model.restoreIfRunning()
            if (request.finish) model.finishFromNotification()
        }
    }

    // ---- The map is in front: the service leaves its questions to the dialogs while this is true, and only while the map is what the
    // person sees (Settings, the account and the sign-in cover it without stopping the activity, and then nothing shows them). The
    // lifecycle here is the map's own, which goes no further than created behind a screen
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val release = RecordingHost.trackLifecycle(lifecycleOwner.lifecycle)
        onDispose(release)
    }

    // Friends' walks on the map (D70). Not held back by the lifecycle: what may no longer be shown is gone at once.
    val liveState = model.live.state.collectAsState()
    val friendsOnMap by remember { derivedStateOf { liveState.value.walks.any { it.position != null } } }
    val friends = remember(model) { FriendsOnMap(model.live.state, model.live::pick, model.live::dismiss) }

    // A dot that is withdrawn fades out: the window stays secure until it has.
    var friendsFading by remember { mutableStateOf(false) }
    LaunchedEffect(friendsOnMap) {
        if (!friendsOnMap) delay(Motion.SMALL_MS.toLong())
        friendsFading = friendsOnMap
    }

    // A walk being recorded is not for the recents overview (the position dot and the line are on this screen), nor is a friend's
    // position: recents keeps a picture of it that nothing would take away when their share ends.
    if ((recording && inFront) || ((friendsOnMap || friendsFading) && inFront)) SecureWindow()

    // ---- Keep the screen on while recording, when the person asked for it
    val view = LocalView.current
    DisposableEffect(recording, settings.screenOn, inFront) {
        view.keepScreenOn = inFront && recording && settings.screenOn
        onDispose { view.keepScreenOn = false }
    }

    // ---- The upload: what waits is sent while the map is seen (R11), and for the late note (R46) the time the phone slept through
    // counts too
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.lookAtUploads()
            model.setInView(true)
            try {
                awaitCancellation()
            } finally {
                model.setInView(false)
            }
        }
    }

    // ---- The compass, only while the map turns with the person and is in front (D49)
    val facing = ui.locate == LocateMode.FACING
    // The needle's north and the map's are not the same. A degree of place changes the difference by less than the needle shakes.
    val place = position?.at?.let { LatLon(it.lat.roundToInt().toDouble(), it.lon.roundToInt().toDouble()) }
    val declination = remember(place) { place?.let { Heading.declination(it, System.currentTimeMillis()) } ?: 0.0 }
    LaunchedEffect(facing, declination, lifecycleOwner) {
        if (!facing) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            HeadingFeed
                .headings(context) { view.display?.rotation ?: Surface.ROTATION_0 }
                .collect { model.onHeading(Heading.round(it + declination)) }
        }
    }

    // ---- Full screen: the system bars go too, and are there over every other screen
    val barsAway = ui.fullscreen && inFront
    DisposableEffect(barsAway, activity) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            val bars = WindowInsetsCompat.Type.systemBars()
            if (barsAway) controller.hide(bars) else controller.show(bars)
        }
        onDispose {
            if (window != null) WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---- The style: the server's, only for the layer chosen (satellite is fetched only while it is), see [rememberLayerStyle]
    val (layer, style) =
        rememberLayerStyle(
            model.settings,
            reload,
            cache = { offlineTileCache(context) },
            load = { StyleLoader.load(BuildConfig.API_BASE_URL, it) },
            onFailed = model::setTilesFailed,
        )
    val contours =
        rememberContours(wanted = settings.contours && style?.fallback == false) {
            StyleLoader.load(BuildConfig.API_BASE_URL, MapLayer.OUTDOOR)
        }
    val calls =
        remember {
            // As it is chosen when a piece is to be asked for again, also before the screen has heard of a change.
            val chosen = model.settings
            PatientCalls.shared.apply { imagery = { chosen.value.layer == MapLayer.SATELLITE } }
        }

    // ---- Permissions, and what each answer goes on to
    val permissions = rememberPermissionFlow(model, settings.sensors, ui.walkAsk)
    val granted = permissions.granted
    LaunchedEffect(granted, inFront) { if (inFront) model.restoreIfRunning() }

    // ---- The person's position, while the screen is in front. While a walk is recorded the service's own fixes give the dot: one
    // reader of the position, not two.
    val readOwnPosition = OwnPosition.sourceWanted(state.phase, granted)
    LaunchedEffect(readOwnPosition) {
        if (!readOwnPosition) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            PositionSource(context).positions().collect(model::onPosition)
        }
    }
    LaunchedEffect(state.last) {
        val last = state.last
        if (state.phase == Phase.RECORDING && last != null) model.onPosition(OwnPosition.fromFix(last))
    }

    val colours =
        OverlayColours(
            MapColours.Walk.toArgb(),
            MapColours.Track.toArgb(),
            MapColours.Start.toArgb(),
            MapColours.Zone.toArgb(),
            MapColours.Follow.toArgb(),
            MapColours.Heat.toArgb(),
            MapColours.Found.toArgb(),
            MapColours.Recording.toArgb(),
        )
    val review = browse.review
    val reviewed = review?.trip?.takeIf { review.status == ReviewStatus.READY }
    val trimming by model.trimmer.state.collectHere()
    val trimSubject = trimming?.subject
    val trimLine = remember(trimSubject) { trimSubject?.let { TrimLine(it.fixes) } }
    val reviewRoom = remember(reviewed?.uuid, LocalWindowInfo.current.containerSize) { ReviewRoom() }
    LaunchedEffect(reviewRoom, reviewRoom.head, reviewRoom.foot, trimSubject == null) {
        if (reviewed != null && trimSubject == null && reviewRoom.ready(reviewed.running)) {
            model.frameReview(reviewed, own = true)
        }
    }
    var trimHeight by remember { mutableIntStateOf(0) }
    // What the forecast's sheet lies over at the bottom of a phone's map, in pixels (R46); 0 without it.
    var forecastCovers by remember { mutableIntStateOf(0) }
    // The bar's open sheet takes a part of the map (R27): the map goes up half as far, so that its middle, where the person is while it
    // follows them, is the middle of what is left.
    var pairCovers by remember { mutableIntStateOf(0) }
    val lifted by animateIntAsState(pairCovers / 2, Motion.pane(), label = "the map over a sheet")
    // The whole track is framed once the trimmer has its height: it stands between the card and the trimmer.
    LaunchedEffect(trimSubject, trimHeight > 0) {
        if (trimSubject != null && trimHeight > 0) model.fitTo(trimSubject.fixes.map { LatLon(it.lat, it.lon) }, own = true)
    }
    val dot = if (reviewed != null) model.browse.dot()?.at else null
    val found by model.routes.state.collectHere()
    var mapDrawn by remember { mutableStateOf(false) }
    val discovery = settings.routes && !recording && following == null && review == null && trimSubject == null && ui.placing == null
    RouteDiscovery(model, calls, enabled = inFront && mapDrawn && discovery)
    val catalogue = !recording && ui.showsCatalogue(found.open?.favourite == true)
    val selection = found.open?.takeIf { catalogue }
    val overlay =
        Overlay(
            walk = state.line,
            start = state.line.firstOrNull()?.firstOrNull(),
            // A walk is private (R19, R41): while one is recorded nothing of other trips is drawn.
            tracks =
                when {
                    recording || selection != null -> TracksView(emptyList(), emptyList(), emptyList())
                    // The trip that is trimmed is drawn by the trimmer alone, or its cut ends would show under the dashes (R44).
                    trimSubject != null -> tracks.without(trimming?.uuid)
                    else -> tracks
                },
            heat =
                if (signedIn &&
                    settings.heat &&
                    selection == null &&
                    !recording &&
                    settings.heatFriends == browse.heat.friends
                ) {
                    browse.heat.trails.orEmpty()
                } else {
                    emptyList()
                },
            review = if (trimSubject != null) emptyList() else reviewed?.segments.orEmpty(),
            dot = dot.takeIf { trimSubject == null },
            followed = if (trimSubject != null) emptyList() else following?.segments.orEmpty(),
            walked = if (trimSubject != null) emptyList() else following?.walked.orEmpty(),
            position = position,
            // The circles as they were drawn (never the shifted ones), only while a new zone is being placed, and never sent anywhere.
            zones = if (ZoneDrawing.shown(ui.placing != null)) zones.map { ZoneCircle(LatLon(it.lat, it.lon), it.radius) } else emptyList(),
            emptied = emptied,
        )

    // ---- The finder. Collapsing the preview keeps its line and photo covers.
    val finding = ui.finder && !recording
    val near = RoutesOnMap.near(camera)
    // A route too small to be seen as a line has a dot. That changes slowly with the zoom, so it is worked out for halves of it.
    val zoomStep = camera?.let { floor(it.zoom * 2) }
    val visible = inFront && !LocalVeiled.current && !ui.fullscreen
    val displayed = selection?.preview?.takeIf { visible }
    val walking = following?.marked?.story?.takeIf { visible && ui.pair == PairHalf.ROUTE && paired(following, browse, ui, recording) }
    val showcase =
        remember(displayed, walking) {
            (displayed?.let(::RouteStory) ?: walking)?.let { RouteShowcase(it, model.routes::locate) }
        }
    if (displayed != null && showcase != null) {
        SelectedRoutePhotos(showcase, selection.messages.orEmpty(), ui.routeSelected, model.routes.finder::retry)
    }
    val picking by model.reports.picking.collectAsStateWithLifecycle(false)
    val reportPin by model.reports.pin.collectAsStateWithLifecycle(null)
    val paths =
        remember(found, near, zoomStep, discovery, catalogue, ui.finderTab, ui.routeSelected, reportPin) {
            val scale = camera?.metresPerPixel
            if (scale != null && (discovery || selection != null)) {
                RoutePaths.of(
                    if (catalogue) found else found.copy(open = null),
                    near && discovery,
                    scale,
                    ui.routeSelected,
                    reportPin,
                    listed = discovery && finding && ui.finderTab == FinderTab.PUBLIC,
                )
            } else {
                null
            }
        }
    // The way of the route that is looked at, else of the one that is followed. A review has the map to itself.
    val markWords =
        mapOf(
            CourseMark.Kind.START to stringResource(R.string.routes_mark_start),
            CourseMark.Kind.END to stringResource(R.string.routes_mark_end),
            CourseMark.Kind.TURN to stringResource(R.string.routes_mark_turn),
            CourseMark.Kind.START_END to stringResource(R.string.routes_mark_start_end),
        )
    val goalWords = stringResource(R.string.map_follow_goal)
    val walkedOn = following?.takeIf { reviewed == null }
    val course =
        remember(paths?.course, paths?.open, walkedOn, markWords, goalWords) {
            val looked = paths?.course
            when {
                looked != null ->
                    CourseShown(
                        looked.way,
                        looked.marks.map { it.at to markWords.getValue(it.kind) },
                        if (looked.directed) listOf(looked.way) else emptyList(),
                    )
                paths?.open == true || walkedOn == null -> null
                else -> CourseShown.ofFollowed(walkedOn, markWords, goalWords)
            }
        }
    LaunchedEffect(inFront) { model.setInFront(inFront) }

    // ---- The warnings (R52). Their client asks only while the map is in front, so it is told before anything needs them.
    WarningsInUse(model.warnings, inFront)
    val warnings = rememberWarnedMap(model.warnings, settings, inFront)
    SayQuietDay(warnings, inFront) { words, tag -> model.say(words, tag = tag) }
    // ---- The precipitation radar (R54)
    val photo = layer == MapLayer.SATELLITE && style?.fallback == false
    RadarInUse(model.radar, inFront, radarAway(ui, browse, recording), ui.weather, photo)
    val signWords =
        mapOf(
            Source.FLOOD to stringResource(R.string.map_warnings_flood),
            Source.LANDSLIDE to stringResource(R.string.map_warnings_landslide),
        )
    // What the finder or the trimmer lies over at the bottom of the map, with the phone's own bar. A wide screen's finder stands beside it.
    val underPanel =
        with(LocalDensity.current) {
            val bar = stillInsets.getBottom(this)
            val reviewFoot = if (reviewed != null && trimSubject == null) reviewRoom.foot else 0
            footCovered(
                finder =
                    ((finderHeight(configuration.screenHeightDp.dp) + FootMargin).roundToPx() + bar)
                        .takeIf { finding && configuration.screenWidthDp < WIDE_FROM_DP },
                forecast = forecastCovers,
                forecastOpen = ui.weather,
                trimmer =
                    (trimHeight + UnderTrimmer.roundToPx() + bar).takeIf { trimSubject != null && trimHeight > 0 }
                        ?: (reviewFoot + UnderTrimmer.roundToPx() + bar).takeIf { reviewFoot > 0 },
            )
        }

    // A wide screen's finder or own list, for what is framed on the map beside it.
    val windowWide = LocalWindowInfo.current.containerSize.width
    val direction = LocalLayoutDirection.current
    val column =
        with(LocalDensity.current) {
            val wide = configuration.screenWidthDp >= WIDE_FROM_DP
            val list = wide && listOpen(ui, recording) && !ui.fullscreen
            val beside =
                if (list) {
                    stillInsets.getLeft(this, direction) + columnWidth(configuration.screenWidthDp).roundToPx()
                } else {
                    0
                }
            // Over a followed route the forecast's pane counts as the card does, where it leaves room beside it (R46).
            val paneWide =
                forecastPaneWidth(
                    (windowWide - stillInsets.getLeft(this, direction) - stillInsets.getRight(this, direction)).toDp(),
                    configuration.screenHeightDp,
                    if (list) columnWidth(configuration.screenWidthDp) else 0.dp,
                ) + PaneInset
            val paned =
                wide &&
                    ui.weather &&
                    following != null &&
                    browse.review == null &&
                    !ui.fullscreen &&
                    configuration.screenWidthDp.dp - beside.toDp() - paneWide >= FRAME_LEAST
            if (list || paned) {
                MapColumn(
                    beside = beside,
                    foot = stillInsets.getBottom(this),
                    pane = if (paned) paneWide.roundToPx() else 0,
                )
            } else {
                null
            }
        }
    val headPx =
        with(LocalDensity.current) {
            val wide = configuration.screenWidthDp >= WIDE_FROM_DP
            // A phone that follows a route has no header.
            val header =
                if (wide) {
                    WIDE_HEADER
                } else if (paired(following, browse, ui, recording)) {
                    0.dp
                } else {
                    52.dp
                }
            stillInsets.getTop(this) + header.roundToPx() + (reviewRoom.head.takeIf { reviewed != null && trimSubject == null } ?: 0)
        }
    // While the route's sheet is open a press on the route is a goal (R27), where there is a way to it.
    val aimed = following?.takeIf { it.way != null && ui.pair == PairHalf.ROUTE && !ui.fullscreen && paired(it, browse, ui, recording) }
    val aim =
        aimed?.let { route ->
            AimOnRoute(route.segments, route.toGoal?.let { LonLatPoint(it.lon, it.lat) }) { place ->
                model.askFollow(if (place == null) FollowAsk.Aim(null) else FollowAsk.AimNear(place))
            }
        }

    TurLinkForestTheme(darkTheme = dark) {
        Surface(
            modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("map-screen"),
            color = MaterialTheme.colorScheme.background,
        ) {
            val taps = remember { TapOutside() }
            Box(Modifier.fillMaxSize().closingTaps(taps, model)) {
                MapCanvas(
                    styleJson = style?.json,
                    calls = calls,
                    satellite = photo,
                    details = settings.details,
                    contours = contours,
                    start = camera,
                    turnable = ui.placing == null,
                    overlay = overlay,
                    colours = colours,
                    commands = model.commands,
                    onCamera = model::cameraMoved,
                    onGesture = model::gesture,
                    onSettled = model::viewSettled,
                    onTrip = model::openReview,
                    paths = paths,
                    showcase = showcase.takeUnless { picking },
                    course = course,
                    trim = trimLine?.let { line -> trimming?.let { TrimShown(line, it.ends) } },
                    covered = underPanel,
                    column = column,
                    finderOpen = ui.finder,
                    onGround = model.routes::groundSeen,
                    onPaths = { hits ->
                        model.setFinder(true)
                        model.setFinderTab(FinderTab.PUBLIC)
                        model.routes.press(hits)
                    },
                    onPart = model.routes.finder::choosePart,
                    // The blank style that stands in while the chosen one is on its way is not the map; late, it is what there is.
                    onDrawn = { late ->
                        if (late || style?.fallback == false) {
                            onDrawn()
                            mapDrawn = true
                        }
                    },
                    onRest = model::cameraRested,
                    headPx = headPx,
                    onBrokeOff = model::cameraBrokeOff,
                    onCarried = model::cameraCarries,
                    onKept = model::cameraKeeps,
                    middle = visibleMiddle,
                    friends = friends,
                    warnings =
                        WarningsOnCanvas(warnings.picture, signWords) { at, closed ->
                            val now = model.ui.value
                            val busy = now.placing != null || model.trimmer.state.value != null
                            warnings.press(at, closed, busy)
                        },
                    radar = model.radar,
                    onTap = model::mapTapped,
                    onPlace = model::placeReport,
                    aim = aim,
                    modifier = Modifier.offset { IntOffset(0, -lifted) },
                    touch = Modifier.touchedAs(TouchedPart.MAP, taps),
                )

                ZonePlacing(ui.placing?.radiusM, camera?.metresPerPixel, Modifier.fillMaxSize())

                MapPaneLayer(
                    showcase = showcase,
                    model = model,
                    ui = ui,
                    state = state,
                    following = following,
                    browse = browse,
                    trimming = trimming,
                    onTrimHeight = { trimHeight = it },
                    reviewRoom = reviewRoom,
                    onForecastCovers = { forecastCovers = it },
                    onPairCovers = { pairCovers = it },
                    signedIn = signedIn,
                    accountOwner = owner,
                    uploadLate = uploadLate,
                    tilesFallback = style?.fallback == true,
                    now = now,
                    warnings = warnings,
                    actions =
                        PaneActions(
                            onLocate = { permissions.press(AfterPermission.LOCATE) },
                            onRecord = { permissions.press(AfterPermission.RECORD) },
                            onFollow = { permissions.press(AfterPermission.FOLLOW) },
                            onFollowRoute = { permissions.press(AfterPermission.FOLLOW_ROUTE) },
                            onPermissionAllow = {
                                permissions.again(ui.restoreAfterPermission)
                            },
                            onRetryTiles = {
                                model.setTilesFailed(false)
                                reload++
                            },
                            onOpenAccount = onOpenAccount,
                            onShareTrip = onShareTrip,
                            onOpenPage = onOpenPage,
                            onOpenSettings = onOpenSettings,
                            onOpenFriends = onOpenFriends,
                            onOpenStats = onOpenStats,
                            onContribution = onContribution,
                            onAbout = { openInBrowser(context, ApiEndpoint.aboutUrl(BuildConfig.API_BASE_URL, language)) },
                            onGpx = { openInBrowser(context, ApiEndpoint.gpxUrl(BuildConfig.API_BASE_URL, language, draw = false)) },
                            onDraw = { openInBrowser(context, ApiEndpoint.gpxUrl(BuildConfig.API_BASE_URL, language, draw = true)) },
                            onShareView = {
                                // Full screen puts the finder away, though it stays open: nothing lies over the map then.
                                val seen = if (ui.fullscreen) null else visibleMiddle.read()
                                model.viewLink(seen)?.let { shareViewLink(context, it, shareTitle, model::say) }
                            },
                            onLogout = onLogout,
                        ),
                    taps = taps,
                )

                Dialogs(model, ui, state, now, language, owner, onSignIn = onOpenAccount, onLogout = onLogout)
            }
        }
    }
}

/** Whether something else has the map, so that the radar is off it for now (R54): a trip that is looked at, or a zone that is placed. */
internal fun radarAway(
    ui: MapUi,
    browse: TripsState,
    recording: Boolean,
): Boolean = ui.placing != null || (browse.review != null && !recording)

/** Whether the bar is a followed route and the walk (R27): not in the review, nor while a zone is placed. */
internal fun paired(
    following: FollowState?,
    browse: TripsState,
    ui: MapUi,
    recording: Boolean,
): Boolean = following != null && ui.placing == null && (browse.review == null || recording)

/** What the panes over the map ask of the screen around them: the permissions and the other screens. */
internal class PaneActions(
    val onLocate: () -> Unit,
    val onRecord: () -> Unit,
    val onFollow: () -> Unit,
    val onFollowRoute: () -> Unit,
    val onPermissionAllow: () -> Unit,
    val onRetryTiles: () -> Unit,
    val onOpenAccount: () -> Unit,
    val onShareTrip: (uuid: String, title: String) -> Unit,
    val onOpenPage: (uuid: String, title: String) -> Unit,
    val onOpenSettings: () -> Unit = {},
    val onOpenFriends: () -> Unit = {},
    val onOpenStats: () -> Unit = {},
    val onContribution: (String?, Boolean) -> Unit = { _, _ -> },
    val onAbout: () -> Unit = {},
    val onGpx: () -> Unit = {},
    val onDraw: () -> Unit = {},
    val onShareView: () -> Unit = {},
    val onLogout: () -> Unit = {},
)

private const val MINUTE_MS = 60_000L

/** What the credits' line takes under the trimmer. */
private val UnderTrimmer = 48.dp

/**
 * The phone's insets as they are with its bars out, also while full screen has them away: the tools do not move then (R38).
 */
private val barsInsets: WindowInsets
    @Composable
    get() = stillInsets.union(WindowInsets.ime)

/** [barsInsets] without the keyboard: they change only when the screen itself does. */
private val stillInsets: WindowInsets
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    get() = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

/**
 * Everything over the map but the dialogs, and what Back closes of it, laid out as the web's `/map` on a phone: the header over the map,
 * the bar of the three actions (or of the walk) under it, and between them the map with its cards at the top left, its tools at the
 * top right and what is said or done at its foot.
 *
 * Full screen (R38) leaves the tools, the compass and the credits, and adds the walk's circle top left. Every other part slides out over
 * its nearest edge and goes on being composed there, so that it comes back as it was. What a part shows is decided inside it, apart from
 * that: its panes ([SlotPane]) come, go and trade places there with the one motion (R43), each on its way out with what it showed last.
 *
 * Bottom panels scroll within the space left by the top card and map tools.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun MapPaneLayer(
    model: MapScreenModel,
    ui: MapUi,
    state: RecorderState,
    following: FollowState?,
    browse: TripsState,
    trimming: Trimming?,
    /** How high the trimmer is, in pixels: the track is framed over it. */
    onTrimHeight: (Int) -> Unit,
    reviewRoom: ReviewRoom = remember { ReviewRoom() },
    signedIn: Boolean,
    accountOwner: String,
    uploadLate: Boolean,
    tilesFallback: Boolean,
    now: Long,
    actions: PaneActions,
    /** How many pixels at the bottom of the screen the forecast's sheet lies over; 0 without it (R46). */
    onForecastCovers: (Int) -> Unit = {},
    /** How many pixels over the bar a sheet of a followed route's bar takes on a phone; 0 without one (R27). */
    onPairCovers: (Int) -> Unit = {},
    /** The phone's clock, as the weather's words read it. */
    weatherClock: () -> Long = System::currentTimeMillis,
    /** The warnings (R52): their group in the layers panel, the map's notes and NVE's credit; null: none of it. */
    warnings: WarnedMap? = null,
    /** How the weather chip and its panel are one thing (R43). */
    weatherGrow: WeatherGrow = remember { WeatherGrow() },
    /** Which part of the screen a finger is on, for a tap outside the forecast and the layers panel. */
    taps: TapOutside = remember { TapOutside() },
    showcase: RouteShowcase? = null,
) {
    val context = LocalContext.current
    val settings by model.settings.collectHere()
    val position by model.position.collectHere()
    val camera by model.camera.collectHere()
    val groups by model.groups.collectHere()
    val visibility by model.visibility.collectHere()
    val badges by model.badges.collectHere()
    val found by model.routes.state.collectHere()
    val favourites by model.favourites.state.collectHere()
    // Not held back by the lifecycle: who sees the person is never shown as it was.
    val sharing by model.sharing.collectAsState()
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val language = AppLocale.of(configuration).tag
    val widthDp = configuration.screenWidthDp
    val heightDp = configuration.screenHeightDp
    val form = BarForm.of(widthDp, heightDp)
    val wide = widthDp >= WIDE_FROM_DP
    val lowScreen = heightDp < MIN_HEIGHT_DP
    // A phone on its side and the like: what stands at the foot keeps to the left, and leaves the right to the tools.
    val lowWide = heightDp <= MIN_HEIGHT_DP && widthDp >= LOW_WIDE_FROM_DP
    val recording = state.phase != Phase.IDLE
    val review = browse.review
    val reviewing = review != null && !recording
    val placing = ui.placing != null
    val full = ui.fullscreen
    val insets = barsInsets
    val sides = insets.only(WindowInsetsSides.Horizontal)
    val direction = LocalLayoutDirection.current

    // ---- The bar of a followed route (R27), and which half's sheet is open. In full screen it comes in for whoever asked to be told.
    val paired = paired(following, browse, ui, recording)
    val bare = paired && !form.inHeader
    val called = full && paired && following?.calls == true
    val half = ui.pair?.takeIf { paired && !full && (it == PairHalf.ROUTE || recording) }
    // A sheet goes with what it is of.
    LaunchedEffect(ui.pair, half) { if (ui.pair != null && half == null) model.closePair() }

    // ---- The weather (R46): asked for while the map is in use and there is room for it, shown by the chip or the panel
    val listOpen = listOpen(ui, recording)
    // A phone on its side: the lists leave a strip of map, where the chip would cover the scale and the credits.
    val weatherRoom = !full && !reviewing && !placing && !(!wide && heightDp <= MIN_HEIGHT_DP && listOpen)
    WeatherInUse(model, weatherRoom)
    val forecast by model.weather.shown.collectHere()
    val weatherWords = rememberWeatherWords()
    // While the radar has steps the chip's sentence is counted down each minute, with the map in front.
    val chipTime = rememberMinute(forecast, counting = forecast?.heard?.rain?.radar == Radar.OK, weatherClock)
    val chip = remember(forecast, weatherWords, chipTime) { forecast?.let { weatherWords.chip(it, chipTime) } }

    // ---- What is warned where the map looks (R52), whether or not there is room to show it
    val warned by model.warnings.here.collectHere()
    val warningWords = rememberWarningWords()
    val here = remember(warned, warningWords) { warned?.let(warningWords::here) }
    val sign = here?.sign
    // On its side a phone has the sheet of a followed route's bar in the chip's place. And where a note, or the credits' box, reaches up to it,
    // the chip steps aside: it says the least of the three, and is there again when they go.
    val footTop = remember { mutableIntStateOf(Int.MAX_VALUE) }
    val chipFoot = with(LocalDensity.current) { (PaneInset + ToolSize + StackGap).roundToPx() }
    val footAtChip by remember(chipFoot) { derivedStateOf { footTop.intValue < chipFoot } }
    // On a phone the menu can leave only half of the rain sentence visible. Keep the forecast in use behind it.
    val cardInPlace = (!wide && ui.menu) || (lowScreen && !bare && half != null) || (footAtChip && !ui.weather)
    // The chip goes where the weather's would, and is there for a sign where the weather is silent.
    val onChip =
        ChipShown(chip, sign).takeIf { weatherRoom && !ui.weather && !cardInPlace && (chip != null || sign != null) }

    // The panel goes when the chip would: and on a phone it is one at a time with the finder and the own list.
    val forecastGone = !weatherRoom || chip == null || (!wide && listOpen)
    val panelShown = forecast.takeIf { ui.weather && !forecastGone }
    // The panel grows out of the chip and back into it while there is one to do it with (R43); else it moves as any pane.
    if (onChip?.card != null) weatherGrow.face = onChip
    // Opening takes a chip that is on the screen; closing takes one that is coming, which need not have been laid out yet, as
    // after the screen was made anew.
    val chipComing = weatherRoom && chip != null
    val weatherGrows = if (panelShown != null) weatherGrow.hasChip else chipComing
    val sheetOpen = !wide && panelShown != null
    LaunchedEffect(ui.weather, forecastGone) { if (ui.weather && forecastGone) model.closeWeather() }
    // The end of a recorded walk takes the panel with it on a phone.
    var walked by remember { mutableStateOf(recording) }
    LaunchedEffect(recording) {
        if (walked && !recording && !wide) model.closeWeather()
        walked = recording
    }
    var sheetPx by remember { mutableIntStateOf(0) }

    // ---- The rain where the previewed outing begins (R46): asked about only while the preview is before the person
    val previewSeen = previewOnShow(ui, found, recording, reviewing)
    val waiting = waitingAt(outingStart(found.open, followedRoute(following)).takeIf { previewSeen }, model, weatherWords, weatherClock)

    // Full screen goes before what it has taken away (R38). A zone's controls it has not taken, so while one is placed full screen
    // stays: a finder, list or review hidden under those controls is still closed first, then the placing.
    val liveState = model.live.state.collectAsState()
    val friendOpen by remember { derivedStateOf { liveState.value.focusedWalk?.position != null } }
    BackHandler(
        enabled =
            ui.menu || ui.weather || half != null || friendOpen || ui.finder || ui.mine || placing || full || ui.layers || review != null,
    ) {
        when {
            ui.menu -> model.setMenu(false)
            ui.layers -> model.setLayers(false)
            half != null -> model.closePair()
            // The forecast panel closes where Escape closes it on the web: after the layers menu, before the rest (R38).
            ui.weather -> model.closeWeather()
            // A friend's open card, before what lies under it.
            friendOpen -> model.live.dismiss()
            full && !placing -> model.setFullscreen(false)
            // One step back at a time: the report's wait for a press on the map, from a route to the list, and then out.
            ui.finder && model.reports.stopPicking() -> {}
            ui.finder -> {
                // "Mine and shared" has a step of its own only while a favourite is looked at in it (R51).
                val none = ui.finderTab == FinderTab.MINE && found.open?.favourite != true
                if (none || !model.routes.finder.back()) model.setFinder(false)
            }
            ui.mine -> model.setMine(false)
            // The trimmer goes first and cuts nothing; while the server is asked there is nothing to go back from.
            trimming != null -> model.trimmer.cancel()
            review != null -> model.closeReview()
            placing -> model.cancelPlacing()
        }
    }

    val reviewed = review?.trip?.takeIf { review.status == ReviewStatus.READY }
    val reviewTitle = reviewed?.let { rowTitle(it.name, it.startedAtMs, it.utcOffsetS) }.orEmpty()
    // The account can change a frame before the model clears its old review and saved card.
    val sameOwner = accountOwner == model.owner.collectHere().value
    val reviewActions =
        ReviewActions(
            onClose = model::closeReview,
            onProgress = model.browse::setProgress,
            onPlay = model.browse::togglePlay,
            onFollow = actions.onFollow,
            onEdit = {
                if (!signedIn) {
                    actions.onOpenAccount()
                } else if (sameOwner) {
                    reviewed?.let { actions.onContribution(it.uuid, true) }
                }
            },
            onSuggest =
                if (signedIn && sameOwner) {
                    { trip -> actions.onContribution(trip.uuid, false) }
                } else {
                    null
                },
            onRecord = {
                model.closeReview()
                actions.onRecord()
            },
            onGpx = model::exportReviewed,
            onRename = { model.askRename(TripAsk(it.uuid, it.name.orEmpty())) },
            onDelete = { model.askDelete(TripAsk(it.uuid, reviewTitle)) },
            onShare = { actions.onShareTrip(it.uuid, reviewTitle) },
            onOpenPage = { actions.onOpenPage(it.uuid, reviewTitle) },
            onTrim = { model.trim(it.uuid) },
            onStats = { model.browse.walkStats() },
        )
    if (LocalInFront.current && signedIn && sameOwner && reviewing && review?.walkStats != null) {
        WalkStatsDialog(
            review.walkStats,
            onRetry = { model.browse.walkStats() },
            onChange = { model.browse.walkStats(it) },
            onProfile = {
                model.browse.closeWalkStats()
                actions.onOpenAccount()
            },
            onClose = model.browse::closeWalkStats,
        )
    }
    val trimActions =
        TrimActions(
            onMove = model.trimmer::move,
            onCancel = model.trimmer::cancel,
            onAsk = model.trimmer::ask,
            onSave = model.trimmer::save,
            onRetry = model.trimmer::retry,
        )
    trimming?.takeIf { it.asking }?.let { TrimConfirmDialog(it, language, trimActions) }
    // This device's copy as it is now: the row and the note change when the walk is sent.
    val held by model.trips.collectHere()
    // The heatmap's switches and what it says (R30): a guest's press shows the sign-in prompt instead of switching it on.
    // The prompt does not wait for the person through another screen.
    var heatSignIn by remember(LocalInFront.current) { mutableStateOf(false) }
    val heatMenu =
        HeatMenu(
            on = settings.heat && signedIn,
            friends = settings.heatFriends,
            signedIn = signedIn,
            note =
                when (browse.heat.status) {
                    HeatStatus.TOO_WIDE -> R.string.map_layers_heat_too_wide
                    HeatStatus.FAILED -> R.string.map_layers_heat_failed
                    else -> null
                }.takeIf { settings.heat },
            askSignIn = heatSignIn && !signedIn,
        )

    // The finder and the own list: under the map on a phone, a column beside it on a wide screen.
    val columnWidth = columnWidth(widthDp)
    val column = wide && listOpen && !full
    val panel = !wide && listOpen
    // A phone on its side with the keyboard up for a list's field has less left than the header takes: it steps aside meanwhile.
    val keyboard = WindowInsets.ime
    val screen = LocalDensity.current
    val keyboardUp by remember(keyboard, screen) { derivedStateOf { keyboard.getBottom(screen) > 0 } }
    // While a phone follows a route the map has the header's place too: the menu's button stands on the map alone (R27).
    val headerAway = full || bare || (lowScreen && listOpen && keyboardUp)

    // The bar of the actions, and of the walk or of a followed route, which take their place (the web's `hasBar`).
    val acting = !recording && !placing && !reviewing
    // On a phone the bar is out under the forecast's sheet as it is under the finder.
    val hasBar = recording || paired || (acting && !((panel || sheetOpen) && !form.inHeader))
    val live = if (recording) liveNumbers(state, now) else null
    val walk =
        live?.let { numbers ->
            WalkStatus.of(state)?.let { WalkHalf(it, NumbersFormat.text(numbers, NumbersFormat.style(language)), numbers.profile) }
        }
    val followedName = following?.let { followedName(it) }.orEmpty()
    val pair = following?.takeIf { paired }?.let { PairShown(routeHalf(it, followedName, recording, position?.at, language), walk) }
    val onPause = { if (state.phase == Phase.PAUSED) model.continueRecording() else model.pause() }
    val onPair = { pressed: PairHalf -> model.pressPair(pressed, alone = !wide) }
    val bar: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            // They trade places: the one going down as the other comes up.
            MotionPane(
                visible = !recording && !paired,
                enter = Motion.slideIn(Motion.Edge.BOTTOM),
                exit = Motion.slideOut(Motion.Edge.BOTTOM),
                leavesUnder = true,
            ) {
                Dock(
                    form = form,
                    sharedTrips = badges.sharedTrips,
                    onFind = { model.setFinder(true) },
                    onRecord = actions.onRecord,
                    onDraw = actions.onDraw,
                )
            }
            val up = Motion.slideIn(Motion.Edge.BOTTOM)
            val down = Motion.slideOut(Motion.Edge.BOTTOM)
            MotionPane(walk.takeUnless { paired }, up, down, leavesUnder = true) {
                WalkBar(
                    form = form,
                    status = it.status,
                    numbers = it.text,
                    onPause = onPause,
                    onFinish = { model.setFinish(true) },
                )
            }
            MotionPane(pair, up, down, leavesUnder = true) {
                FollowPair(
                    form = form,
                    route = it.route,
                    walk = it.walk,
                    shared = sharing.sign,
                    open = half,
                    bearing = { camera?.bearing ?: 0.0 },
                    onPress = onPair,
                    onRecord = actions.onRecord,
                )
            }
        }
    }

    // ---- How much of the screen the header and the bar take; both are measured, since large text makes them higher
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val still = stillInsets
    val sheeted = bare && half != null
    val barStands = ((hasBar && !full) || called) && !form.inHeader
    val bars = rememberMapBars(!headerAway, barStands, if (wide) WIDE_HEADER else 52.dp, if (paired) form.pair else form.height, still)
    val mapInsets = insets.union(WindowInsets(0.dp, bars.top, 0.dp, bars.bottom))
    val startPad by animateDpAsState(if (column) columnWidth else 0.dp, Motion.pane(), label = "beside the column")
    // What a pane slides over besides its own height: the phone's inset and the header or the bar.
    val underTop = with(density) { bars.top.roundToPx() }
    val underBottom = with(density) { bars.bottom.roundToPx() }

    // ---- What the panes at the top and at the right take, so that what stands at the foot keeps clear of them
    var cardPx by remember { mutableIntStateOf(0) }
    var toolsPx by remember { mutableIntStateOf(0) }
    var creditsPx by remember { mutableIntStateOf(0) }
    var radarPx by remember { mutableIntStateOf(0) }
    // Over a phone's sheet the map is a strip, which is for what the sheet speaks of: the radar's own strip is away, and the radar stays on.
    // In full screen the lists are out, and what they leave of the map is all of it.
    val listed = panel && !full
    val layersCover = lowScreen || widthDp <= 820 || (column && widthDp <= 1212)
    // A short landscape window can have a list in a column but no room beside it for both the chip and the controls.
    val stripCovered =
        listed ||
            sheetOpen ||
            (bare && half != null) ||
            (lowScreen && (column || half != null || panelShown != null)) ||
            (ui.layers && layersCover)
    LaunchedEffect(model.radar, stripCovered) { model.radar.covered(stripCovered) }
    val layersFocus = remember { FocusRequester() }
    val cloudFocus = remember { FocusRequester() }
    // The strip that a list or the forecast leaves of a low map. The tools stand in one row in it: beside the menu's button, and not under it.
    val inStrip = lowWide && (listed || sheetOpen)
    // The finder's paths are there to be seen, and the map is too far out for them.
    val farOut =
        ui.finder &&
            ui.finderTab == FinderTab.PUBLIC &&
            !recording &&
            found.hasPaths &&
            found.open == null &&
            !RoutesOnMap.near(camera)
    val menuAlone = bare && !full
    val underMenu = if (menuAlone && !inStrip) ToolStep else 0.dp
    // Whether it is there. What it says changes with every picture while the hour plays, and is read in the strip alone.
    val strip = model.radar.takeIf { it.showing && !stripCovered }
    val stripInRow = recording || following != null || full || lowScreen
    val atDock = !wide && !stripInRow
    // The sheet of a followed route's bar, over the bar on a phone. On its side a phone has it to the left, as every foot pane.
    var pairPx by remember { mutableIntStateOf(0) }
    val rooms =
        with(density) {
            FootRoom(
                area = window.height.toDp() - bars.top - bars.bottom,
                OnMap(
                    card = if (reviewing && !full) cardPx.toDp() else 0.dp,
                    tools = toolsPx.toDp() + underMenu,
                    credits = creditsPx.toDp(),
                    strip = if (strip != null) radarPx.toDp() + StackGap else 0.dp,
                    pair = if (sheeted) pairPx.toDp() else 0.dp,
                ),
                screen = heightDp.dp,
                low = lowScreen,
                beside = lowWide,
                leaving = if (recording || paired) 0.dp else bars.ofBar,
            )
        }
    val pairOver = if (sheeted && !lowWide) pairPx else 0
    val coveredByPair by rememberUpdatedState(onPairCovers)
    LaunchedEffect(pairOver) { coveredByPair(pairOver) }
    // The sheet keeps the height it opened with until the window changes: a newer answer scrolls in it.
    var sheetHeld by remember(widthDp, heightDp, density.fontScale) { mutableIntStateOf(0) }
    LaunchedEffect(sheetOpen) { if (!sheetOpen) sheetHeld = 0 }
    // The window without what the phone has at its sides. `screenWidthDp` has them on Android 15 and newer, and not before.
    val wideDp = with(density) { (window.width - sides.getLeft(this, direction) - sides.getRight(this, direction)).toDp() }
    val covers =
        if (sheetOpen && sheetPx > 0) sheetPx + with(density) { FootMargin.roundToPx() } + underBottom else 0
    val told by rememberUpdatedState(onForecastCovers)
    LaunchedEffect(covers) { told(covers) }
    val paneWide = forecastPaneWidth(wideDp, heightDp, if (column) columnWidth else 0.dp)
    val panelPane: @Composable (Shown, Arrival, Shape, Modifier, PaddingValues) -> Unit = { shown, arrival, shape, place, around ->
        WeatherPanel(
            shown = shown,
            grow = weatherGrow,
            arrival = arrival,
            words = weatherWords,
            yrAddress = { model.weather.yrForecastAddress(language) },
            screenHeightDp = heightDp,
            onClose = model::closeWeather,
            shape = shape,
            modifier = place,
            touch = Modifier.touchedAs(TouchedPart.FORECAST, taps),
            clock = weatherClock,
            warnings = here,
            // A row speaks of today: the warning opens for today, and the day row goes there with it.
            onWarning = { model.warnings.sheet.open(SheetView.One(it), day = 0) },
            radar =
                model.radar.takeIf { it.offers }?.let { radar ->
                    RadarSwitch(radar.on, radar.offered) {
                        radar.switch()
                        if (radar.on && stripCovered) model.closeWeather()
                    }
                },
            around = around,
        )
    }

    // ---- The sheets of a followed route's bar, wherever they stand
    val routeSheet = following?.takeIf { half == PairHalf.ROUTE }?.let { RouteSheetShown(it, followedName, about = !recording && !it.link) }
    val walkSheet = walk?.takeIf { half == PairHalf.WALK }
    val routePane: @Composable (RouteSheetShown, Boolean, Modifier) -> Unit = { shown, card, place ->
        RouteSheet(
            state = shown.state,
            name = shown.name,
            languageTag = language,
            about = shown.about,
            showcase = showcase?.takeIf { it.story == shown.state.marked?.story },
            actions =
                RouteSheetActions(
                    onAim = { model.askFollow(FollowAsk.Aim(it)) },
                    onTell = { model.askFollow(FollowAsk.Tell(it)) },
                    onWhole = model::showWholeRoute,
                    onStop = model::stopFollow,
                    onAbout = model::aboutFollowed,
                ),
            card = card,
            modifier = place,
        )
    }
    val walkPane: @Composable (WalkHalf, Boolean, Modifier) -> Unit = { shown, card, place ->
        WalkSheet(
            walk = shown,
            sharing = sharing.takeIf { it.uuid != null },
            actions =
                WalkSheetActions(
                    onPause = onPause,
                    onFinish = { model.setFinish(true) },
                    onShare = actions.onOpenFriends,
                    onUnshare = model.ownSharing.stop,
                ),
            card = card,
            modifier = place,
        )
    }

    // ---- The finder and the own list, wherever they stand
    val finder =
        FinderShown(
            ui.finderTab,
            badges.sharedTrips,
            found,
            followedRoute(following),
            groups,
            ui.query,
            browse.finder,
            browse.sharedKnown,
            favourites,
        )
    val routeWords =
        remember(language, resources) { RouteWords(NumbersFormat.style(language)) { id, args -> resources.getString(id, *args) } }
    val mine = MineShown(groups?.own, visibility, ui.query, browse.finder, browse.listComplete)
    // What the previewed route runs into (R52), in words, for its preview in either view of the finder.
    val along by model.warnings.along.collectHere()
    val alongSaid = remember(along, warningWords) { along?.let(warningWords::along) }
    val finderPane: @Composable (FinderShown, Dp, Modifier, PaddingValues) -> Unit = { shown, high, place, around ->
        val at = position?.at
        val here = remember(at) { at?.let { LonLatPoint(it.lon, it.lat) } }
        val looked = shown.routes.open
        // What a favourite opened stands in "Mine and shared" (R51); every other preview in the public view. The star is of the one
        // that is on show, once it has its answer and it is known whether it is a favourite.
        val star =
            looked
                ?.preview
                ?.takeIf { shown.favourites.list != null && looked.favourite == (shown.tab == FinderTab.MINE) }
                ?.let { preview ->
                    PaneStar(shown.favourites.has(preview.summary)) {
                        // What it is at the press, not at the last drawing: two quick presses are a save and its removal.
                        model.star(
                            preview,
                            !model.favourites.state.value
                                .has(preview.summary),
                        )
                    }
                }
        // Back stands in the tabs' place only over what this view shows: a favourite in "Mine and shared", the rest in the public one.
        val stepped = if (looked != null) looked.favourite == (shown.tab == FinderTab.MINE) else shown.tab == FinderTab.PUBLIC
        val routes: @Composable (RouteFinderState) -> Unit = { state ->
            RoutePane(
                state = state,
                followed = shown.followed,
                position = here,
                words = routeWords,
                actions = routeActions(model.routes, actions.onFollowRoute, showcase),
                report = remember(signedIn) { ReportSlot(model.reports, signedIn, actions.onOpenAccount) },
                favourites = shown.favourites,
                wait = waiting,
                warnings = alongSaid,
                onWarning = { model.warnings.sheet.open(SheetView.One(it.item), day = it.day) },
            )
        }
        FinderPane(
            around = around,
            tab = shown.tab,
            sharedTrips = shown.sharedTrips,
            height = high,
            onTab = model::setFinderTab,
            onClose = model::dismissFinder,
            modifier = place,
            star = star,
            head = if (stepped) routeHead(shown.routes, routeWords) { model.routes.finder.back() } else null,
            public = { routes(shown.routes.copy(open = looked?.takeUnless { it.favourite })) },
            mine = {
                // Kept over a look at a favourite, so that Back finds the list where it was.
                val scroll = rememberLazyListState()
                val kept = looked?.takeIf { it.favourite }
                AnimatedContent(
                    targetState = kept,
                    modifier = Modifier.fillMaxSize(),
                    contentKey = { it != null },
                    transitionSpec = { stepping(if (targetState != null) 1 else -1) },
                    label = "a favourite",
                ) { open ->
                    Leaving((open != null) != (kept != null), Modifier.fillMaxSize()) {
                        if (open != null) {
                            routes(shown.routes.copy(open = open, choices = null))
                        } else {
                            // The rows of an account that is gone have no way out: another list stands there in the same frame.
                            key(model.emptied.collectHere().value) {
                                MineAndShared(
                                    groups = shown.groups,
                                    query = shown.query,
                                    status = shown.status,
                                    sharedKnown = shown.sharedKnown,
                                    signedIn = signedIn,
                                    languageTag = language,
                                    onQuery = model::setQuery,
                                    onOpen = { row -> model.openReview(row.uuid) },
                                    onMine = { model.setMine(true) },
                                    onSignIn = actions.onOpenAccount,
                                    onAdd = model::notReady,
                                    favourites =
                                        FavouritesUi(
                                            state = shown.favourites,
                                            words = routeWords,
                                            position = here,
                                            onOpen = { row ->
                                                row.favourite.opens?.let { model.routes.finder.openFavourite(it.id, row.title) }
                                            },
                                            onRemove = model::removeFavourite,
                                            onRetry = model::retryFavourites,
                                        ),
                                    scroll = scroll,
                                )
                            }
                        }
                    }
                }
            },
        )
    }
    val minePane: @Composable (MineShown, Modifier, PaddingValues) -> Unit = { shown, place, around ->
        MyTracks(
            rows = shown.rows,
            visibility = shown.visibility,
            query = shown.query,
            status = shown.status,
            complete = shown.complete,
            signedIn = signedIn,
            languageTag = language,
            onQuery = model::setQuery,
            onClose = { model.setMine(false) },
            onOpen = { row -> model.openReview(row.uuid) },
            onShow = { row, on -> model.showTrack(row.uuid, on) },
            onShowAll = model::setTracks,
            onSignIn = actions.onOpenAccount,
            modifier = place,
            around = around,
        )
    }

    MapUnderStatus(headerAway, fades = !full, settings.layer == MapLayer.SATELLITE, with(density) { still.getTop(density).toDp() })
    // The map pales behind the scale and the credits, wherever the foot has them, and under all else that stands on it. Read as it is drawn, so
    // that it glides with them.
    val creditsFoot = remember { mutableIntStateOf(0) }
    // On its side a phone has a followed route's sheet as a card under the credits, with the map beside it.
    MapFade(settings.layer == MapLayer.SATELLITE, on = !(lowWide && sheeted)) { creditsFoot.intValue + FootMargin.toPx() }

    // ---- Top: the walk's circle in full screen, the review's card and the map's own chips
    val reviewCard = review.takeIf { reviewing && !placing }
    // While the panel closes into the chip on a phone the chip is over it, so that it can be pressed from the first frame. Not on a
    // wide screen, where the panel is in the chip's stack, and not over a menu that is open.
    val backToChip = !wide && !ui.layers && !ui.menu && panelShown == null && weatherGrows && weatherGrow.arrival != null
    EdgeStack(
        Motion.Edge.TOP,
        mapInsets,
        Modifier
            .zIndex(if (backToChip) 1f else 0f)
            .fillMaxSize()
            .windowInsetsPadding(sides)
            .padding(start = startPad),
    ) {
        // Full screen takes away the numbers, so a circle says that a walk goes on (R38). It is a part of the stack, so that what
        // comes in by itself stands clear of it.
        SlotPart(Motion.Edge.TOP, out = false) {
            SlotPane(
                WalkStatus.of(state).takeIf { full },
                Motion.growIn(),
                Motion.shrinkAway(),
                Modifier.padding(start = 12.dp, top = 12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    WalkCircle(it)
                    // Full screen takes the sharing's button away too: the sign stays (R38).
                    if (sharing.sign != SharePhase.OFF) LiveSharingSign(sharing.sign)
                }
            }
        }
        val down = Motion.slideIn(Motion.Edge.TOP, beyond = underTop)
        val up = Motion.slideOut(Motion.Edge.TOP, beyond = underTop)
        SlotPart(Motion.Edge.TOP, out = full) {
            SlotPane(reviewCard, down, up) {
                ReviewTop(
                    it,
                    language,
                    reviewActions,
                    // As the web's: at the top left, leaving the tools their place at the right.
                    Modifier
                        .padding(start = 12.dp, top = 12.dp, end = 12.dp + ToolStrip)
                        .widthIn(max = CARD_WIDTH)
                        .onSizeChanged { size ->
                            cardPx = size.height + with(density) { 12.dp.roundToPx() }
                            reviewRoom.head = cardPx
                        },
                    trimming = trimming,
                    trim =
                        it.trip?.let { trip ->
                            ReviewMenu.trim(trip, held.firstOrNull { row -> row.walk.uuid == trip.uuid }?.walk, signedIn)
                        },
                )
            }
            SlotPane(
                Unit.takeIf { farOut },
                down,
                up,
                // In the strip over a list there is one row for it, the scale and the credits: it has the scale's place there.
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp + ToolStrip)
                    .wrapContentWidth(if (inStrip) Alignment.Start else Alignment.CenterHorizontally),
            ) { RouteZoomIn(model.routes::zoomIn) }
        }
        SlotPart(Motion.Edge.TOP, out = false) {
            NoteSlot(Questions.errorNote(state.error).takeIf { recording }) {
                NoteBar(stringResource(it.text), it.tag, Modifier.padding(start = 12.dp, end = 12.dp + ToolStrip))
            }
        }
        // The weather chip and, on a wide screen, the pane that takes its place.
        SlotPart(Motion.Edge.TOP, out = full) {
            // A chip that the panel grows out of, or closes into, is there and gone at once: the panel is what moves.
            val chipGrows = onChip?.card != null || panelShown != null
            // One the panel is closing into stays where it was, should it go on the way: the panel is still headed there.
            val chipAimedAt = weatherGrow.arrival?.moving == true
            val routeName =
                found.open
                    ?.preview
                    ?.summary
                    ?.takeIf { ui.routeSelected && !recording && !reviewing && !placing && !ui.weather }
                    ?.let(routeWords::title)
            // Leave the clear button available on very short maps where notes or radar leave room for one card.
            val bothHeight = with(density) { (PaneInset + ToolSize + 8.dp + 48.dp + StackGap).roundToPx() }
            val fitsBoth by remember(bothHeight) { derivedStateOf { footTop.intValue >= bothHeight } }
            val weatherHere = onChip.takeIf { routeName == null || fitsBoth }
            SlotPane(
                (weatherHere to routeName).takeIf { weatherHere != null || routeName != null },
                if (chipGrows && weatherGrow.arrival != null) EnterTransition.None else Motion.slideIn(Motion.Edge.LEFT),
                if (chipAimedAt || (chipGrows && weatherGrows)) ExitTransition.None else Motion.slideOut(Motion.Edge.LEFT),
                Modifier.padding(start = PaneInset, top = PaneInset, end = PaneInset + ToolStrip),
            ) { (weather, route) ->
                Column(Modifier.semantics { isTraversalGroup = true }) {
                    if (weather != null) {
                        WeatherChip(
                            weather,
                            grow = weatherGrow,
                            modifier = Modifier,
                            onOpen = {
                                if (weather.card != null) {
                                    model.openWeather(alone = !wide)
                                } else {
                                    // The sign alone speaks of today, and opens its warning, or the list of those here.
                                    weather.sign?.let { model.warnings.sheet.openAt(it.items, day = 0) }
                                }
                            },
                        )
                    }
                    MotionPane(route, Motion.fade(), Motion.fadeAway()) { name ->
                        Box(
                            Modifier
                                .padding(top = if (weather != null) 8.dp else 0.dp)
                                .onGloballyPositioned { showcase?.badge = it.boundsInRoot() },
                        ) {
                            SelectedRoute(
                                name,
                                onOpen = { model.setFinder(true) },
                                onClear = { model.setFinder(false) },
                            )
                        }
                    }
                }
            }
            val corner = TransformOrigin(0f, 0f)
            GrownPane(
                panelShown.takeIf { wide },
                weatherGrow,
                weatherGrows,
                Motion.growIn(corner),
                Motion.shrinkAway(corner),
                Modifier.padding(start = PaneInset, top = PaneInset),
            ) { shown, arrival ->
                val most = rooms.paneOver(with(density) { footTop.intValue.toDp() })
                panelPane(shown, arrival, RoundedCornerShape(12.dp), Modifier.width(paneWide).heightIn(max = most), NothingAround)
            }
        }
    }

    // ---- The tools: at the top right, under the menu's button where that stands alone. The foot of the map is for what is read there
    val toolsTop by animateDpAsState(ToolsInset + underMenu, Motion.pane(), label = "the tools under the menu")
    val besideMenu = if (menuAlone && inStrip) ToolStep else 0.dp
    val toolsEnd by animateDpAsState(ToolsInset + besideMenu, Motion.pane(), label = "the tools beside the menu")
    // With the keyboard up a phone's list has all that is left of the map: the tools would lie on it.
    val toolsStand = !(listed && keyboardUp)
    // Among the tools, or at the foot of the layers panel.
    val zoom = ZoomButtons({ model.zoom(true) }, { model.zoom(false) }, camera?.atMax != true, camera?.atMin != true)
    val zoomTools = zoomAmongTools(widthDp.dp, with(density) { (window.height - still.getTop(density) - still.getBottom(density)).toDp() })
    OverMap(mapInsets) {
        // A zone being placed has no tools: the circle on the screen is the zone only for a map that stands as it is (R20).
        MotionPane(
            visible = !placing && toolsStand,
            enter = Motion.slideIn(Motion.Edge.RIGHT),
            exit = Motion.slideOut(Motion.Edge.RIGHT),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = toolsTop, end = toolsEnd),
        ) {
            Tools(
                locate = ui.locate,
                camera = camera,
                onNorth = model::north,
                fit = reviewing,
                onFit = model::fit,
                fullscreen = full,
                onFullscreen = { model.setFullscreen(false) },
                onLocate = actions.onLocate,
                satellite = settings.layer == MapLayer.SATELLITE,
                onLayers = model::toggleLayers,
                zoom = zoom.takeIf { zoomTools },
                onShare = actions.onShareView,
                modifier = Modifier.onSizeChanged { toolsPx = it.height },
                layersButton = Modifier.focusRequester(layersFocus).touchedAs(TouchedPart.LAYERS_BUTTON, taps),
                radar = model.radar.takeIf { it.shortcut && !stripCovered },
                radarButton = Modifier.focusRequester(cloudFocus).touchedAs(TouchedPart.RADAR, taps),
                alone = bare && !inStrip,
                inStrip = inStrip,
            )
        }
        MotionPane(
            visible = menuAlone,
            enter = Motion.growIn(),
            exit = Motion.shrinkAway(),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = ToolsInset, end = ToolsInset),
        ) {
            ToolButton({ model.setMenu(true) }, stringResource(R.string.nav_open_menu), "map-menu") { WebIcon(R.drawable.ic_web_menu) }
        }
    }

    // A low screen has no room for the layers panel or the forecast over the credits' box, which is its words meanwhile: Esri's name is in them.
    val creditsBox = creditsOpen(settings, ui.credits, full) && !(lowScreen && (ui.layers || panelShown != null))

    // ---- The foot: what is said, what a pane needs of it, the scale bar with the credits, and the finder or the own list
    // It has the whole width of the map. Only where it could reach up to the tools does it end short of them: in the strip that a panel or a
    // sheet leaves, and in a window that is low for the text's size. A review's foot is never that high ([FootRoom.foot]).
    val meets = remember { MeetsTools() }
    meets.foot = rooms.meetsTools(density.fontScale, meets.foot)
    meets.line = rooms.lineMeetsTools(density.fontScale, meets.line)
    val crowded = listed || sheetOpen || pairOver > 0 || lowScreen || meets.foot
    // In the strip the compass and the tools beside the menu's button take their steps of it too.
    val row = ToolStrip + besideMenu + if (inStrip && compassShown(ui.locate, camera)) ToolStep else 0.dp
    val short = row.takeIf { crowded && !placing && (full || !reviewing) } ?: 0.dp
    val beside = shortOf(short)
    // Over the finder there is often room under the tools for the scale's line, and for that alone: what is said there still ends short of them.
    val creditsBeside = shortOf(if (listed && ui.finder && !inStrip && !meets.line) 0.dp else short)
    EdgeStack(
        Motion.Edge.BOTTOM,
        mapInsets,
        Modifier.fillMaxSize().windowInsetsPadding(sides).padding(start = startPad),
        margin = FootMargin,
        onRoom = { footTop.intValue = it },
    ) {
        // A note that waits for full screen to end has a part of its own: it leaves with the rest, and its time does not run out unseen.
        // A note's time runs only while it is the one the screen has.
        SlotPart(Motion.Edge.BOTTOM, out = false, modifier = beside) {
            NotePanes(ui.note?.takeUnless { it.waits }) {
                NoteHost(it, onSeen = model::noteSeen, running = ui.note?.key == it.key)
            }
        }
        SlotPart(Motion.Edge.BOTTOM, out = full, modifier = beside) {
            NotePanes(ui.note?.takeIf { it.waits }) {
                NoteHost(it, onSeen = model::noteSeen, running = !full && ui.note?.key == it.key)
            }
        }
        // One card for the saved walk and any trim suggestion. Keep it clear of the other panes (R45).
        val saved =
            if (!sameOwner ||
                recording ||
                reviewing ||
                placing ||
                listOpen ||
                sheetOpen ||
                ui.layers ||
                ui.weather ||
                ui.menu ||
                half != null
            ) {
                null
            } else {
                savedNote(ui, held)
            }
        SlotPart(Motion.Edge.BOTTOM, out = full, modifier = beside) {
            // Discard private readings in the same frame as an account change, including a card already fading out.
            key(model.emptied.collectHere().value, accountOwner) {
                NoteSlot(saved?.takeIf { ui.note == null && ui.permission == null && !(ui.tilesFailed && tilesFallback) }) {
                    SavedWalkNote(
                        it,
                        language,
                        onOpen = { if (it.offer != null) model.takeTrimOffer() else model.openWalkStats(it.uuid) },
                        onClose = model::dropTrimOffer,
                        onContribution = if (signedIn && sameOwner) { edit -> actions.onContribution(it.uuid, edit) } else null,
                        modifier = Modifier.padding(horizontal = 12.dp).heightIn(max = rooms.foot),
                    )
                }
            }
        }
        // The one note about sending (R46): it says nothing while a walk goes on, or beside another note.
        SlotPart(Motion.Edge.BOTTOM, out = full, modifier = beside) {
            val alone = ui.note == null && ui.permission == null && !(ui.tilesFailed && tilesFallback)
            NoteSlot(Unit.takeIf { uploadLate && !recording && alone && saved == null }) {
                NoteBar(stringResource(R.string.map_note_upload_late), "map-note-upload-late", NoteInset)
            }
        }
        SlotPart(Motion.Edge.BOTTOM, out = false, modifier = beside) {
            NoteSlot(ui.permission) {
                PermissionPane(
                    it,
                    onAllow = actions.onPermissionAllow,
                    onSettings = { openAppSettings(context) },
                    onClose = model::closePermission,
                )
            }
        }
        SlotPart(Motion.Edge.BOTTOM, out = false, modifier = beside) {
            NoteSlot(Unit.takeIf { ui.tilesFailed && tilesFallback }) {
                NoteBar(stringResource(R.string.map_note_tiles_failed), "map-tiles-note", NoteInset, action = {
                    TextButton(onClick = actions.onRetryTiles, modifier = Modifier.testTag("map-tiles-retry")) {
                        Text(stringResource(R.string.map_note_tiles_retry))
                    }
                })
            }
        }
        // The warnings' own notes (R52): an empty map must never read as nothing warned, so they stay in full screen.
        if (warnings != null) {
            // Kept through the map's moves, which draw this again.
            val said =
                remember(warnings.asked, warnings.on, warnings.sheet.day) {
                    warnings.asked?.let { of ->
                        val lines = warningNotes(of, warnings.on, warnings.sheet.day)
                        if (lines.isEmpty()) null else lines to dayDate(warnings.sheet.day, of.at)
                    }
                }
            val late = fetchingLate(warnings)
            SlotPart(Motion.Edge.BOTTOM, out = false, modifier = beside) {
                SlotPane(said, Motion.fade(), Motion.fadeAway()) { (lines, date) ->
                    WarningNotesPane(
                        lines,
                        date,
                        onRead = { warnings.sheet.open(SheetView.All) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                        // A share of the screen at most: what stands under it, NVE's and the map's credits among it, keeps its room.
                        most = rooms.foot.coerceAtMost(maxOf(rooms.area * WARNING_NOTE_SHARE, FOOT_LEAST)),
                    )
                }
            }
            SlotPart(Motion.Edge.BOTTOM, out = false, modifier = beside) {
                SlotPane(Unit.takeIf { late }, Motion.fade(), Motion.fadeAway()) {
                    NoteBar(stringResource(R.string.map_warnings_fetching), "map-warnings-fetching", NoteInset)
                }
            }
        }
        val rise = Motion.slideIn(Motion.Edge.BOTTOM, beyond = underBottom)
        val sink = Motion.slideOut(Motion.Edge.BOTTOM, beyond = underBottom)
        // At the foot of the map, to the left where it is low and wide.
        val footWidth = if (lowWide) Modifier.widthIn(max = FOOT_WIDTH) else Modifier
        val footPane = Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).then(footWidth)
        // A phone on its side has no room under the review's card: its foot stands to the right of the card, short of the tools, as
        // wide as is left there.
        val besideCard = (wideDp - CARD_WIDTH - ToolStrip).coerceAtMost(FOOT_WIDTH)
        // Beside the card the scale's line is not under it either, so it reaches down past that line. An open credits box is wider
        // than the card, and is stood above like any pane.
        val pastCredits = lowWide && !creditsBox
        val reviewMost = if (pastCredits) (rooms.area - FootGaps).coerceAtLeast(FOOT_LEAST) else rooms.foot
        val reviewPane =
            if (lowWide) {
                Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.End)
                    .padding(end = ToolStrip)
                    .widthIn(max = besideCard)
                    .then(if (pastCredits) Modifier.reaching { creditsPx } else Modifier)
            } else {
                footPane
            }
        // A zone being placed keeps its controls: full screen has no button then, and they are how the placing ends.
        SlotPart(Motion.Edge.BOTTOM, out = full && !placing) {
            SlotPane(ui.placing, rise, sink, footPane) {
                ZonePlacingControls(
                    radiusM = it.radiusM,
                    onRadius = model::setPlacingRadius,
                    onConfirm = { camera?.let { at -> model.confirmPlacing(at.centre) } },
                    onCancel = model::cancelPlacing,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
            val trimmed = trimming.takeIf { !placing && !recording && !listOpen && trimming?.subject != null }
            // Its foot comes when the trip has been read.
            SlotPane(
                review.takeIf { reviewing && !placing && !listOpen && trimmed == null && reviewed?.running == false },
                rise,
                sink,
                reviewPane,
            ) {
                ReviewController(
                    it,
                    language,
                    reviewActions,
                    Modifier.padding(horizontal = 12.dp).heightIn(max = reviewMost).onSizeChanged { size -> reviewRoom.foot = size.height },
                    showProfile = !lowScreen,
                )
            }
            SlotPane(trimmed, rise, sink, reviewPane) {
                TrimPanel(
                    it,
                    language,
                    scrolls = minOf(heightDp.dp * if (lowScreen) 0.4f else 0.6f, reviewMost),
                    actions = trimActions,
                    modifier = Modifier.padding(horizontal = 12.dp).onSizeChanged { size -> onTrimHeight(size.height) },
                )
            }
        }
        // The walk's sharing (D72), just above the walk bar. It leaves with the rest in full screen, where the sign stands. While a route is
        // followed its buttons are in the walk's sheet, and only what has to be read stands here (R27).
        SlotPart(Motion.Edge.BOTTOM, out = full, modifier = beside) {
            val buttons = !paired && (sharing.running || sharing.phase != SharePhase.OFF)
            val told = sharing.earlierStopping || (sharing.uuid != null && (buttons || sharing.endedToTell != null))
            NoteSlot(sharing.takeIf { told }) {
                ShareBar(
                    it,
                    onOpen = actions.onOpenFriends,
                    onStop = model.ownSharing.stop,
                    onDismiss = model.ownSharing.dismiss,
                    modifier = Modifier.padding(horizontal = 12.dp),
                    buttons = !paired,
                )
            }
        }
        val credits: @Composable () -> Unit = {
            StackPart(out = false, modifier = creditsBeside) {
                MapCredits(
                    satellite = settings.layer == MapLayer.SATELLITE,
                    open = creditsBox,
                    onOpen = { model.setCredits(true) },
                    onOk = { model.setCredits(false) },
                    camera = camera,
                    scaleShown = !full && !(inStrip && farOut),
                    // Under the card alone where the review's foot stands beside it: with large text the words wrap there.
                    modifier =
                        (
                            if (pastCredits &&
                                reviewing
                            ) {
                                Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = CARD_WIDTH + 12.dp)
                            } else {
                                Modifier.fillMaxWidth()
                            }
                        ).padding(horizontal = PaneInset)
                            .onSizeChanged { creditsPx = it.height }
                            .onGloballyPositioned { creditsFoot.intValue = it.boundsInRoot().bottom.roundToInt() },
                    routes =
                        catalogueShown(
                            found,
                            following,
                            !recording && ui.showsCatalogue(found.open?.favourite == true),
                            ui.routeSelected,
                        ),
                    contours = settings.contours,
                    warned = warnings?.credited.orEmpty(),
                    radar = model.radar.showing,
                    radarNamed = strip != null && !stripInRow,
                )
            }
        }
        RadarAndCredits(atDock, credits) {
            SlotPart(
                Motion.Edge.BOTTOM,
                out = false,
                modifier = if (atDock) Modifier else beside,
                aside = lowWide && !reviewing && !column,
            ) {
                // In landscape keep the strip on the right, clear of the weather chip and in line with the credits.
                val side by animateFloatAsState(if (lowWide && !reviewing) 1f else -1f, Motion.pane(), label = "the strip's side")
                SlotPane(strip, rise, sink, Modifier.fillMaxWidth().wrapContentWidth(BiasAlignment.Horizontal(side))) { radar ->
                    RadarStrip(
                        // On its way out it stays as it was.
                        lastOf(radar.strip) ?: return@SlotPane,
                        at = { radar.at },
                        compact = stripInRow,
                        format = weatherWords.format,
                        actions =
                            RadarStripActions(
                                onPlay = model.radar::toggle,
                                onPick = model.radar::pick,
                                onOff = {
                                    layersFocus.requestFocus()
                                    radar.turnOff()
                                },
                                onHide = {
                                    cloudFocus.requestFocus()
                                    radar.toggleVisibility()
                                },
                                yrAddress = { model.weather.yrRadarAddress(language) },
                                onWide = model::widenForRadar,
                            ),
                        modifier =
                            Modifier
                                .then(
                                    if (atDock) {
                                        Modifier.padding(top = PaneInset - StackGap, bottom = PaneInset - FootMargin)
                                    } else {
                                        Modifier.widthIn(max = STRIP_WIDTH + PaneInset * 2)
                                    },
                                ).padding(horizontal = PaneInset)
                                .onSizeChanged { size -> radarPx = size.height }
                                .touchedAs(TouchedPart.RADAR, taps),
                    )
                }
            }
        }
        SlotPart(Motion.Edge.BOTTOM, out = full) {
            // A phone's sheets go from edge to edge and on down under the phone's own bar, or to the walk's bar where that stands.
            val sidesOf = sides.asPaddingValues()
            val around =
                PaddingValues.Absolute(
                    left = sidesOf.calculateLeftPadding(direction),
                    right = sidesOf.calculateRightPadding(direction),
                    bottom = FootMargin + bars.bare,
                )
            val edges = Modifier.toTheEdges(around)
            SlotPane(finder.takeIf { panel && ui.finder }, rise, sink, edges) { finderPane(it, rooms.finder, Modifier, around) }
            SlotPane(mine.takeIf { panel && ui.mine }, rise, sink, edges) {
                minePane(it, Modifier.heightIn(max = rooms.list + around.calculateBottomPadding()), around)
            }
            // The sheets of a followed route's bar: on the bar itself, from edge to edge.
            val onBar =
                if (lowWide) {
                    footPane.padding(start = 12.dp)
                } else {
                    Modifier.reaching { with(density) { FootMargin.roundToPx() } }
                }
            val sheet = Modifier.heightIn(max = rooms.pairSheet).onSizeChanged { size -> pairPx = size.height }
            SlotPane(routeSheet.takeIf { bare }, rise, sink, onBar) { routePane(it, lowWide, sheet) }
            SlotPane(walkSheet.takeIf { bare }, rise, sink, onBar) { walkPane(it, lowWide, sheet) }
            // The forecast's sheet on a phone, in the finder's place and as it stands.
            GrownPane(panelShown.takeIf { !wide }, weatherGrow, weatherGrows, rise, sink, edges) { shown, arrival ->
                val foot = around.calculateBottomPadding()
                val held = if (sheetHeld > 0) Modifier.height(with(density) { sheetHeld.toDp() } + foot) else Modifier
                panelPane(
                    shown,
                    arrival,
                    SheetShape,
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = rooms.forecast + foot)
                        .then(held)
                        .onSizeChanged { size ->
                            sheetPx = size.height - with(density) { foot.roundToPx() }
                            // Not as it leaves: the next one opens with a height of its own.
                            if (sheetOpen && sheetHeld == 0) sheetHeld = sheetPx
                        },
                    around,
                )
            }
        }
    }

    // ---- The column of a wide screen: the finder or the own list beside the map
    OverMap(mapInsets) {
        val enter = Motion.slideIn(Motion.Edge.LEFT)
        val exit = Motion.slideOut(Motion.Edge.LEFT)
        val place = Modifier.width(columnWidth).padding(8.dp)
        MotionPane(finder.takeIf { column && ui.finder }, enter, exit) { finderPane(it, rooms.area - 16.dp, place, NothingAround) }
        MotionPane(mine.takeIf { column && ui.mine }, enter, exit) { minePane(it, place.fillMaxHeight(), NothingAround) }
    }

    // ---- The sheets of a followed route's bar on a wide screen: a card under the header, below the bar that is in it. A phone on its side
    // is so low that it would hide the person in the middle of the map: there it is at the left, in the weather chip's place
    var pairAt by remember { mutableIntStateOf(0) }
    OverMap(mapInsets) {
        val left = mapInsets.getLeft(density, direction)
        val room = window.width - left - mapInsets.getRight(density, direction)
        val under =
            Modifier.offset {
                val inset = PaneInset.roundToPx()
                val most = room - PairSheetWidth.roundToPx() - inset
                val least = startPad.roundToPx() + inset
                if (lowScreen) return@offset IntOffset(least, inset)
                IntOffset((pairAt - left - PairSheetWidth.roundToPx() / 2).coerceIn(least, maxOf(least, most)), inset)
            }
        val down = Motion.slideIn(Motion.Edge.TOP, beyond = underTop)
        val up = Motion.slideOut(Motion.Edge.TOP, beyond = underTop)
        val card = Modifier.width(PairSheetWidth).heightIn(max = rooms.paneOver(with(density) { footTop.intValue.toDp() }))
        MotionPane(routeSheet.takeIf { paired && !bare }, down, up, under, leavesUnder = true) { routePane(it, true, card) }
        MotionPane(walkSheet.takeIf { paired && !bare }, down, up, under, leavesUnder = true) { walkPane(it, true, card) }
    }

    // ---- The layers menu, beside the tools and over every pane, so that none lies on a row of it. It grows out of the Layers button
    OverMap(mapInsets) {
        val room = wideDp - startPad - BesideTools - besideMenu - 12.dp
        val columns = lowWide && room >= LayersWidth * 2
        // On a phone it reaches to the left edge of all that stands on the map, so that no strip of the weather's chip is left beside it.
        val menuWide =
            when {
                columns -> LayersWidth * 2
                room < LAYERS_FILL_UNDER -> room
                else -> LayersWidth
            }
        // The middle of the button, in shares of the menu's size. The menu's upper edge is in line with the tools'. How high it is, is known
        // from its first frame, in which it is still nothing but that point.
        var menuPx by remember { mutableIntStateOf(0) }
        val menuHigh = with(density) { menuPx.toDp() }.takeIf { menuPx > 0 } ?: rooms.area
        val button =
            TransformOrigin(
                1 + (BesideTools - LayersFromEdge) / menuWide,
                (layersUnderTop(alone = bare && !inStrip) - ToolRim) / menuHigh,
            )
        val onMine =
            {
                model.setLayers(false)
                model.setMine(true)
            }.takeIf { acting && !full }
        MotionPane(
            LayersShown(settings.layer == MapLayer.SATELLITE, heatMenu, settings.details).takeIf { ui.layers && !placing },
            Motion.growIn(button),
            Motion.shrinkAway(button),
            Modifier.align(Alignment.TopEnd).padding(
                start = PaneInset,
                top = toolsTop + ToolRim,
                end = BesideTools + besideMenu,
                // It ends over the scale and the credits, and scrolls: Esri's name stays in view with its photographs.
                bottom = rooms.underLayers(toolsTop + ToolRim),
            ),
        ) {
            LayersMenu(
                satellite = it.satellite,
                heat = it.heat,
                routes = settings.routes,
                activity = routeWords.chosen(found.activities),
                onRoutes = { model.update { current -> current.copy(routes = !current.routes) } },
                details = it.details,
                onDetails = model::setDetails,
                onPick = { satellite ->
                    model.setLayer(if (satellite) MapLayer.SATELLITE else MapLayer.OUTDOOR)
                    model.setLayers(false)
                },
                onHeat = { if (signedIn) model.setHeat(!settings.heat) else heatSignIn = true },
                onHeatFriends = { model.setHeatFriends(!settings.heatFriends) },
                onSignIn = {
                    model.setLayers(false)
                    heatSignIn = false
                    actions.onOpenAccount()
                },
                foot =
                    LayersFoot(
                        onFullscreen = { model.setFullscreen(true) }.takeIf { !full },
                        zoom = zoom.takeUnless { zoomTools },
                        onShare =
                            {
                                model.setLayers(false)
                                actions.onShareView()
                            }.takeIf { bare },
                    ),
                onMine = onMine,
                twoColumns = columns,
                width = menuWide,
                modifier =
                    Modifier.heightIn(max = rooms.area * (2f / 3f)).touchedAs(TouchedPart.LAYERS, taps).onSizeChanged {
                        menuPx =
                            it.height
                    },
                weather =
                    model.radar.takeIf { radar -> radar.offers }?.let { radar ->
                        {
                            WeatherGroup(radar.on) {
                                radar.switch()
                                if (radar.on && layersCover) model.setLayers(false)
                            }
                        }
                    },
                warnings =
                    warnings?.takeUnless { of -> of.off }?.let { of ->
                        {
                            WarningsGroup(
                                of,
                                onSwitch = model::switchWarnings,
                                onList = { openWarningList(of) { model.setLayers(false) } },
                            )
                        }
                    },
            )
        }
    }

    // ---- The header, over what slides under it
    bars.header.AnimatedVisibility(visible = { it }, enter = Motion.slideIn(Motion.Edge.TOP), exit = Motion.slideOut(Motion.Edge.TOP)) {
        Leaving(headerAway) {
            MapHeader(
                widthDp = widthDp,
                languageTag = language,
                position = PositionShown(ui.locate, position?.accuracyM).takeIf { !reviewing },
                onLocate = actions.onLocate,
                friendRequests = badges.friendRequests.takeIf { signedIn },
                onFriends = actions.onOpenFriends,
                onMenu = { model.setMenu(true) },
                insets = still.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                modifier = Modifier.onSizeChanged { bars.headerIs(it.height) },
                actions =
                    if (form.inHeader) {
                        form.width to {
                            MotionPane(
                                visible = hasBar,
                                enter = Motion.fade(),
                                exit = Motion.fadeAway(),
                                modifier =
                                    Modifier.onGloballyPositioned {
                                        pairAt =
                                            it
                                                .boundsInRoot()
                                                .center.x
                                                .roundToInt()
                                    },
                            ) { bar() }
                        }
                    } else {
                        null
                    },
            )
        }
    }

    // ---- In full screen on a wide screen, the bar that comes in for its news has a ground of its own where the header was
    OverMap(mapInsets, Alignment.TopCenter) {
        MotionPane(
            visible = called && form.inHeader,
            enter = Motion.slideIn(Motion.Edge.TOP, beyond = underTop),
            exit = Motion.slideOut(Motion.Edge.TOP, beyond = underTop),
            modifier = Modifier.padding(top = PaneInset),
        ) { Pane(Modifier.width(form.width)) { bar() } }
    }

    // ---- The bar under the map, on a phone
    Box(Modifier.fillMaxSize()) {
        bars.bar.AnimatedVisibility(
            visible = { it },
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = Motion.slideIn(Motion.Edge.BOTTOM),
            exit = Motion.slideOut(Motion.Edge.BOTTOM),
        ) {
            Leaving(!barStands) {
                Surface(
                    modifier = Modifier.fillMaxWidth().onSizeChanged { bars.barIs(it.height) },
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 8.dp,
                ) {
                    Box(Modifier.windowInsetsPadding(still.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) { bar() }
                }
            }
        }
    }

    // ---- The menu, over all of it
    val dark = Appearance.dark(settings.theme, androidx.compose.foundation.isSystemInDarkTheme())
    MapMenu(
        state =
            MenuState(
                signedIn,
                AppLocale.of(configuration),
                dark,
                friends = badges.friendRequests.takeIf { signedIn && bare },
                find = paired && !recording,
            ).takeIf { ui.menu },
        onClose = { model.setMenu(false) },
        actions =
            MenuActions(
                onContributions = {
                    model.setMenu(false)
                    actions.onContribution(null, false)
                },
                onStats = {
                    model.setMenu(false)
                    actions.onOpenStats()
                },
                onProfile = {
                    model.setMenu(false)
                    actions.onOpenAccount()
                },
                onLogin = {
                    model.setMenu(false)
                    actions.onOpenAccount()
                },
                onSettings = {
                    model.setMenu(false)
                    actions.onOpenSettings()
                },
                onGpx = {
                    model.setMenu(false)
                    actions.onGpx()
                },
                onAbout = {
                    model.setMenu(false)
                    actions.onAbout()
                },
                onLogout = {
                    model.setMenu(false)
                    // R34: with a walk the leave question comes first; the trip is kept whatever is answered.
                    if (Questions.logoutAsksFirst(state.phase)) model.setLeaveAsk(true) else actions.onLogout()
                },
                onLanguage = {
                    model.setMenu(false)
                    AppLocale.apply(it)
                },
                onTheme = { model.setTheme(if (dark) ThemeChoice.LIGHT else ThemeChoice.DARK) },
                onFind = { model.setFinder(true) },
                onFriends = {
                    model.setMenu(false)
                    actions.onOpenFriends()
                },
            ),
        // Under the header, or under its button where that stands alone.
        top = bars.top + if (bare) ToolStrip else 0.dp,
    )

    // ---- The warnings' dialog (R52), for whatever opens it: a window of its own, so not over another screen
    if (LocalInFront.current) WarningDialog(model.warnings.sheet)
}

/** A pane that is read and not pressed: it comes and goes where it stands. */
@Composable
private fun <T : Any> NoteSlot(
    shown: T?,
    content: @Composable (T) -> Unit,
) = SlotPane(shown, Motion.fade(), Motion.fadeAway(), content = content)

/** A [NoteSlot] for the one note at a time: a note that takes another's place fades in while that one fades out. */
@Composable
private fun NotePanes(
    note: Note?,
    content: @Composable (Note) -> Unit,
) = SlotPanes(note, Note::key, Motion.fade(), Motion.fadeAway(), content)

/** What the bar of a followed route shows, held for it while it leaves (R43). The other `…Shown` classes do the same for their panes. */
private data class PairShown(
    val route: RouteHalf,
    val walk: WalkHalf?,
)

/** What a followed route goes by: a marked one's own name, and else the trip's, which is its day where it has none. */
@Composable
private fun followedName(following: FollowState): String =
    if (following.marked == null) rowTitle(following.name, following.startedAtMs, following.utcOffsetS) else following.name.orEmpty()

/** The route's half of the bar, in the words of the app's language. */
@Composable
private fun routeHalf(
    following: FollowState,
    name: String,
    recording: Boolean,
    here: LatLon?,
    language: String,
): RouteHalf {
    val resources = LocalResources.current
    val from = here?.let { LonLatPoint(it.lon, it.lat) }
    return RouteHalf.of(following, name, recording, from, NumbersFormat.style(language)) { id, args ->
        resources.getString(id, *args.toTypedArray())
    }
}

/** What the route's sheet shows. */
private data class RouteSheetShown(
    val state: FollowState,
    val name: String,
    val about: Boolean,
)

/** What the public view asks of [routes]. */
private fun routeActions(
    routes: RoutesOnMap,
    onFollow: () -> Unit,
    showcase: RouteShowcase?,
): RouteActions =
    with(routes.finder) {
        RouteActions(
            showcase = showcase,
            onType = ::type,
            onSubmit = ::submit,
            onToggle = ::toggle,
            onEvery = ::everyActivity,
            onSelect = ::select,
            onPart = ::choosePart,
            onRetry = ::retry,
            onRest = ::fetchRest,
            onWiden = ::widen,
            onSearchEvery = ::searchEveryActivity,
            onNearEnd = ::nearEnd,
            onFollow = onFollow,
        )
    }

/**
 * The clock, read when [key] is new and, while [counting], again each minute the map is in front: what is counted down is
 * never read off an old one.
 */
@Composable
private fun rememberMinute(
    key: Any?,
    counting: Boolean,
    clock: () -> Long,
): Long {
    var time by remember(key) { mutableLongStateOf(clock()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(key, counting, lifecycle) {
        if (!counting) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                time = clock()
                delay(MINUTE_MS)
            }
        }
    }
    return time
}

/**
 * A layer over the map, between the header and the bar. **Not a `Box`, which is inlined:** what is in it would be compiled into
 * [MapPaneLayer] itself, and over 255 registers the build tool (D8) mixes values up without a word (`scripts/check-registers.mjs`).
 */
@Composable
private fun OverMap(
    insets: WindowInsets,
    alignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(insets), contentAlignment = alignment, content = content)
}

/**
 * The full phone strip stands next to the dock (R54). Keep both parts keyed while they swap places, so the
 * scale can finish fading when full screen takes the dock away and the strip becomes compact.
 */
@Composable
private fun RadarAndCredits(
    atDock: Boolean,
    credits: @Composable () -> Unit,
    strip: @Composable () -> Unit,
) {
    repeat(2) { index ->
        val isCredits = (index == 0) == atDock
        key(isCredits) { if (isCredits) credits() else strip() }
    }
}

/** Asks for the weather where the map looks (R46) while there is [room] to show it. */
@Composable
private fun WeatherInUse(
    model: MapScreenModel,
    room: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, room) {
        if (!room) {
            model.weather.use(false)
            return@LaunchedEffect
        }
        // Nothing is asked behind another screen, in the background or with the screen off, also while a walk is recorded.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.weather.use(true)
            try {
                awaitCancellation()
            } finally {
                model.weather.use(false)
            }
        }
    }
}

/** What the rain says of waiting before setting out from [start], in words; null for nothing to say, and nothing is asked without a start. */
@Composable
private fun waitingAt(
    start: LonLatPoint?,
    model: MapScreenModel,
    words: WeatherWords,
    clock: () -> Long,
): String? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, start) {
        if (start == null) {
            model.weather.start(null)
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.weather.start(start)
            try {
                awaitCancellation()
            } finally {
                model.weather.start(null)
            }
        }
    }
    val ahead by model.weather.ahead.collectHere()
    // Of this start only: an answer about another one is not said here, not for a frame.
    val rain = ahead?.takeIf { it.at == start }?.rain
    val now = rememberMinute(ahead, counting = rain?.radar == Radar.OK, clock)
    return startWait(rain, now)?.let(words::waiting)
}

/**
 * Where the reviewed outing on show begins, for the weather's word on waiting there (R46): only for one that may be followed
 * and is not the one being followed.
 */
internal fun outingStart(
    open: OpenRoute?,
    followed: FollowedRoute?,
): LonLatPoint? {
    val summary = open?.looked?.summary ?: return null
    val may = summary.outing && summary.follow && (open.press as? RoutePress.Failed)?.why != RouteProblem.NOT_FOLLOWABLE
    val going = followed?.id == summary.id && followed.part == open.part
    return summary.start.takeIf { may && !going }
}

/** What the finder needs to know of what is followed; null while nothing is. */
private fun followedRoute(following: FollowState?): FollowedRoute? =
    following?.let { FollowedRoute(it.marked?.id, it.marked?.part, it.name) }

/** What the finder shows. */
private data class FinderShown(
    val tab: FinderTab,
    val sharedTrips: Int,
    val routes: RouteFinderState,
    val followed: FollowedRoute?,
    val groups: FinderGroups?,
    val query: String,
    val status: FinderStatus,
    val sharedKnown: Boolean,
    val favourites: FavouritesState,
)

/** What "My tracks" shows. */
private data class MineShown(
    val rows: List<FinderRow>?,
    val visibility: TrackVisibility,
    val query: String,
    val status: FinderStatus,
    val complete: Boolean,
)

/** What the layers menu shows. */
private data class LayersShown(
    val satellite: Boolean,
    val heat: HeatMenu,
    val details: MapDetails,
)

/**
 * Reports itself [by] pixels lower than it is, so that the stack it is in lays the next part under its lower end. Only for a pane
 * that stands to the side of that part, or that is to reach the bar over the stack's margin.
 */
private fun Modifier.reaching(by: () -> Int): Modifier =
    layout { measurable, constraints ->
        val placed = measurable.measure(constraints)
        layout(placed.width, (placed.height - by()).coerceAtLeast(0)) { placed.place(0, 0) }
    }

/** [now], or the last there was when there is none any more. */
@Composable
private fun <T : Any> lastOf(now: T?): T? {
    val kept = remember { arrayOf<Any?>(null) }
    if (now != null) kept[0] = now
    @Suppress("UNCHECKED_CAST")
    return kept[0] as T?
}

/** A screen this low gets a low screen's graphs and panes (the web's `max-height: 510px`). */
internal const val MIN_HEIGHT_DP = 510

/** From this width a low screen has its foot panes to the left. */
private const val LOW_WIDE_FROM_DP = 640

/** The header of a wide screen, before large text makes it higher. */
private val WIDE_HEADER = 56.dp

/** From this width the column beside the map is the wider one. */
private const val WIDE_COLUMN_FROM_DP = 920

private fun columnWidth(widthDp: Int): Dp = if (widthDp >= WIDE_COLUMN_FROM_DP) 392.dp else 344.dp

/** Whether the finder or the own list has a place: a column beside the map on a wide screen, else a panel at its foot. */
private fun listOpen(
    ui: MapUi,
    recording: Boolean,
): Boolean = !recording && ui.placing == null && (ui.finder || ui.mine)

/** The review's card at the top left, at most. */
private val CARD_WIDTH = 320.dp

/** A foot pane on a low and wide screen, at most. */
private val FOOT_WIDTH = 400.dp

/** The most of the screen's height the warnings' note takes; more of it is scrolled. */
private const val WARNING_NOTE_SHARE = 0.4f

/** Where the layers menu ends: left of the tools, in line with what else ends short of them. */
private val BesideTools = ToolStrip + PaneInset

/** The middle of the tools from the edge of the map: their inset, and half of the 48 dp a finger has. */
private val LayersFromEdge = 34.dp

/** The forecast's pane on a wide screen, at most; on a low one it has two columns and may be wider. */
private val PANE_WIDEST = 420.dp
private val LOW_PANE_WIDEST = 760.dp

/** The tools from the edges of the map: a finger's 48 dp round the 44 that are drawn, which so stand [PaneInset] in. */
private val ToolsInset = PaneInset - ToolRim

/** With less than this beside the tools the layers menu takes all of it. */
private val LAYERS_FILL_UNDER = 420.dp

/** What must be left of the map beside the forecast's pane for a route to be framed there. */
private val FRAME_LEAST = 240.dp

/** What [FootRoom] said the last time of the foot and the tools. A plain holder: it changes only along with what recomposes the panes. */
private class MeetsTools {
    var foot = false
    var line = false
}

/** Room at the right for the tools, which comes and goes with the one motion. */
@Composable
private fun shortOf(tools: Dp): Modifier {
    val room by animateDpAsState(tools, Motion.pane(), label = "short of the tools")
    return Modifier.padding(end = room)
}

/** The width of the forecast's pane in a window [wide] without its insets: left of the tools' column, and right of the [column] where one is open. */
private fun forecastPaneWidth(
    wide: Dp,
    heightDp: Int,
    column: Dp,
): Dp {
    val widest = if (heightDp <= MIN_HEIGHT_DP) LOW_PANE_WIDEST else PANE_WIDEST
    return minOf(widest, wide - column - PaneInset * 2 - ToolStrip).coerceAtLeast(0.dp)
}

/** The map's dialogs. A dialog is a window of its own, so none is there unless the map is in front. */
@Composable
internal fun Dialogs(
    model: MapScreenModel,
    ui: MapUi,
    state: no.turlink.app.recording.RecorderState,
    now: Long,
    language: String,
    owner: String,
    onSignIn: () -> Unit,
    onLogout: () -> Unit,
) {
    // Over another screen the walk's questions are the notifications' to ask.
    if (!LocalInFront.current) return
    val walk = state.walk
    if (ui.finish && walk != null) {
        val live = liveNumbers(state, now)
        val style = NumbersFormat.style(language)
        FinishDialog(
            profile = live?.profile ?: Numbers.Profile.Waiting,
            numbers = live?.let { NumbersFormat.text(it, style) } ?: NumbersFormat.Text("", "", "", ""),
            placeholder = tripTitle(walk),
            fixes = walk.nextN,
            storageError = ui.finishError || state.error == RecorderError.STORAGE,
            onSave = model::save,
            onGpx = model::exportRunning,
            onDiscard = { model.askDiscard(true) },
            onBack = { model.setFinish(false) },
            discarding =
                if (ui.discardAsk) {
                    Discarding(owesServer(walk, owner), onConfirm = model::discard, onBack = { model.askDiscard(false) })
                } else {
                    null
                },
        )
    }
    ui.guestLimit?.let { limit ->
        val oldest = limit.oldest
        GuestLimitDialog(
            oldestName = tripTitle(oldest),
            onExport = { model.exportTrip(oldest) },
            onSignIn = {
                model.guestLimitDismiss()
                onSignIn()
            },
            onContinue = model::guestLimitContinue,
            onDismiss = model::guestLimitDismiss,
        )
    }
    ui.adopt?.let { AdoptDialog(it.trips, it.favourites?.ids?.size ?: 0, onAnswer = model::adopt) }
    if (ui.zoneOffer) ZoneOfferDialog(onAdd = model::zoneOfferAdd, onSkip = model::zoneOfferSkip)
    ui.linkAsk?.let { ask ->
        val followed by model.following.collectHere()
        LinkWalkDialog(
            ask,
            replaces = followed != null,
            located = hasFine(LocalContext.current),
            onFollow = model::followLinkWalk,
            onNotNow = model::dropLinkWalk,
        )
    }
    ui.deleteAsk?.let { DeleteTripDialog(it.title, onConfirm = { model.deleteTrip(it) }, onBack = { model.askDelete(null) }) }
    ui.renameAsk?.let { RenameTripDialog(it, onSave = { text -> model.renameTrip(it, text) }, onBack = { model.askRename(null) }) }
    // The questions of the recording, while the map is in front (away from it the same ones are notifications).
    if (state.phase == Phase.RECORDING && state.still) StillDialog(onStop = model::stillStop, onContinue = model::stillContinue)
    if (state.phase == Phase.RESUME) ResumeDialog(state.gapMinutes ?: 0, onContinue = model::resumeContinue, onStop = model::resumeStop)
    // Behind the finish dialog the reminder waits, so that Back closes the one in front; Back on the reminder itself changes nothing.
    if (Questions.reminderOpen(state.phase, state.reminder, ui.finish)) {
        PausedReminderDialog(onContinue = model::reminderContinue, onFinish = model::reminderFinish, onDismiss = model::reminderDismiss)
    }
    if (ui.leaveAsk) {
        val sharing by model.sharing.collectAsState()
        LeaveDialog(
            linkWaits = sharing.waits,
            onStay = { model.setLeaveAsk(false) },
            onGo = {
                model.setLeaveAsk(false)
                onLogout()
            },
        )
    }
}

/** The notes over the bar stand one inset from the map's edges, as the panes do. */
private val NoteInset = Modifier.padding(horizontal = 12.dp)

@Composable
private fun NoteHost(
    note: Note,
    onSeen: (Long) -> Unit,
    running: Boolean,
) {
    // Its time runs only while it is in view: full screen has some notes wait, behind another screen all of them do, and so do they
    // while the map they are on is still covered (a sign-in after a log out ends on a map built anew, D41).
    val inView = running && LocalInFront.current && !LocalVeiled.current
    LaunchedEffect(note.key, inView) {
        if (!inView) return@LaunchedEffect
        delay(NOTE_MS)
        onSeen(note.key)
    }
    NoteBar(noteText(note), note.tag, NoteInset)
}

@Composable
internal fun noteText(note: Note): String =
    when (note) {
        is Note.Text -> stringResource(note.res, *note.args.toTypedArray())
        is Note.Plural -> pluralStringResource(note.res, note.count, note.count)
        is Note.CleaningStopped ->
            listOfNotNull(
                pluralStringResource(R.plurals.map_zone_clean_done, note.done.cleaned, note.done.cleaned),
                stringResource(R.string.map_zone_clean_progress, note.done.trips, note.done.total),
                note.why?.let { stringResource(it) },
            ).joinToString(" ")
    }

@Composable
private fun PermissionPane(
    note: PermissionNote,
    onAllow: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    Pane(NoteInset.fillMaxWidth().testTag("map-permission-note")) {
        Column(Modifier.padding(horizontal = SheetInset, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (note) {
                PermissionNote.EXPLAIN -> {
                    Text(stringResource(R.string.map_permission_rationale))
                    FramedButton(
                        onClick = onAllow,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("map-permission-allow"),
                    ) {
                        Text(stringResource(R.string.map_permission_allow))
                    }
                }
                PermissionNote.SETTINGS -> {
                    Text(stringResource(R.string.map_note_no_permission))
                    Text(stringResource(R.string.map_note_no_permission_how), style = MaterialTheme.typography.bodySmall)
                    FramedButton(
                        onClick = onSettings,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("map-permission-settings"),
                    ) {
                        Text(stringResource(R.string.map_permission_open_settings))
                    }
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.wordsAtStart().testTag("map-permission-close")) {
                Text(stringResource(R.string.nav_close))
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    context.openIfAvailable(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
