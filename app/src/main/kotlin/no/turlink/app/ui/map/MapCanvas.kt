package no.turlink.app.ui.map

import android.annotation.SuppressLint
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import no.turlink.app.map.Circles
import no.turlink.app.map.DetailChange
import no.turlink.app.map.DetailRules
import no.turlink.app.map.Fit
import no.turlink.app.map.FitTarget
import no.turlink.app.map.MapDetails
import no.turlink.app.map.MapTurn
import no.turlink.app.map.PatientCalls
import no.turlink.app.map.TrackPaint
import no.turlink.app.map.contours.DemContours
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.service.Position
import no.turlink.app.routes.RoutePaths
import no.turlink.app.trips.Box
import no.turlink.app.trips.DrawnRoute
import no.turlink.app.trips.HeatTrail
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.SettledView
import no.turlink.app.trips.TracksView
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.reach
import no.turlink.app.ui.theme.Motion
import no.turlink.app.weather.Rest
import no.turlink.app.weather.Seen
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.gestures.ProgressiveGesture
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.coroutines.coroutineContext
import kotlin.math.hypot
import kotlin.math.min

/** What the camera shows now, for the scale bar, the zoom buttons and the placing of a zone. */
data class CameraInfo(
    val centre: LatLon,
    val zoom: Double,
    val metresPerPixel: Double,
    /** The direction at the top of the screen, in degrees from north. */
    val bearing: Double = 0.0,
    /** How far the map leans back, in degrees from straight above. */
    val tilt: Double = 0.0,
) {
    /** Whether there is a north to put back up (the compass button shows). */
    val turned: Boolean get() = MapTurn.turned(bearing, tilt)
    val atMin: Boolean get() = zoom <= MapDefaults.MIN_ZOOM + 0.01
    val atMax: Boolean get() = zoom >= MapDefaults.MAX_ZOOM - 0.01
}

/** The map's limits and its first view (Norway's middle until the person's own place is known). */
object MapDefaults {
    const val MIN_ZOOM = 3.0
    const val MAX_ZOOM = 19.0
    const val FIRST_ZOOM = 5.0
    const val FIRST_LAT = 64.5
    const val FIRST_LON = 12.0
    const val FOLLOW_ZOOM = 15.0
}

private const val SRC_TRACKS = "tl-tracks"
private const val SRC_WALK = "tl-walk"
private const val SRC_START = "tl-start"
private const val SRC_RING = "tl-ring"
private const val SRC_HERE = "tl-here"
private const val SRC_ZONES = "tl-zones"

/** The lowest layer of the person's own place. */
private const val LAYER_RING = "tl-ring-fill"

private const val SRC_REVIEW = "tl-review"
private const val SRC_FOLLOW = "tl-follow"
private const val SRC_WALKED = "tl-follow-walked"
private const val SRC_DOT = "tl-review-dot"
private const val TAP_RADIUS_DP = 22

/** So near its goal a press on the route takes the goal away. */
private const val GOAL_RADIUS_DP = 28

/** The colours of the lines and dots drawn over the style (the contract's tokens, `--walk`, `--track`, `--start`, `--follow`). */
data class OverlayColours(
    /** One's own walk, and one's own place. */
    val walk: Int,
    val track: Int,
    val start: Int,
    val zone: Int,
    /** The route that is followed. */
    val follow: Int,
    /** The marked routes of the finder. */
    val found: Int,
    /** The new end of a trip that is trimmed. */
    val end: Int,
)

/** A hidden zone as the person drew it: the centre and the radius in metres (never the shifted circle the recording uses, R20). */
data class ZoneCircle(
    val centre: LatLon,
    val radiusM: Double,
)

/**
 * What is drawn over the base map: the walk, its start, the other trips (the device's own and the account's, each line owned by a trip
 * a tap opens, with a marker at its start), the heat, the trip in review with its dot, the route that is followed and what of it is walked,
 * the person's dot and its ring, and the zones while shown.
 */
data class Overlay(
    val walk: List<List<LatLon>>,
    val start: LatLon?,
    val tracks: TracksView,
    val position: Position?,
    val zones: List<ZoneCircle> = emptyList(),
    val heat: List<HeatTrail> = emptyList(),
    val review: List<List<LonLatPoint>> = emptyList(),
    val dot: LonLatPoint? = null,
    val followed: List<List<LonLatPoint>> = emptyList(),
    val walked: List<List<LonLatPoint>> = emptyList(),
    /** Moves when whose all of this was is gone (a log out, "Remove everything"): it leaves the map at once, and does not fade (R43). */
    val emptied: Int = 0,
    /** Match the switch even between requests for visible walks. */
    val heatOn: Boolean = heat.isNotEmpty(),
)

/** A press on the followed route chooses a goal there while its sheet is open (R27); [onAim] has the place, or null to take it away. */
internal class AimOnRoute(
    val lines: List<List<LonLatPoint>>,
    val goal: LonLatPoint?,
    val onAim: (LonLatPoint?) -> Unit,
)

/**
 * The finder or the own list as a column beside the map, in pixels: its right edge and the phone's bar below.
 * [pane] is how much more the forecast's pane takes beside it while a route is followed, for what is framed (R46); with no list
 * the column's [beside] is 0. In a landscape review [playback] occupies the right and [beside] is just the left inset.
 */
data class MapColumn(
    val beside: Int,
    val foot: Int,
    val pane: Int = 0,
    val playback: Int = 0,
)

/**
 * The map: MapLibre Native in a Compose view, with the server's style ([styleJson], addresses made absolute by
 * [no.turlink.app.map.StyleAddress]) and our own few layers over it (the walk's line, its start, My tracks, the dot and its accuracy
 * ring). MapLibre's own compass, logo and attribution are off: the screen draws its own and the credits are one tap away.
 *
 * The camera starts at [start] (what the map showed before another screen took its place), or on the whole of Norway, and is driven by
 * [commands] (zoom, fit, follow, north up); a gesture of the person is [onGesture], which lets go of Follow. [satellite] says what
 * [styleJson] is: over photographs the saved tracks are drawn stronger ([TrackPaint]). [turnable]: see [MapGestures].
 * [calls] is what MapLibre asks for the map with, and says when it is to ask again.
 * [details] are what the layers panel takes off the style's own layers (R35), also on the style already drawn and without a network.
 * [contours] makes the contour lines' tiles ([rememberContours]), null until they have been wanted.
 *
 * [course] has the arrows and named ends of the route of the catalogue that is looked at or followed ([CourseLayers]).
 * [paths] are the finder's marked routes ([RouteLayers]), null while it is not open; [trailPress] and [onPart] tell of a press on them.
 * [trim] is the cut of a trip as it is being set ([TrimLayers]); the end that is moved is kept in view.
 * [covered] is how many pixels at the bottom the finder's panel or the trimmer lies over: what is framed stands above it, and [onGround] tells of the
 * ground seen there, also when the finder opens ([finderOpen]). [column] is the finder or the own list where it stands beside the map
 * (a wide screen): what is framed then stands to its right and under the header. [middle] is told how to read the middle of what no
 * pane covers, and [onKept] of a view link's move about the middle the map has.
 */
