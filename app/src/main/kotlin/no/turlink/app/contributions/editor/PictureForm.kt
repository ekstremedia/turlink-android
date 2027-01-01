package no.turlink.app.contributions.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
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
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.Route
import no.turlink.app.ui.map.PhotoImage
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.tabular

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
        PictureForm(
            walk,
            line,
            draft,
            photo.placeId,
            busy,
            { draft = it },
            image = { PhotoImage(photo.id, label, it, full = true, shape = ButtonShape) { api.image(photo.id, false) } },
        ) { ready ->
            FramedButton(
                remove,
                Modifier.weight(1.2f).fillMaxHeight().testTag("walk-photo-delete"),
                enabled = !busy,
                danger = true,
                contentPadding = actionPadding,
            ) {
                Text(stringResource(R.string.walk_editor_remove_photo), textAlign = TextAlign.Center)
            }
            if (photo.placeId == null) {
                MainButton(
                    { save(draft) },
                    Modifier.weight(1f).fillMaxHeight().testTag("walk-photo-place"),
                    enabled = ready && draft != page.original,
                    contentPadding = actionPadding,
                ) {
                    Text(stringResource(R.string.account_save))
                }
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
            val picture = ready
            if (picture == null) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (failed) {
                            Text(stringResource(R.string.walk_editor_invalid), color = MaterialTheme.colorScheme.error)
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    if (size > 1) SkipPicture(skip, busy, Modifier.fillMaxWidth())
                }
            } else {
                PictureForm(
                    walk,
                    line,
                    pin,
                    place?.id,
                    busy,
                    { pin = it },
                    image = { PhotoImage("picked-$index", label, it, full = true, shape = ButtonShape) { picture.jpeg } },
                    showMetadata = true,
                ) { enabled ->
                    if (size > 1) SkipPicture(skip, busy, Modifier.weight(0.8f).fillMaxHeight())
                    MainButton(
                        { send(picture, pin) },
                        Modifier.weight(1.2f).fillMaxHeight().testTag("walk-photo-upload"),
                        enabled,
                        contentPadding = actionPadding,
                    ) {
                        Text(stringResource(R.string.walk_editor_upload), textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

private val actionPadding = PaddingValues(8.dp)

@Composable
private fun SkipPicture(
    skip: () -> Unit,
    busy: Boolean,
    modifier: Modifier,
) {
    FramedButton(skip, modifier.testTag("walk-photo-skip"), enabled = !busy, contentPadding = actionPadding) {
        Text(stringResource(R.string.walk_editor_skip), textAlign = TextAlign.Center)
    }
}

/** A map tap can search a whole walk. Do not save the previous pin while that search is running. */
@Composable
private fun PictureForm(
    walk: SavedWalk,
    line: Route?,
    pin: PhotoPin?,
    placeId: String?,
    busy: Boolean,
    set: (PhotoPin?) -> Unit,
    image: @Composable (Modifier) -> Unit,
    showMetadata: Boolean = false,
    actions: @Composable RowScope.(Boolean) -> Unit,
) {
    val place = walk.places.firstOrNull { it.id == placeId }
    var pending by remember { mutableStateOf(false) }
    var tap by remember { mutableStateOf<LatLon?>(null) }
    LaunchedEffect(tap, line) {
        val at = tap ?: return@LaunchedEffect
        if (line == null) return@LaunchedEffect
        val snapped = withContext(Dispatchers.Default) { line.photoPinAt(at) }
        // A slider move or Remove pin can supersede this tap before recomposition cancels the job.
        if (tap == at) {
            set(snapped)
            tap = null
        }
    }
    val pick: ((LatLon) -> Unit)? =
        if (placeId == null && line != null) {
            { if (!busy) tap = it }
        } else {
            null
        }
    PictureLayout(
        showMetadata = showMetadata,
        preview = { modifier, compact ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                image(Modifier.fillMaxWidth().weight(1f))
                val map = if (compact) Modifier.height(140.dp) else Modifier.weight(1f)
                WalkMap(
                    walk.points,
                    listOfNotNull(pin?.at),
                    map.fillMaxWidth().clip(ButtonShape).testTag("walk-photo-map"),
                    onGesturePending = { pending = it },
                    pinKind = place?.kind,
                    onPick = pick,
                )
            }
        },
        details = {
            if (placeId != null) {
                place?.let { Text(it.title(), style = MaterialTheme.typography.titleMedium) }
                Text(stringResource(R.string.walk_editor_fixed))
            } else {
                PicturePin(line, pin, busy || pending) {
                    tap = null
                    set(it)
                }
            }
        },
        actions = { actions(!busy && !pending && tap == null) },
    )
}

@Composable
private fun CameraNotice(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.walk_editor_metadata),
        modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** On short phones scroll the preview and controls together, keeping the camera notice above Upload. */
@Composable
private fun PictureLayout(
    showMetadata: Boolean,
    preview: @Composable (Modifier, Boolean) -> Unit,
    details: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
        val sideBySide = maxWidth >= 512.dp && maxWidth > maxHeight + 32.dp
        val inset = Modifier.padding(horizontal = 16.dp)
        if (!sideBySide && maxHeight < 520.dp) {
            // Reserve a line of controls, a slider and an action, plus two lines for the notice at standard text size.
            val controlsHeight = 48.dp * 3 + 8.dp + if (showMetadata) 40.dp else 0.dp
            val previewHeight = (maxHeight - controlsHeight).coerceIn(236.dp, 300.dp)
            Column(Modifier.fillMaxSize()) {
                // Put the inset inside the scroll area. Both side margins scroll even beside a map that owns its drags.
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .then(inset),
                ) {
                    preview(Modifier.fillMaxWidth().height(previewHeight), true)
                    details()
                }
                if (showMetadata) CameraNotice(inset)
                PictureActions(inset.padding(top = 8.dp), actions)
            }
        } else {
            // Keep the notice above the action. At very large scales in landscape, let it lead the scroll area.
            val scrollNotice = sideBySide && maxHeight < 320.dp && LocalDensity.current.fontScale > 1.3f
            val detailsHeight = maxHeight * 0.30f
            Row(inset.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (sideBySide) preview(Modifier.weight(1f).fillMaxHeight(), false)
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!sideBySide) preview(Modifier.fillMaxWidth().weight(1f), false)
                    val space = if (sideBySide) Modifier.weight(1f) else Modifier.heightIn(max = detailsHeight)
                    Column(space.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        if (showMetadata && scrollNotice) CameraNotice(Modifier.padding(bottom = 8.dp))
                        details()
                    }
                    if (showMetadata && !scrollNotice) CameraNotice()
                    PictureActions(Modifier, actions)
                }
            }
        }
    }
}

