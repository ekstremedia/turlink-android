package no.turlink.app.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.partsInOrder
import kotlin.math.pow

/** An ordered trail has a strip, never a spurious direction where the source cannot identify one. */
@Composable
internal fun PartStrip(
    preview: RoutePreview,
    selected: Int,
    opened: Boolean,
    modifier: Modifier = Modifier,
    onPart: (Int) -> Unit,
) {
    val order = remember(preview) { preview.partsInOrder() }
    val part = preview.parts.getOrNull(selected) ?: return
    val chosen = order.indexOf(part).takeIf { it >= 0 } ?: return
    val weights = remember(order) { order.map { it.lengthM.coerceAtLeast(1.0).pow(0.7) } }
    val total = weights.sum()
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = if (dark) Color(0xFFD98BBD) else Color(0xFF8A2F6B)
    val muted = if (dark) Color(0xFF708C80) else Color(0xFF83978C)
    val description = stringResource(R.string.routes_parts_of, (chosen + 1).toString(), order.size.toString())
    val pointed = (LocalTrailPreviews.current?.current as? Trail.Public)?.hit?.takeIf { it.id == preview.summary.id }
    val highlighted = order.indexOfFirst { it.section == pointed?.part }.takeIf { it >= 0 } ?: chosen
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics { contentDescription = description }
            .testTag("route-part-strip"),
    ) {
        val simple = order.size > 24 || maxWidth < 8.dp * order.size
        val gap = if (simple) 0.dp else 3.dp
        val least = if (simple) 0.dp else 8.dp
        val extra = maxWidth - least * order.size
        val base = if (opened) 8.dp else 5.dp
        val tall = if (opened) 16.dp else 9.dp
        // Give each segment its share of the entire row, including the space between painted bars.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            order.forEachIndexed { i, segment ->
                val index = preview.parts.indexOf(segment)
                val trail =
                    remember(preview, segment) {
                        Trail.Public(PathHit(preview.summary.id, 0.0, part = segment.section), partLines = segment.lines)
                    }
                val source = rememberTrailSource(trail)
                val label = stringResource(R.string.routes_parts_of, (i + 1).toString(), order.size.toString())
                val share = least + extra * (weights[i] / total).toFloat()
                Box(
                    Modifier
                        .weight(share.value.coerceAtLeast(0.001f))
                        .height(48.dp)
                        .selectable(
                            selected = chosen == i,
                            interactionSource = source,
                            indication = null,
                            role = Role.Button,
                            onClick = { onPart(index) },
                        ).semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxWidth().height(if (i == highlighted) tall else base)) {
                        val width = (size.width - gap.toPx()).coerceAtLeast(0f)
                        val radius = if (simple) 0f else 2.dp.toPx()
                        drawRoundRect(
                            color = if (i == highlighted) ink else muted,
                            topLeft = Offset((size.width - width) / 2f, 0f),
                            size = Size(width, size.height),
                            cornerRadius = CornerRadius(radius),
                        )
                    }
                }
            }
        }
    }
}

/** An explicit way to open the entire route, including when there is no strip. */
@Composable
internal fun PartOverview(
    preview: RoutePreview,
    selected: Int,
    words: RouteWords,
    onPart: (Int?) -> Unit,
) {
    val ordered = remember(preview) { preview.partsInOrder().isNotEmpty() }
    val north = preview.axis == "ns"
    val first = if (north) R.string.routes_parts_south else R.string.routes_parts_west
    val last = if (north) R.string.routes_parts_north else R.string.routes_parts_east
    val whole = listOfNotNull(stringResource(R.string.routes_parts_whole), words.previewLength(preview, null)).joinToString(", ")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = ordered && maxWidth / LocalDensity.current.fontScale < 260.dp
        Column {
            PartStrip(preview, selected, opened = true, onPart = onPart)
            if (stacked) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Direction(first)
                    Direction(last)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (ordered && !stacked) Direction(first)
                TextButton({ onPart(null) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("route-whole")) {
                    Text(whole, textAlign = TextAlign.Center)
                }
                if (ordered && !stacked) Direction(last)
            }
        }
    }
}

@Composable
private fun Direction(
    @androidx.annotation.StringRes label: Int,
) {
    Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