@SuppressLint("ClickableViewAccessibility") // The touch listener only watches: the map view takes the touch as before.
@Composable
internal fun MapCanvas(
    styleJson: String?,
    calls: PatientCalls,
    satellite: Boolean,
    details: MapDetails,
    contours: DemContours?,
    start: CameraInfo?,
    turnable: Boolean,
    overlay: Overlay,
    colours: OverlayColours,
    commands: Flow<MapCommand>,
    onCamera: (CameraInfo) -> Unit,
    onGesture: () -> Unit,
    onSettled: (SettledView) -> Unit,
    trailPress: TrailPress?,
    paths: RoutePaths?,
    rowPreview: Trail? = null,
    course: CourseShown?,
    trim: TrimShown?,
    covered: Int,
    creditsPx: Int,
    column: MapColumn?,
    finderOpen: Boolean,
    onGround: (Box) -> Unit,
    onPart: (Int) -> Unit,
    onDrawn: (late: Boolean) -> Unit,
    /** The camera has come to rest, with what of the map no pane covers: where the weather is looked for (R46). */
    onRest: (Rest) -> Unit,
    /** How high the header over the top of the map is, in pixels. */
    headPx: Int,
    /** Where a move of the camera was broken off by another, before it had arrived (R46). */
    onBrokeOff: (LatLon) -> Unit,
    /** Where the camera is about to take itself to keep the trimmer's handle in view, told before it moves. */
    onCarried: (LatLon) -> Unit,
    /** Where a view link takes the camera about the middle the map already has, told before it moves (R46). */
    onKept: (LatLon) -> Unit,
    middle: VisibleMiddle,
    modifier: Modifier = Modifier,
    /** Friends' walks, or null where the map shows none (D70). */
    friends: FriendsOnMap? = null,
    /** The warned areas and what a press on them does (R52), or null where the map shows none. */
    warnings: WarningsOnCanvas? = null,
    /** The precipitation radar (R54), which draws itself on the style; null where the map shows none. */
    radar: MapRadar? = null,
    /** A tap on the map, before anything under it has it: true where it closed a panel (R46, R35). */
    onTap: () -> Boolean = { false },
    onReviewGround: (() -> Unit)? = null,
    /** Next, before all of that: true where the press marked a place that was asked for, and is then nothing else to what lies there. */
    onPlace: (LatLon) -> Boolean = { false },
    /** Null while a press on the followed route chooses nothing: a goal is not set by a finger that moves the map. */
    aim: AimOnRoute? = null,
    /** For the map's own view alone, without what this lays over it. */
    touch: Modifier = Modifier,
    showcase: RouteShowcase? = null,
) {
    val context = LocalContext.current
    val inFront = LocalInFront.current
    val gestured by rememberUpdatedState(onGesture)
    val settled by rememberUpdatedState(onSettled)
    val trails by rememberUpdatedState(trailPress)
    val heat by rememberUpdatedState(remember(overlay.heat, overlay.emptied) { HeatWalks(overlay.heat) })
    val pointer by rememberUpdatedState(remember(overlay.emptied) { mutableStateOf<TrailHover?>(null) })
    val drawn by rememberUpdatedState(onDrawn)
    val rested by rememberUpdatedState(onRest)
    val brokeOff by rememberUpdatedState(onBrokeOff)
    val carried by rememberUpdatedState(onCarried)
    val kept by rememberUpdatedState(onKept)
    val head by rememberUpdatedState(headPx)
    val ground by rememberUpdatedState(onGround)
    val partPressed by rememberUpdatedState(onPart)
    val hidden by rememberUpdatedState(covered)
    val credits by rememberUpdatedState(creditsPx)
    val side by rememberUpdatedState(column)
    val routesShown by rememberUpdatedState(paths)
    var routes by remember { mutableStateOf<RouteLayers?>(null) }
    var pins by remember { mutableStateOf<RoutePinLayer?>(null) }
    var courses by remember { mutableStateOf<CourseLayers?>(null) }
    // Kept from one style to the next: what stood on the old one stands on the new one at once.
    val courseLevel = remember { Animatable(0f) }
    val heatEase = remember { EasedLayers() }
    val tracksEase = remember { EasedLayers() }
    val reviewEase = remember { EasedLayers() }
    val followEase = remember { EasedLayers() }
    var trims by remember { mutableStateOf<TrimLayers?>(null) }
    var friendLayers by remember { mutableStateOf<FriendLayers?>(null) }
    val friendly by rememberUpdatedState(friends)
    var areas by remember { mutableStateOf<WarningLayers?>(null) }
    val warned by rememberUpdatedState(warnings)
    var rain by remember { mutableStateOf<RadarLayer?>(null) }
    val radarNow by rememberUpdatedState(radar)
    val told by rememberUpdatedState(onTap)
    val reviewGround by rememberUpdatedState(onReviewGround)
    val placed by rememberUpdatedState(onPlace)
    val highlighted by rememberUpdatedState(showcase)
    val aiming by rememberUpdatedState(aim)
    // Moves with every frame the camera moves: only the friend's card and route thumbnails need it.
    val moves = remember { mutableIntStateOf(0) }
    // The json the style on the map was made of: the details' filters start from its own.
    var styled by remember { mutableStateOf<String?>(null) }
    // Where MapLibre's source waits for its tiles to be made; they are made on [DemContours]' own threads.
    val contourScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    DisposableEffect(contourScope) { onDispose { contourScope.cancel() } }
    val detailsShown by rememberUpdatedState(details)
    val contoursShown by rememberUpdatedState(contours)
    val trimmed by rememberUpdatedState(trim)
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var glider by remember { mutableStateOf<CameraGlide?>(null) }
    // The glides run with the screen's frames and the phone's animator scale (R43).
    val glides = rememberCoroutineScope()
    var ready by remember { mutableIntStateOf(0) }

    val mapView =
        remember {
            MapLibre.getInstance(context)
            HttpRequestUtil.setOkHttpClient(calls)
            val options =
                MapLibreMapOptions.createFromAttributes(context).apply {
                    compassEnabled(false)
                    logoEnabled(false)
                    attributionEnabled(false)
                    camera(
                        CameraPosition
                            .Builder()
                            .target(LatLng(start?.centre?.lat ?: MapDefaults.FIRST_LAT, start?.centre?.lon ?: MapDefaults.FIRST_LON))
                            .zoom(start?.zoom ?: MapDefaults.FIRST_ZOOM)
                            .bearing(start?.bearing ?: 0.0)
                            .tilt(start?.tilt ?: 0.0)
                            .build(),
                    )
                }
            MapView(context, options).apply { onCreate(null) }
        }

    RouteMapFocus(mapView, trailPress?.view?.step, inFront)

    // What of the map no pane covers, as it is drawn now; null while nothing does.
    fun uncovered(of: MapLibreMap) = of.seen(side?.beside ?: 0, head, hidden, mapView.width - (side?.playback ?: 0), mapView.height)

    DisposableEffect(mapView) {
        mapView.getMapAsync { loaded ->
            loaded.setMinZoomPreference(MapDefaults.MIN_ZOOM)
            loaded.setMaxZoomPreference(MapDefaults.MAX_ZOOM)
            // Whose move the camera is making; a new map's is the app's (R46).
            val cause = CameraCause { brokeOff(it) }
            val rest =
                MapRest(loaded, glides, onCamera = { onCamera(it) }, onSettled = {
                    settled(it)
                    val seen = uncovered(loaded)
                    ground(seen?.ground ?: it.box)
                    val at = loaded.cameraInfo()
                    rested(Rest(at.centre, it.zoom, it.box, seen, cause.isPersons(at.centre), at.bearing, at.tilt))
                })
            val glide =
                CameraGlide(
                    now = { loaded.cameraInfo() },
                    move = { to ->
                        loaded.put(to)
                        onCamera(loaded.cameraInfo())
                    },
                    // A map that is gone by then would answer with no place, and fingers that drag on come to rest by themselves.
                    rest = { mapView.post { if (!mapView.isDestroyed && !loaded.fingersOn()) rest.come() } },
                    cause = cause,
                )
            rest.glide = glide
            // A finger on the map stops the glide where it is, as it stops MapLibre's own animations.
            var mouse = false
            mapView.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    mouse = event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
                    glide.stop()
                }
                false
            }
            loaded.addOnCameraMoveListener {
                moves.intValue++
                onCamera(loaded.cameraInfo())
                radarNow?.moved(loaded::viewBox)
            }
            loaded.addOnCameraIdleListener(rest::come)
            loaded.gesturesManager.setRotateGestureListener(
                TurnGesture(
                    object : Turnable {
                        override val turnable get() = loaded.uiSettings.isRotateGesturesEnabled
                        override val pinching get() = loaded.gesturesManager.standardScaleGestureDetector.isInProgress
                        override val bearing get() = loaded.cameraPosition.bearing

                        override fun taken() {
                            if (!loaded.fingersOn()) loaded.cancelTransitions()
                        }

                        override fun turn(
                            bearing: Double,
                            x: Float,
                            y: Float,
                        ) {
                            glide.fingers()
                            rest.fingers = true
                            gestured()
                            loaded.setFocalBearing(bearing, x, y, 0L)
                            // MapLibre tells of a move only when its own gestures make it, and fingers that only turn make none.
                            onCamera(loaded.cameraInfo().copy(bearing = bearing))
                        }

                        override fun left() {
                            // A drag or a pinch that goes on comes to rest by itself.
                            // A map that is gone by then would answer with no place, and that must not be kept as the camera.
                            if (!loaded.fingersOn()) mapView.post { if (!mapView.isDestroyed) rest.come() }
                        }
                    },
                ),
            )
            mapView.setOnHoverListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT || trails?.view?.selection == true) {
                    pointer.value = null
                } else {
                    val point = PointF(event.x, event.y)
                    val density = mapView.resources.displayMetrics.density
                    val visible = routes.takeIf { routesShown != null }
                    val hit = trails?.hits(loaded, visible, heat, point, density, reach = 9.0)?.firstOrNull()
                    pointer.value = hit?.let { TrailHover(it, routesShown) }
                }
                false
            }
            loaded.addOnMapClickListener { at ->
                // First, as any press on the map: it closes what is open over it, and does its own work too (R35, R46).
                val closed = told()
                if (placed(LatLon(at.latitude, at.longitude))) return@addOnMapClickListener true
                val screen = loaded.projection.toScreenLocation(at)
                val r = TAP_RADIUS_DP * mapView.resources.displayMetrics.density
                // A friend's dot lies over everything, as on the web; any other press on the map closes the card.
                val friend = friendLayers?.at(loaded, screen, r)
                if (friend != null) {
                    friendly?.onPick?.invoke(friend)
                    return@addOnMapClickListener true
                }
                // A press that closes a friend's card is that alone for the warned areas.
                val card =
                    friendly
                        ?.state
                        ?.value
                        ?.focusedWalk
                        ?.position != null
                friendly?.onDismiss?.invoke()
                val details = highlighted
                if (details != null) {
                    val key =
                        loaded
                            .queryRenderedFeatures(screen, RoutePinLayer.Group.PUBLISHED.id, RoutePinLayer.Group.TOLD.id)
                            .firstNotNullOfOrNull { if (it.hasProperty("key")) it.getStringProperty("key") else null }
                    if (key != null && details.press(key)) return@addOnMapClickListener true
                }
                if (aiming?.let { aimAt(loaded, it, at, screen, mapView.resources.displayMetrics.density) } == true) {
                    return@addOnMapClickListener true
                }
                pointer.value = null
                reviewGround?.let { close ->
                    val around = RectF(screen.x - r, screen.y - r, screen.x + r, screen.y + r)
                    if (!closed && loaded.queryRenderedFeatures(around, "$SRC_REVIEW-line", "tl-review-dot").isEmpty()) close()
                    return@addOnMapClickListener true
                }
                val finger = trails
                val visible = routes.takeIf { routesShown != null }
                val scale = mapView.resources.displayMetrics.density
                val taken =
                    if (finger == null) {
                        false
                    } else {
                        val hits = finger.hits(loaded, visible, heat, screen, scale, if (mouse) 9.0 else 18.0)
                        val part = finger.part(hits)
                        if (part != null) {
                            partPressed(part)
                            true
                        } else {
                            finger.choose(hits, LonLatPoint(at.longitude, at.latitude))
                        }
                    }
                // The areas lie under everything: a press is theirs only where nothing over them took it (R52).
                if (!taken && !card && !coveredAt(loaded, screen, mapView.resources.displayMetrics.density)) {
                    warned?.onPress?.invoke(LatLon(at.latitude, at.longitude), closed)
                }
                taken
            }
            loaded.addOnCameraMoveStartedListener { reason ->
                pointer.value = null
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    glide.fingers()
                    rest.fingers = true
                    gestured()
                }
            }
            glider = glide
            map = loaded
            middle.read = { uncovered(loaded)?.middle }
        }
        mapView.addOnDidFinishRenderingMapListener { fully -> if (fully && ready > 0) drawn(false) }
        onDispose {
            mapView.setOnHoverListener(null)
            middle.read = { null }
        }
    }

    // A map that cannot draw all of its view (no connection) is not to stay covered for it.
    LaunchedEffect(mapView) {
        delay(DRAWN_AT_THE_LATEST_MS)
        drawn(true)
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapView.onStart()
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    Lifecycle.Event.ON_STOP -> mapView.onStop()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    LaunchedEffect(map, turnable) { map?.uiSettings?.let { MapGestures.apply(it, turnable) } }

    // What MapLibre was told has failed.
    LaunchedEffect(map, calls) {
        val loaded = map ?: return@LaunchedEffect
        calls.rounds { names -> loaded.askAgain(mapView, names) }
    }

    // The style: set when it arrives or changes, and our layers go on top of it.
    LaunchedEffect(map, styleJson) {
        val loaded = map ?: return@LaunchedEffect
        val json = styleJson ?: return@LaunchedEffect
        loaded.setStyle(Style.Builder().fromJson(json)) { style ->
            // At once, so that nothing that is switched off is drawn first.
            style.show(json, detailsShown)
            style.showContours(detailsShown.contours, contoursShown, contourScope)
            styled = json
            // First, under all of the person's own.
            routes = RouteLayers(style, satellite, colours.found)
            addOverlayLayers(style, colours, TrackPaint.over(satellite))
            courses =
                CourseLayers(
                    style,
                    colours.follow,
                    named = style.layers.any { it is SymbolLayer },
                    under = LAYER_RING,
                    level = courseLevel.value,
                )
            pins = RoutePinLayer(style, context.resources.displayMetrics.density, under = LAYER_RING)
            trims = TrimLayers(style, colours)
            // Puts nothing on the style until there is something to draw, and then under all of the above.
            areas = WarningLayers(style, context.resources.displayMetrics.density, warned?.words.orEmpty())
            rain = RadarLayer(style)
            // Last, so on top.
            friendLayers = FriendLayers(style, context.resources.displayMetrics.density, FriendLayers.FRIEND_LINE)
            ready++
        }
    }

    // A switch of the layers panel was pressed, the account's choices arrived, or the contour maker did.
    LaunchedEffect(map, styled, details, contours) {
        val style = map?.style ?: return@LaunchedEffect
        val json = styled ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        style.show(json, details)
        style.showContours(details.contours, contours, contourScope)
    }

    // The data on top, whenever it changes (and once the style has come).
    LaunchedEffect(ready, overlay) {
        val style = map?.style ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        style.source(SRC_WALK)?.setGeoJson(lines(overlay.walk))
        style.source(SRC_START)?.setGeoJson(points(listOfNotNull(overlay.start)))
        style.source(SRC_HERE)?.setGeoJson(points(listOfNotNull(overlay.position?.at)))
        style.source(SRC_RING)?.setGeoJson(ring(overlay.position))
        style.source(SRC_ZONES)?.setGeoJson(zoneCircles(overlay.zones))
    }

    // The heat, My tracks, the trip that is looked at and the followed route ease in and out, each by itself: nothing breaks off the way
    // of another.
    val over = pointer.value
    val hovered =
        if (over != null && trailPress != null && !trailPress.view.selection) {
            remember(over, paths, overlay.tracks, heat) { over.visible(paths, overlay.tracks, heat) }
        } else {
            null
        }
    if (over != null && hovered == null) {
        SideEffect { if (pointer.value === over) pointer.value = null }
    }
    val pointedAt = if (rowPreview != null) (rowPreview as? Trail.Walk)?.row else trailPress?.walk ?: (hovered as? Trail.Walk)?.row
    val dimmed = trailPress?.view?.selection == true
    val strength =
        androidx.compose.animation.core
            .animateFloatAsState(
                if (rowPreview != null) {
                    0f
                } else if (dimmed) {
                    0.32f
                } else {
                    1f
                },
                Motion.small(),
                label = "other trails",
            )
    LaunchedEffect(ready, strength.value) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        if (overlay.heat.isNotEmpty()) style.drawAt(strength.value, HEAT_STRENGTHS)
        if (overlay.tracks.owners.isNotEmpty()) style.drawAt(strength.value, trackStrengths(TrackPaint.over(satellite)))
    }
    LaunchedEffect(ready, heat, pointedAt) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        val json = pointedAt?.lines?.let { withContext(Dispatchers.Default) { heatHighlight(it) } } ?: EMPTY
        if (style.isFullyLoaded) style.source(SRC_HEAT_FOCUS)?.setGeoJson(json)
    }
    LaunchedEffect(ready, heat) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        val answer = heat
        val json = withContext(Dispatchers.Default) { heatLines(answer.trails, answer.generation) }
        if (!style.isFullyLoaded) return@LaunchedEffect
        heatEase.ease(
            there = overlay.heat.isNotEmpty(),
            emptied = overlay.emptied,
            fill = { style.source(SRC_HEAT)?.setGeoJson(json) },
            draw = { style.drawAt(it * strength.value, HEAT_STRENGTHS) },
            empty = { style.empty(SRC_HEAT) },
        )
    }
    LaunchedEffect(ready, overlay.tracks, overlay.emptied) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        tracksEase.ease(
            there = overlay.tracks.owners.isNotEmpty() || overlay.tracks.markers.isNotEmpty(),
            emptied = overlay.emptied,
            fill = {
                style.source(SRC_TRACKS)?.setGeoJson(ownedLines(overlay.tracks))
            },
            draw = { style.drawAt(it * strength.value, trackStrengths(TrackPaint.over(satellite))) },
            empty = { style.empty(SRC_TRACKS) },
        )
    }
    LaunchedEffect(ready, overlay.review, overlay.emptied) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        reviewEase.ease(
            there = overlay.review.isNotEmpty(),
            emptied = overlay.emptied,
            fill = { style.source(SRC_REVIEW)?.setGeoJson(routeLines(overlay.review)) },
            draw = { style.drawAt(it, REVIEW_STRENGTHS) },
            empty = { style.empty(SRC_REVIEW, SRC_DOT) },
        )
    }
    // The dot moves with every frame of a play. When the trip goes it stays where it was, and goes with the line.
    LaunchedEffect(ready, overlay.dot) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        if (overlay.dot != null) style.source(SRC_DOT)?.setGeoJson(dotAt(overlay.dot))
    }

    // The followed route is as long as its source has it, and what is walked of it grows every few metres: not told anew at each position.
    LaunchedEffect(ready, overlay.followed, overlay.emptied) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        followEase.ease(
            there = overlay.followed.isNotEmpty(),
            emptied = overlay.emptied,
            fill = { style.source(SRC_FOLLOW)?.setGeoJson(routeLines(overlay.followed)) },
            draw = { style.drawAt(it, FOLLOW_STRENGTHS) },
            empty = { style.empty(SRC_FOLLOW, SRC_WALKED) },
        )
    }
    LaunchedEffect(ready, overlay.walked, overlay.followed.isEmpty()) {
        val style = map?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        if (overlay.followed.isNotEmpty()) style.source(SRC_WALKED)?.setGeoJson(routeLines(overlay.walked))
    }

    // Friends' walks, read straight from their state and not through the composition: what may no longer be shown leaves the style
    // (at once, or when its fade is over), also behind another screen and in the background, where nothing is recomposed.
    val friendFade = remember(friends?.state) { FriendFade() }
    LaunchedEffect(friendLayers, friends?.state) {
        val layers = friendLayers ?: return@LaunchedEffect
        val states = friends?.state ?: return@LaunchedEffect
        val motion = coroutineContext[MotionDurationScale]
        // A style made anew starts empty: what was on its way out is not carried into it, and what is there does not ease in again.
        friendFade.settle()
        try {
            friendFade.drive(states, { friendFadeMs(motion?.scaleFactor) }, SystemClock::elapsedRealtime, layers::show)
        } finally {
            layers.clear()
        }
    }

    // The warned areas, on a new style as on a new picture, and once they have faded what is to be taken off.
    LaunchedEffect(areas, warnings?.picture) {
        val layers = areas ?: return@LaunchedEffect
        if (map?.style?.isFullyLoaded != true) return@LaunchedEffect
        val ms = fadeOf(WarningLayers.FADE_MS)
        layers.show(warnings?.picture, ms)
        delay(ms)
        layers.rest()
    }

    // The radar draws on the style that is on, and never on one the map has let go of.
    DisposableEffect(rain, radar) {
        val layer = rain
        if (layer != null) radar?.attach(layer)
        onDispose { if (layer != null) radar?.detach(layer) }
    }

    // The marked routes, and once they have faded what is to be taken off.
    val pointed = (hovered as? Trail.Public)?.hit
    LaunchedEffect(routes, paths, pointed, rowPreview, overlay.heatOn) {
        val layers = routes ?: return@LaunchedEffect
        if (map?.style?.isFullyLoaded != true) return@LaunchedEffect
        val ms = fadeOf(RouteLayers.FADE_MS)
        val hover = pointed?.takeIf { rowPreview == null }?.let { paths?.copy(selectedId = it.id, part = it.part) }
        layers.show(hover ?: paths, ms, overlay.heatOn)
        delay(ms)
        layers.rest()
    }

    PinsOnMap(pins, paths?.pins.orEmpty(), showcase)

    val courseEmptyings = remember { Emptyings() }
    LaunchedEffect(courses, course, overlay.emptied) {
        val layers = courses ?: return@LaunchedEffect
        if (map?.style?.isFullyLoaded != true) return@LaunchedEffect
        layers.show(course)
        val level = if (course == null) 0f else 1f
        val gone = courseEmptyings.moved(overlay.emptied)
        if (gone) courseLevel.snapTo(level) else courseLevel.animateTo(level, Motion.small()) { layers.fade(value) }
        // Also where nothing was left to move, as when the style was changed in the middle of it.
        layers.fade(level)
        layers.rest()
    }

    // The cut follows the handle: worked out off the main thread, and what a drag passes meanwhile is skipped.
    val reviewed by rememberUpdatedState(overlay.review.isNotEmpty())
    LaunchedEffect(trims) {
        val layers = trims ?: return@LaunchedEffect
        snapshotFlow { trimmed }.conflate().collect { shown ->
            // The trip's own line comes up under the cut one before that goes, or the trip would blink.
            if (shown == null && reviewed) delay(fadeOf(Motion.SMALL_MS.toLong()))
            layers.show(shown?.let { withContext(Dispatchers.Default) { it.track.geoJson(it.ends) } })
        }
    }
    LaunchedEffect(map) {
        val loaded = map ?: return@LaunchedEffect
        var before: TrimShown? = null
        snapshotFlow { trimmed }.conflate().collect { shown ->
            val moved = shown?.movedFrom(before)
            before = shown
            // One move at a time: where the end is by the time this one is over is looked at next.
            val glide = glider ?: return@collect
            val to = moved?.let { reveal(loaded, it, density.density, mapView.width, mapView.height, head, hidden) } ?: return@collect
            // Said here, since the trimmer may be closed before the move comes to rest.
            carried(to)
            glide.go(glides, MoveBy.APP, CameraAim(centre = to), Motion.pane())
            delay(Motion.PANE_MS.toLong())
        }
    }

    // The panel came, went or changed its height: another part of the ground is seen over it.
    // Told anew when the finder opens too: beside the map it covers nothing at the foot, and the map may not move again.
    LaunchedEffect(map, covered, column?.beside, headPx, finderOpen) {
        val loaded = map ?: return@LaunchedEffect
        if (finderOpen && mapView.width > 0 && mapView.height > 0) onGround(uncovered(loaded)?.ground ?: loaded.viewBox())
    }

    // The camera obeys only once the first style is in: a command that comes earlier (the first position often does) waits in the channel
    // instead of being swallowed by a map that has not drawn yet.
    // Behind another screen none is taken: it waits in the channel, and a glide that goes on stops where it is.
    LaunchedEffect(map, ready > 0, inFront) {
        val loaded = map ?: return@LaunchedEffect
        val glide = glider ?: return@LaunchedEffect
        if (!inFront) glide.cancel()
        if (ready == 0 || !inFront) return@LaunchedEffect
        commands.collect { command ->
            when (command) {
                MapCommand.ZoomIn -> loaded.zoomBy(1.0, glide, glides)
                MapCommand.ZoomOut -> loaded.zoomBy(-1.0, glide, glides)
                is MapCommand.ZoomTo -> {
                    val anchor = if (command.aboutVisible) uncovered(loaded)?.middle else null
                    val target = anchor?.let { loaded.cameraInfo().zoomCentre(it, command.zoom) }
                    glide.go(glides, command.by, CameraAim(centre = target, zoom = command.zoom))
                }
                is MapCommand.Show -> glide.go(glides, command.by, command.view.aim())
                is MapCommand.Fit -> {
                    // The press on Fit may have closed the forecast: its room is the map's again before the route is framed.
                    repeat(2) { withFrameNanos { } }
                    val top = Fit.topTaken((head / density.density).toDouble(), trimming = trimmed != null)
                    fit(
                        loaded,
                        glide,
                        glides,
                        command.by,
                        command.target,
                        density.density,
                        hidden,
                        side,
                        top,
                        mapView.height,
                        routesShown?.open == true || trails?.view?.card == true,
                        credits,
                        if (command.onlyIfOutside) mapView.width else null,
                    )
                }
                MapCommand.North -> glide.north(glides, command.by)
                is MapCommand.Follow -> follow(loaded, glide, glides, command)
                is MapCommand.Link -> {
                    val had = uncovered(loaded)?.middle ?: loaded.cameraInfo().centre
                    // The finder that the link opens takes its part of the map first: the link's place comes to the middle of the rest.
                    repeat(2) { withFrameNanos { } }
                    val free = FreeMiddle.of(side?.beside ?: 0, head, hidden, density.density)
                    val move = LinkAim.of(loaded.cameraInfo(), command.place, free, uncovered(loaded)?.middle, had)
                    move.keeps?.let(kept)
                    glide.go(glides, command.by, move.aim, snap())
                }
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = touch.fillMaxSize().testTag("map-canvas"), update = { it.reach(inFront) })
        if (showcase != null && map != null && ready > 0) {
            RoutePhotoMarkers(showcase, moves, map!!, column?.beside ?: 0, headPx, covered)
        }
        if (rowPreview == null && map != null && ready > 0) PressMark(trailPress?.view, map!!, moves, colours)
        HeatPoint(hovered.takeIf { rowPreview == null })
        friends?.let { shown ->
            FriendCardPane(shown, moves) { at ->
                map?.projection?.toScreenLocation(LatLng(at.lat, at.lon))?.let { Offset(it.x, it.y) }
            }
        }
    }
}

