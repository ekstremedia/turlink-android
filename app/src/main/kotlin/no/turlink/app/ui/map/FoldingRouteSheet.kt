package no.turlink.app.ui.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion
import kotlin.math.roundToInt

/**
 * Content-sized route menus can fold to their title. Measure the open content so the handle follows the finger immediately.
 * The content leaves while folded. What it saves, such as the place in a list, is there when it opens again.
 */
@Composable
internal fun FoldingRouteSheet(
    title: String,
    close: (() -> Unit)? = null,
    closeTag: String = "map-finder-close",
    openDetails: (() -> Unit)? = null,
    foldedTitle: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (LocalConfiguration.current.finderBeside()) {
        content()
        return
    }
    val drag = remember { SheetDrag() }
    val kept = rememberSaveableStateHolder()
    var folded by remember { mutableStateOf(false) }
    val level =
        when {
            folded -> FinderLevel.SMALL
            openDetails != null -> FinderLevel.HALF
            else -> FinderLevel.FULL
        }
    var travel by remember { mutableIntStateOf(0) }
    // Settle from the actual finger position on release or cancellation.
    val handleSize = with(LocalDensity.current) { 48.dp.roundToPx() }
    val distance = with(LocalDensity.current) { drag.offset.toPx() }
    val hidden by animateFloatAsState(
        ((if (folded) travel else 0) + distance).coerceIn(0f, travel.toFloat()),
        if (distance == 0f) Motion.screen() else snap(),
        label = "Route menu",
    )
    Column(Modifier.fillMaxWidth()) {
        RouteHandle(
            level,
            drag,
            changeHeight = { next ->
                when {
                    next == level -> Unit
                    next == FinderLevel.FULL && openDetails != null -> openDetails()
                    else -> folded = !folded
                }
            },
            label = stringResource(if (openDetails != null) R.string.routes_expand else R.string.finder_routes_panel_size),
        )
        val atTitle = folded && hidden == travel.toFloat() && distance >= 0f
        if (atTitle && foldedTitle != null) {
            foldedTitle()
        } else if (atTitle) {
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(horizontal = SheetInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (close != null) CloseCross(stringResource(R.string.nav_close), closeTag, close, CrossAtEdge)
            }
        } else {
            Box(
                Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val body = measurable.measure(constraints)
                        val small = 48.dp.roundToPx().coerceAtMost(body.height)
                        val exposed = (body.height - hidden.roundToInt()).coerceIn(small, body.height)
                        layout(body.width, exposed) { body.placeRelative(0, 0) }
                    }.onSizeChanged { travel = (it.height - handleSize).coerceAtLeast(0) },
            ) { kept.SaveableStateProvider("content", content) }
        }
    }
}
