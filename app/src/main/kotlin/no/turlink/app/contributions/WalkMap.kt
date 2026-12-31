package no.turlink.app.contributions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.map.MapStyles
import no.turlink.app.map.StyleLoader
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MapLayer
import no.turlink.app.ui.map.MapCredits
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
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

private fun Style.walkLayers() {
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

/** A self-contained outdoor map. Never pass a private walk to a web page or a third-party map. */
@Composable
internal fun WalkMap(
    points: List<WalkPoint>,
    pins: List<LatLon>,
    modifier: Modifier,
    showJoins: Boolean = false,
    onPick: ((LatLon) -> Unit)? = null,
) {
    val context = LocalContext.current
    val padding = with(LocalDensity.current) { 32.dp.roundToPx() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pick by rememberUpdatedState(onPick)
    val view =
        remember {
            MapLibre.getInstance(context)
            val options =
                MapLibreMapOptions.createFromAttributes(context).apply {
                    logoEnabled(false)
                    attributionEnabled(false)
                    textureMode(true)
                }
            MapView(context, options).apply { onCreate(null) }
        }
    var style by remember { mutableStateOf<Style?>(null) }
    var credit by remember { mutableStateOf(false) }
    Box(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        MapCredits(false, credit, { credit = true }, { credit = false }, null, false, Modifier.align(Alignment.BottomEnd))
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
        val bounds =
            withContext(Dispatchers.Default) {
                val box = LatLngBounds.Builder()
                points.forEach { box.include(LatLng(it.at.lat, it.at.lon)) }
                pins.forEach { box.include(LatLng(it.lat, it.lon)) }
                if (points.size + pins.size >= 2) box.build() else null
            }
        view.getMapAsync { map ->
            map.addOnMapLongClickListener { where ->
                pick?.invoke(LatLon(where.latitude, where.longitude))
                pick != null
            }
            map.setStyle(Style.Builder().fromJson(json)) { loaded ->
                loaded.walkLayers()
                style = loaded
                val start = points.firstOrNull()?.at ?: return@setStyle
                val camera =
                    if (bounds == null || (bounds.latitudeSpan == 0.0 && bounds.longitudeSpan == 0.0)) {
                        CameraUpdateFactory.newLatLngZoom(LatLng(start.lat, start.lon), 16.0)
                    } else {
                        CameraUpdateFactory.newLatLngBounds(bounds, padding)
                    }
                map.moveCamera(camera)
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
    LaunchedEffect(ready, pins) {
        ready.getSourceAs<GeoJsonSource>(POINT)?.setGeoJson(geometry("MultiPoint", JSONArray().apply { pins.forEach { put(it.xy()) } }))
    }
}
