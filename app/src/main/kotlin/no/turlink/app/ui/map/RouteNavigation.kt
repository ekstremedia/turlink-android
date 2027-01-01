package no.turlink.app.ui.map

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion

/** Predict only the next dismissal. A cancelled edge gesture restores the same panel, focus and map. */
@Composable
internal fun mapBack(
    enabled: Boolean,
    moving: Boolean,
    wide: Boolean,
    onBack: () -> Unit,
): Modifier {
    var progress by remember { mutableFloatStateOf(0f) }
    val position = animateFloatAsState(if (moving) progress else 0f, if (progress > 0f) snap() else Motion.small(), label = "Back")
    PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { progress = it.progress }
            onBack()
        } finally {
            progress = 0f
        }
    }
    if (!moving) return Modifier
    return Modifier.graphicsLayer {
        val fraction = position.value
        if (wide) translationX = -size.width * fraction * 0.25f else translationY = size.height * fraction * 0.25f
        alpha = 1f - fraction * 0.3f
    }
}

/** A phone can show one additional height. Drag down a step at a time, just like Back. */
internal class DetailHead(
    val name: String,
    val full: Boolean,
    val expand: (() -> Unit)?,
    val back: () -> Unit,
)

@Composable
internal fun DetailHead.Handle() {
    val lift = expand ?: return
    val label = stringResource(if (full) R.string.routes_collapse else R.string.routes_expand)
    Box(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .pointerInput(full) {
                var delta = 0f
                detectVerticalDragGestures(onDragStart = { delta = 0f }, onDragEnd = {
                    when {
                        delta > 20.dp.toPx() -> back()
                        delta < -20.dp.toPx() && !full -> lift()
                    }
                }) { _, y -> delta += y }
            }.clickable(role = Role.Button, onClickLabel = label, onClick = if (full) back else lift)
            .testTag("route-handle"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(36.dp, 4.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
    }
}
