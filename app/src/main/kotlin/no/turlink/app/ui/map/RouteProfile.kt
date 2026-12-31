package no.turlink.app.ui.map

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
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.reading
import no.turlink.app.trips.LonLatPoint
import kotlin.math.roundToInt

/** A finger on the profile moves the pointer on the route, without moving the camera or starting a new search. */
@Composable
internal fun RouteProfile(
    line: List<LonLatPoint>?,
    details: RouteShowcase,
    words: RouteWords,
) {
    val preview = details.story
    val total = preview.summary.totalM?.takeIf { it > 0 } ?: return
    val samples = preview.notes?.profile?.takeIf { it.size >= 2 } ?: return
    if (line == null) return
    var path by remember(details) { mutableStateOf<ProfileLine?>(null) }
    LaunchedEffect(line) { path = withContext(Dispatchers.Default) { ProfileLine(line) } }
    var slider by remember(details) { mutableFloatStateOf(0f) }
    var touched by remember(details) { mutableStateOf(false) }
    val sample = samples.reading(slider.toDouble())
    LaunchedEffect(details, path, touched, sample) {
        if (touched) details.cursor = path?.point(sample.distance / total, preview.summary.finish == RouteFinish.RETURN_SAME_WAY)
    }
    DisposableEffect(details) { onDispose { details.cursor = null } }
    val plot = remember(samples) { Numbers.Profile.Drawn(samples.map { it.height }) }
    val fractions =
        remember(samples) {
            val start = samples.first().distance
            val extent = samples.last().distance - start
            samples.map { ((it.distance - start) / extent).toFloat() }
        }
    val title = stringResource(R.string.map_profile_label)
    val readout = words.distance(sample.distance) + " · " + words.count(sample.height.roundToInt()) + " m"
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(readout, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("route-profile-readout"))
        Box(contentAlignment = Alignment.Center) {
            val ink = MaterialTheme.colorScheme.secondary
            Profile(
                plot,
                line = ink,
                modifier = Modifier.padding(horizontal = 8.dp),
                filled = true,
                tag = "route-profile",
                fractions = fractions,
            )
            Slider(
                value = slider,
                onValueChange = {
                    slider = it
                    touched = true
                },
                colors =
                    SliderDefaults.colors(
                        thumbColor = ink,
                        activeTrackColor = Color.Transparent,
                        inactiveTrackColor = Color.Transparent,
                    ),
                modifier =
                    Modifier.fillMaxWidth().height(56.dp).testTag("route-profile-handle").semantics {
                        contentDescription = title
                        stateDescription = readout
                    },
            )
        }
    }
}
