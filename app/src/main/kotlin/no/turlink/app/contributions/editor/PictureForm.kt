package no.turlink.app.contributions.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.contributions.ContributionApi
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.contributions.SavedWalk
import no.turlink.app.contributions.WalkMap
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.Route
import no.turlink.app.ui.map.PhotoImage
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton

/** Check the source and final pin again at send time. Never retry a POST on an uncertain answer. */
internal suspend fun uploadPicture(
    api: ContributionApi,
    walk: SavedWalk,
    picture: NewPicture,
    pin: PhotoPin?,
    place: WalkPlace?,
) {
    val body = withContext(Dispatchers.Default) { picture.body(walk.revision, pin, place) }
    checkPositions(api.zones(), picture.gps, picture.source, place?.at ?: pin?.at)
    val answer = api.request("POST", "route-photos/for/trip/${walk.id}", body)
    if (answer.optString("id").isBlank() || (place != null && answer.optString("place_id") != place.id)) throw ContributionFailure(0)
}

@Composable
private fun Measured(
    walk: SavedWalk,
    content: @Composable (Route?) -> Unit,
) {
    // A stationary walk has a null line. Distinguish it from a walk we have not yet measured.
    val result by produceState<Result<Route?>?>(null, walk.points) {
        value = Result.success(withContext(Dispatchers.Default) { photoLine(walk.points) })
    }
    if (result == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        content(result?.getOrNull())
    }
}

/** A saved pin can move or be cleared. A place photo follows its marker instead. */
@Composable
internal fun SavedPicture(
    walk: SavedWalk,
    page: Page.Photo,
    api: ContributionApi,
    busy: Boolean,
    remove: () -> Unit,
    save: (PhotoPin?) -> Unit,
) {
    Measured(walk) { line ->
        val photo = page.photo
        var draft by page.draft
        val label = stringResource(R.string.walk_editor_photo, walk.photos.indexOf(photo) + 1, walk.photos.size)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, style = MaterialTheme.typography.titleLarge)
            PhotoImage(photo.id, label, Modifier.fillMaxWidth().height(292.dp), full = true) { api.image(photo.id, false) }
            PicturePin(walk, line, draft, photo.placeId, busy) { draft = it }
            if (photo.placeId == null) {
                MainButton(
                    { save(draft) },
                    Modifier.fillMaxWidth().testTag("walk-photo-place"),
                    enabled = !busy && draft != page.original,
                ) {
                    Text(stringResource(R.string.account_save))
                }
            }
            FramedButton(remove, Modifier.fillMaxWidth().testTag("walk-photo-delete"), enabled = !busy, danger = true) {
                Text(stringResource(R.string.walk_editor_remove_photo))
            }
        }
    }
}

/** Keep a single decoded photo in flight and ask before sending the camera metadata. */
@Composable
internal fun PickedPicture(
    walk: SavedWalk,
    page: Page.Picked,
    busy: Boolean,
    skip: () -> Unit,
    send: (NewPicture, PhotoPin?) -> Unit,
) {
    val index = page.index
    val size = page.items.size
    val uri = page.items[index]
    val place = page.place
    val resolver = LocalContext.current.contentResolver
    Measured(walk) { line ->
        key(index) {
            var ready by page.ready
            var failed by remember { mutableStateOf(false) }
            var pin by page.pin
            LaunchedEffect(uri, line) {
                if (ready != null) return@LaunchedEffect
                try {
                    val photo = withContext(Dispatchers.IO) { preparePicture(resolver, uri, walk.points) }
                    pin =
                        if (place != null) {
                            PhotoPin(place.at, "manual")
                        } else {
                            withContext(Dispatchers.Default) {
                                guessPin(
                                    line,
                                    photo.source,
                                    photo.gps != null,
                                )
                            }
                        }
                    ready = photo
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
            }
            val label = stringResource(R.string.walk_editor_photo, index + 1, size)
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(label, style = MaterialTheme.typography.titleLarge)
                val picture = ready
                when {
                    failed -> Text(stringResource(R.string.walk_editor_invalid), color = MaterialTheme.colorScheme.error)
                    picture == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        PhotoImage("picked-$index", label, Modifier.fillMaxWidth().height(200.dp), full = true) { picture.jpeg }
                        PicturePin(walk, line, pin, place?.id, busy) { pin = it }
                        Text(stringResource(R.string.walk_editor_metadata), style = MaterialTheme.typography.bodyMedium)
                        MainButton({ send(picture, pin) }, Modifier.fillMaxWidth().testTag("walk-photo-upload"), !busy) {
                            Text(stringResource(R.string.walk_editor_upload))
                        }
                    }
                }
                if (size > 1) {
                    TextButton(
                        skip,
                        Modifier.testTag("walk-photo-skip"),
                        enabled = !busy,
                    ) { Text(stringResource(R.string.walk_editor_skip)) }
                }
            }
        }
    }
}

@Composable
private fun PicturePin(
    walk: SavedWalk,
    line: Route?,
    pin: PhotoPin?,
    placeId: String?,
    busy: Boolean,
    set: (PhotoPin?) -> Unit,
) {
    WalkMap(walk.points, listOfNotNull(pin?.at), Modifier.fillMaxWidth().height(195.dp))
    if (placeId != null) {
        walk.places.firstOrNull { it.id == placeId }?.let { Text(it.title(), style = MaterialTheme.typography.titleMedium) }
        Text(stringResource(R.string.walk_editor_fixed))
        return
    }
    val status =
        when (pin?.method) {
            "gps" -> R.string.walk_editor_gps
            "time" -> R.string.walk_editor_time
            "manual" -> R.string.walk_editor_manual
            else -> R.string.walk_editor_unplaced
        }
    Text(stringResource(status))
    if (line != null) {
        val hint = stringResource(R.string.walk_editor_slide)
        val style = NumbersFormat.style(AppLocale.of(LocalConfiguration.current).tag)
        val lookup = pin?.takeIf { it.along == null }?.at
        val original by produceState<Double?>(null, line, lookup) {
            value =
                lookup?.let {
                    withContext(Dispatchers.Default) { line.locate(it.lat, it.lon, null).alongM }
                }
        }
        val distance = if (pin == null) null else pin.along ?: original
        if (distance != null) Text(NumbersFormat.distanceKm(distance, style))
        Text(hint, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = ((distance ?: 0.0) / line.lengthM).toFloat(),
            onValueChange = {
                val along = it * line.lengthM
                set(PhotoPin(line.at(along), "manual", along))
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("walk-photo-slider").semantics { contentDescription = hint },
        )
    }
    if (pin != null) {
        TextButton(
            { set(null) },
            Modifier.testTag("walk-photo-unpin"),
            enabled = !busy,
        ) { Text(stringResource(R.string.walk_editor_unpin)) }
    }
}
