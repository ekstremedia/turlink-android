package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import no.turlink.app.follow.FollowState
import no.turlink.app.routes.CourseMark
import no.turlink.app.trips.DrawnRoute
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** A line somebody walks, as the map shows it: a named dot at each of [marks], and arrows along [arrows]. */
data class CourseShown(
    /** The line, which the words keep clear of. */
    val way: List<LonLatPoint>,
    val marks: List<Pair<LonLatPoint, String>>,
    /** Where the arrows are, in the direction they point: along an outing that is looked at, and from a person to their goal. */
    val arrows: List<List<LonLatPoint>> = emptyList(),
) {
    companion object {
        /** An end's own mark stands aside for the goal's within this of it. */
        private const val SAME_PLACE_M = 30.0

        /** The route that is followed (R27): the names of its ends, [goalWords] at the goal, and arrows towards that alone. */
        fun ofFollowed(
            state: FollowState,
            words: Map<CourseMark.Kind, String>,
            goalWords: String,
        ): CourseShown? {
            val goal = state.toGoal?.let { LonLatPoint(it.lon, it.lat) }
            val ends = state.marks.filter { goal == null || DrawnRoute.metresApart(it.at, goal) > SAME_PLACE_M }
            val marks = ends.map { it.at to words.getValue(it.kind) } + listOfNotNull(goal?.let { it to goalWords })
            if (marks.isEmpty()) return null
            return CourseShown(state.segments.singleOrNull() ?: state.segments.flatten(), marks, state.towards)
        }

        /**
         * Whether the words of a mark at [at] stand over its dot, which is where the line is not: against where the line goes from there, for
         * each end of it that is there. A leg is where the line has come a tenth as far off as it ever does.
         */
        fun wordsAbove(
            at: LonLatPoint,
            way: List<LonLatPoint>,
        ): Boolean {
            val narrow = cos(Math.toRadians(at.lat))
            val points = way.map { (it.lon - at.lon) * narrow to it.lat - at.lat }
            val near = points.fold(0.0) { most, (east, north) -> max(most, hypot(east, north)) } / 10
            var up = 0.0
            listOf(points, points.asReversed()).forEach { line ->
                val first = line.firstOrNull() ?: return@forEach
                if (hypot(first.first, first.second) >= near) return@forEach
                val leg = line.firstOrNull { (east, north) -> hypot(east, north) >= near } ?: return@forEach
                up -= leg.second / hypot(leg.first, leg.second)
            }
            return up >= 0
        }
    }
}

/**
 * What the map says of a line somebody walks (R27): named dots where it starts and where it ends or turns, and small arrows along the way.
 * One for the route that is followed, which has arrows only towards a goal, and the one that is looked at; the line itself is drawn by
 * whoever has it, under these. A port of `resources/js/map/course.ts`.
 */
