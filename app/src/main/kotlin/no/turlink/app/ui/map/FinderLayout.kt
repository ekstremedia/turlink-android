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

/** A handle and a single heading row, each with a 48 dp touch target. */
internal val TitleHeight = 96.dp

/** Leave the route in view above the facts and actions. A return link occupies one extra row. */
internal fun RouteView.compactHeight(fontScale: Float): Dp {
    val base =
        when {
            fromList && current == null -> 300.dp
            pages.size > 1 -> 276.dp
            (current as? Trail.Public)?.hit?.part != null -> 280.dp
            else -> 252.dp
        }
    // At large text sizes the action moves below the distance. Keep the entire button above the fold.
    return base + 96.dp * (fontScale - 1f).coerceIn(0f, 1f)
}

/** Even at full height the visible map strip must leave a complete touch target for the credits. */
internal fun FootRoom.sheetHeight(
    ui: MapUi,
    fontScale: Float = 1f,
): Dp =
    when {
        ui.coversMap() -> (area - 48.dp - FootMargin).coerceAtLeast(48.dp)
        ui.routesView.step == RouteView.Step.OPEN && ui.routesView.level == FinderLevel.SMALL -> TitleHeight
        ui.routesView.step == RouteView.Step.OPEN -> minOf(finder, ui.routesView.compactHeight(fontScale))
        ui.routesView.step != RouteView.Step.LIST -> finder
        ui.finderLevel == FinderLevel.SMALL -> 48.dp
        else -> minOf(400.dp, finder)
    }
