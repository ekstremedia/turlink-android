package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import no.turlink.app.map.CacheGuard
import no.turlink.app.map.DEFAULT_CACHE_BYTES
import no.turlink.app.map.MapStyles
import no.turlink.app.map.StyleChoice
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
 * the layer, and only then is the layer's own style fetched ([load]) and set. Without the server's style the empty one stays
 * ([onFailed]): the line, the dot, the zones and the camera work offline. [reload] moves to try again.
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
    onFailed: () -> Unit,
): LayerStyle {
    // Derived, so that only a change of layer recomposes: the other settings are not this function's concern.
    val all = settings.collectAsState()
    val layer by remember(all) { derivedStateOf { all.value.layer } }
    val front by rememberUpdatedState(LocalInFront.current)
    val guard = remember { CacheGuard(cache(), DEFAULT_CACHE_BYTES) }
    val style by produceState<StyleChoice?>(null, layer, reload) {
        value = MapStyles.choose(null)
        snapshotFlow { front }.first { it }
        val ready = guard.prepare(layer)
        val loaded = if (ready) load(layer) else null
        if (loaded == null) onFailed()
        value = MapStyles.choose(loaded)
    }
    return LayerStyle(layer, style)
}
