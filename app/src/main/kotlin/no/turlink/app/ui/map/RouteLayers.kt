package no.turlink.app.ui.map

import android.graphics.PointF
import android.graphics.RectF
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.PathHits
import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RouteDot
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RouteTiles
import no.turlink.app.routes.WalkerPath
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.Motion
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/**
 * The marked routes on the map (`docs/map-screen.md`, "As built (the web's route finder)"): every route's path from the site's own vector
 * tiles, the lines of the walkers' routes that are listed, which are in no tile, those a name search found drawn stronger on top, the
 * route that is looked at, and a dot for a route no path shows. They lie under
 * the base map's names and under everything of the person's own. The colours and widths are the web's (`route-paths.ts`).
 *
 * One of these belongs to one [style]. The tiles are asked for only once [show] has been given their address, and none while the map is too
 * far out ([rest]).
 */
internal class RouteLayers(
    private val style: Style,
    private val satellite: Boolean,
    private val colour: Int,
) {
    private var tiles: RouteTiles? = null
    private var activities: List<RouteActivity>? = null
    private var front: Set<String>? = null
    private var chosen: List<Pair<Int?, List<LonLatPoint>>> = emptyList()
    private var part: Int? = null
    private var dots: List<RouteDot> = emptyList()
    private var walkers: List<WalkerPath> = emptyList()
    private var seen: Boolean? = null
    private var fade = FADE_MS

    init {
        // Under the names: over the last layer of the base map that is not one. Asked before anything of the app's is on the style.
        val base = style.layers
        val names = base.getOrNull(base.indexOfLast { it !is SymbolLayer } + 1)?.id
        style.addSource(GeoJsonSource(CHOSEN, NOTHING))
        style.addSource(GeoJsonSource(DOTS, NOTHING))
        style.addSource(GeoJsonSource(WALKERS, NOTHING))
        val lines =
            paths(WALKERS, WALKERS, WALKERS_FRONT) +
                listOf(line(CHOSEN_CASING, CHOSEN, WHITE, WIDE_CASING), line(CHOSEN, CHOSEN, colour, WIDE))
        val dot =
            CircleLayer(DOTS, DOTS).withProperties(
                PropertyFactory.circleColor(colour),
                PropertyFactory.circleRadius(DOT_RADIUS),
                PropertyFactory.circleStrokeColor(WHITE),
                PropertyFactory.circleStrokeWidth(DOT_CASING),
            )
        dot.ease(TransitionOptions(fade, 0))
        (lines + dot).forEach { layer: Layer -> if (names == null) style.addLayer(layer) else style.addLayerBelow(layer, names) }
    }

    /** Draws [paths], or with null nothing. What changes eases in and out over [ms]; [rest] is to be called that much later. */
    fun show(
        paths: RoutePaths?,
        ms: Long,
    ) {
        if (gone) return
        fadeOver(ms)
        useTiles(paths?.tiles)
        val near = paths?.near == true
        if (near && seen != true) visible(true)
        if (paths != null) {
            filter(paths.activities, paths.front)
            draw(paths)
        }
        val named = paths?.front.orEmpty().isNotEmpty()
        val open = paths?.open == true
        val back = if (satellite) AERIAL_DIM else DIM
        val base =
            if (!near) {
                0f
            } else if (open || named) {
                back
            } else {
                1f
            }
        val front =
            if (!near || !named) {
                0f
            } else if (open) {
                back
            } else {
                1f
            }
        opacity(BASE, base)
        opacity(FRONT, front)
        // A walker's route in a named list was found by that name, as every other in it.
        val walked = paths?.walkers.orEmpty().isNotEmpty()
        opacity(WALKERS, if (walked) base else 0f)
        opacity(WALKERS_FRONT, if (walked) front else 0f)
        chosenOpacity(if (open) 1f else 0f, paths?.part)
        style.getLayer(DOTS)?.setProperties(
            PropertyFactory.circleOpacity(dotStrength(paths, back)),
            PropertyFactory.circleStrokeOpacity(dotStrength(paths, back)),
        )
        wanted = near
        kept = open to paths?.dots.orEmpty().isNotEmpty()
        keptWalkers = walked
    }

    private fun fadeOver(ms: Long) {
        if (ms == fade) return
        fade = ms
        val ease = TransitionOptions(ms, 0)
        (PATHS + CHOSEN_CASING + CHOSEN).forEach { lineLayer(it)?.setLineOpacityTransition(ease) }
        style.getLayerAs<CircleLayer>(DOTS)?.ease(ease)
    }

    private fun CircleLayer.ease(ease: TransitionOptions) {
        setCircleOpacityTransition(ease)
        setCircleStrokeOpacityTransition(ease)
    }

    /** Another style has been asked for, as while these faded: MapLibre throws at whoever touches this one after that. */
    private val gone get() = !style.isFullyLoaded

    private var wanted = false
    private var kept = false to false
    private var keptWalkers = false

    /** What has faded is taken off, so that no tile is asked for and nothing unseen can be pressed. */
    fun rest() {
        if (gone) return
        if (!wanted && seen != false) visible(false)
        if (!kept.first && chosen.isNotEmpty()) {
            chosen = emptyList()
            source(CHOSEN)?.setGeoJson(NOTHING)
        }
        if (!kept.second && dots.isNotEmpty()) {
            dots = emptyList()
            source(DOTS)?.setGeoJson(NOTHING)
        }
        if (!keptWalkers && walkers.isNotEmpty()) {
            walkers = emptyList()
            source(WALKERS)?.setGeoJson(NOTHING)
        }
    }

    /** The part of the route that is looked at under the finger, or null. */
    fun partAt(
        map: MapLibreMap,
        at: PointF,
        density: Float,
    ): Int? =
        map
            .queryRenderedFeatures(around(at, PathHits.REACH_DP * density), CHOSEN)
            .firstNotNullOfOrNull { if (it.hasProperty(PART)) it.getNumberProperty(PART).toInt() else null }

    /** The routes whose path or dot is under the finger, the nearest first. */
    fun at(
        map: MapLibreMap,
        at: PointF,
        density: Float,
    ): List<PathHit> {
        if (kept.first) return emptyList() // Fading paths no longer take a tap.
        val found = map.queryRenderedFeatures(around(at, PathHits.DOT_REACH_DP * density), BASE, WALKERS, DOTS)
        return PathHits.meant(found.mapNotNull { hit(map, at, density, it) })
    }

    private fun hit(
        map: MapLibreMap,
        at: PointF,
        density: Float,
        feature: Feature,
    ): PathHit? {
        fun text(key: String) = if (feature.hasNonNullValueForProperty(key)) feature.getProperty(key).asString else null
        val id = text(ROUTE) ?: return null

        fun away(line: List<Point>): Double {
            val places = line.map { map.projection.toScreenLocation(LatLng(it.latitude(), it.longitude())) }
            return PathHits.distance(at.x.toDouble(), at.y.toDouble(), places.map { it.x.toDouble() to it.y.toDouble() }) / density
        }
        return when (val shape = feature.geometry()) {
            is Point -> PathHit(id, away(listOf(shape)), dot = true)
            is LineString -> path(id, away(shape.coordinates()), ::text)
            is MultiLineString -> path(id, shape.coordinates().minOfOrNull(::away) ?: return null, ::text)
            else -> null
        }
    }

    private fun path(
        id: String,
        dp: Double,
        text: (String) -> String?,
    ) = PathHit(id, dp, text("name"), text("number"), text("activity"), boat = text("boat") == "true")

    // ----------------------------------------------------------------------------------------------------------------

    /** Another publication has another address: its layers are made anew. */
    private fun useTiles(next: RouteTiles?) {
        if (next == null || next == tiles) return
        TILE_PATHS.forEach { style.removeLayer(it) }
        style.removeSource(SOURCE)
        val set =
            TileSet("2.2.0", next.url).apply {
                setMinZoom(next.minZoom.toFloat())
                setMaxZoom(next.maxZoom.toFloat())
            }
        style.addSource(VectorSource(SOURCE, set))
        paths(SOURCE, BASE, FRONT).forEach {
            it.setSourceLayer(SOURCE_LAYER)
            style.addLayerBelow(it, WALKERS_CASING)
        }
        tiles = next
        activities = null
        front = null
        seen = null
    }

    private fun filter(
        activities: List<RouteActivity>,
        front: Set<String>,
    ) {
        if (tiles == null) return
        val chosen = among("activity", activities.map { it.code })
        if (activities != this.activities) listOf(BASE_CASING, BASE).forEach { lineLayer(it)?.setFilter(chosen) }
        // What a search found stays while it fades: the filter is emptied only by another search.
        if (activities != this.activities || (front != this.front && front.isNotEmpty())) {
            listOf(FRONT_CASING, FRONT).forEach { lineLayer(it)?.setFilter(Expression.all(chosen, among(ROUTE, front))) }
            this.front = front
        }
        this.activities = activities
    }

    private fun among(
        property: String,
        values: Collection<String>,
    ): Expression = Expression.`in`(Expression.get(property), Expression.literal(values.toTypedArray<Any>()))

    private fun draw(paths: RoutePaths) {
        if (paths.chosen.isNotEmpty() && paths.chosen != chosen) {
            chosen = paths.chosen
            source(CHOSEN)?.setGeoJson(linesOf(paths.chosen))
        }
        if (paths.dots.isNotEmpty() && paths.dots != dots) {
            dots = paths.dots
            source(DOTS)?.setGeoJson(dotsOf(paths.dots))
        }
        if (paths.walkers.isNotEmpty() && paths.walkers != walkers) {
            walkers = paths.walkers
            source(WALKERS)?.setGeoJson(walkersOf(paths.walkers))
        }
    }

    private fun dotStrength(
        paths: RoutePaths?,
        back: Float,
    ) = if (paths == null || paths.dots.isEmpty()) {
        0f
    } else if (paths.open) {
        back
    } else {
        1f
    }

    private fun opacity(
        set: String,
        value: Float,
    ) = listOf("$set-casing", set).forEach { lineLayer(it)?.setProperties(PropertyFactory.lineOpacity(value)) }

    /** Where a part is looked at, the other parts step back. */
    private fun chosenOpacity(
        value: Float,
        next: Int?,
    ) {
        // A route on its way out keeps the look it had.
        if (value > 0f) part = next
        val only = part
        val strength =
            if (only == null || value == 0f) {
                Expression.literal(value)
            } else {
                Expression.switchCase(
                    Expression.eq(Expression.get(PART), Expression.literal(only)),
                    Expression.literal(value),
                    Expression.literal(OTHER_PARTS),
                )
            }
        listOf(CHOSEN_CASING, CHOSEN).forEach { lineLayer(it)?.setProperties(PropertyFactory.lineOpacity(strength)) }
    }

    private fun visible(on: Boolean) {
        seen = on
        PATHS.forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE)) }
    }

    /** The lines of [source] as every route is drawn ([base]), and over them as one that was found by its name is ([front]). */
    private fun paths(
        source: String,
        base: String,
        front: String,
    ) = listOf(
        line("$base-casing", source, WHITE, if (satellite) AERIAL_CASING else THIN_CASING),
        line(base, source, colour, if (satellite) AERIAL else THIN),
        line("$front-casing", source, WHITE, WIDE_CASING),
        line(front, source, colour, WIDE),
    )

    private fun line(
        id: String,
        source: String,
        colour: Int,
        width: Expression,
    ) = LineLayer(id, source)
        .withProperties(
            PropertyFactory.lineColor(colour),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(0f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).also { it.setLineOpacityTransition(TransitionOptions(fade, 0)) }

    private fun lineLayer(id: String): LineLayer? = style.getLayerAs(id)

    private fun source(id: String): GeoJsonSource? = style.getSourceAs(id)

    companion object {
        /** How long the lines take to come, go and step back. */
        const val FADE_MS = Motion.SMALL_MS.toLong()

        private const val SOURCE = "tl-found"
        private const val SOURCE_LAYER = "routes"
        private const val BASE = "tl-found-line"
        private const val BASE_CASING = "$BASE-casing"
        private const val FRONT = "tl-found-front"
        private const val FRONT_CASING = "$FRONT-casing"
        private const val CHOSEN = "tl-found-chosen"
        private const val CHOSEN_CASING = "$CHOSEN-casing"
        private const val DOTS = "tl-found-dots"
        private const val WALKERS = "tl-found-walkers"
        private const val WALKERS_CASING = "$WALKERS-casing"
        private const val WALKERS_FRONT = "tl-found-walkers-front"
        private val TILE_PATHS = listOf(BASE_CASING, BASE, FRONT_CASING, FRONT)
        private val PATHS = TILE_PATHS + listOf(WALKERS_CASING, WALKERS, "$WALKERS_FRONT-casing", WALKERS_FRONT)

        private const val ROUTE = "route"
        private const val PART = "part"

        private const val WHITE = android.graphics.Color.WHITE
        private const val DIM = 0.5f

        /** Over the photograph the casing shines, so the others step further back there. */
        private const val AERIAL_DIM = 0.34f
        private const val OTHER_PARTS = 0.4f
        private const val DOT_RADIUS = 5f
        private const val DOT_CASING = 2f

        private const val NOTHING = """{"type":"FeatureCollection","features":[]}"""

        // Far out hundreds of paths meet round a town: hairlines there with no casing, so that the map still reads under them.
        private val THIN_CASING = widths(10 to 0f, 11 to 2.8f, 13 to 5f, 16 to 6.6f)
        private val THIN = widths(7 to 0.6f, 9 to 0.8f, 10 to 1.1f, 11 to 1.6f, 13 to 2.4f, 16 to 3.4f)

        // Over the photograph a thin line is lost among the trees: there the far zooms keep their casing.
        private val AERIAL_CASING = widths(7 to 2f, 9 to 2.6f, 10 to 2.9f, 11 to 3f, 13 to 5f, 16 to 6.6f)
        private val AERIAL = widths(7 to 0.8f, 9 to 1.2f, 10 to 1.4f, 11 to 1.7f, 13 to 2.4f, 16 to 3.4f)
        private val WIDE_CASING = widths(7 to 5f, 10 to 6f, 13 to 7.4f, 16 to 9f)
        private val WIDE = widths(7 to 2.6f, 10 to 3.2f, 13 to 4f, 16 to 5f)

        private fun widths(vararg stops: Pair<Int, Float>): Expression =
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                *stops.map { (zoom, width) -> Expression.stop(zoom, width) }.toTypedArray(),
            )

        private fun around(
            at: PointF,
            reach: Double,
        ) = RectF(at.x, at.y, at.x, at.y).apply { inset(-reach.toFloat(), -reach.toFloat()) }

        private fun place(at: LonLatPoint) = JSONArray().put(at.lon).put(at.lat)

        private fun along(line: List<LonLatPoint>) = JSONArray().apply { line.forEach { put(place(it)) } }

        private fun linesOf(lines: List<Pair<Int?, List<LonLatPoint>>>): String =
            collection(
                lines.filter { it.second.size >= 2 }.map { (part, line) ->
                    feature("LineString", along(line), JSONObject().apply { part?.let { put(PART, it) } })
                },
            )

        /** With what a tile says of a path, for a press on one ([hit]). */
        private fun walkersOf(paths: List<WalkerPath>): String =
            collection(
                paths.filter { it.line.size >= 2 }.map {
                    val said = JSONObject().put(ROUTE, it.id).putOpt("name", it.name).put("activity", it.activity.code)
                    feature("LineString", along(it.line), said)
                },
            )

        private fun dotsOf(dots: List<RouteDot>): String =
            collection(dots.map { feature("Point", place(it.at), JSONObject().put(ROUTE, it.id)) })

        private fun feature(
            type: String,
            coordinates: JSONArray,
            properties: JSONObject,
        ) = JSONObject()
            .put("type", "Feature")
            .put("properties", properties)
            .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))

        private fun collection(features: List<JSONObject>): String =
            JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString()
    }
}
