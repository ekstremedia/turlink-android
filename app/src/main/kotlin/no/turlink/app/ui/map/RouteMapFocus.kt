package no.turlink.app.ui.map

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.res.stringResource
import no.turlink.app.R

/** MapLibre draws trails inside one native view. Return there when the last card closes, never behind a list or review. */
@Composable
internal fun RouteMapFocus(
    map: View,
    step: RouteView.Step?,
    inFront: Boolean,
) {
    val label = stringResource(R.string.map_canvas_description)
    SideEffect {
        // Update the retained native view on a language change without recreating the map or announcing it every frame.
        if (map.contentDescription != label) map.contentDescription = label
    }
    var previous by remember(map) { mutableStateOf(step) }
    LaunchedEffect(map, step, inFront) {
        val was = previous
        previous = step
        val selected = was == RouteView.Step.CARD || was == RouteView.Step.OPEN || was == RouteView.Step.PICK
        if (inFront && step == RouteView.Step.MAP && selected) {
            withFrameNanos { }
            if (map.isAttachedToWindow) map.requestFocus()
        }
    }
}
