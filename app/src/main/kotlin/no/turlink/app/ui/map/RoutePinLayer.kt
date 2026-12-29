package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import no.turlink.app.routes.RoutePin
import no.turlink.app.ui.theme.Motion
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.ceil

/**
 * The places on the map that walkers have written of, while the panel of their route is open: a sign on a disc, as the web's places have
 * (`resources/js/place-icons.ts`). The words are in the panel (`route-messages`), so these are for the eye alone and take no press.
 *
 * The place marked for a report that is being written lies over them, in a layer of its own: it comes and goes by itself.
 *
 * One of these belongs to one [style]. It lies under the layer [under], the first of the person's own place.
 */
internal class RoutePinLayer(
    private val style: Style,
    private val density: Float,
    under: String,
) {
    init {
        RoutePin.Kind.entries.forEach { style.addImage(imageOf(it), pinBitmap(it, density)) }
        Group.entries.forEach { group ->
            style.addSource(GeoJsonSource(group.id, EMPTY))
            val layer =
                SymbolLayer(group.id, group.id).withProperties(
                    PropertyFactory.iconImage(Expression.get(SIGN)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconOpacity(0f),
                )
            // The app sets each step itself: MapLibre's own fade can stop half-way on a new style ([CourseLayers]).
            layer.setIconOpacityTransition(TransitionOptions(0, 0))
            style.addLayerBelow(layer, under)
        }
    }

    /** Those that come and go together, the lowest first. */
    enum class Group(
        val id: String,
    ) {
        TOLD("tl-route-pins"),
        OWN("tl-route-pins-own"),
    }

    /** Another style has been asked for: MapLibre throws at whoever touches this one after that. */
    private val gone get() = !style.isFullyLoaded

    fun show(
        group: Group,
        pins: List<RoutePin>,
    ) {
        if (!gone) style.getSourceAs<GeoJsonSource>(group.id)?.setGeoJson(collection(pins))
    }

    /** One step of their coming or going: from 0, not there, to 1. */
    fun fade(
        group: Group,
        value: Float,
    ) {
        if (!gone) style.getLayer(group.id)?.setProperties(PropertyFactory.iconOpacity(value))
    }

    companion object {
        private const val SIGN = "sign"
        private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

        private fun imageOf(kind: RoutePin.Kind) = "tl-route-pin-${kind.name.lowercase()}"

        private fun collection(pins: List<RoutePin>): String {
            val features =
                // The last lies on top, and that is to be a danger.
                pins.sortedBy { it.kind == RoutePin.Kind.DANGER }.map {
                    JSONObject()
                        .put("type", "Feature")
                        .put("properties", JSONObject().put(SIGN, imageOf(it.kind)))
                        .put(
                            "geometry",
                            JSONObject().put("type", "Point").put("coordinates", JSONArray().put(it.at.lon).put(it.at.lat)),
                        )
                }
            return JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString()
        }
    }
}

/** Has [pins] on [layer], easing in and out; what goes is drawn until it has faded. */
@Composable
internal fun PinsOnMap(
    layer: RoutePinLayer?,
    pins: List<RoutePin>,
) {
    val (own, told) = pins.partition { it.kind == RoutePin.Kind.OWN }
    GroupOnMap(layer, RoutePinLayer.Group.TOLD, told)
    GroupOnMap(layer, RoutePinLayer.Group.OWN, own)
}

@Composable
private fun GroupOnMap(
    layer: RoutePinLayer?,
    group: RoutePinLayer.Group,
    pins: List<RoutePin>,
) {
    val level = remember { Animatable(0f) }
    LaunchedEffect(layer, pins) {
        if (layer == null) return@LaunchedEffect
        if (pins.isNotEmpty()) layer.show(group, pins)
        val to = if (pins.isEmpty()) 0f else 1f
        level.animateTo(to, Motion.small()) { layer.fade(group, value) }
        // Also where nothing was left to move, as on a new style.
        layer.fade(group, to)
        if (pins.isEmpty()) layer.show(group, pins)
    }
}

/** A sign in white on a disc of its colour with a white rim, which reads on the drawn map and on the photograph. The web's own drawing. */
internal fun pinBitmap(
    kind: RoutePin.Kind,
    density: Float,
): Bitmap {
    val size = ceil(SIZE_DP * density).toInt()
    val bitmap = createBitmap(size, size)
    bitmap.density = (density * DPI).toInt()
    val canvas = Canvas(bitmap)
    canvas.scale(size / BOX, size / BOX)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = kind.colour
    canvas.drawCircle(BOX / 2, BOX / 2, DISC, paint)
    paint.style = Paint.Style.STROKE
    paint.color = android.graphics.Color.WHITE
    paint.strokeWidth = RIM
    canvas.drawCircle(BOX / 2, BOX / 2, DISC, paint)
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    paint.strokeWidth = LINE
    canvas.withTranslation(INSET, INSET) {
        scale(SCALE, SCALE)
        drawPath(PathParser.createPathFromPathData(kind.sign), paint)
    }
    return bitmap
}

private val RoutePin.Kind.colour: Int
    get() =
        when (this) {
            RoutePin.Kind.DANGER -> 0xFFB42331.toInt()
            RoutePin.Kind.CAUTION -> 0xFFA04D06.toInt()
            RoutePin.Kind.OWN -> 0xFF46536C.toInt()
        }

/** In a box of 24 by 24. */
private val RoutePin.Kind.sign: String
    get() =
        when (this) {
            RoutePin.Kind.DANGER -> "M8 2h8l6 6v8l-6 6H8l-6-6V8zM12 7v6m0 4v.1"
            RoutePin.Kind.CAUTION -> "M10 5Q12 1 14 5L22 19Q23 21 20 21H4Q1 21 2 19ZM12 10v4m0 3v.1"
            RoutePin.Kind.OWN -> "M20 10q0 5-8 12Q4 15 4 10a8 8 0 1 1 16 0ZM15 10a3 3 0 1 1-6 0a3 3 0 1 1 6 0"
        }

private const val SIZE_DP = 30
private const val DPI = 160

// The web draws it in a square of 64.
private const val BOX = 64f
private const val DISC = 29f
private const val RIM = 4f
private const val INSET = 11f
private const val SCALE = 1.75f
private const val LINE = 2.2f
