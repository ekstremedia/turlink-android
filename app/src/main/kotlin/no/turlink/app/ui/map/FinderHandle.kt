package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import no.turlink.app.R

/** R39. A tap opens the summary or toggles half and full. A drag always takes one step. */
enum class FinderLevel {
    SMALL,
    HALF,
    FULL,
    ;

    fun press(): FinderLevel = if (this == HALF) FULL else HALF

    fun drag(down: Boolean): FinderLevel = entries[(ordinal + if (down) -1 else 1).coerceIn(0, entries.lastIndex)]
}

/** The phone sheet leaves its edges to system navigation. The handle works with a keyboard too. */
@Composable
internal fun FinderHandle(
    level: FinderLevel,
    summary: String,
    change: (FinderLevel) -> Unit,
    close: () -> Unit,
) {
    val current = rememberUpdatedState(change)
    val label = stringResource(R.string.finder_routes_panel_size)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .testTag("route-handle")
                .pointerInput(level) {
                    var travel = 0f
                    detectVerticalDragGestures(
                        onDragStart = { travel = 0f },
                        onDragEnd = { if (kotlin.math.abs(travel) >= 24.dp.toPx()) current.value(level.drag(travel > 0)) },
                    ) { change, amount ->
                        change.consume()
                        travel += amount
                    }
                }.clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = label,
                    role = Role.Button,
                ) { change(level.press()) },
            contentAlignment = if (level == FinderLevel.SMALL) Alignment.CenterStart else Alignment.Center,
        ) {
            if (level == FinderLevel.SMALL) {
                Text(summary, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Box(
                    Modifier
                        .size(40.dp, 4.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .semantics { contentDescription = label },
                )
            }
        }
        if (level == FinderLevel.SMALL) CloseCross(stringResource(R.string.nav_close), "map-finder-close", close, CrossAtEdge)
    }
}