/** How long a map built anew waits for its whole view before it is shown as it is. */
private const val DRAWN_AT_THE_LATEST_MS = 1_500L

/** Whether a gesture of the fingers is going on. */
private fun MapLibreMap.fingersOn(): Boolean = gesturesManager.detectors.any { it is ProgressiveGesture<*> && it.isInProgress }

/** The camera has come to rest: what the fingers left almost straight is made straight ([MapTurn.settled]), and then the view is told of. */
private class MapRest(
    private val map: MapLibreMap,
    private val scope: CoroutineScope,
    private val onCamera: (CameraInfo) -> Unit,
    private val onSettled: (SettledView) -> Unit,
) {
    /** The last move was the person's own. Where a command of the app put the camera, nothing is straightened. */
    var fingers = false

    /** What moves the camera a frame at a time for the app: MapLibre takes the end of each step for rest, and it is not. */
    var glide: CameraGlide? = null

    fun come() {
        val now = map.cameraPosition
        onCamera(map.cameraInfo())
        if (glide?.running == true) return
        val straight = if (fingers) MapTurn.settled(now.bearing, now.tilt) else null
        fingers = false
        val straightener = glide
        if (straight != null && straightener != null) {
            // The camera comes to rest once more after this, and that view is the settled one.
            straightener.go(scope, MoveBy.INHERIT, CameraAim(bearing = straight.bearing, tilt = straight.tilt))
            return
        }
        onSettled(SettledView(map.viewBox(), now.zoom))
    }
}

