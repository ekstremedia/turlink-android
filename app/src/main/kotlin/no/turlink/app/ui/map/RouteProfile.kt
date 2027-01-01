package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.recording.Numbers
import no.turlink.app.routes.ProfileLine
import no.turlink.app.routes.RouteFinish
import no.turlink.app.routes.RouteTerrain
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.reading
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.ButtonShape
import kotlin.math.roundToInt

/** A finger or an accessibility action on the graph moves the map pointer without moving the camera or searching. */
@Composable
internal fun RouteProfile(
    line: List<LonLatPoint>?,
    details: RouteShowcase,
    words: RouteWords,
    terrain: RouteTerrain? = null,
) {
    val preview = details.story
    val samples = (terrain?.samples ?: preview.notes?.profile)?.takeIf { it.size >= 2 } ?: return
    val total = (terrain?.samples?.last()?.distance ?: preview.summary.totalM)?.takeIf { it > 0 } ?: return
    if (line == null) return
    var path by remember(line) { mutableStateOf<ProfileLine?>(null) }
    LaunchedEffect(line) { path = withContext(Dispatchers.Default) { ProfileLine(line) } }
    var slider by remember(details, line, samples) { mutableFloatStateOf(0f) }
    var touched by remember(details, line, samples) { mutableStateOf(false) }
    val sample = samples.reading(slider.toDouble())
    LaunchedEffect(details, path, touched, sample) {
        if (touched) details.cursor = path?.point(sample.distance / total, preview.summary.finish == RouteFinish.RETURN_SAME_WAY)
    }
    DisposableEffect(details, line, samples) { onDispose { details.cursor = null } }
    val plot = remember(samples) { Numbers.Profile.Drawn(samples.map { it.height }) }
    val fractions =
        remember(samples) {
            val start = samples.first().distance
            val extent = samples.last().distance - start
            samples.map { ((it.distance - start) / extent).toFloat() }
        }
    val title = stringResource(if (terrain == null) R.string.map_profile_label else R.string.map_follow_terrain)
    val readout = words.distance(sample.distance) + " · " + words.count(sample.height.roundToInt()) + " m"
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = if (dark) Color(0xFFD98BBD) else Color(0xFF8A2F6B)
    val ground = if (dark) Color(0xFF2D463D) else Color(0xFFD2E1CE)
    val high = maxOf(86.dp, 52.dp * LocalDensity.current.fontScale)
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Box(Modifier.fillMaxWidth().height(high), contentAlignment = Alignment.Center) {
            Profile(
                plot,
                line = ink,
                modifier = Modifier.height(high).toEdges(),
                filled = true,
                tag = "route-profile",
                fractions = fractions,
                fill = ground,
            )
            if (touched) {
                Text(
                    readout,
                    style = MaterialTheme.typography.labelLarge,
                    modifier =
                        Modifier
                            .align(if (slider > 0.5f) Alignment.TopStart else Alignment.TopEnd)
                            .background(MaterialTheme.colorScheme.surface, ButtonShape)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("route-profile-readout"),
                )
            } else {
                val label = MaterialTheme.typography.bodySmall
                val large = LocalDensity.current.fontScale >= 1.6f
                Text(words.count(plot.samples.max().roundToInt()) + " m", Modifier.align(Alignment.TopEnd), style = label)
                if (!large) {
                    Text(words.count(plot.samples.first().roundToInt()) + " m", Modifier.align(Alignment.BottomStart), style = label)
                    Text(words.count(plot.samples.last().roundToInt()) + " m", Modifier.align(Alignment.BottomEnd), style = label)
                }
            }
            Slider(
                value = slider,
                onValueChange = {
                    slider = it
                    touched = true
                },
                colors =
                    SliderDefaults.colors(
                        thumbColor = if (touched) ink else Color.Transparent,
                        activeTrackColor = Color.Transparent,
                        inactiveTrackColor = Color.Transparent,
                    ),
                modifier =
                    Modifier.fillMaxWidth().height(high).toEdges().testTag("route-profile-handle").semantics {
                        contentDescription = title
                        stateDescription = readout
                    },
            )
        }
    }
}

/** The curve and its touch target extend to the sheet edge while the labels stay aligned with the numbers. */
private fun Modifier.toEdges(): Modifier =
    layout { measurable, room ->
        val margin = SheetInset.roundToPx()
        val width = room.maxWidth + 2 * margin
        val graph = measurable.measure(room.copy(minWidth = width, maxWidth = width))
        layout(room.maxWidth, graph.height) { graph.place(-margin, 0) }
    }
