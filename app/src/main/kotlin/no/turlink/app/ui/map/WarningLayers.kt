package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import no.turlink.app.recording.LatLon
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.WarningColors
import no.turlink.app.warnings.Source
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.ceil

/*
 * The warned areas on the MapLibre map (map-screen R52): a port of the layers of `resources/js/map/warnings-layer.ts`. Each
 * area has an edge in its level's colour, a light fill that fades as the map comes closer, and a sign with the level, so that
 * colour is never the only one. The kind is told apart by the edge and the sign: an avalanche region has a solid edge and a
 * round sign, a flood area dashes and a flood's word, a landslide area dots and a landslide's word.
 *
 * The areas lie under the contours, roads and paths, and the signs under the first names, on either base map. The web stretches
 * one image round the map's letters; here each sign is drawn as a picture of its own, which needs no letters from the style.
 */

/** The areas go under the first of these that the style has; the last is the app's own first layer. */
internal val UNDER_AREAS = listOf("contour-minor", "road-service-casing", "steps", "tl-zones-fill")

/** The signs go under the first of the base map's names, so that a sign never takes the room of one. */
private val UNDER_SIGNS = listOf("water-name", "tl-zones-fill")

internal fun warningSourceId(source: Source) = "tl-warnings-${source.wire}"

internal fun warningFillId(source: Source) = "${warningSourceId(source)}-fill"

internal fun warningEdgeId(source: Source) = "${warningSourceId(source)}-edge"

internal fun warningSignId(source: Source) = "${warningSourceId(source)}-sign"

/** The sources that lie over [source], which is added under them whenever it comes. */
private fun over(source: Source) = DRAWN_SOURCES.drop(DRAWN_SOURCES.indexOf(source) + 1)

/**
 * The layer the areas of [source] are added under, of those the style [has]; null: on top. A kind that is there already is
 * under the contours, whenever those came, so going under it keeps both that and the order of the kinds.
 */
internal fun areasUnder(
    source: Source,
    has: (String) -> Boolean,
): String? = over(source).map(::warningFillId).firstOrNull(has) ?: UNDER_AREAS.firstOrNull(has)

/** The layer the signs of [source] are added under, of those the style [has]; null: on top. */
internal fun signsUnder(
    source: Source,
    has: (String) -> Boolean,
): String? = over(source).map(::warningSignId).firstOrNull(has) ?: UNDER_SIGNS.firstOrNull(has)

/** How the edges differ, in widths of the line. The two hazards are often warned over the same area. */
private fun dashes(source: Source): Array<Float>? =
    when (source) {
        Source.FLOOD -> arrayOf(3f, 1.5f)
        Source.LANDSLIDE -> arrayOf(0.1f, 2f)
        else -> null
    }

/** A flood's sign over the middle and a landslide's under it, both clear of an avalanche region's sign. In dp. */
private fun offset(source: Source): Array<Float> =
    when (source) {
        Source.FLOOD -> arrayOf(0f, -SIGN_OFFSET)
        Source.LANDSLIDE -> arrayOf(0f, SIGN_OFFSET)
        else -> arrayOf(0f, 0f)
    }

private const val SIGN_OFFSET = 29f
private const val SIGN_HEIGHT = 22f
private const val SIGN_RING = 1.5f
private const val SIGN_PAD = 7f
private const val LEVEL_TEXT = 13f
private const val WORD_TEXT = 12f

/**
 * A sign: a disc for an avalanche region and a pill as wide as its words for a flood or a landslide, in the level's colour
 * with a white ring. [density] is the screen's: the style reads the picture by it.
 */
