package no.turlink.app.contributions

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.map.MapStyles
import no.turlink.app.map.StyleLoader
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.routes.RoutePin
import no.turlink.app.ui.map.CameraAim
import no.turlink.app.ui.map.CameraGlide
import no.turlink.app.ui.map.MoveBy
import no.turlink.app.ui.map.PreviewCredits
import no.turlink.app.ui.map.ToolButton
import no.turlink.app.ui.map.ToolGap
import no.turlink.app.ui.map.cameraInfo
import no.turlink.app.ui.map.pinBitmap
import no.turlink.app.ui.map.put
import no.turlink.app.ui.theme.WebIcon
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

private fun LatLon.xy() = JSONArray().put(lon).put(lat)

private fun geometry(
    type: String,
    coordinates: JSONArray,
) = JSONObject().put("type", type).put("coordinates", coordinates).toString()

/** Draw recorded segments separately. Only the public preview shows the proposed straight joins. */
internal fun walkLines(
    points: List<WalkPoint>,
    joins: Boolean,
): String {
    val lines = JSONArray()
    var line = JSONArray()
    points.forEachIndexed { i, p ->
        if (i > 0 && p.start) {
            if (joins) lines.put(JSONArray().put(points[i - 1].at.xy()).put(p.at.xy()))
            if (line.length() > 1) lines.put(line)
            line = JSONArray()
        }
        if (!joins) line.put(p.at.xy())
    }
    if (line.length() > 1) lines.put(line)
    return geometry("MultiLineString", lines)
}

// The outdoor style already has a layer called TRACK. Keep all overlay IDs in the app's namespace.
private const val TRACK = "turlink-contribution-line"
private const val GAP = "turlink-contribution-bridge"
private const val POINT = "turlink-contribution-pin"

private fun Style.walkLayers(editor: Boolean) {
    listOf(TRACK, GAP, POINT).forEach { addSource(GeoJsonSource(it)) }
    addLayer(LineLayer(TRACK, TRACK).withProperties(PropertyFactory.lineColor("#1267CC"), PropertyFactory.lineWidth(4f)))
    addLayer(
        LineLayer(
            GAP,
            GAP,
        ).withProperties(
            PropertyFactory.lineColor("#D8530B"),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineDasharray(arrayOf(2f, 1f)),
        ),
    )
    if (editor) {
        addLayer(
            SymbolLayer(POINT, POINT).withProperties(
                PropertyFactory.iconImage(POINT),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        return
    }
    addLayer(
        CircleLayer(
            POINT,
            POINT,
        ).withProperties(
            PropertyFactory.circleRadius(6f),
            PropertyFactory.circleColor("#903384"),
            PropertyFactory.circleStrokeWidth(2f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
        ),
    )
}

private fun LatLng.position() = LatLon(latitude, wrap().longitude)

/** A stationary walk still has a useful centre. Keep room for the line even with the keyboard open. */
private fun LatLngBounds.frame(
    padding: Int,
    editorView: MapView? = null,
) = when {
    latitudeSpan == 0.0 && longitudeSpan == 0.0 -> CameraUpdateFactory.newLatLngZoom(center, 16.0)
    editorView == null -> CameraUpdateFactory.newLatLngBounds(this, padding)
    else -> {
        // Fit below the tools on tall maps. A short map has room beside them instead.
        val short = editorView.height < 5 * padding
        val edge = minOf(padding, editorView.height / 5)
        val top = if (short) edge else padding * 2 + padding / 4
        val right = if (short) minOf(editorView.width / 2, 4 * padding) else padding
        val bottom = minOf(editorView.height / 3, padding * 3 / 2)
        CameraUpdateFactory.newLatLngBounds(this, 0.0, 0.0, edge, top, right, bottom)
    }
}

/** The editor alone owns drags inside its map. MapLibre still receives the entire gesture. */
@SuppressLint("ClickableViewAccessibility") // Only observe. MapLibre confirms taps and the centre button offers a separate action.
private fun MapView.keepGestures(
    glide: CameraGlide,
    waiting: (Boolean) -> Unit,
) {
    // A second finger can press Save while the SDK is still deciding between a tap and a zoom.
    // Zoom and pan never send a click, so release the guard after the system double-tap window.
    val settled = Runnable { waiting(false) }
    setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.removeCallbacks(settled)
                waiting(true)
                glide.stop()
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.parent?.requestDisallowInterceptTouchEvent(false)
                view.postDelayed(settled, ViewConfiguration.getDoubleTapTimeout().toLong())
            }
        }
        false
    }
}

/** Refit the walk only on request. An old, distant pin must not keep the walk zoomed out. */
private class EditorCamera(
    val map: MapLibreMap,
    private val bounds: LatLngBounds,
    private val view: MapView,
    private val padding: Int,
) {
    val glide = CameraGlide(map::cameraInfo, map::put, {})

    fun fit(): CameraAim? {
        val fit = bounds.frame(padding, view).getCameraPosition(map) ?: return null
        return CameraAim((fit.target ?: bounds.center).position(), fit.zoom, 0.0, 0.0)
    }
}