/** The ground that the whole view shows. */
private fun MapLibreMap.viewBox(): Box {
    val bounds = projection.visibleRegion.latLngBounds
    return Box(bounds.longitudeWest, bounds.latitudeSouth, bounds.longitudeEast, bounds.latitudeNorth)
}

/**
 * What of a map of this size no pane covers, when one covers the foot ([covered]) or stands [beside] it: the middle of that and
 * the ground it shows. Null when nothing does, or the map has no size yet.
 */
private fun MapLibreMap.seen(
    beside: Int,
    head: Int,
    covered: Int,
    width: Int,
    height: Int,
): Seen? {
    if (beside <= 0 && covered <= 0) return null
    val left = beside.toFloat()
    val top = head.toFloat()
    val bottom = (height - covered).toFloat()
    if (width <= left || bottom <= top) return null
    val corners =
        listOf(PointF(left, top), PointF(width.toFloat(), top), PointF(left, bottom), PointF(width.toFloat(), bottom))
            .map(projection::fromScreenLocation)
    val middle = projection.fromScreenLocation(PointF((left + width) / 2, (top + bottom) / 2))
    return Seen(
        LatLon(middle.latitude, middle.longitude),
        Box(corners.minOf { it.longitude }, corners.minOf { it.latitude }, corners.maxOf { it.longitude }, corners.maxOf { it.latitude }),
    )
}

