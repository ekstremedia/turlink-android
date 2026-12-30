package no.turlink.app.ui.map

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.map.Drew
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.coroutines.resume

/**
 * Has MapLibre ask once more for the tiles in view that it was told have failed ([no.turlink.app.map.PatientCalls]), and only for those.
 *
 * It asks for a tile again when the tile has left the view and comes back. So for a moment it is to look for the tiles of the zoom
 * outside this one: it draws the ones that had come meanwhile, for they cover the same ground, and lets go of the ones that had not.
 * Nothing of the map goes away, as it would with sources made anew.
 *
 * A tile that was drawn without its letters never asks for them again, so with [names] all tiles are to be made anew, from what the
 * phone has kept. MapLibre then looks outside until it can draw the map from there, and keeps no tile that it does not draw.
 *
 * Says what the map drew from there. When that was nothing all is as it was.
 */
internal suspend fun MapLibreMap.askAgain(
    view: MapView,
    names: Boolean,
): Drew {
    // One frame may have been on its way already.
    suspend fun drew() = withTimeoutOrNull(FRAMES_AT_THE_LATEST_MS) { repeat(2) { view.frame(this@askAgain) } } != null
    tileCacheEnabled = !names
    tileLodZoomShift = minOf(-1.0, PHOTOGRAPHS_LAST - cameraPosition.zoom)
    try {
        if (!drew()) return Drew.NOTHING
        if (!names) return Drew.ALL
        return when {
            withTimeoutOrNull(TILES_AT_THE_LATEST_MS) { while (!view.frame(this@askAgain)) Unit } != null -> Drew.ALL
            // It can have gone behind a screen meanwhile.
            drew() -> Drew.SOME
            else -> Drew.NOTHING
        }
    } finally {
        if (!view.isDestroyed) {
            tileLodZoomShift = 0.0
            tileCacheEnabled = true
        }
    }
}

/** Waits until [map] has drawn a frame more, and says whether all that it is to draw was there. */
private suspend fun MapView.frame(map: MapLibreMap): Boolean =
    suspendCancellableCoroutine { continuation ->
        val listener =
            object : MapView.OnDidFinishRenderingFrameListener {
                override fun onDidFinishRenderingFrame(
                    fully: Boolean,
                    encodingTime: Double,
                    renderingTime: Double,
                ) {
                    removeOnDidFinishRenderingFrameListener(this)
                    if (continuation.isActive) continuation.resume(fully)
                }
            }
        addOnDidFinishRenderingFrameListener(listener)
        continuation.invokeOnCancellation { post { removeOnDidFinishRenderingFrameListener(listener) } }
        map.triggerRepaint()
    }

/** Past this zoom the photographs are those of the deepest there are, also one zoom further out. */
private const val PHOTOGRAPHS_LAST = 17.0
private const val FRAMES_AT_THE_LATEST_MS = 1_000L

/** In poor signal the tiles stay as they are when it takes longer than this, and get their names in a later round. */
private const val TILES_AT_THE_LATEST_MS = 10_000L
