package no.turlink.app.ui.map

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.contributions.PublicPhotos
import no.turlink.app.contributions.editor.placeLabel
import no.turlink.app.routes.RouteMessage
import no.turlink.app.routes.RoutePhoto
import no.turlink.app.routes.RoutePin
import no.turlink.app.routes.RouteStory
import no.turlink.app.routes.RouteTerrain
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.WalkerPlace
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.WebIcon
import java.util.Locale

/** The same preview drives the rows and the map. All choices disappear with this version of this route. */
internal class RouteShowcase(
    val story: RouteStory,
    private val locate: (LonLatPoint) -> Unit,
    private val read: suspend (String, String) -> List<RoutePhoto>? = { id, revision ->
        RoutesJson.photos(PublicPhotos.list(id, revision))
    },
    val image: suspend (String, Boolean) -> ByteArray = PublicPhotos::image,
) {
    val places = story.notes?.places.orEmpty()

    /** One profile per part, valid for this preview only and retained when its card grows. */
    var terrain by mutableStateOf<Map<Int?, RouteTerrain>>(emptyMap())
    var requested by mutableStateOf(false)
    var collapsed by mutableStateOf(false)
    var cardBounds by mutableStateOf(Rect.Zero)
    var selectedPhoto by mutableStateOf<String?>(null)
    var pointedPhoto by mutableStateOf<String?>(null)
    var message by mutableStateOf<RouteMessage?>(null)
    var messages by mutableStateOf(emptyList<RouteMessage>())
    var place by mutableStateOf<WalkerPlace?>(null)
    var cursor by mutableStateOf<LonLatPoint?>(null)
    var album by mutableStateOf<Album?>(null)
    var photos by mutableStateOf<List<RoutePhoto>?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var attempt by mutableIntStateOf(0)
    var stale by mutableStateOf(false)
        private set

    class Album(
        val entries: List<RoutePhoto>,
        val first: Int,
    )

    val placedPhotos by derivedStateOf {
        // A place shows its own pictures. Only pull one out when Highlight or Show on map explicitly requests it.
        val highlighted = pointedPhoto ?: selectedPhoto
        photos.orEmpty().filter { it.at != null && (it.kind == null || it.id == highlighted) }
    }

    val pins by derivedStateOf {
        if (collapsed) {
            emptyList()
        } else {
            places.mapIndexed {
                index,
                place,
                ->
                RoutePin(place.at, RoutePin.Kind.ofPlace(place.kind), "place-$index")
            }
        }
    }

    suspend fun load() {
        if (photos != null) return
        failed = false
        try {
            photos = withContext(Dispatchers.IO) { read(story.summary.id, story.revision) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ContributionFailure) {
            stale = failure.status == 409
        } catch (_: Exception) {
            // The preview and all its places still work without a gallery.
        }
        failed = photos == null
    }

    fun press(key: String): Boolean {
        if (key.startsWith("report-")) {
            val id = key.removePrefix("report-").toIntOrNull() ?: return false
            message = messages.getOrNull(id)?.takeIf { it.at != null } ?: return false
            return true
        }
        val index = key.removePrefix("place-").toIntOrNull()
        if (collapsed && index != null) return false
        if (index != null) {
            place = places.getOrNull(index) ?: return false
        } else {
            val all = photos ?: return false
            val start = all.indexOfFirst { it.id == key }
            if (start < 0) return false
            album = Album(all, start)
        }
        return true
    }

    fun show(
        at: LonLatPoint,
        photo: RoutePhoto? = null,
    ) {
        selectedPhoto = photo?.id
        place = null
        album = null
        cursor = null
        locate(at)
    }
}

/** Own the gallery for the entire selection. A lazy row may never enter composition on a short phone. */
@Composable
internal fun SelectedRoutePhotos(
    details: RouteShowcase,
    messages: List<RouteMessage>,
    collapsed: Boolean,
    refresh: () -> Unit,
) {
    LaunchedEffect(details, collapsed, messages) {
        if (!collapsed) details.requested = true
        details.collapsed = collapsed
        details.messages = if (collapsed) emptyList() else messages
        if (details.message !in details.messages) details.message = null
        if (collapsed) {
            details.place = null
            details.cursor = null
        }
    }
    RouteShowcaseDialogs(details, refresh)
}

/** A place opened from the list or its map sign, with the gallery on top when a picture was chosen. */
@Composable
internal fun RouteShowcaseDialogs(
    details: RouteShowcase,
    refresh: (() -> Unit)?,
) {
    if (details.requested) LaunchedEffect(details, details.attempt) { details.load() }
    val place = details.place
    val album = details.album
    if (album != null) {
        RouteGallery(album, details)
    } else if (details.message != null) {
        ReportDetail(details.message!!) { details.message = null }
    } else if (place != null) {
        val kind = stringResource(placeLabel(place.kind))
        val close = { details.place = null }
        AppDialog(
            title = place.name ?: kind,
            tag = "route-place-dialog",
            onDismiss = close,
            answers = {
                DialogAnswer(stringResource(R.string.route_place_show), "route-place-zoom", { details.show(place.at) }, main = true)
                DialogAnswer(stringResource(R.string.map_live_close), "route-place-close", close)
            },
        ) {
            if (place.name != null) Text(kind)
            place.note?.let { Text(it) }
            Text(String.format(Locale.ROOT, "%.5f, %.5f", place.at.lat, place.at.lon), style = MaterialTheme.typography.bodySmall)
            RouteCarousel(details, refresh, place)
        }
    }
}

/** List and map use the same signs, names and actions. The zoom shortcut does not open a dialog first. */
@Composable
internal fun RoutePlaces(details: RouteShowcase) {
    val places = details.places
    if (places.isEmpty()) return
    val names = places.map { it.name ?: stringResource(placeLabel(it.kind)) }
    val title =
        if (places.size == 1) {
            stringResource(R.string.route_places_one)
        } else {
            stringResource(R.string.route_places_count, places.size.toString())
        }
    RouteFold(
        icon = R.drawable.ic_web_locate,
        title = title,
        line = names.joinToString(", "),
        tag = "route-places",
    ) {
        places.forEachIndexed { index, place ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("route-place-open")
                        .clickable(role = Role.Button) { details.place = place },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val density = LocalDensity.current.density
                    val sign = remember(place.kind, density) { pinBitmap(RoutePin.Kind.ofPlace(place.kind), density).asImageBitmap() }
                    Image(sign, null, Modifier.size(30.dp))
                    Text(names[index])
                }
                val label = stringResource(R.string.route_place_locate, names[index])
                IconButton(
                    onClick = { details.show(place.at) },
                    modifier = Modifier.testTag("route-place-locate").semantics { contentDescription = label },
                ) { WebIcon(R.drawable.ic_web_locate) }
            }
        }
    }
}
