package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
    drag: SheetDrag,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RouteHandle(
            level,
            drag,
            change,
            Modifier.weight(1f),
            label = stringResource(R.string.finder_routes_panel_size),
            summary = summary.takeIf { level == FinderLevel.SMALL },
        )
        if (level == FinderLevel.SMALL) CloseCross(stringResource(R.string.nav_close), "map-finder-close", close, CrossAtEdge)
    }
}
