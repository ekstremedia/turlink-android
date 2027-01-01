package no.turlink.app.ui.map

import android.content.res.Configuration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** R39 keeps a usable strip of map alongside low phones and a second column on large tablets. */
internal fun Configuration.finderBeside(): Boolean =
    screenWidthDp >= WIDE_FROM_DP || screenHeightDp <= MIN_HEIGHT_DP && screenWidthDp >= 640

internal fun Configuration.listWidth(): Dp = if (screenHeightDp <= MIN_HEIGHT_DP) 320.dp else 392.dp

internal fun Configuration.sideBySide(view: RouteView): Boolean =
    screenWidthDp >= 1112 && screenHeightDp > MIN_HEIGHT_DP && view.step == RouteView.Step.OPEN && view.fromList && view.current == null

internal fun Configuration.listRoom(view: RouteView): Dp = if (sideBySide(view)) listWidth() * 2 else listWidth()

internal fun MapUi.coversMap(): Boolean = routesView.full || routesView.step == RouteView.Step.LIST && finderLevel == FinderLevel.FULL

/** The map is still there under a full sheet. Its credits and controls return with the visible map. */
internal fun FootRoom.sheetHeight(ui: MapUi): Dp =
    when {
        ui.coversMap() -> (area - 8.dp - FootMargin).coerceAtLeast(48.dp)
        ui.routesView.step != RouteView.Step.LIST -> finder
        ui.finderLevel == FinderLevel.SMALL -> 48.dp
        else -> minOf(400.dp, finder)
    }