/** A press [at] the followed route: that place is the goal, or with the goal there already none is. False where the route is not. */
private fun aimAt(
    map: MapLibreMap,
    aim: AimOnRoute,
    at: LatLng,
    screen: PointF,
    density: Float,
): Boolean {
    fun away(place: LonLatPoint) =
        map.projection.toScreenLocation(LatLng(place.lat, place.lon)).let { hypot(it.x - screen.x, it.y - screen.y) } / density
    val place = DrawnRoute.nearestOf(aim.lines, LonLatPoint(at.longitude, at.latitude)) ?: return false
    if (away(place) > TAP_RADIUS_DP) return false
    val again = aim.goal?.let(::away)?.let { it <= GOAL_RADIUS_DP } == true
    aim.onAim(place.takeUnless { again })
    return true
}

/** Read the view used by camera glides on the main map and in the walk editor. */
internal fun MapLibreMap.cameraInfo(): CameraInfo {
    val position = cameraPosition
    val target = position.target ?: LatLng(MapDefaults.FIRST_LAT, MapDefaults.FIRST_LON)
    return CameraInfo(
        LatLon(target.latitude, target.longitude),
        position.zoom,
        projection.getMetersPerPixelAtLatitude(target.latitude),
        position.bearing,
        position.tilt,
    )
}