@Composable
private fun EditorTools(
    camera: EditorCamera,
    onPick: ((LatLon) -> Unit)?,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val map = camera.map
    Row(modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(ToolGap)) {
        if (onPick != null) {
            ToolButton(
                {
                    camera.glide.stop()
                    map.cancelTransitions()
                    map.cameraPosition.target?.let { onPick(it.position()) }
                },
                stringResource(R.string.walk_editor_center),
                "walk-map-center",
            ) { WebIcon(R.drawable.ic_web_locate_fixed) }
        }
        ToolButton(
            { camera.fit()?.let { camera.glide.go(scope, MoveBy.PERSON, it) } },
            stringResource(R.string.walk_editor_fit),
            "walk-map-fit",
        ) { WebIcon(R.drawable.ic_web_scan) }
    }
}

/** A self-contained outdoor map. Never pass a private walk to a web page or a third-party map. */
@Composable
internal fun WalkMap(
    points: List<WalkPoint>,
    pins: List<LatLon>,
    modifier: Modifier,
    showJoins: Boolean = false,
    pinKind: String? = null,
    onGesturePending: ((Boolean) -> Unit)? = null,
    onPick: ((LatLon) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val padding = with(density) { 32.dp.roundToPx() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val editor = onGesturePending != null
    val pick by rememberUpdatedState(onPick)
    val view =
        remember {
            MapLibre.getInstance(context)
            val options =
                MapLibreMapOptions.createFromAttributes(context).apply {
                    if (editor) compassEnabled(false) // Fit restores north. Leave this corner for the editor tools.
                    logoEnabled(false)
                    attributionEnabled(false)
                    textureMode(true)
                }
            MapView(context, options).apply { onCreate(null) }
        }
    var style by remember { mutableStateOf<Style?>(null) }
    var camera by remember { mutableStateOf<EditorCamera?>(null) }
    BoxWithConstraints(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        camera?.let { EditorTools(it, onPick, Modifier.align(Alignment.TopEnd)) }
        val bottom = if (maxHeight < 100.dp) 0.dp else 12.dp
        val inset = if (editor) Modifier.padding(start = 8.dp, end = 8.dp, bottom = bottom) else Modifier
        PreviewCredits(inset.align(Alignment.BottomEnd))
    }
    DisposableEffect(view, lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> view.onStart()
                    Lifecycle.Event.ON_RESUME -> view.onResume()
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    Lifecycle.Event.ON_STOP -> view.onStop()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view.onDestroy()
        }
    }
    LaunchedEffect(view) {
        val json = MapStyles.choose(StyleLoader.load(BuildConfig.API_BASE_URL, MapLayer.OUTDOOR)).json
        val start = points.firstOrNull()?.at ?: return@LaunchedEffect
        val bounds =
            withContext(Dispatchers.Default) {
                if (points.size == 1) {
                    LatLngBounds.from(start.lat, start.lon, start.lat, start.lon)
                } else {
                    val box = LatLngBounds.Builder()
                    points.forEach { box.include(LatLng(it.at.lat, it.at.lon)) }
                    box.build()
                }
            }
        view.getMapAsync { map ->
            map.setStyle(Style.Builder().fromJson(json)) { loaded ->
                loaded.walkLayers(editor)
                style = loaded
                // Include any saved pin on entry. Neither subsequent taps nor a type change move the camera.
                val initial = pins.fold(bounds) { box, at -> box.include(LatLng(at.lat, at.lon)) }
                map.moveCamera(initial.frame(padding, view.takeIf { editor }))
                if (onGesturePending != null) {
                    camera = EditorCamera(map, bounds, view, padding).also { view.keepGestures(it.glide, onGesturePending) }
                    // MapLibre emits this only from onSingleTapConfirmed, never the first tap of a double tap.
                    map.addOnMapClickListener { where ->
                        val action = pick ?: return@addOnMapClickListener false
                        action(where.position())
                        onGesturePending(false)
                        true
                    }
                }
            }
        }
    }
    val ready = style ?: return
    LaunchedEffect(ready, points, showJoins) {
        val (line, bridges) =
            withContext(Dispatchers.Default) {
                walkLines(points, false) to
                    if (showJoins) walkLines(points, true) else null
            }
        ready.getSourceAs<GeoJsonSource>(TRACK)?.setGeoJson(line)
        bridges?.let { ready.getSourceAs<GeoJsonSource>(GAP)?.setGeoJson(it) }
    }
    if (editor) {
        LaunchedEffect(ready, pinKind, density.density) {
            val kind = pinKind?.let { RoutePin.Kind.ofPlace(it) } ?: RoutePin.Kind.PHOTO
            ready.addImage(POINT, pinBitmap(kind, density.density))
        }
    }
    LaunchedEffect(ready, pins) {
        ready.getSourceAs<GeoJsonSource>(POINT)?.setGeoJson(geometry("MultiPoint", JSONArray().apply { pins.forEach { put(it.xy()) } }))
    }
}
