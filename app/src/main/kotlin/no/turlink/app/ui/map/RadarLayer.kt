package no.turlink.app.ui.map

import android.graphics.Bitmap
import no.turlink.app.trips.Box
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.ImageSource

internal const val RADAR_LAYER = "tl-radar"

/**
 * The layer the radar is added under, of those the style [has]; null: on top. It lies on the ground of either base map (over Satellite's
 * photographs) and under everything that is drawn on it: the warned areas that are there, contours, roads, paths and names. Areas that
 * come later go right under the contours too ([areasUnder]), and so over this.
 */
internal fun radarUnder(has: (String) -> Boolean): String? =
    DRAWN_SOURCES.map(::warningFillId).firstOrNull(has) ?: UNDER_AREAS.firstOrNull(has)

/**
 * The radar's precipitation on one style of the MapLibre map (map-screen R54): one image over a part of the country, a port of
 * `resources/js/map/radar-layer.ts`. It is lighter as the map comes close, where a kilometre of rain would cover all there is to
 * see. Made when there is something to draw, it fades in and out. A new style has a new one.
 */
internal class RadarLayer(
    private val style: Style,
) : RadarSurface {
    private var source: ImageSource? = null
    private var over: Box? = null

    /** It is on its way out. */
    private var fading = false

    /** Another style has been asked for: MapLibre throws at whoever touches this one after that. */
    private val gone get() = !style.isFullyLoaded

    override fun show(
        image: Bitmap,
        box: Box,
        fadeMs: Long,
    ) {
        if (gone) return
        val there = source
        if (there == null) {
            add(ImageSource(RADAR_LAYER, corners(box), image))
            opacity(1f, fadeMs)
        } else {
            if (box != over) there.setCoordinates(corners(box))
            there.setImage(image)
            if (fading) opacity(1f, fadeMs)
        }
        over = box
        fading = false
    }

    override fun hide(fadeMs: Long) {
        if (gone || source == null || fading) return
        fading = true
        opacity(0f, fadeMs)
    }

    override fun rest() {
        if (gone || !fading) return
        style.removeLayer(RADAR_LAYER)
        style.removeSource(RADAR_LAYER)
        source = null
        over = null
        fading = false
    }

    private fun add(made: ImageSource) {
        style.addSource(made)
        source = made
        val layer =
            RasterLayer(RADAR_LAYER, RADAR_LAYER).withProperties(
                PropertyFactory.rasterOpacity(0f),
                PropertyFactory.rasterFadeDuration(0f),
                // A cell of the radar is a kilometre, and is shown as one.
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_NEAREST),
            )
        val under = radarUnder { style.getLayer(it) != null }
        if (under == null) style.addLayer(layer) else style.addLayerBelow(layer, under)
    }

    private fun opacity(
        value: Float,
        fadeMs: Long,
    ) {
        val layer = style.getLayerAs<RasterLayer>(RADAR_LAYER) ?: return
        layer.setRasterOpacityTransition(TransitionOptions(fadeMs, 0))
        layer.setProperties(
            PropertyFactory.rasterOpacity(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(9, value),
                    Expression.stop(13, 0.6f * value),
                ),
            ),
        )
    }

    /** From the top left, the way the clock goes: MapLibre asks for top left, top right, bottom right, bottom left. */
    private fun corners(box: Box) =
        LatLngQuad(
            LatLng(box.north, box.west),
            LatLng(box.north, box.east),
            LatLng(box.south, box.east),
            LatLng(box.south, box.west),
        )
}