/** Puts the camera at [view] at once. */
internal fun MapLibreMap.put(view: CameraInfo) =
    moveCamera(
        CameraUpdateFactory.newCameraPosition(
            CameraPosition
                .Builder(cameraPosition)
                .target(LatLng(view.centre.lat, view.centre.lon))
                .zoom(view.zoom)
                .bearing(view.bearing)
                .tilt(view.tilt)
                .build(),
        ),
    )

private fun CameraInfo.aim() = CameraAim(centre, zoom, bearing, tilt)

/** One step in or out, counted from where a glide is already headed: two presses are two levels. */
private fun MapLibreMap.zoomBy(
    levels: Double,
    glide: CameraGlide,
    scope: CoroutineScope,
) {
    val from = glide.zoomAim ?: cameraPosition.zoom
    val to = (from + levels).coerceIn(MapDefaults.MIN_ZOOM, MapDefaults.MAX_ZOOM)
    glide.go(scope, MoveBy.INHERIT, (glide.aim ?: CameraAim()).copy(zoom = to), Motion.pane())
}

/** Takes the camera to the person: closer and turned only as the command says, and else as the person has it ([CameraGlide.followZoom]). */
private fun follow(
    map: MapLibreMap,
    glide: CameraGlide,
    scope: CoroutineScope,
    command: MapCommand.Follow,
) {
    val now = map.cameraPosition
    val at = LatLon(command.at.lat, command.at.lon)
    val bearing = command.bearing
    val zoom = glide.followZoom(command.closer)
    if (command.level && glide.running) {
        glide.north(scope, command.by, at, zoom)
    } else if (bearing != null) {
        // The compass speaks several times a second, and each of its moves takes over from the last: at an even speed they are one
        // turn. It is the person's own turning and no motion of R43, so MapLibre moves it.
        glide.handOver(command.by, at, zoom)
        val next = CameraPosition.Builder(now).target(LatLng(at.lat, at.lon)).bearing(bearing)
        zoom?.let(next::zoom)
        map.easeCamera(CameraUpdateFactory.newCameraPosition(next.build()), TURN_MS, false)
    } else {
        val flat = 0.0.takeIf { command.level }
        // A new position in the middle of a zoom does not stop the zoom.
        glide.go(scope, command.by, CameraAim(at, zoom, flat, flat))
    }
}

private const val TURN_MS = 250

