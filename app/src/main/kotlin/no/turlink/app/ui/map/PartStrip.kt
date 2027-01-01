package no.turlink.app.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R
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
    Canvas(
        modifier
            .fillMaxWidth()
            .height(if (opened) 16.dp else 9.dp)
            .semantics { contentDescription = description }
            .testTag("route-part-strip"),
    ) {
        val base = if (opened) 8.dp.toPx() else 5.dp.toPx()
        val gap = 3.dp.toPx()
        val least = 5.dp.toPx()
        val extra = size.width - (order.size - 1) * gap - order.size * least

        fun piece(
            x: Float,
            width: Float,
            current: Boolean,
        ) {
            val high = if (current) size.height else base
            drawRoundRect(
                color = if (current) ink else muted,
                topLeft = Offset(x, (size.height - high) / 2),
                size = Size(width, high),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
        }
        if (order.size > 24 || extra < 0) {
            piece(0f, size.width, false)
            val at = (weights.take(chosen).sum() + weights[chosen] / 2) / total
            val marker = minOf(size.width, 8.dp.toPx())
            piece((size.width - marker) * at.toFloat(), marker, true)
        } else {
            var left = 0f
            weights.forEachIndexed { i, weight ->
                val width = least + extra * (weight / total).toFloat()
                piece(left, width, i == chosen)
                left += width + gap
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
    onWhole: () -> Unit,
) {
    val ordered = remember(preview) { preview.partsInOrder().isNotEmpty() }
    val north = preview.axis == "ns"
    val first = if (north) R.string.routes_parts_south else R.string.routes_parts_west
    val last = if (north) R.string.routes_parts_north else R.string.routes_parts_east
    val whole = listOfNotNull(stringResource(R.string.routes_parts_whole), words.previewLength(preview, null)).joinToString(", ")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = ordered && maxWidth / LocalDensity.current.fontScale < 260.dp
        Column {
            PartStrip(preview, selected, opened = true)
            if (stacked) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Direction(first)
                    Direction(last)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (ordered && !stacked) Direction(first)
                TextButton(onWhole, Modifier.weight(1f).heightIn(min = 48.dp).testTag("route-whole")) {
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