internal fun signBitmap(
    source: Source,
    level: Int,
    word: String,
    density: Float,
): Bitmap {
    val text = signText(source, level, word)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = (if (source == Source.AVALANCHE) LEVEL_TEXT else WORD_TEXT) * density
        }
    val height = SIGN_HEIGHT * density
    val width = if (source == Source.AVALANCHE) height else maxOf(height, paint.measureText(text) + 2 * SIGN_PAD * density)
    val ring = SIGN_RING * density
    val bitmap = Bitmap.createBitmap(ceil(width + 2 * ring).toInt(), ceil(height + 2 * ring).toInt(), Bitmap.Config.ARGB_8888)
    bitmap.density = (density * DPI).toInt()
    val canvas = Canvas(bitmap)
    val middle = bitmap.width / 2f
    val centre = bitmap.height / 2f
    val box = RectF(middle - width / 2 - ring, centre - height / 2 - ring, middle + width / 2 + ring, centre + height / 2 + ring)
    paint.color = android.graphics.Color.WHITE
    canvas.drawRoundRect(box, box.height() / 2, box.height() / 2, paint)
    box.inset(ring, ring)
    paint.color = WarningColors.of(level).toArgb()
    canvas.drawRoundRect(box, box.height() / 2, box.height() / 2, paint)
    paint.color = WarningColors.on(level).toArgb()
    canvas.drawText(text, middle, centre - (paint.ascent() + paint.descent()) / 2, paint)
    return bitmap
}

private const val DPI = 160

/** What the map canvas is told of the warnings. */
internal class WarningsOnCanvas(
    /** What to draw; null while every switch is off. */
    val picture: WarningPicture?,
    /** The words of a flood's and a landslide's signs. */
    val words: Map<Source, String>,
    /** A press that nothing lying over the areas took, at this place, and whether it closed a panel. */
    val onPress: (at: LatLon, closed: Boolean) -> Unit,
)

/** The layers that lie over the warned areas, besides the markers, tracks and paths that open something of their own. */
private val OVER_AREAS =
    arrayOf(
        "tl-review-line",
        "tl-follow-line",
        "tl-walk-line",
        "tl-start-dot",
        "tl-here-dot",
        "tl-review-dot",
        "tl-course-way",
        "tl-course-marks",
        "tl-friends-line",
    )

/** How near a finger is to one of them when it is meant. */
private const val OVER_REACH_DP = 10f

/** Whether a line or dot lies under the finger at [at], a place on the screen: the press is then not the area's. */
internal fun coveredAt(
    map: MapLibreMap,
    at: PointF,
    density: Float,
): Boolean {
    val reach = OVER_REACH_DP * density
    return map.queryRenderedFeatures(RectF(at.x - reach, at.y - reach, at.x + reach, at.y + reach), *OVER_AREAS).isNotEmpty()
}

/**
 * The warnings of one style. A source's layers are made when it first has something to draw, fade in and out, and are taken
 * off again by [rest] once they have faded. A new style has a new one.
 */