private fun fit(
    map: MapLibreMap,
    glide: CameraGlide,
    scope: CoroutineScope,
    by: MoveBy,
    target: FitTarget,
    density: Float,
    /** The pixels at the bottom that the finder's panel lies over; 0 without it. */
    covered: Int,
    column: MapColumn?,
    /** What is taken at the top ([Fit.topTaken]). */
    topDp: Double,
    height: Int,
    publicRoute: Boolean,
    credits: Int,
    checkWidth: Int?,
) {
    val margins =
        Fit.margins(
            coveredDp = (covered / density).toDouble(),
            besideDp = (((column?.beside ?: 0) + (column?.pane ?: 0)) / density).toDouble(),
            headDp = topDp,
            footDp = ((column?.foot ?: 0) / density).toDouble(),
            leastTopDp = TOP_DP,
            heightDp = (height / density).toDouble(),
            publicRoute = publicRoute,
            creditsDp = (credits / density).toDouble(),
            playbackDp = ((column?.playback ?: 0) / density).toDouble(),
        )

    fun px(dp: Double) = (dp * density).toInt()
    val points = target.points.map { LatLng(it.lat, it.lon) }
    if (points.size == 1) {
        val one = LatLon(points.first().latitude, points.first().longitude)
        val zoom = min(target.maxZoom, MapDefaults.FOLLOW_ZOOM)
        val centre = if ((column?.playback ?: 0) > 0) Fit.screenCentre(one, zoom, margins) else one
        glide.go(scope, by, CameraAim(centre, zoom, 0.0, 0.0))
        return
    }
    val bounds = LatLngBounds.Builder().includes(points).build()
    val side = (SIDE_DP * density).toInt()
    // Framed as a map on paper, north up and flat, whichever way the camera was: "above" and "below" the panes are north and south.
    val padding = intArrayOf(px(margins.left), px(margins.top), px(margins.right), px(margins.bottom))
    // Project all four corners since the person may have rotated the map after opening the card.
    if (checkWidth != null) {
        val projection = map.projection
        val visible =
            RectF(padding[0].toFloat(), padding[1].toFloat(), (checkWidth - padding[2]).toFloat(), (height - padding[3]).toFloat())
        val corners = listOf(bounds.northEast, bounds.northWest, bounds.southWest, bounds.southEast)
        if (corners.all { projection.toScreenLocation(it).let { point -> visible.contains(point.x, point.y) } }) return
    }
    val camera = map.getCameraForLatLngBounds(bounds, padding, 0.0, 0.0)
    if (camera == null) {
        glide.handOver(by, LatLon(bounds.center.latitude, bounds.center.longitude))
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, side))
    } else {
        val zoom = min(camera.zoom, target.maxZoom)
        val framed = camera.target ?: bounds.center
        // A centre of its own and not the one MapLibre worked out, which counts on its padding ([Fit.screenCentre]).
        val centre = Fit.screenCentre(LatLon(framed.latitude, framed.longitude), zoom, margins)
        glide.go(scope, by, CameraAim(centre, zoom, 0.0, 0.0))
    }
}

/** Where the map has to go for [place] to be in the part that can be seen between the panes; null when it is there already. */
private fun reveal(
    map: MapLibreMap,
    place: LatLng,
    density: Float,
    width: Int,
    height: Int,
    head: Int,
    covered: Int,
): LatLon? {
    val at = map.projection.toScreenLocation(place)
    val sides = SIDE_DP * density / 2..width - SIDE_DP * density / 2
    val top = Fit.topTaken((head / density).toDouble(), trimming = true) + SIDE_DP / 2
    val heights = (top * density).toFloat()..height - covered - SIDE_DP * density / 2
    if (heights.isEmpty() || (at.x in sides && at.y in heights)) return null
    val middle = PointF((sides.start + sides.endInclusive) / 2, (heights.start + heights.endInclusive) / 2)
    val to = map.projection.fromScreenLocation(PointF(width / 2f + at.x - middle.x, height / 2f + at.y - middle.y))
    return LatLon(to.latitude, to.longitude)
}

private const val SIDE_DP = 48
private const val TOP_DP = 96.0

private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

private fun Style.source(id: String): GeoJsonSource? = getSourceAs<GeoJsonSource>(id)

/** Shows and hides the map's details on this style, which was made of [styleJson] (R35). */
private fun Style.show(
    styleJson: String,
    details: MapDetails,
) {
    DetailRules.changes(styleJson, details).forEach { change ->
        val layer = getLayer(change.layer) ?: return@forEach
        when (change) {
            is DetailChange.Shown ->
                layer.setProperties(PropertyFactory.visibility(if (change.shown) Property.VISIBLE else Property.NONE))
            is DetailChange.Filtered -> (layer as? SymbolLayer)?.setFilter(Expression.raw(change.filter))
        }
    }
}

/** [ms], and nothing with "Remove animations": MapLibre's own fades do not ask the phone about it. */
private suspend fun fadeOf(ms: Long): Long = if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) 0 else ms

private fun Style.empty(vararg sources: String) {
    if (isFullyLoaded) sources.forEach { source(it)?.setGeoJson(EMPTY) }
}

private const val CASING_OPACITY = 0.95f

/** What of the followed route has been walked is pale: 68 % of white over it leaves 32 % of its colour. */
private const val WALKED_OPACITY = 0.68f

/** How strongly the layers that ease in and out are drawn when they are all there. */
private fun trackStrengths(paint: TrackPaint) = mapOf("tl-tracks-casing" to paint.outlineOpacity, "tl-tracks-line" to paint.opacity)

private val REVIEW_STRENGTHS = mapOf("$SRC_REVIEW-casing" to CASING_OPACITY, "$SRC_REVIEW-line" to 1f, "tl-review-dot" to 1f)
private val FOLLOW_STRENGTHS =
    mapOf("$SRC_FOLLOW-casing" to CASING_OPACITY, "$SRC_FOLLOW-line" to 1f, SRC_WALKED to WALKED_OPACITY)