internal class CourseLayers(
    private val style: Style,
    colour: Int,
    /** A style with no names on it has no letters either. */
    private val named: Boolean,
    /** The layer the arrows and the dots lie under: the first of the person's own place, which a named end must not hide. */
    under: String,
    /** How strong they are from the first picture of this style: 1 where a line was shown on the last one, so that a new style is no news. */
    private var level: Float,
) {
    private var shown: CourseShown? = null

    init {
        style.addImage(ARROW, arrow(colour))
        style.addSource(GeoJsonSource(WAY, EMPTY))
        style.addSource(GeoJsonSource(MARKS, EMPTY))
        // The names have a source of their own: a tile waits for its letters, and the dots are not to wait with them.
        if (named) style.addSource(GeoJsonSource(WORDS, EMPTY))
        style.addLayerBelow(
            SymbolLayer(WAY, WAY).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(SPACING),
                PropertyFactory.iconImage(ARROW),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconOpacity(level),
            ),
            under,
        )
        style.addLayerBelow(
            CircleLayer(MARKS, MARKS).withProperties(
                PropertyFactory.circleColor(android.graphics.Color.WHITE),
                PropertyFactory.circleRadius(DOT),
                PropertyFactory.circleStrokeColor(colour),
                PropertyFactory.circleStrokeWidth(RING),
                PropertyFactory.circleOpacity(level),
                PropertyFactory.circleStrokeOpacity(level),
            ),
            under,
        )
        if (named) {
            val above = Expression.eq(Expression.get(ABOVE), Expression.literal(true))
            val over = Expression.literal(arrayOf<Any>(0f, -OFF))
            val below = Expression.literal(arrayOf<Any>(0f, OFF))
            style.addLayer(
                SymbolLayer(WORDS, WORDS).withProperties(
                    PropertyFactory.textField(Expression.get(TEXT)),
                    PropertyFactory.textFont(arrayOf(FONT)),
                    PropertyFactory.textSize(TEXT_SIZE),
                    PropertyFactory.textAnchor(
                        Expression.switchCase(above, Expression.literal("bottom"), Expression.literal("top")),
                    ),
                    PropertyFactory.textOffset(Expression.switchCase(above, over, below)),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                    PropertyFactory.textColor(INK),
                    PropertyFactory.textHaloColor(android.graphics.Color.WHITE),
                    PropertyFactory.textHaloWidth(HALO),
                    PropertyFactory.textOpacity(level),
                ),
            )
        }
        // MapLibre's own fade can stop half-way where it begins with a new style, and the dots then stay pale. The app sets each step ([fade]).
        val still = TransitionOptions(0, 0)
        style.getLayerAs<SymbolLayer>(WAY)?.setIconOpacityTransition(still)
        style.getLayerAs<CircleLayer>(MARKS)?.setCircleOpacityTransition(still)
        style.getLayerAs<CircleLayer>(MARKS)?.setCircleStrokeOpacityTransition(still)
        style.getLayerAs<SymbolLayer>(WORDS)?.setTextOpacityTransition(still)
    }

    /** Has [course] on the map, as strong as [fade] says; with null what is there stays while it fades, and [rest] then takes it off. */
    fun show(course: CourseShown?) {
        if (gone) return
        // Each by itself: the arrows go with the person, every few metres, and the rest stands.
        if (course != null) {
            if (course.arrows != shown?.arrows) source(WAY)?.setGeoJson(arrowsOf(course.arrows))
            if (course.marks != shown?.marks || course.way != shown?.way) {
                val marks = marksOf(course)
                source(MARKS)?.setGeoJson(marks)
                source(WORDS)?.setGeoJson(marks)
            }
        }
        shown = course
    }

    /** One step of their coming or going: from 0, not there, to 1. */
    fun fade(value: Float) {
        if (gone || value == level) return
        level = value
        style.getLayer(WAY)?.setProperties(PropertyFactory.iconOpacity(value))
        style.getLayer(MARKS)?.setProperties(PropertyFactory.circleOpacity(value), PropertyFactory.circleStrokeOpacity(value))
        style.getLayer(WORDS)?.setProperties(PropertyFactory.textOpacity(value))
    }

    /** What has faded is taken off. */
    fun rest() {
        if (gone || shown != null) return
        listOf(WAY, MARKS, WORDS).forEach { source(it)?.setGeoJson(EMPTY) }
    }

    /** Another style has been asked for: MapLibre throws at whoever touches this one after that. */
    private val gone get() = !style.isFullyLoaded

    private fun source(id: String): GeoJsonSource? = style.getSourceAs(id)

    companion object {
        private const val WAY = "tl-course-way"
        private const val MARKS = "tl-course-marks"
        private const val WORDS = "tl-course-words"
        private const val ARROW = "tl-course-arrow"
        private const val TEXT = "text"
        private const val ABOVE = "above"
        private const val FONT = "Noto Sans Bold"
        private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
        private const val SPACING = 110f
        private const val DOT = 5f
        private const val RING = 3f
        private const val TEXT_SIZE = 13f
        private const val HALO = 1.8f

        /** From the dot's middle to the words, in their own size. */
        private const val OFF = 0.9f
        private val INK = android.graphics.Color.rgb(0x12, 0x2B, 0x23)

        /** The arrow's square, and its head's corners, pointing east as a symbol along a line does: solid, so that it stands on the line. */
        private const val SIZE = 40
        private const val EDGE = 8f
        private val HEAD = listOf(31f to 20f, 11f to 8f, 15f to 20f, 11f to 32f)

        /** In the line's colour with a white edge, so that it reads on the line and beside it. */
        private fun arrow(colour: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            val path =
                Path().apply {
                    HEAD.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
                    close()
                }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
            val canvas = Canvas(bitmap)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = EDGE
            paint.color = android.graphics.Color.WHITE
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            paint.color = colour
            canvas.drawPath(path, paint)
            return bitmap
        }

        private fun place(at: LonLatPoint) = JSONArray().put(at.lon).put(at.lat)

        private fun arrowsOf(lines: List<List<LonLatPoint>>): String =
            collection(
                lines.filter { it.size > 1 }.map { line ->
                    feature("LineString", JSONArray().apply { line.forEach { put(place(it)) } }, JSONObject())
                },
            )

        private fun marksOf(course: CourseShown): String =
            collection(
                course.marks.map { (at, text) ->
                    feature("Point", place(at), JSONObject().put(TEXT, text).put(ABOVE, CourseShown.wordsAbove(at, course.way)))
                },
            )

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
