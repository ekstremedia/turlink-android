package no.turlink.app.ui.map

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.turlink.app.ui.theme.Motion

/** Track only the current gesture. The settled height belongs to RouteView, so Back and rotation still work. */
internal class SheetDrag {
    var offset by mutableStateOf(0.dp)
        private set

    fun move(down: Dp) {
        offset += down
    }

    fun reset() {
        offset = 0.dp
    }

    /** Small movements settle back. A deliberate drag advances one position without closing the route. */
    fun finish(level: FinderLevel): FinderLevel {
        val next = if (offset in (-24).dp..24.dp) level else level.drag(down = offset > 0.dp)
        reset()
        return next
    }

    @Composable
    fun height(
        rooms: FootRoom,
        ui: MapUi,
    ): Dp {
        val list = ui.routesView.step == RouteView.Step.LIST
        val small = if (list) 48.dp else TitleHeight
        val compact =
            if (list) {
                minOf(
                    rooms.finder,
                    400.dp,
                )
            } else {
                minOf(rooms.finder, ui.routesView.compactHeight(LocalDensity.current.fontScale))
            }
        val tall = (rooms.area - 48.dp - FootMargin).coerceAtLeast(compact)
        val level = if (list) ui.finderLevel else ui.routesView.level
        val anchor =
            when (level) {
                FinderLevel.SMALL -> small
                FinderLevel.HALF -> compact
                FinderLevel.FULL -> tall
            }
        val height by animateDpAsState(
            (anchor - offset).coerceIn(small, tall),
            if (offset == 0.dp) Motion.screen() else snap(),
            label = "Route sheet height",
        )
        return height
    }
}