private fun addOverlayLayers(
    style: Style,
    colours: OverlayColours,
    tracks: TrackPaint,
) {
    listOf(
        SRC_ZONES,
        SRC_HEAT,
        SRC_HEAT_FOCUS,
        SRC_TRACKS,
        SRC_REVIEW,
        SRC_FOLLOW,
        SRC_WALKED,
        SRC_WALK,
        SRC_RING,
        SRC_START,
        SRC_HERE,
        SRC_DOT,
    ).forEach { style.addSource(GeoJsonSource(it, EMPTY)) }

    // A solid line on a white casing.
    fun line(
        source: String,
        colour: Int,
        width: Expression,
        casing: Expression,
    ) {
        fun draw(layer: Layer) {
            if (source == SRC_HEAT_FOCUS) style.addTrail(layer) else style.addLayer(layer)
        }
        draw(
            LineLayer("$source-casing", source).withProperties(
                PropertyFactory.lineColor(WHITE),
                PropertyFactory.lineWidth(casing),
                PropertyFactory.lineOpacity(CASING_OPACITY),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            ),
        )
        draw(
            LineLayer("$source-line", source).withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            ),
        )
    }
    // The zones lie under the lines: they say where nothing is recorded, they do not hide what is.
    style.addLayer(
        FillLayer("tl-zones-fill", SRC_ZONES).withProperties(PropertyFactory.fillColor(colours.zone), PropertyFactory.fillOpacity(0.16f)),
    )
    style.addLayer(
        LineLayer("tl-zones-line", SRC_ZONES).withProperties(
            PropertyFactory.lineColor(colours.zone),
            PropertyFactory.lineWidth(2f),
            PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
        ),
    )
    // The outline is the same line, so a gap in a track stays a gap; a tap is still looked for on `tl-tracks-line` alone.
    if (tracks.outlineWidth > 0f) {
        style.addTrail(
            LineLayer("tl-tracks-casing", SRC_TRACKS).withProperties(
                PropertyFactory.lineColor(WHITE),
                PropertyFactory.lineWidth(tracks.outlineWidth),
                PropertyFactory.lineOpacity(tracks.outlineOpacity),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            ),
        )
    }
    style.addTrail(
        LineLayer("tl-tracks-line", SRC_TRACKS).withProperties(
            PropertyFactory.lineColor(colours.track),
            PropertyFactory.lineWidth(tracks.width),
            PropertyFactory.lineOpacity(tracks.opacity),
            PropertyFactory.lineJoin("round"),
            PropertyFactory.lineCap("round"),
        ),
    )
    // A single track can otherwise cover the entire colour scale.
    style.addHeatLayers()
    line(SRC_HEAT_FOCUS, colours.track, Expression.literal(5.6f), Expression.literal(10f))
    style.addTrail(
        CircleLayer("tl-heat-focus-dot", SRC_HEAT_FOCUS).withFilter(Expression.raw("""["==",["geometry-type"],"Point"]""")).withProperties(
            PropertyFactory.circleColor(colours.track),
            PropertyFactory.circleRadius(5f),
            PropertyFactory.circleStrokeColor(WHITE),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
    line(SRC_REVIEW, colours.track, Expression.literal(REVIEW_WIDTH), Expression.literal(REVIEW_CASING))
    // The followed route is so wide that it shows on both sides of one's own line over it (R27).
    line(SRC_FOLLOW, colours.follow, followWidth(), followCasing())
    style.addLayer(
        LineLayer(SRC_WALKED, SRC_WALKED).withProperties(
            PropertyFactory.lineColor(WHITE),
            PropertyFactory.lineWidth(followWidth()),
            PropertyFactory.lineOpacity(WALKED_OPACITY),
            PropertyFactory.lineCap("butt"),
            PropertyFactory.lineJoin("round"),
        ),
    )
    line(SRC_WALK, colours.walk, Expression.literal(WALK_WIDTH), Expression.literal(WALK_CASING))
    style.addLayer(
        FillLayer(LAYER_RING, SRC_RING).withProperties(PropertyFactory.fillColor(colours.walk), PropertyFactory.fillOpacity(0.12f)),
    )
    style.addLayer(
        LineLayer("tl-ring-line", SRC_RING).withProperties(
            PropertyFactory.lineColor(colours.walk),
            PropertyFactory.lineWidth(1f),
            PropertyFactory.lineOpacity(0.52f),
        ),
    )
    style.addLayer(
        CircleLayer("tl-start-dot", SRC_START).withProperties(
            PropertyFactory.circleColor(colours.start),
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleStrokeColor(WHITE),
            PropertyFactory.circleStrokeWidth(2.5f),
        ),
    )
    style.addLayer(
        CircleLayer("tl-here-dot", SRC_HERE).withProperties(
            PropertyFactory.circleColor(colours.walk),
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeColor(WHITE),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
    // The handle's dot of the review, on the trip's line.
    style.addLayer(
        CircleLayer("tl-review-dot", SRC_DOT).withProperties(
            PropertyFactory.circleColor(colours.walk),
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeColor(WHITE),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
    style.withoutOwnFade((HEAT_STRENGTHS + trackStrengths(tracks) + REVIEW_STRENGTHS + FOLLOW_STRENGTHS).keys)
}

private val WHITE = android.graphics.Color.WHITE

// The lines and their casings, in dp, as on the web.
private const val REVIEW_WIDTH = 5f
private const val REVIEW_CASING = 8f
private const val FOLLOW_WIDTH = 10.5f
private const val FOLLOW_CASING = 14f
private const val FOLLOW_WIDTH_FAR = 3.5f
private const val FOLLOW_CASING_FAR = 5.5f
private const val WALK_WIDTH = 4.4f
private const val WALK_CASING = 7.5f

/** A width that goes by the zoom: [far] from zoom 9 and out, [near] from zoom 13, where one walks. A network is lines from afar, no blot. */
internal fun byZoom(
    far: Float,
    near: Float,
): Expression = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(9, far), Expression.stop(13, near))

/** The line of the followed route, and the white edge it lies on. */
internal fun followWidth() = byZoom(FOLLOW_WIDTH_FAR, FOLLOW_WIDTH)

internal fun followCasing() = byZoom(FOLLOW_CASING_FAR, FOLLOW_CASING)

private fun coordinates(line: List<LatLon>): JSONArray = JSONArray().apply { line.forEach { put(JSONArray().put(it.lon).put(it.lat)) } }

private fun collection(vararg features: JSONObject): String {
    val list = JSONArray()
    features.forEach(list::put)
    return JSONObject()
        .put("type", "FeatureCollection")
        .put("features", list)
        .toString()
}

private fun feature(geometry: JSONObject): JSONObject =
    JSONObject()
        .put("type", "Feature")
        .put("properties", JSONObject())
        .put("geometry", geometry)

/** The lines as one `MultiLineString`; a run of fewer than two points is not a line. */
private fun lines(runs: List<List<LatLon>>): String {
    val drawn = runs.filter { it.size >= 2 }
    if (drawn.isEmpty()) return EMPTY
    val runsJson = JSONArray()
    drawn.forEach { runsJson.put(coordinates(it)) }
    val geometry =
        JSONObject()
            .put("type", "MultiLineString")
            .put("coordinates", runsJson)
    return collection(feature(geometry))
}

private fun feature(
    geometry: JSONObject,
    trip: String,
): JSONObject = feature(geometry).also { it.put("properties", JSONObject().put("trip", trip)) }

private fun place(point: LonLatPoint): JSONArray = JSONArray().put(point.lon).put(point.lat)

private fun lineOf(line: List<LonLatPoint>): JSONArray = JSONArray().apply { line.forEach { put(place(it)) } }

/** Each line of another trip as a feature of its own, named by the trip it belongs to: what a tap reads. */
private fun ownedLines(view: TracksView): String {
    val features =
        view.lines.indices
            .filter { view.lines[it].size >= 2 }
            .map { i ->
                feature(JSONObject().put("type", "LineString").put("coordinates", lineOf(view.lines[i])), view.owners[i])
            }
    return if (features.isEmpty()) EMPTY else collection(*features.toTypedArray())
}

private fun routeLines(lines: List<List<LonLatPoint>>): String {
    val drawn = lines.filter { it.size >= 2 }
    if (drawn.isEmpty()) return EMPTY
    val coordinates = JSONArray().apply { drawn.forEach { put(lineOf(it)) } }
    return collection(feature(JSONObject().put("type", "MultiLineString").put("coordinates", coordinates)))
}

private fun dotAt(at: LonLatPoint?): String =
    if (at == null) EMPTY else collection(feature(JSONObject().put("type", "Point").put("coordinates", place(at))))

private fun points(places: List<LatLon>): String {
    if (places.isEmpty()) return EMPTY
    val geometry = JSONObject().put("type", "MultiPoint").put("coordinates", coordinates(places))
    return collection(feature(geometry))
}

/** The accuracy ring: the circle of the fix's accuracy (at most a kilometre), nothing without one. */
private fun ring(position: Position?): String {
    val accuracy = position?.accuracyM?.takeIf { it.isFinite() && it > 0 } ?: return EMPTY
    val around = Circles.around(position.at, min(accuracy, MAX_RING_M))
    val geometry = JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(coordinates(around)))
    return collection(feature(geometry))
}

private fun zoneCircles(zones: List<ZoneCircle>): String {
    if (zones.isEmpty()) return EMPTY
    val features =
        zones.map { zone ->
            val around = Circles.around(zone.centre, zone.radiusM)
            feature(JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(coordinates(around))))
        }
    return collection(*features.toTypedArray())
}

private const val MAX_RING_M = 1000.0
