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
import no.turlink.app.routes.tileHit
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.Motion
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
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
    private var matches: Set<String>? = null
    private var front: Pair<Set<String>, Int?>? = null
    private var chosen: List<Pair<Int?, List<LonLatPoint>>> = emptyList()
    private var ends: List<LonLatPoint> = emptyList()
    private var part: Int? = null
    private var dots: List<RouteDot> = emptyList()
    private var walkers: List<WalkerPath> = emptyList()
    private var seen: Boolean? = null
    private var fade = FADE_MS
    private var heating = false
    private val ink get() = if (heating) HEAT_ROUTE else colour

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
        val endpoints =
            CircleLayer(ENDS, CHOSEN).withFilter(Expression.raw("""["==",["geometry-type"],"Point"]""")).withProperties(
                PropertyFactory.circleColor(WHITE),
                PropertyFactory.circleRadius(4f),
                PropertyFactory.circleStrokeColor(colour),
                PropertyFactory.circleStrokeWidth(3.2f),
                PropertyFactory.circleOpacity(0f),
                PropertyFactory.circleStrokeOpacity(0f),
            )
        dot.ease(TransitionOptions(fade, 0))
        endpoints.ease(TransitionOptions(fade, 0))
        (lines + dot + endpoints).forEach { layer: Layer ->
            if (names == null) {
                style.addLayer(layer)
            } else {
                style.addLayerBelow(layer, names)
            }
        }
    }

    /** Draws [paths], or with null nothing. What changes eases in and out over [ms]; [rest] is to be called that much later. */
    fun show(
        paths: RoutePaths?,
        ms: Long,
        heat: Boolean,
    ) {
        if (gone) return
        fadeOver(ms)
        if (heating != heat) changeHeat(heat)
        if (paths != null) useTiles(paths.tiles)
        val near = paths?.near == true
        val open = paths?.open == true
        val back = DIM
        val lifted = paths?.selectedId?.takeIf { paths.chosen.isEmpty() }
        val ids =
            if (lifted != null) {
                setOf(lifted)
            } else {
                paths
                    ?.front
                    .orEmpty()
                    .takeUnless { paths?.filtering == true || open }
                    .orEmpty()
            }
        if (near && seen != true) visible(true)
        if (paths != null) {
            filter(paths.activities, paths.front.takeIf { paths.filtering }, ids, paths.part)
            draw(paths)
        }
        val dim = open || paths?.dimmed == true || ids.isNotEmpty()
        val namedStrength = if (heat) HEAT_NAMED else NAMED_STRENGTH
        val plainStrength = if (heat) HEAT_PLAIN else PLAIN_STRENGTH
        val base = if (!near) 0f else namedStrength * if (dim) back else 1f
        val plain = if (!near) 0f else plainStrength * if (dim) PLAIN_DIM else 1f
        val raised = if (near && ids.isNotEmpty()) 1f else 0f
        opacity(BASE, base)
        opacity(PLAIN, plain)
        opacity(FRONT, raised)
        val walked = paths?.walkers.orEmpty().isNotEmpty()
        opacity(WALKERS, if (walked) base else 0f)
        opacity(WALKERS_FRONT, if (walked) raised else 0f)
        val hasLine = paths?.chosen.orEmpty().isNotEmpty()
        chosenOpacity(if (hasLine) 1f else 0f, paths?.part)
        style.getLayer(DOTS)?.setProperties(
            PropertyFactory.circleOpacity(dotStrength(paths, back)),
            PropertyFactory.circleStrokeOpacity(dotStrength(paths, back)),
        )
        wanted = near
        kept = hasLine to paths?.dots.orEmpty().isNotEmpty()
        keptWalkers = walked
    }

    /** R30. Leave the foreground stroke and hit layers intact. Only the ground and route overview change. */
    private fun changeHeat(heat: Boolean) {
        heating = heat
        val ease = TransitionOptions(fade, 0)
        if (!satellite) {
            val veil =
                style.getLayerAs<BackgroundLayer>(VEIL)
                    ?: BackgroundLayer(VEIL)
                        .withProperties(
                            PropertyFactory.backgroundColor(HEAT_VEIL),
                            PropertyFactory.backgroundOpacity(0f),
                        ).also { style.addLayerBelow(it, if (tiles == null) WALKERS_CASING else PLAIN_CASING) }
            veil.setBackgroundOpacityTransition(ease)
            veil.setProperties(PropertyFactory.backgroundOpacity(if (heat) VEIL_OPACITY else 0f))
        }
        listOf(BASE, WALKERS, PLAIN).forEach { id ->
            lineLayer(id)?.apply {
                setLineColorTransition(ease)
                setProperties(PropertyFactory.lineColor(ink))
            }
            if (id != PLAIN) {
                listOf(id, "$id-casing").forEach { name ->
                    lineLayer(name)?.apply {
                        setLineWidthTransition(ease)
                        setProperties(PropertyFactory.lineWidth(namedWidth(edge = name != id)))
                    }
                }
            }
        }
    }

    private fun fadeOver(ms: Long) {
        if (ms == fade) return
        fade = ms
        val ease = TransitionOptions(ms, 0)
        (PATHS + CHOSEN_CASING + CHOSEN).forEach { lineLayer(it)?.setLineOpacityTransition(ease) }
        style.getLayerAs<CircleLayer>(DOTS)?.ease(ease)
        style.getLayerAs<CircleLayer>(ENDS)?.ease(ease)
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
            ends = emptyList()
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
        selected: PathHit? = null,
    ): List<PathHit> {
        val layers =
            buildList {
                if (wanted && tiles != null) {
                    add(BASE)
                    if (map.cameraPosition.zoom >= PLAIN_FROM) add(PLAIN)
                }
                if (wanted && keptWalkers) add(WALKERS)
                if (kept.second) add(DOTS)
                // When the list closes a selected walker's own drawn line can still open its details.
                if (kept.first && selected != null) add(CHOSEN)
            }
        if (layers.isEmpty()) return emptyList()
        val found = map.queryRenderedFeatures(around(at, PathHits.DOT_REACH_DP * density), *layers.toTypedArray())
        return PathHits.meant(found.mapNotNull { hit(map, at, density, it, selected) })
    }

    private fun hit(
        map: MapLibreMap,
        at: PointF,
        density: Float,
        feature: Feature,
        selected: PathHit?,
    ): PathHit? {
        fun text(key: String) = if (feature.hasNonNullValueForProperty(key)) feature.getProperty(key).asString else null
        val id = text(ROUTE) ?: selected?.id ?: return null

        fun away(line: List<Point>): Double {
            val places = line.map { map.projection.toScreenLocation(LatLng(it.latitude(), it.longitude())) }
            return PathHits.distance(at.x.toDouble(), at.y.toDouble(), places.map { it.x.toDouble() to it.y.toDouble() }) / density
        }
        return when (val shape = feature.geometry()) {
            is Point -> PathHit(id, away(listOf(shape)), dot = true)
            is LineString -> {
                val dp = away(shape.coordinates())
                if (text(ROUTE) == null) selected?.copy(dp = dp) else tileHit(id, dp, ::text)
            }
            is MultiLineString -> tileHit(id, shape.coordinates().minOfOrNull(::away) ?: return null, ::text)
            else -> null
        }
    }

    /** Another publication has another address: its layers are made anew. */
    private fun useTiles(next: RouteTiles?) {
        if (next == tiles) return
        if (tiles != null) {
            TILE_PATHS.forEach { style.removeLayer(it) }
            style.removeSource(SOURCE)
        }
        tiles = next
        activities = null
        front = null
        seen = null
        if (next == null) return
        val set =
            TileSet("2.2.0", next.url).apply {
                setMinZoom(next.minZoom.toFloat())
                setMaxZoom(next.maxZoom.toFloat())
            }
        style.addSource(VectorSource(SOURCE, set))
        val plain =
            listOf(
                line(PLAIN_CASING, SOURCE, WHITE, if (satellite) AERIAL_PLAIN_CASING else Expression.literal(0f)),
                line(PLAIN, SOURCE, ink, if (satellite) AERIAL_PLAIN else THIN_PLAIN),
            ).onEach { it.minZoom = PLAIN_FROM }
        (plain + paths(SOURCE, BASE, FRONT)).forEach {
            it.setSourceLayer(SOURCE_LAYER)
            style.addLayerBelow(it, if (it.id == FRONT || it.id == FRONT_CASING) FIRST_SELECTION else WALKERS_CASING)
        }
    }

    /** Keep the name filter separate from the lifted line. Paging need not re-filter all the base strokes. */
    private fun filter(
        activities: List<RouteActivity>,
        matches: Set<String>?,
        ids: Set<String>,
        part: Int?,
    ) {
        if (tiles != null && (activities != this.activities || matches != this.matches)) {
            val active = among("activity", activities.map { it.code })
            val visible = if (matches == null) active else Expression.all(active, among(ROUTE, matches))
            val named = Expression.any(Expression.has("name"), Expression.has("number"))
            listOf(BASE_CASING, BASE).forEach { lineLayer(it)?.setFilter(Expression.all(visible, named)) }
            listOf(PLAIN_CASING, PLAIN).forEach { lineLayer(it)?.setFilter(Expression.all(visible, Expression.not(named))) }
            this.activities = activities
            this.matches = matches
        }
        val focus = ids to part
        if (ids.isNotEmpty() && focus != front) {
            val routes = among(ROUTE, ids)
            val featured =
                if (part == null) {
                    routes
                } else {
                    Expression.all(routes, Expression.eq(Expression.get(PART), Expression.literal(part)))
                }
            listOf(FRONT_CASING, FRONT, "$WALKERS_FRONT-casing", WALKERS_FRONT).forEach { lineLayer(it)?.setFilter(featured) }
            front = focus
        }
    }

    private fun among(
        property: String,
        values: Collection<String>,
    ): Expression =
        if (values.isEmpty()) {
            Expression.literal(false)
        } else {
            Expression.`in`(Expression.get(property), Expression.literal(values.toTypedArray<Any>()))
        }

    private fun draw(paths: RoutePaths) {
        if (paths.chosen.isNotEmpty() && (paths.chosen != chosen || paths.ends != ends)) {
            chosen = paths.chosen
            ends = paths.ends
            source(CHOSEN)?.setGeoJson(linesOf(chosen, ends))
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
        style.getLayer(ENDS)?.setProperties(PropertyFactory.circleOpacity(value), PropertyFactory.circleStrokeOpacity(value))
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
        line("$base-casing", source, WHITE, namedWidth(edge = true)),
        line(base, source, ink, namedWidth(edge = false)),
        line("$front-casing", source, WHITE, WIDE_CASING),
        line(front, source, colour, WIDE),
    )

    private fun namedWidth(edge: Boolean): Expression {
        val stops =
            when {
                satellite && edge -> AERIAL_CASING
                satellite -> AERIAL
                edge -> THIN_CASING
                else -> THIN
            }
        return widths(*stops, factor = if (heating) 0.78f else 1f)
    }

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

        private const val VEIL = "tl-heat-veil"
        private const val SOURCE = "tl-found"
        private const val SOURCE_LAYER = "routes"
        private const val BASE = "tl-found-line"
        private const val BASE_CASING = "$BASE-casing"
        private const val PLAIN = "tl-found-plain"
        private const val PLAIN_CASING = "$PLAIN-casing"
        private const val FRONT = "tl-found-front"
        private const val FRONT_CASING = "$FRONT-casing"
        private const val CHOSEN = "tl-found-chosen"
        private const val CHOSEN_CASING = "$CHOSEN-casing"
        private const val ENDS = "tl-found-ends"
        private const val DOTS = "tl-found-dots"
        private const val WALKERS = "tl-found-walkers"
        private const val WALKERS_CASING = "$WALKERS-casing"
        private const val WALKERS_FRONT = "tl-found-walkers-front"

        /** The first lifted line. Own tracks and heat go between it and the grey route overview. */
        const val FIRST_SELECTION = "$WALKERS_FRONT-casing"
        private val TILE_PATHS = listOf(BASE_CASING, BASE, PLAIN_CASING, PLAIN, FRONT_CASING, FRONT)
        private val PATHS = TILE_PATHS + listOf(WALKERS_CASING, WALKERS, "$WALKERS_FRONT-casing", WALKERS_FRONT)

        private const val ROUTE = "route"
        private const val PART = "part"

        private const val WHITE = android.graphics.Color.WHITE
        private const val DIM = 0.5f

        private const val PLAIN_FROM = 10f
        private const val PLAIN_DIM = 0.3f
        private const val NAMED_STRENGTH = 0.9f
        private const val PLAIN_STRENGTH = 0.78f
        private const val OTHER_PARTS = 0.4f
        private const val DOT_RADIUS = 5f
        private const val DOT_CASING = 2f

        private const val NOTHING = """{"type":"FeatureCollection","features":[]}"""

        // Far out hundreds of paths meet round a town: hairlines there with no casing, so that the map still reads under them.
        private val THIN_CASING = arrayOf(10 to 0f, 11 to 2.8f, 13 to 5f, 16 to 6.6f)
        private val THIN = arrayOf(7 to 0.6f, 9 to 0.8f, 10 to 1.1f, 11 to 1.6f, 13 to 2.4f, 16 to 3.4f)

        // Over the photograph a thin line is lost among the trees: there the far zooms keep their casing.
        private val AERIAL_CASING = arrayOf(7 to 2f, 9 to 2.6f, 10 to 2.9f, 11 to 3f, 13 to 5f, 16 to 6.6f)
        private val AERIAL = arrayOf(7 to 0.8f, 9 to 1.2f, 10 to 1.4f, 11 to 1.7f, 13 to 2.4f, 16 to 3.4f)
        private val THIN_PLAIN = widths(10 to 0.6f, 11 to 1f, 13 to 1.6f, 16 to 2.4f)
        private val AERIAL_PLAIN_CASING = widths(10 to 2.03f, 11 to 2.1f, 13 to 3.5f, 16 to 4.62f)
        private val AERIAL_PLAIN = widths(10 to 0.98f, 11 to 1.19f, 13 to 1.68f, 16 to 2.38f)
        private val WIDE_CASING = widths(7 to 6f, 10 to 8f, 13 to 10f, 16 to 12f)
        private val WIDE = widths(7 to 3.2f, 10 to 4.6f, 13 to 5.6f, 16 to 6.6f)

        private fun widths(
            vararg stops: Pair<Int, Float>,
            factor: Float = 1f,
        ): Expression =
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                *stops.map { (zoom, width) -> Expression.stop(zoom, width * factor) }.toTypedArray(),
            )

        private fun around(
            at: PointF,
            reach: Double,
        ) = RectF(at.x, at.y, at.x, at.y).apply { inset(-reach.toFloat(), -reach.toFloat()) }

        private fun place(at: LonLatPoint) = JSONArray().put(at.lon).put(at.lat)

        private fun along(line: List<LonLatPoint>) = JSONArray().apply { line.forEach { put(place(it)) } }

        private fun linesOf(
            lines: List<Pair<Int?, List<LonLatPoint>>>,
            ends: List<LonLatPoint>,
        ): String {
            val strokes =
                lines.filter { it.second.size >= 2 }.map { (part, line) ->
                    feature("LineString", along(line), JSONObject().apply { part?.let { put(PART, it) } })
                }
            return collection(strokes + ends.map { feature("Point", place(it), JSONObject()) })
        }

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

/** In the gap between public routes and the selected line, always below place names. */
internal fun Style.addTrail(layer: Layer) = addLayerBelow(layer, RouteLayers.FIRST_SELECTION)
