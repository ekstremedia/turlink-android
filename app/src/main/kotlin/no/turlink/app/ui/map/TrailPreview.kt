package no.turlink.app.ui.map

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RouteRow
import no.turlink.app.routes.RouteSummary
import no.turlink.app.trips.TracksView

/** R39. The most recent row takes precedence. Leaving a hovered row can reveal a still-focused row. */
internal class TrailPreviews {
    private val active = mutableStateListOf<Pair<MutableInteractionSource, Trail>>()
    val current get() = active.lastOrNull()?.second

    fun show(
        source: MutableInteractionSource,
        trail: Trail,
    ) {
        active.add(source to trail)
    }

    fun clear(source: MutableInteractionSource) {
        active.removeAll { it.first === source }
    }
}

internal val LocalTrailPreviews = staticCompositionLocalOf<TrailPreviews?> { null }

/** Observe the row's own click gesture. The scroll container can cancel it without activating the row. */
@Composable
internal fun rememberTrailSource(trail: Trail?): MutableInteractionSource {
    val source = remember { MutableInteractionSource() }
    val previews = LocalTrailPreviews.current
    if (previews != null && trail != null) {
        val held by source.collectIsPressedAsState()
        val hovered by source.collectIsHoveredAsState()
        val focused by source.collectIsFocusedAsState()
        if (held || hovered || focused) {
            DisposableEffect(previews, source, trail) {
                previews.show(source, trail)
                onDispose { previews.clear(source) }
            }
        }
    }
    return source
}

/** A search marker is not a tile part. The whole parent route is the line for a listed outing. */
internal fun RouteSummary.trail() = Trail.Public(PathHit(routeId ?: id, 0.0), walker = byWalker)

/** Only use local map geometry. Row drawings are thumbnails, never positions. */
internal fun Trail.forMap(
    paths: RoutePaths?,
    tracks: TracksView,
    rows: List<RouteRow>?,
): Trail? =
    when (this) {
        is Trail.Walk -> {
            val drawn = if (!fromHeat && row.uuid in tracks.owners) row.drawnOn(tracks) else row
            copy(row = drawn).takeIf { drawn.lines.orEmpty().any { it.size >= 2 } }
        }
        is Trail.Public -> {
            val line =
                paths?.walkers?.firstOrNull { it.id == hit.id }?.line
                    ?: rows?.firstOrNull { it.id == hit.id }?.walkerPath.orEmpty()
            when {
                paths == null -> null
                partLines.isNotEmpty() -> this
                line.size >= 2 -> copy(line = line)
                paths.dots.any { it.id == hit.id } -> this
                !walker && paths.near && paths.tiles != null -> this
                else -> null
            }
        }
    }

/** Isolate just the raised feature or the supplied walker's line. Leave the underlying search and selection intact. */
internal fun RoutePaths.isolate(trail: Trail): RoutePaths {
    val route = trail as? Trail.Public
    val hit = route?.hit
    val line = route?.line.orEmpty()
    val section = route?.partLines.orEmpty()
    return copy(
        selectedId = hit?.id,
        part = hit?.part.takeIf { section.isEmpty() },
        front = emptySet(),
        filtering = true,
        chosen =
            when {
                section.isNotEmpty() -> section.map { null to it }
                line.isNotEmpty() -> listOf(null to line)
                else -> emptyList()
            },
        walkers = emptyList(),
        dots = dots.filter { it.id == hit?.id },
        ends = emptyList(),
        pins = emptyList(),
        course = null,
        open = false,
    )
}
