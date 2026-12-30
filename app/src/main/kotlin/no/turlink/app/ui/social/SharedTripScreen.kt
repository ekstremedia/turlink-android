package no.turlink.app.ui.social

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.ServerTrack
import no.turlink.app.trips.SharedLoad
import no.turlink.app.trips.SharedTrip
import no.turlink.app.trips.SharedTripLoader
import no.turlink.app.trips.shownHeights
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.BackArrow
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.map.MapColours
import no.turlink.app.ui.map.Profile
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular

/** What the screen shows of a code: still being read, or what reading it ended in. */
private sealed interface Reading {
    data object Busy : Reading

    data class Done(
        val load: SharedLoad,
    ) : Reading
}

/**
 * The trip a link points to (`shared-page`): the cut trip with its numbers, its line and its height profile, read with **no account and
 * no cookie**. A code that is withdrawn, expired, unknown, or of a trip that is not finished is one and the same "no longer available":
 * nothing here can tell them apart. The code is a secret that opens the trip: it is held only by the screen's owner (never saved, never
 * in a log), and the window is kept out of the recents.
 *
 * Walk the same trip follows the cut line (the map asks for the location permission first); the GPX is offered only where the share
 * allows it; See it in 3D opens the flyover of the same code.
 */
@Composable
fun SharedTripScreen(
    code: String,
    loader: SharedTripLoader,
    kept: SharedLoad?,
    onRead: (SharedLoad) -> Unit,
    onWalkSame: () -> Unit,
    onGpx: (SharedTrip) -> Unit,
    onFlyover: () -> Unit,
    onBack: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    // What was read before a rotation (kept in the view model's memory, never in saved state) is shown at once and not asked for again.
    var reading by remember { mutableStateOf<Reading>(kept?.let { Reading.Done(it) } ?: Reading.Busy) }
    val inFront = LocalInFront.current
    LaunchedEffect(code, attempt, inFront) {
        // A screen on its way out reads nothing, and a read it had begun stops with it.
        if (!inFront || (attempt == 0 && reading is Reading.Done)) return@LaunchedEffect
        reading = Reading.Busy
        val load = loader.load(code)
        onRead(load)
        reading = Reading.Done(load)
    }
    BackHandler(onBack = onBack)
    SecureWindow()

    TurLinkForestTheme {
        Surface(modifier = Modifier.fillMaxSize().testTag("shared-page"), color = MaterialTheme.colorScheme.background) {
            val gone = (reading as? Reading.Done)?.load == SharedLoad.Gone
            val page = Modifier.fillMaxSize().safeDrawingPadding()
            // The unavailable page scrolls below Back so that the contours reach both edges and the way back stays in sight.
            Column(
                modifier = if (gone) page else page.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(if (gone) Modifier.padding(start = 20.dp, top = 12.dp) else Modifier) {
                    BackArrow("shared-back", onBack)
                }
                when (val now = reading) {
                    Reading.Busy ->
                        Text(
                            stringResource(R.string.share_page_loading),
                            modifier = Modifier.testTag("shared-loading").semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    is Reading.Done ->
                        when (val load = now.load) {
                            SharedLoad.Gone -> Unavailable()
                            SharedLoad.Failed -> Failed { attempt++ }
                            is SharedLoad.Ready -> Trip(load.trip, onWalkSame, onGpx, onFlyover)
                        }
                }
            }
        }
    }
}

/** The one message for every dead code, below the same heart as the site's shared_trip.html. */
@Composable
private fun Unavailable() {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("shared-unavailable")) {
        val short = maxHeight <= 446.dp
        val width =
            if (short) {
                maxOf(288.dp, maxHeight * 0.65f)
            } else {
                maxOf(352.dp, (maxWidth * 1.44f).coerceIn(maxHeight * 0.65f, maxHeight * 0.85f))
            }
        val centre = maxHeight * if (short) 0.18f else 0.26f
        // Reserve the halo even when the words need the whole height, then let them scroll with the picture.
        val space = maxOf(if (short) 96.dp else 112.dp, centre + width * 0.13f + 12.dp)
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .contourHeart(width, centre)
                    .padding(horizontal = 20.dp)
                    .padding(top = space, bottom = if (short) 12.dp else 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 480.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 14.dp),
            ) {
                Text(
                    stringResource(R.string.share_page_unavailable_title),
                    modifier = Modifier.semantics { heading() },
                    style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(R.string.share_page_unavailable),
                    modifier = Modifier.widthIn(max = 300.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Failed(onRetry: () -> Unit) {
    Text(
        stringResource(R.string.share_page_failed),
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("shared-failed").semantics { liveRegion = LiveRegionMode.Polite },
    )
    FramedButton(onClick = onRetry, modifier = Modifier.accountButton().testTag("shared-retry")) {
        Text(stringResource(R.string.account_retry))
    }
}

/** The height profile of a shared trip: smoothed by the times its points have (R44). */
internal fun sharedProfile(track: ServerTrack): Numbers.Profile = Numbers.profile(track.shownHeights().filterNotNull())

@Composable
private fun Trip(
    trip: SharedTrip,
    onWalkSame: () -> Unit,
    onGpx: (SharedTrip) -> Unit,
    onFlyover: () -> Unit,
) {
    val style = NumbersFormat.style(appLanguage())
    val server = trip.trip
    AccountHeading(title = trip.name ?: stringResource(R.string.share_page_title), tag = "shared-title")
    trip.ownerName?.let { Text(stringResource(R.string.map_review_shared_by, it), modifier = Modifier.testTag("shared-owner")) }
    if (trip.hideEndsM > 0) {
        Text(
            stringResource(R.string.share_page_hidden_ends, trip.hideEndsM),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("shared-hidden-note"),
        )
    }
    if (trip.tooShort) {
        Text(stringResource(R.string.share_page_too_short), modifier = Modifier.testTag("shared-too-short"))
    } else {
        Route(server.track)
        val profile = remember(server.track) { sharedProfile(server.track) }
        // In the colour of the line over it, which is the trip's own here as on the web.
        Profile(profile, MapColours.Route, tag = "shared-profile")
        // The profile is drawn from the line the server thinned for the page: the web says so too.
        trip.simplified?.let {
            Text(
                stringResource(R.string.share_page_simplified, it.shown, it.total),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("shared-simplified"),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Figure(R.string.map_numbers_distance, server.distanceM?.let { NumbersFormat.distanceKm(it, style) } ?: DASH, "shared-distance")
            Figure(R.string.map_numbers_ascent, NumbersFormat.metres(server.ascentM, style), "shared-ascent")
            Figure(
                R.string.map_numbers_time,
                server.durationS?.let { NumbersFormat.runningTime((it * MS).toLong()) } ?: DASH,
                "shared-time",
            )
        }
        // Nothing to walk along when the cut line has fewer than two points.
        if (trip.walkable) {
            FramedButton(onClick = onWalkSame, modifier = Modifier.accountButton().testTag("shared-walk-same")) {
                Text(stringResource(R.string.share_page_walk_same))
            }
        }
        FramedButton(onClick = onFlyover, modifier = Modifier.accountButton().testTag("shared-flyover")) {
            Text(stringResource(R.string.share_page_flyover))
        }
        // The GPX only where the share allows it (the server refuses the rest in any case).
        if (trip.gpx) {
            FramedButton(onClick = { onGpx(trip) }, modifier = Modifier.accountButton().testTag("shared-gpx")) {
                Text(stringResource(R.string.share_page_gpx))
            }
        }
    }
}

@Composable
private fun Figure(
    label: Int,
    value: String,
    tag: String,
) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            tabular(value),
            style = MaterialTheme.typography.titleMedium.figures(),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag(tag),
        )
    }
}

/** The cut line, drawn to fit a square and keeping its shape ([Boxes.routeDrawing]); a picture, so it says what it is aloud. */
@Composable
private fun Route(track: ServerTrack) {
    val line = MapColours.Route
    val name = stringResource(R.string.share_page_route)
    val segments = remember(track) { segmentsOf(track) }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1.6f)
            .semantics { contentDescription = name }
            .testTag("shared-route"),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val units = DRAWING_UNITS
            val drawn = Boxes.routeDrawing(segments, units, DRAWING_PAD)
            val scale = minOf(size.width, size.height) / units.toFloat()
            val left = (size.width - units.toFloat() * scale) / 2
            for (segment in drawn) {
                val path = Path()
                segment.forEachIndexed { i, p ->
                    val at = Offset(left + p.x.toFloat() * scale, p.y.toFloat() * scale)
                    if (i == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
                }
                drawPath(path, line, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** The track as the segments the drawing takes: a new one begins at each index of `starts`. */
internal fun segmentsOf(track: ServerTrack): List<List<LonLatPoint>> {
    val points = track.lon.indices.map { LonLatPoint(track.lon[it], track.lat[it]) }
    if (points.size < 2) return emptyList()
    val starts = (listOf(0) + track.starts).filter { it in points.indices }.distinct().sorted()
    return starts.mapIndexed { i, from -> points.subList(from, starts.getOrNull(i + 1) ?: points.size) }
}

private const val DRAWING_UNITS = 300.0
private const val DRAWING_PAD = 12.0
private const val MS = 1000
private const val DASH = "–"
