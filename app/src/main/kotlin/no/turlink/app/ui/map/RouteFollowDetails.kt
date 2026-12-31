package no.turlink.app.ui.map

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import no.turlink.app.R
import no.turlink.app.follow.FollowState
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.RouteWords

/** Read the selected revision even while recording. Only an explicit request for photos needs the network. */
@Composable
internal fun FollowedDetails(
    state: FollowState,
    details: RouteShowcase,
    language: String,
) {
    val resources = LocalResources.current
    val words =
        remember(language, resources) {
            RouteWords(NumbersFormat.style(language)) { id, args -> resources.getString(id, *args) }
        }
    val story = details.story
    val summary = story.summary
    RouteShowcaseDialogs(details, refresh = null)
    RouteFold(
        icon = R.drawable.ic_web_info,
        title = stringResource(R.string.route_follow_details),
        line = (summary.totalM ?: summary.lengthM)?.let(words::distance),
        tag = "map-follow-details",
    ) {
        state.marked?.walker?.let { Text(listOfNotNull(madeBy(it), it.licence?.label).joinToString(" · ")) }
        story.notes?.let {
            SharedDate(it)
            Told(it, Modifier)
            RouteProfile(state.segments.firstOrNull(), details, words)
        }
        RoutePlaces(details)
        RouteCarousel(details, refresh = null)
    }
}
