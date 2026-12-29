package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import no.turlink.app.map.CacheGuard
import no.turlink.app.map.DEFAULT_CACHE_BYTES
import no.turlink.app.map.MapRetry
import no.turlink.app.map.MapStyles
import no.turlink.app.map.StyleChoice
import no.turlink.app.map.StyleLoader
import no.turlink.app.map.TileCache
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.MapLayer
import no.turlink.app.ui.LocalInFront

/** The base map's layer as it is chosen, and the style the map is given now (null before the first one). */
internal data class LayerStyle(
    val layer: MapLayer,
    val style: StyleChoice?,
)

/**
 * The style of the chosen layer: the server's, and only for that layer (satellite is asked for only while it is chosen). The map is
 * first given the local empty style (which names no source, so the old layer's tiles stop coming), then the [cache] is made ready for
 * the layer, and only then is the layer's own style fetched ([load]) and set. Without the server's style the empty one stays: the line,
 * the dot, the zones and the camera work offline. [onFailed] is told so, and told when it has come: it is asked for again when [retry]
 * says, and at once when [reload] moves. What MapLibre says of its loading is no answer to this, for the empty style loads too.
 *
 * [retry] is told here when the map is in front, for all that asks by it: the style, the pieces of the map and the contours.
 *
 * When [edition] moves the style is asked for anew, and the one on the map stays until the new one is here.
 *
 * The layer is read as it is, also behind a screen (Settings changes it): the old layer's style leaves the kept map at once, so that
 * nothing of it can be asked for, and the new one's is asked for only when the map is in front again.
 */
@Composable
internal fun rememberLayerStyle(
    settings: StateFlow<DeviceSettings>,
    reload: Int,
    cache: () -> TileCache,
    load: suspend (MapLayer) -> String?,
    onFailed: (Boolean) -> Unit,
    retry: MapRetry = MapRetry.shared,
    edition: StateFlow<Int> = StyleLoader.edition,
): LayerStyle {
    // Derived, so that only a change of layer recomposes: the other settings are not this function's concern.
    val all = settings.collectAsState()
    val layer by remember(all) { derivedStateOf { all.value.layer } }
    val front by rememberUpdatedState(LocalInFront.current)
    val guard = remember { CacheGuard(cache(), DEFAULT_CACHE_BYTES) }
    LifecycleStartEffect(retry) {
        retry.seen(true)
        onStopOrDispose { retry.seen(false) }
    }
    val style by produceState<StyleChoice?>(null, layer, reload) {
        value = MapStyles.choose(null)
        snapshotFlow { front }.first { it }
        edition.collectLatest {
            var tries = 0
            while (true) {
                val since = retry.mark()
                val loaded = if (guard.prepare(layer)) load(layer) else null
                val old = value?.takeUnless { it.fallback }
                onFailed(loaded == null && old == null)
                value = if (loaded == null && old != null) old else MapStyles.choose(loaded)
                if (loaded != null) break
                retry.pause(tries++, since)
            }
        }
    }
    return LayerStyle(layer, style)
}
