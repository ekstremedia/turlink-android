package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** The distance belongs to the same section as Follow. Keep both legible on narrow phones and at large text sizes. */
@Composable
internal fun RouteActionRow(
    distance: RouteFigure?,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (distance == null || maxWidth / LocalDensity.current.fontScale < 300.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (distance != null) RouteFigures(listOf(distance))
                actions()
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RouteFigures(listOf(distance), Modifier.weight(1f))
                Column(Modifier.weight(2f)) { actions() }
            }
        }
    }
}
