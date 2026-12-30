package no.turlink.app.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.map.StyleLoader
import no.turlink.app.map.contours.CachedRanges
import no.turlink.app.map.contours.ContourTile
import no.turlink.app.map.contours.DemContours
import no.turlink.app.map.contours.HttpRanges
import no.turlink.app.map.contours.RangeReader
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomVectorSource
import java.io.File
import java.io.IOException

/**
 * The maker of the contour tiles, from the first time the lines are [wanted] (null before). It reads the terrain archive that the
 * Outdoor style ([outdoor]) names for its hillshade, also under Satellite, whose style names none. A style that could not be read is
 * asked for again with the tiles that wait for it, and so is the one of a new edition of the map.
 */
@Composable
internal fun rememberContours(
    wanted: Boolean,
    outdoor: suspend () -> String?,
): DemContours? {
    val context = LocalContext.current
    val load by rememberUpdatedState(outdoor)
    val made = remember { arrayOfNulls<DemContours>(1) }
    if (wanted && made[0] == null) {
        made[0] =
            DemContours({
                val url = load()?.let(::terrainOf) ?: throw IOException("no style that names the terrain")
                withContext(Dispatchers.IO) { terrainAt(context, url) }
            })
    }
    return made[0]
}

/** The terrain archive a style's hillshade reads, as an address the app can ask for itself. */
internal fun terrainOf(styleJson: String): String? {
    val terrain = JSONObject(styleJson).optJSONObject("sources")?.optJSONObject("terrain")
    return terrain?.optString("url")?.removePrefix("pmtiles://")?.ifEmpty { null }
}

/** The archive at [url], with what is read of it kept on the disk. An older archive's parts are dropped. */
private fun terrainAt(
    context: Context,
    url: String,
): RangeReader {
    val all = File(context.cacheDir, CACHE_FOLDER)
    val folder = File(all, url.substringAfterLast('/'))
    all.listFiles()?.filter { it != folder }?.forEach { it.deleteRecursively() }
    return CachedRanges(folder, CACHE_BYTES, HttpRanges(url, gone = StyleLoader::gone))
}

/**
 * The zooms the contour source has tiles for: **as deep as the map goes**. MapLibre Native 13.8.0 draws a tile past a source's
 * deepest zoom at two zooms at once while the camera passes, and cancelling one of those takes the listener of the other with it
 * (`CustomVectorTileLoader::cancelTile`): the answer is then dropped, and the ground stays as coarse as the tile above.
 */
internal val contourZooms = DemContours.FIRST_ZOOM..MapDefaults.MAX_ZOOM.toInt()

/**
 * The contour lines on this style (R35), with the web's colours and widths (`contours.ts`): a source of tiles made on the phone and
 * its three layers, added the first time they are on. Hidden layers ask for no tile. A style without a base map (the blank one that
 * stands in without a network, or between two layers) gets none.
 */
internal fun Style.showContours(
    on: Boolean,
    tiles: DemContours?,
    scope: CoroutineScope,
) {
    if (getSource(CONTOUR_SOURCE) == null) {
        if (!on || tiles == null || getSource(BASE_SOURCE) == null) return
        addContours(tiles, scope)
    }
    val visibility = PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE)
    listOf(MINOR, MAJOR, LABELS).forEach { getLayer(it)?.setProperties(visibility) }
}

private fun Style.addContours(
    tiles: DemContours,
    scope: CoroutineScope,
) {
    addSource(CustomVectorSource(CONTOUR_SOURCE, tiles, scope, contourZooms.first, contourZooms.last))
    val major = Expression.gte(Expression.get("level"), Expression.literal(1))
    // The lines under the roads on Outdoor, under the steps and trails on Satellite.
    val below = LINES_BEFORE.firstOrNull { getLayer(it) != null }
    under(contourLine(MINOR, MINOR_OPACITY, MINOR_COLOUR, MINOR_FAR, MINOR_NEAR), below)
    under(contourLine(MAJOR, MAJOR_OPACITY, MAJOR_COLOUR, MAJOR_FAR, MAJOR_NEAR).withFilter(major), below)
    val labels =
        SymbolLayer(LABELS, CONTOUR_SOURCE).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            PropertyFactory.textField(Expression.concat(Expression.toString(Expression.get("ele")), Expression.literal(" m"))),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(LABEL_SIZE),
            PropertyFactory.textColor(LABEL_COLOUR),
            PropertyFactory.textHaloColor(LABEL_HALO),
            PropertyFactory.textHaloWidth(LABEL_HALO_WIDTH),
        )
    labels.sourceLayer = ContourTile.LAYER
    labels.setFilter(major)
    labels.minZoom = LABELS_FROM
    // Under the style's first label, so that a contour's number never takes the room of a peak, a hut or a place name.
    under(labels, layers.firstOrNull { it is SymbolLayer }?.id)
}

private fun contourLine(
    id: String,
    opacity: Float,
    colour: String,
    far: Float,
    near: Float,
) = LineLayer(id, CONTOUR_SOURCE)
    .withSourceLayer(ContourTile.LAYER)
    .withProperties(
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        PropertyFactory.lineColor(colour),
        PropertyFactory.lineOpacity(opacity),
        PropertyFactory.lineWidth(
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                Expression.stop(DemContours.FIRST_ZOOM, far),
                Expression.stop(DemContours.LAST_ZOOM, near),
            ),
        ),
    )

private fun Style.under(
    layer: Layer,
    other: String?,
) = if (other != null) addLayerBelow(layer, other) else addLayer(layer)

private const val CACHE_FOLDER = "contours"
private const val CACHE_BYTES = 30L * 1024 * 1024
private const val BASE_SOURCE = "basemap"
private const val CONTOUR_SOURCE = "turlink-contours"
private const val MINOR = "contour-minor"
private const val MAJOR = "contour-major"
private const val LABELS = "contour-label"
private const val MINOR_OPACITY = 0.55f
private const val MINOR_COLOUR = "#b08968"
private const val MINOR_FAR = 0.3f
private const val MINOR_NEAR = 0.8f
private const val MAJOR_OPACITY = 0.75f
private const val MAJOR_COLOUR = "#8c6239"
private const val MAJOR_FAR = 0.6f
private const val MAJOR_NEAR = 1.4f
private const val LABEL_SIZE = 10f
private const val LABEL_COLOUR = "#6b4a2b"
private const val LABEL_HALO = "rgba(255,255,255,0.85)"
private const val LABEL_HALO_WIDTH = 1.2f
private const val LABELS_FROM = 12f
private val LINES_BEFORE = listOf("road-service-casing", "steps")
