package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.map.contours.DemContours
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.terrainProfile

/** One job for the visible route and part. Opening the same card or loading its photos leaves the job alone. */
@Composable
internal fun RouteElevation(
    open: OpenRoute,
    showcase: RouteShowcase,
    source: DemContours,
) {
    val route = open.looked ?: return
    val part = open.part
    LaunchedEffect(showcase, part, source) {
        if (part in showcase.terrain) return@LaunchedEffect
        val heights = withContext(Dispatchers.Default) { terrainProfile(route, source::terrainTile) }
        if (heights != null) showcase.terrain += part to heights
    }
}

/** The duration uses the same units in the route card and the opened route. */
@Composable
internal fun routeDuration(
    minutes: Int,
    words: RouteWords,
): String =
    if (minutes < 60) {
        stringResource(R.string.units_duration_minutes, words.count(minutes))
    } else {
        stringResource(R.string.units_duration_hours, words.count(minutes / 60), words.count(minutes % 60))
    }
