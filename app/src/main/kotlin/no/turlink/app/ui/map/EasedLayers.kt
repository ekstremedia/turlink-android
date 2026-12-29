package no.turlink.app.ui.map

import androidx.compose.animation.core.Animatable
import no.turlink.app.ui.theme.Motion
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.TransitionOptions

/**
 * How strongly one thing of the person's own is drawn on the map, from 0 to 1: it eases in when there is something to draw and out when
 * there is not (R43). MapLibre does not fade new data, so the layers' opacity does it. Kept from one style to the next: what stood on the
 * old one stands on the new one at once.
 */
internal class EasedLayers {
    private val level = Animatable(0f)
    private val emptyings = Emptyings()

    /**
     * Brings the layers to where they are to be. [fill] gives them what is [there] before they are seen, and [empty] takes it away once
     * they are not. [emptied] moves when whose it was is gone ([Emptyings]): then there is no way in between, also for what was on its
     * way out already.
     */
    suspend fun ease(
        there: Boolean,
        emptied: Int,
        fill: () -> Unit,
        draw: (Float) -> Unit,
        empty: () -> Unit,
    ) {
        if (there) fill()
        val to = if (there) 1f else 0f
        if (emptyings.moved(emptied)) {
            level.snapTo(to)
            draw(to)
            if (!there) empty()
            return
        }
        draw(level.value)
        level.animateTo(to, Motion.small()) { draw(value) }
        // Also where nothing was left to move, as when the style was changed in the middle of it.
        draw(to)
        if (!there) empty()
    }
}

/** Tells a log out or "Remove everything" from every other change: what was somebody's leaves the map in one frame, and never fades (R43). */
internal class Emptyings {
    private var seen: Int? = null

    /** Whether the count has moved since it was last asked. */
    fun moved(count: Int): Boolean = (seen != null && seen != count).also { seen = count }
}

/**
 * MapLibre fades every new opacity itself, over 300 ms. Behind steps of our own that is a second fade, which is not over when the lines are
 * taken away, and which "Remove animations" does not know of. So the layers that [drawAt] draws have none.
 */
internal fun Style.withoutOwnFade(ids: Collection<String>) {
    val still = TransitionOptions(0, 0)
    for (id in ids) {
        when (val layer = getLayer(id)) {
            is LineLayer -> layer.lineOpacityTransition = still
            is FillLayer -> layer.fillOpacityTransition = still
            is CircleLayer -> {
                layer.circleOpacityTransition = still
                layer.circleStrokeOpacityTransition = still
            }
            else -> Unit
        }
    }
}

/** Draws each layer of [strengths] at [level] of its own full opacity. Not one of a style the map has let go of, which throws. */
internal fun Style.drawAt(
    level: Float,
    strengths: Map<String, Float>,
) {
    if (!isFullyLoaded) return
    for ((id, full) in strengths) {
        val value = full * level
        when (val layer = getLayer(id)) {
            is LineLayer -> layer.setProperties(PropertyFactory.lineOpacity(value))
            is FillLayer -> layer.setProperties(PropertyFactory.fillOpacity(value))
            is CircleLayer -> layer.setProperties(PropertyFactory.circleOpacity(value), PropertyFactory.circleStrokeOpacity(value))
            else -> Unit
        }
    }
}
