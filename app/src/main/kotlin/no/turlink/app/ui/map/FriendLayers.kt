package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import no.turlink.app.recording.LatLon
import no.turlink.app.social.LiveState
import no.turlink.app.ui.social.FriendCardView
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.roundToInt

/** A friend's dot: which walk, where, and whether the position is old (the ring is dashed). */
data class FriendDot(
    val source: String,
    val at: LatLon,
    val stale: Boolean,
) {
    override fun toString() = "FriendDot(redacted)"
}

/** The card of the dot that is pressed: the name, and how old the position was when it was asked for ([ageMs] at [askedMs]). */
data class FriendCard(
    val source: String,
    val at: LatLon,
    val name: String,
    val ageMs: Long,
    val askedMs: Long,
) {
    override fun toString() = "FriendCard(redacted)"
}

/** What the map draws of friends' walks (D70): the dots, the one trail, and the open card. Never saved or logged. */
data class FriendsShown(
    val dots: List<FriendDot> = emptyList(),
    /** The trail as the source takes it, or empty for none. */
    val trail: String = "",
    /** Whose [trail] it is, by its source: another's eases in, the same one's is drawn anew. */
    val trailOf: String? = null,
    /** The trail is that of the open card: drawn broader and solid. */
    val strong: Boolean = false,
    val card: FriendCard? = null,
) {
    override fun toString() = "FriendsShown(redacted)"

    companion object {
        /** As the web's `friends-overlay.ts` picks from its state: a trail only of a walk that is shown, under the consent it was read. */
        fun of(state: LiveState): FriendsShown {
            val dots =
                state.walks.mapNotNull { walk ->
                    walk.position?.let { FriendDot(walk.grant.source, it.at, walk.grant.source in state.stale) }
                }
            val trail = state.trail?.takeIf { read -> state.walks.any { it.grant == read.walk.grant } }
            val open = state.focusedWalk
            val card =
                open?.position?.let { at ->
                    FriendCard(open.grant.source, at.at, open.name, maxOf(0, open.serverMs - at.takenMs), open.askedMs)
                }
            return FriendsShown(
                dots = dots,
                trail =
                    trail
                        ?.takeIf { it.lines.isNotEmpty() }
                        ?.geoJson
                        .orEmpty(),
                trailOf = trail?.walk?.grant?.source,
                strong = trail != null && open != null && trail.walk.grant.sameWalk(open.grant),
                card = card,
            )
        }
    }
}

/** What the map needs of friends' walks: their state, and what a press on a dot, the card or the map does. */
class FriendsOnMap(
    val state: StateFlow<LiveState>,
    val onPick: (source: String) -> Unit,
    val onDismiss: () -> Unit,
)

/** Where the card's dot is, kept while the card is on its way out. */
private class Anchor {
    var at: LatLon? = null
}

/** From the dot's middle to the card above it. */
private val CARD_LIFT = 15.dp

/**
 * The open card over its dot, growing out of it and shrinking back (R43). It is placed by the map's own projection ([screenAt]) each
 * time the camera moves ([moves]), without being drawn anew. When everything has to go at once ([LiveState.cuts]) it does not
 * shrink, and once it has gone nothing of whom it showed, or where, is kept.
 */
@Composable
internal fun FriendCardPane(
    friends: FriendsOnMap,
    moves: IntState,
    screenAt: (LatLon) -> Offset?,
) {
    // Not held back by the lifecycle: a card that may no longer be shown is gone before the map is seen again.
    val state by friends.state.collectAsState()
    val card = remember(state) { FriendsShown.of(state).card }
    var spent by remember { mutableIntStateOf(0) }
    LaunchedEffect(card == null) {
        if (card == null) {
            delay(Motion.SMALL_MS.toLong())
            spent++
        }
    }
    val below = TransformOrigin(0.5f, 1f)
    // A pane made anew holds no card and no place: at once when everything goes, and after its way out otherwise.
    key(state.cuts, spent) {
        val anchor = remember { Anchor() }
        if (card != null) anchor.at = card.at
        MotionPane(
            shown = card,
            enter = Motion.growIn(below),
            exit = Motion.shrinkAway(below),
            modifier =
                Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        // Read here, so that a move of the camera only places the card again.
                        moves.intValue
                        val at = anchor.at?.let(screenAt) ?: return@layout
                        placeable.place(
                            (at.x - placeable.width / 2f).roundToInt(),
                            (at.y - CARD_LIFT.toPx() - placeable.height).roundToInt(),
                        )
                    }
                },
        ) { FriendCardView(it, onClose = friends.onDismiss) }
    }
}

/**
 * Friends' dots and the one trail, on top of the map's other layers (`docs/map-screen.md`, "As built on Android (friends' live
 * walks)"; a port of `resources/js/map/friends-overlay.ts`). The data is in the style's sources only while it may be shown, or for
 * the length of its fade: [FriendFade] says what each picture has, and [clear] empties them.
 */
