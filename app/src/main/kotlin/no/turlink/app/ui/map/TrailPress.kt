package no.turlink.app.ui.map

import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.PathHits
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TracksView
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.roundToInt

/** Read only the pieces the style rendered under this finger. Neither the press nor the returned indices leave the map. */
internal class TrailPress(
    val view: RouteView,
    private val tracks: TracksView,
    private val own: List<FinderRow>,
    selection: OpenRoute?,
    val choose: (List<Trail>, LonLatPoint) -> Boolean,
) {
    /** Keep the full drawn line when the list row has only a small sketch. */
    val walk: FinderRow? get() = (view.current as? Trail.Walk)?.row?.takeIf { view.card }

    private val drawn = selection?.let { RouteHitResolver(it, (view.current as? Trail.Public)?.hit.takeIf { view.card }) }

    fun part(hits: List<Trail>): Int? = if (view.step == RouteView.Step.OPEN) drawn?.nearestPart(hits) else null

    fun hits(
        map: MapLibreMap,
        routes: RouteLayers?,
        heat: HeatWalks,
        screen: PointF,
        density: Float,
        reach: Double,
    ): List<Trail> {
        val radius = (density * reach).toFloat()
        val rect = RectF(screen.x - radius, screen.y - radius, screen.x + radius, screen.y + radius)
        val found = mutableListOf<Trail>()
        val paths = routes?.at(map, screen, density, drawn).orEmpty()
        (drawn?.paths(paths, reach) ?: paths).mapTo(found) { Trail.Public(it) }
        if (tracks.owners.isNotEmpty()) {
            for (feature in map.queryRenderedFeatures(rect, "tl-tracks-line")) {
                val id = feature.getStringProperty("trip") ?: continue
                val row = own.firstOrNull { it.uuid == id && it.openable } ?: continue
                if (id !in tracks.owners) continue
                found += Trail.Walk(row.drawnOn(tracks), distance(feature, map, screen, density))
            }
        }
        if (heat.trails.isNotEmpty()) {
            val parts = mutableMapOf<Int, Double>()
            for (feature in map.queryRenderedFeatures(rect, HEAT_LINE, HEAT_DOT)) {
                if (feature.getNumberProperty("generation")?.toInt() != heat.generation) continue
                val index = feature.getNumberProperty("trail")?.toInt() ?: continue
                val off = distance(feature, map, screen, density)
                parts[index] = minOf(parts[index] ?: Double.POSITIVE_INFINITY, off)
            }
            for ((index, off) in parts) {
                heat.trails
                    .getOrNull(index)
                    ?.walks
                    ?.mapTo(found) { Trail.Walk(it, off, fromHeat = true) }
            }
        }
        return trailsHere(found, reach)
    }

    private fun distance(
        feature: Feature,
        map: MapLibreMap,
        at: PointF,
        density: Float,
    ): Double {
        val projection = map.projection

        fun off(line: List<Point>) =
            PathHits.distance(
                at.x.toDouble(),
                at.y.toDouble(),
                line.map { point ->
                    val screen = projection.toScreenLocation(LatLng(point.latitude(), point.longitude()))
                    screen.x.toDouble() to screen.y.toDouble()
                },
            ) / density
        return when (val shape = feature.geometry()) {
            is Point -> off(listOf(shape))
            is LineString -> off(shape.coordinates())
            is MultiLineString -> shape.coordinates().minOfOrNull(::off) ?: Double.POSITIVE_INFINITY
            else -> Double.POSITIVE_INFINITY
        }
    }
}

/** The selected place follows the projection through pan, tilt and rotation without moving the camera. */
@Composable
internal fun PressMark(
    view: RouteView?,
    map: MapLibreMap,
    moves: IntState,
    colours: OverlayColours,
) {
    val card = view?.takeIf { it.card }
    val density = LocalDensity.current
    MotionPane(card, Motion.fade(), Motion.fadeAway(), Modifier.fillMaxSize()) { spot ->
        val row = (spot.current as? Trail.Walk)?.row

        fun Modifier.centred(
            point: LonLatPoint,
            diameter: Int,
        ) = offset {
            moves.intValue
            val xy = map.projection.toScreenLocation(LatLng(point.lat, point.lon))
            val half = with(density) { diameter.dp.toPx() } / 2
            IntOffset((xy.x - half).roundToInt(), (xy.y - half).roundToInt())
        }
        Box(Modifier.fillMaxSize()) {
            val colour = Color(if (row != null) colours.track else colours.found)
            row?.lines?.firstOrNull()?.firstOrNull()?.let {
                Box(Modifier.centred(it, 26).size(26.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                    WebIcon(R.drawable.ic_web_footprints, tint = colour, size = 18.dp)
                }
            }
            spot.at?.let { point ->
                Canvas(Modifier.centred(point, 18).size(18.dp)) {
                    drawCircle(Color.White)
                    drawCircle(colour, radius = 7.5.dp.toPx(), style = Stroke(3.dp.toPx()))
                    drawCircle(colour, radius = 3.dp.toPx())
                }
            }
        }
    }
}