internal class WarningLayers(
    private val style: Style,
    private val density: Float,
    /** The words of a flood's and a landslide's signs. */
    private val words: Map<Source, String>,
) {
    /** What each source on the style has been given. */
    private val given = HashMap<Source, String>()
    private val images = HashSet<String>()

    /** The sources that are on their way out. */
    private val fading = HashSet<Source>()

    private var fade = FADE_MS

    /** Another style has been asked for: MapLibre throws at whoever touches this one after that. */
    private val gone get() = !style.isFullyLoaded

    /** Draws [picture], and lets what it no longer has fade over [ms]; [rest] is to be called that much later. */
    fun show(
        picture: WarningPicture?,
        ms: Long,
    ) {
        if (gone) return
        if (ms != fade) {
            fade = ms
            given.keys.forEach(::ease)
        }
        for (source in DRAWN_SOURCES) {
            val data = picture?.data?.get(source)
            if (data == null) {
                if (source in given && fading.add(source)) opacity(source, 0f)
                continue
            }
            picture.areas[source].orEmpty().forEach { sign(source, it.level) }
            val was = given[source]
            if (was == null) {
                add(source, data)
            } else if (was !== data) {
                style.getSourceAs<GeoJsonSource>(warningSourceId(source))?.setGeoJson(data)
            }
            given[source] = data
            if (was == null || fading.remove(source)) opacity(source, 1f)
        }
    }

    /** What has faded is taken off. */
    fun rest() {
        if (gone) return
        for (source in fading) {
            style.removeLayer(warningSignId(source))
            style.removeLayer(warningEdgeId(source))
            style.removeLayer(warningFillId(source))
            style.removeSource(warningSourceId(source))
            given -= source
        }
        fading.clear()
    }

    private fun sign(
        source: Source,
        level: Int,
    ) {
        val name = signImage(source, level)
        if (!images.add(name)) return
        style.addImage(name, signBitmap(source, level, words[source].orEmpty(), density))
    }

    private fun add(
        source: Source,
        data: String,
    ) {
        val id = warningSourceId(source)
        style.addSource(GeoJsonSource(id, data))
        val colour = Expression.toColor(Expression.get("colour"))
        val fill =
            FillLayer(warningFillId(source), id).withProperties(
                PropertyFactory.fillColor(colour),
                PropertyFactory.fillOpacity(0f),
            )
        val edge =
            LineLayer(warningEdgeId(source), id).withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineWidth(
                    Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(6, 1.2f), Expression.stop(12, 3f)),
                ),
                PropertyFactory.lineOpacity(0f),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        dashes(source)?.let {
            edge.setProperties(
                PropertyFactory.lineDasharray(it),
                PropertyFactory.lineCap(if (source == Source.LANDSLIDE) Property.LINE_CAP_ROUND else Property.LINE_CAP_BUTT),
            )
        }
        val sign =
            SymbolLayer(warningSignId(source), id).withProperties(
                PropertyFactory.iconImage(Expression.get("sign")),
                PropertyFactory.iconOffset(offset(source)),
                // Signs that would lie on one another are not drawn: an area that crosses tiles is signed once in each.
                PropertyFactory.iconPadding(0f),
                PropertyFactory.symbolSortKey(Expression.product(Expression.literal(-1), Expression.get("level"))),
                PropertyFactory.iconOpacity(0f),
            )
        val areas = areasUnder(source) { style.getLayer(it) != null }
        val signs = signsUnder(source) { style.getLayer(it) != null }
        listOf(fill, edge).forEach { if (areas == null) style.addLayer(it) else style.addLayerBelow(it, areas) }
        if (signs == null) style.addLayer(sign) else style.addLayerBelow(sign, signs)
        ease(source)
    }

    /** What changes in the layers of [source] takes [fade] from now on. */
    private fun ease(source: Source) {
        val ease = TransitionOptions(fade, 0)
        style.getLayerAs<FillLayer>(warningFillId(source))?.setFillOpacityTransition(ease)
        style.getLayerAs<LineLayer>(warningEdgeId(source))?.setLineOpacityTransition(ease)
        style.getLayerAs<SymbolLayer>(warningSignId(source))?.setIconOpacityTransition(ease)
    }

    private fun opacity(
        source: Source,
        value: Float,
    ) {
        // Far out the fill says where; close in it would hide the ground, and the edge and the sign stay. The two hazards
        // lie on one another, and fill more lightly.
        val weight = if (source == Source.AVALANCHE) value else HAZARD_FILL * value
        style.getLayer(warningFillId(source))?.setProperties(
            PropertyFactory.fillOpacity(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(6, 0.3f * weight),
                    Expression.stop(9, 0.2f * weight),
                    Expression.stop(12, 0.04f * weight),
                ),
            ),
        )
        style.getLayer(warningEdgeId(source))?.setProperties(PropertyFactory.lineOpacity(EDGE * value))
        style.getLayer(warningSignId(source))?.setProperties(PropertyFactory.iconOpacity(value))
    }

    companion object {
        /** How long the areas take to come and go. */
        const val FADE_MS = Motion.PANE_MS.toLong()

        private const val HAZARD_FILL = 0.7f
        private const val EDGE = 0.9f
    }
}