@Composable
private fun PictureActions(
    modifier: Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = actions,
    )
}

@Composable
private fun PicturePin(
    line: Route?,
    pin: PhotoPin?,
    busy: Boolean,
    set: (PhotoPin?) -> Unit,
) {
    val status =
        when (pin?.method) {
            "gps" -> R.string.walk_editor_gps
            "time" -> R.string.walk_editor_time
            "manual" -> R.string.walk_editor_manual
            else -> if (line != null) R.string.walk_editor_slide else R.string.walk_editor_unplaced
        }
    val lookup = pin?.takeIf { it.along == null }?.at
    val original by produceState<Double?>(null, line, lookup) {
        value =
            if (line != null && lookup != null) {
                withContext(Dispatchers.Default) { line.locate(lookup.lat, lookup.lon, null).alongM }
            } else {
                null
            }
    }
    val distance = if (pin == null) null else pin.along ?: original
    val style = NumbersFormat.style(AppLocale.of(LocalConfiguration.current).tag)
    val km = distance?.let { NumbersFormat.distanceKm(it, style) }
    val method = stringResource(status)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val buttonWidth = maxWidth * 0.42f
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tabular(if (km == null) method else "$method · $km"),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (pin != null) {
                TextButton(
                    { set(null) },
                    Modifier.widthIn(max = buttonWidth).testTag("walk-photo-unpin"),
                    enabled = !busy,
                    contentPadding = actionPadding,
                ) { Text(stringResource(R.string.walk_editor_unpin), textAlign = TextAlign.Center) }
            }
        }
    }
    if (line != null) {
        val hint = stringResource(R.string.walk_editor_slide)
        val state = km ?: stringResource(R.string.walk_editor_unplaced)
        Slider(
            value = ((distance ?: 0.0) / line.lengthM).toFloat(),
            onValueChange = {
                val along = it * line.lengthM
                set(PhotoPin(line.at(along), "manual", along))
            },
            enabled = !busy,
            modifier =
                Modifier.fillMaxWidth().testTag("walk-photo-slider").semantics {
                    contentDescription = hint
                    stateDescription = state
                },
        )
    }
}
