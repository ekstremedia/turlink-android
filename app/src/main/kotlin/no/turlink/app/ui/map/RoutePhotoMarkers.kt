package no.turlink.app.ui.map

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import no.turlink.app.R
import no.turlink.app.routes.RoutePhoto
import no.turlink.app.ui.theme.ButtonShape
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.roundToInt

/** Group by distance to an actual photo. The first picture anchors the group at every zoom. */
internal class PhotoGroup(
    val anchor: Offset,
    first: RoutePhoto,
) {
    val photos = mutableListOf(first)
}

/** R39. Keep at most four covers on phones, seven on wide maps, just like the web gallery. */
internal fun groupPhotos(
    points: List<Pair<RoutePhoto, Offset>>,
    width: Float,
    height: Float,
): List<PhotoGroup> {
    val visible = points.filter { (_, p) -> p.x in 0f..width && p.y in 0f..height }
    val limit = if (width < 744) 4 else 7
    var radius = 84f
    while (true) {
        val groups = mutableListOf<PhotoGroup>()
        for ((photo, point) in visible) {
            val near = groups.firstOrNull { (it.anchor - point).getDistanceSquared() < radius * radius }
            if (near != null) near.photos.add(photo) else groups.add(PhotoGroup(point, photo))
            if (groups.size > limit) break
        }
        if (groups.size <= limit) return groups
        radius *= 1.4f
    }
}

/** Prefer above. Near the header put the picture beside its anchor, clear of any sign at that same spot. */
internal fun coverCorner(
    anchor: Offset,
    side: Float,
    width: Float,
    height: Float,
    badge: Rect = Rect.Zero,
): Offset {
    val gap = 18f
    val above = anchor.y >= gap + side
    val x =
        when {
            above -> anchor.x - side / 2
            anchor.x < width / 2 -> anchor.x + gap
            else -> anchor.x - gap - side
        }
    val left = x.coerceIn(0f, maxOf(0f, width - side))
    val top = (if (above) anchor.y - gap - side else anchor.y - side / 2).coerceIn(0f, maxOf(0f, height - side))
    if (Rect(left, top, left + side, top + side).overlaps(badge)) {
        val below = maxOf(badge.bottom + 4f, anchor.y + gap)
        if (below + side <= height) return Offset(left, below)
    }
    return Offset(left, top)
}

/** Only the covers in the viewport request a thumbnail. Moving the camera keeps each cover's decoded image. */
@Composable
internal fun RoutePhotoMarkers(
    details: RouteShowcase,
    moves: IntState,
    map: MapLibreMap,
    leftPx: Int,
    topPx: Int,
    coveredPx: Int,
) {
    val photos = details.placedPhotos
    if (photos.isEmpty()) return
    val density = LocalDensity.current.density
    val selected = details.pointedPhoto ?: details.selectedPhoto
    val ordered = remember(photos, selected) { photos.sortedBy { it.id != selected } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Project into the uncovered map, so neither the header nor an open panel clips the strip or its cover.
        val width = maxWidth.value - leftPx / density
        val height = maxHeight.value - (topPx + coveredPx) / density
        val points =
            remember(ordered, moves.intValue, constraints, map, density, leftPx, topPx) {
                val projection = map.projection
                ordered.map { photo ->
                    val at = checkNotNull(photo.at)
                    val point = projection.toScreenLocation(LatLng(at.lat, at.lon))
                    photo to Offset((point.x - leftPx) / density, (point.y - topPx) / density)
                }
            }
        val badge =
            if (details.collapsed) {
                val rect = details.cardBounds
                Rect(
                    (rect.left - leftPx) / density,
                    (rect.top - topPx) / density,
                    (rect.right - leftPx) / density,
                    (rect.bottom - topPx) / density,
                )
            } else {
                Rect.Zero
            }
        for (group in groupPhotos(points, width, height)) {
            val cover = group.photos.first()
            key(cover.id) {
                val chosen = selected == cover.id
                val tag = if (chosen) "route-photo-pin" else "route-photo-marker"
                val side = if (chosen) 64 else 48
                val corner = coverCorner(group.anchor, side.toFloat(), width, height, badge)
                var expanded by remember(group.photos) { mutableStateOf(false) }
                val label = stringResource(R.string.route_photos_title)
                val count = group.photos.size
                val rim = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
                Box(Modifier.offset { IntOffset(leftPx + (corner.x * density).roundToInt(), topPx + (corner.y * density).roundToInt()) }) {
                    Surface(
                        modifier =
                            Modifier
                                .size(side.dp)
                                .testTag(tag)
                                .clip(ButtonShape)
                                .clickable(role = Role.Button) {
                                    if (count == 1) details.press(cover.id) else expanded = true
                                }.border(if (chosen) 3.dp else 2.dp, rim, ButtonShape),
                        shape = ButtonShape,
                        shadowElevation = 3.dp,
                    ) {
                        PhotoImage(cover.id, if (count > 1) "$label ($count)" else label, Modifier.fillMaxSize()) {
                            details.image(cover.id, true)
                        }
                    }
                    if (count > 1) {
                        Surface(Modifier.align(Alignment.TopEnd), shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                            Text(
                                "$count",
                                Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (expanded) PhotoStrip(details, group.photos) { expanded = false }
                }
            }
        }
    }
}

/** Focus stays in the strip until a picture, Back or a tap outside it is chosen. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PhotoStrip(
    details: RouteShowcase,
    photos: List<RoutePhoto>,
    close: () -> Unit,
) {
    var first by remember { mutableIntStateOf(0) }
    Popup(alignment = Alignment.Center, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        Surface(shape = ButtonShape, shadowElevation = 5.dp) {
            Row(
                Modifier.padding(6.dp).semantics { testTagsAsResourceId = true }.testTag("route-photo-strip"),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (photos.size > 3) Step(true, first > 0) { first-- }
                for (index in first until minOf(first + 3, photos.size)) {
                    val photo = photos[index]
                    PhotoImage(
                        photo.id,
                        stringResource(R.string.walk_editor_photo, index + 1, photos.size),
                        Modifier.size(56.dp).clip(ButtonShape).testTag("route-photo-open-${photo.id}").clickable(role = Role.Button) {
                            close()
                            details.press(photo.id)
                        },
                    ) { details.image(photo.id, true) }
                }
                if (photos.size > 3) Step(false, first + 3 < photos.size) { first++ }
            }
        }
    }
}
