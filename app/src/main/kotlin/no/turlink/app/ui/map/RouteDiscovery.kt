package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import no.turlink.app.map.PatientCalls
import no.turlink.app.recording.Phase

/**
 * R39. Start the versioned map source only once the base map has drawn. No search area is needed.
 * MapLibre also checks live state on its worker thread, including during the fade and on retries.
 */
@Composable
internal fun RouteDiscovery(
    model: MapScreenModel,
    calls: PatientCalls,
    enabled: Boolean,
) {
    val finder = model.routes.finder
    DisposableEffect(model, calls, enabled) {
        if (enabled) {
            val settings = model.settings
            val recorder = model.recorder
            val following = model.following
            calls.routes = {
                settings.value.routes && recorder.value.phase == Phase.IDLE && following.value == null && finder.state.value.tiles != null
            }
            finder.showTiles(true)
        }
        onDispose {
            calls.routes = { false }
            finder.showTiles(false)
        }
    }
    LaunchedEffect(calls, enabled) {
        if (enabled) calls.retiredRoutes.collect(finder::tilesGone)
    }
}
