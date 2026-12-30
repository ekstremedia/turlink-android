package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.KeptRows
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.wordsAtStart

/**
 * The settings' page of the hidden zones (`map-zones`, R19 to R21): what a zone is, one row for each with its size, "remove this area from
 * trips already uploaded" and Remove, and the button that places a new one on the map. A zone lives on this device only.
 */
@Composable
internal fun ZonesSection(
    zones: List<Zone>,
    /** The one that is being cleaned out of past trips, if any. */
    cleaning: CleaningZone?,
    signedIn: Boolean,
    onAdd: () -> Unit,
    onResize: (Zone, Int) -> Unit,
    onRemove: (Zone) -> Unit,
    onClean: (Zone) -> Unit,
) {
    Column(Modifier.testTag("map-zones"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AccountHeading(title = stringResource(R.string.map_zone_title))
        Text(
            stringResource(R.string.map_zone_explain),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.map_zone_wider),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // In one place with the button, each with the room under it inside, so that the button moves softly when one comes or goes.
        Column {
            Unfolding(zones.isEmpty()) {
                Text(
                    stringResource(R.string.map_zone_none),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            KeptRows(zones, id = { it.id }) { zone ->
                Box(
                    Modifier.padding(bottom = 10.dp),
                ) { ZoneRow(zone, cleaning, signedIn, onResize, onRemove, onClean) }
            }
            FramedButton(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("map-zone-add"),
            ) {
                Text(stringResource(R.string.map_zone_add))
            }
        }
    }
}

@Composable
private fun ZoneRow(
    zone: Zone,
    cleaning: CleaningZone?,
    signedIn: Boolean,
    onResize: (Zone, Int) -> Unit,
    onRemove: (Zone) -> Unit,
    onClean: (Zone) -> Unit,
) {
    var radius by remember(zone.id, zone.radius) { mutableFloatStateOf(zone.radius.toFloat()) }
    Column(Modifier.fillMaxWidth().testTag("map-zone-${zone.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.map_zone_radius, radius.toInt()), style = MaterialTheme.typography.titleSmall)
        Slider(
            value = radius,
            onValueChange = { radius = it },
            onValueChangeFinished = { onResize(zone, Zones.clampRadius(radius.toDouble())) },
            valueRange = Zones.MIN_RADIUS_M.toFloat()..Zones.MAX_RADIUS_M.toFloat(),
            modifier = Modifier.testTag("map-zone-radius-${zone.id}"),
        )
        if (signedIn) {
            val mine = cleaning?.takeIf { it.zone == zone.id }
            val total = mine?.total
            TextButton(
                onClick = { onClean(zone) },
                enabled = cleaning == null,
                modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("map-zone-clean-${zone.id}"),
            ) { Text(stringResource(if (mine != null) R.string.map_zone_cleaning else R.string.map_zone_clean)) }
            Text(
                if (total != null) {
                    stringResource(R.string.map_zone_clean_progress, mine.looked, total)
                } else {
                    stringResource(R.string.map_zone_clean_explain)
                },
                modifier = Modifier.testTag("map-zone-clean-note-${zone.id}"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = { onRemove(zone) },
            modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("map-zone-remove-${zone.id}"),
        ) {
            Text(stringResource(R.string.map_zone_remove), color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * Placing a zone (`map-zone-placing`, R20): a crosshair at the middle of the map with the circle around it, a size slider from 100 m
 * to 1 km, and Hide / Cancel. The circle is the radius at this zoom: [metresPerPixel] turns metres into dp.
 */
@Composable
internal fun ZonePlacing(
    /** Null while no zone is placed. */
    radiusM: Int?,
    metresPerPixel: Double?,
    modifier: Modifier = Modifier,
) {
    val last = remember { intArrayOf(0) }
    if (radiusM != null) last[0] = radiusM
    // Not a MotionPane: a pane on its way out stops the fingers, and the whole map is under this one.
    AnimatedVisibility(radiusM != null, modifier, Motion.fade(), Motion.fadeAway()) { Crosshair(last[0], metresPerPixel) }
}

@Composable
private fun Crosshair(
    radiusM: Int,
    metresPerPixel: Double?,
) {
    val purple = MapColours.Zone
    Box(Modifier.fillMaxSize().testTag("map-zone-placing")) {
        // The crosshair and the circle sit over the middle of the screen's map: the camera's centre is where the zone will be.
        val dp = metresPerPixel?.takeIf { it > 0 }?.let { (radiusM / it).toFloat() }
        Canvas(Modifier.align(Alignment.Center).size(1.dp)) {
            val ring = (dp ?: 0f) * density
            if (ring > 0f) {
                drawCircle(purple.copy(alpha = 0.18f), radius = ring, center = Offset.Zero)
                drawCircle(purple, radius = ring, center = Offset.Zero, style = Stroke(width = 2.dp.toPx()))
            }
            val arm = 12.dp.toPx()
            drawLine(purple, Offset(-arm, 0f), Offset(arm, 0f), strokeWidth = 2.dp.toPx())
            drawLine(purple, Offset(0f, -arm), Offset(0f, arm), strokeWidth = 2.dp.toPx())
        }
    }
}

/** The controls under the placing: the hint, the size slider and the two answers. */
@Composable
internal fun ZonePlacingControls(
    radiusM: Int,
    onRadius: (Int) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Pane(modifier = modifier.fillMaxWidth().testTag("map-zone-controls")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.map_zone_place_hint), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.map_zone_radius, radiusM), style = MaterialTheme.typography.titleSmall)
            Slider(
                value = radiusM.toFloat(),
                onValueChange = { onRadius(Zones.clampRadius(it.toDouble())) },
                valueRange = Zones.MIN_RADIUS_M.toFloat()..Zones.MAX_RADIUS_M.toFloat(),
                modifier = Modifier.testTag("map-zone-radius"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FramedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("map-zone-cancel"),
                ) {
                    Text(stringResource(R.string.map_zone_place_cancel))
                }
                MainButton(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("map-zone-confirm"),
                ) {
                    Text(stringResource(R.string.map_zone_place_confirm))
                }
            }
        }
    }
}