internal class FriendLayers(
    private val style: Style,
    density: Float,
    line: Int,
) {
    private var shown: FriendFrame? = null

    init {
        style.addImage(SOLID, dot(density, line, dashed = false))
        style.addImage(DASHED, dot(density, line, dashed = true))
        style.addSource(GeoJsonSource(TRAIL, EMPTY, GeoJsonOptions().withLineMetrics(true)))
        style.addSource(GeoJsonSource(DOTS, EMPTY))
        for ((id, colour) in listOf(CASING to android.graphics.Color.WHITE, LINE to line)) {
            val layer =
                LineLayer(id, TRAIL).withProperties(
                    PropertyFactory.lineCap("round"),
                    PropertyFactory.lineJoin("round"),
                    PropertyFactory.lineGradient(fading(colour)),
                    PropertyFactory.lineOpacity(0f),
                )
            // Every picture of a movement is set as it is: MapLibre's own transition would run behind them.
            layer.lineOpacityTransition = TransitionOptions(0, 0)
            layer.lineWidthTransition = TransitionOptions(0, 0)
            style.addLayer(layer)
        }
        style.addLayer(
            SymbolLayer(DOTS, DOTS).withProperties(
                PropertyFactory.iconImage(Expression.get(ICON)),
                PropertyFactory.iconOpacity(Expression.get(LEVEL)),
                PropertyFactory.iconSize(Expression.get(SIZE)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    fun show(next: FriendFrame) {
        if (!style.isFullyLoaded) return
        val before = shown
        shown = next
        if (before?.dots != next.dots) style.getSourceAs<GeoJsonSource>(DOTS)?.setGeoJson(dotsOf(next.dots))
        if (before?.trail?.geoJson != next.trail?.geoJson) {
            style.getSourceAs<GeoJsonSource>(TRAIL)?.setGeoJson(next.trail?.geoJson ?: EMPTY)
        }
        val trail = next.trail ?: return
        if (before?.trail?.level == trail.level && before.trail.strength == trail.strength) return
        style.getLayer(LINE)?.setProperties(
            PropertyFactory.lineWidth(3f + 2f * trail.strength),
            PropertyFactory.lineOpacity((0.65f + 0.35f * trail.strength) * trail.level),
        )
        style.getLayer(CASING)?.setProperties(
            PropertyFactory.lineWidth(5f + 3f * trail.strength),
            PropertyFactory.lineOpacity((0.55f + 0.35f * trail.strength) * trail.level),
        )
    }

    /** Takes everything out of the sources: nothing draws here any more. */
    fun clear() = show(FriendFrame())

    /** The source of the walk whose dot is at [at] or within [reach] pixels of it, or null. */
    fun at(
        map: MapLibreMap,
        at: PointF,
        reach: Float,
    ): String? =
        map
            .queryRenderedFeatures(RectF(at.x - reach, at.y - reach, at.x + reach, at.y + reach), DOTS)
            // One on its way out cannot be pressed (R43).
            .firstNotNullOfOrNull { if (it.hasProperty(WALK) && !it.hasProperty(LEAVING)) it.getStringProperty(WALK) else null }

    /** Older fixes stay visible: the clear stop lies before the line's start. It starts over after a gap. */
    private fun fading(colour: Int): Expression =
        Expression.interpolate(
            Expression.linear(),
            Expression.lineProgress(),
            Expression.stop(-1.2f, Expression.color(colour and 0x00FFFFFF)),
            Expression.stop(0.65f, Expression.color(colour)),
            Expression.stop(1f, Expression.color(colour)),
        )

    companion object {
        /** The web's `--friend-line`, the same in both looks. */
        const val FRIEND_LINE = 0xFF007766.toInt()

        private const val DOTS = "tl-friends-dot"
        private const val TRAIL = "tl-friends-trail"
        private const val LINE = "tl-friends-line"
        private const val CASING = "tl-friends-casing"
        private const val SOLID = "tl-friend-dot"
        private const val DASHED = "tl-friend-dot-stale"
        private const val ICON = "icon"
        private const val WALK = "walk"
        private const val LEVEL = "level"
        private const val SIZE = "size"
        private const val LEAVING = "leaving"
        private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

        /** The web's dot: 20 across, with a white ring of 3 that is dashed for an old position. */
        fun dot(
            density: Float,
            colour: Int,
            dashed: Boolean,
        ): Bitmap {
            val size = 20 * density
            val ring = 3 * density
            val room = 4 * density
            val side = (size + 2 * room).toInt()
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            // The style's images are read at the screen's density, so that the dot is as big as it is drawn here.
            bitmap.density = (density * 160).toInt()
            val canvas = Canvas(bitmap)
            val middle = side / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = colour
            paint.setShadowLayer(3 * density, 0f, density, 0x66000000)
            canvas.drawCircle(middle, middle, size / 2, paint)
            paint.clearShadowLayer()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = ring
            paint.color = android.graphics.Color.WHITE
            val radius = (size - ring) / 2
            if (dashed) {
                val dash = (2 * Math.PI * radius / DASHES / 2).toFloat()
                paint.pathEffect = DashPathEffect(floatArrayOf(dash, dash), 0f)
            }
            canvas.drawCircle(middle, middle, radius, paint)
            return bitmap
        }

        private const val DASHES = 7

        /** A dot grows from half its size as it fades in (the web's), and back as it goes. */
        fun dotsOf(dots: List<FadedDot>): String =
            collection(
                dots.map { (dot, level, leaving) ->
                    val properties =
                        JSONObject()
                            .put(WALK, dot.source)
                            .put(ICON, if (dot.stale) DASHED else SOLID)
                            .put(LEVEL, level.toDouble())
                            .put(SIZE, 0.5 + 0.5 * level)
                    if (leaving) properties.put(LEAVING, true)
                    feature("Point", place(dot.at), properties)
                },
            )

        private fun place(at: LatLon) = JSONArray().put(at.lon).put(at.lat)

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
