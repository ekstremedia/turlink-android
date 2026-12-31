package no.turlink.app.contributions.editor

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.contributions.ContributionApi
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.contributions.SavedWalk
import no.turlink.app.contributions.WalkMap
import no.turlink.app.contributions.WalkPhoto
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.ui.map.PhotoImage
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.WebIcon
import java.util.UUID

/** A picker grant belongs to this visit. Never save it or an unfinished position into a Bundle. */
internal sealed interface Page {
    data object List : Page

    class Place(
        val place: WalkPlace?,
        start: LatLon,
    ) : Page {
        val draft = mutableStateOf(place ?: WalkPlace(UUID.randomUUID().toString(), "other", start, "", "", false, false, 0.0))
        val placed = mutableStateOf(place != null)

        /** Like the server, measure directly to each end even for a marker off the line. */
        fun move(
            at: LatLon,
            points: kotlin.collections.List<WalkPoint>,
        ) {
            val edge = minOf(Geodesy.between(at, points.first().at), Geodesy.between(at, points.last().at))
            draft.value = draft.value.copy(at = at, edge = edge, showNearEnds = false)
            placed.value = true
        }

        fun canShowNearEnds(hideEndsM: Int) = placed.value && !draft.value.onlyForMe && draft.value.edge < hideEndsM

        fun setPrivate(onlyForMe: Boolean) {
            draft.value = draft.value.copy(onlyForMe = onlyForMe, showNearEnds = false)
        }
    }

    class Photo(
        val photo: WalkPhoto,
    ) : Page {
        val original = photo.at?.let { PhotoPin(it, photo.method ?: "manual") }
        val draft = mutableStateOf(original)
    }

    class Picked(
        val items: kotlin.collections.List<Uri>,
        val place: WalkPlace?,
        val index: Int,
    ) : Page {
        val ready = mutableStateOf<NewPicture?>(null)
        val pin = mutableStateOf<PhotoPin?>(null)
    }
}

/** One write at a time. Read back uncertain writes before a second POST could create a duplicate. */
internal class WalkEditorState(
    private val scope: CoroutineScope,
) {
    var page by mutableStateOf<Page>(Page.List)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<Int?>(null)
    var deleting by mutableStateOf(false)
    var target: String? = null
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        target = null
        deleting = false
        open(Page.List)
    }

    fun open(next: Page) {
        error = null
        page = next
    }

    fun write(
        reload: () -> Unit,
        next: Page = Page.List,
        action: suspend () -> Unit,
    ) {
        if (busy) return
        busy = true
        error = null
        job =
            scope.launch {
                try {
                    action()
                    open(next)
                    if (next == Page.List) reload()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: HiddenPicture) {
                    error = R.string.walk_editor_hidden
                } catch (e: Exception) {
                    val status = (e as? ContributionFailure)?.status ?: 0
                    when (status) {
                        429 -> error = R.string.walk_editor_busy
                        422 -> error = R.string.walk_editor_failed
                        else -> {
                            open(Page.List)
                            error = if (status in listOf(404, 409, 412)) R.string.walk_editor_stale else R.string.walk_editor_unknown
                            reload()
                        }
                    }
                } finally {
                    busy = false
                }
            }
    }
}

/** Always read the current zones, even for a previously allowed marker. */
internal suspend fun ContributionApi.savePlace(
    walkId: String,
    place: WalkPlace,
) {
    checkPositions(zones(), place.at)
    request("PUT", "trips/$walkId/places/${place.id}", place.body())
}

/** Edit places on the owner's saved walk and choose photos from the system picker. */
@Composable
internal fun WalkEditor(
    walk: SavedWalk,
    hideEndsM: Int,
    api: ContributionApi,
    reload: () -> Unit,
    back: () -> Unit,
    editor: WalkEditorState,
) {
    val list = rememberLazyListState()
    val page = editor.page
    val busy = editor.busy

    fun leave() {
        if (editor.busy) return
        if (page == Page.List) {
            back()
        } else {
            editor.open(Page.List)
            if (page is Page.Picked) reload()
        }
    }
    BackHandler { leave() }
    val picker =
        rememberLauncherForActivityResult(PickMultipleVisualMedia(30)) { items ->
            val target = editor.target
            editor.target = null
            if (items.isNotEmpty()) {
                val place = walk.places.firstOrNull { it.id == target }
                when {
                    // A result delivered after losing the target must not silently upload a marker photo as an ordinary photo.
                    (target != "" && place == null) -> editor.error = R.string.walk_editor_stale
                    walk.photos.size + items.size > 30 -> editor.error = R.string.walk_editor_full
                    else -> editor.open(Page.Picked(items, place, 0))
                }
            }
        }

    fun pick(place: WalkPlace?) {
        editor.target = place?.id.orEmpty()
        try {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            editor.target = null
            editor.error = R.string.walk_editor_invalid
        }
    }
    Column(Modifier.fillMaxSize().testTag("walk-editor")) {
        // The keyboard takes Back first. Leave its header space to the focused field on short screens.
        if (page !is Page.Place || !WindowInsets.isImeVisible) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(::leave, Modifier.testTag("walk-editor-back"), enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.account_back))
                }
                val title =
                    when (page) {
                        Page.List -> walk.name
                        is Page.Place -> {
                            val label = if (page.place == null) R.string.walk_editor_add_place else R.string.walk_editor_edit_place
                            stringResource(label)
                        }
                        is Page.Photo -> stringResource(R.string.walk_editor_photo, walk.photos.indexOf(page.photo) + 1, walk.photos.size)
                        is Page.Picked -> stringResource(R.string.walk_editor_photo, page.index + 1, page.items.size)
                    }
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (page == Page.List) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        editor.error?.let {
            Text(
                stringResource(it),
                Modifier.padding(horizontal = 16.dp).testTag("walk-editor-error").semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
        }
        when (page) {
            Page.List -> EditorOverview(walk, api, list, editor::open, ::pick)
            is Page.Place ->
                PlaceForm(walk, page, hideEndsM, busy, { editor.deleting = true }) { place ->
                    editor.write(reload) { api.savePlace(walk.id, place) }
                }
            is Page.Photo ->
                SavedPicture(walk, page, api, busy, { editor.deleting = true }) { pin ->
                    editor.write(reload) {
                        if (pin != null) checkPositions(api.zones(), page.photo.gps, pin.at)
                        api.request("PUT", "route-photos/${page.photo.id}", pinBody(pin))
                    }
                }
            is Page.Picked -> {
                val next = if (page.index < page.items.lastIndex) Page.Picked(page.items, page.place, page.index + 1) else Page.List
                PickedPicture(
                    walk,
                    page,
                    busy,
                    skip = {
                        editor.open(next)
                        if (next == Page.List) reload()
                    },
                    send = { picture, pin ->
                        editor.write(reload, next) {
                            uploadPicture(api, walk, picture, pin, page.place)
                        }
                    },
                )
            }
        }
    }
    if (editor.deleting) {
        ConfirmRemoval(page is Page.Photo, { editor.deleting = false }) {
            editor.deleting = false
            val path =
                when (page) {
                    is Page.Photo -> "route-photos/${page.photo.id}"
                    is Page.Place -> "trips/${walk.id}/places/${requireNotNull(page.place).id}"
                    else -> return@ConfirmRemoval
                }
            editor.write(reload) { api.request("DELETE", path) }
        }
    }
}

@Composable
private fun EditorOverview(
    walk: SavedWalk,
    api: ContributionApi,
    list: LazyListState,
    open: (Page) -> Unit,
    pick: (WalkPlace?) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        state = list,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.walk_editor_title), style = MaterialTheme.typography.headlineSmall)
        }
        item {
            val pins = remember(walk) { walk.places.map { it.at } + walk.photos.mapNotNull { it.at } }
            WalkMap(walk.points, pins, Modifier.fillMaxWidth().height(190.dp))
        }
        item {
            Text(
                stringResource(R.string.walk_editor_photos),
                Modifier.testTag("walk-photos"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.walk_editor_added), style = MaterialTheme.typography.bodyMedium)
        }
        item {
            Album(walk.photos.filter { it.placeId == null }, api) { open(Page.Photo(it)) }
            if (walk.photos.size < 30) {
                MainButton({ pick(null) }, Modifier.fillMaxWidth().testTag("walk-photo-add")) {
                    Text(stringResource(R.string.walk_editor_add_photo))
                }
            } else {
                Text(stringResource(R.string.walk_editor_full))
            }
        }
        item {
            Text(
                stringResource(R.string.walk_editor_places),
                Modifier.testTag("walk-places"),
                style = MaterialTheme.typography.titleMedium,
            )
            if (walk.places.size < 50) {
                FramedButton(
                    { open(Page.Place(null, walk.points.first().at)) },
                    Modifier.fillMaxWidth().testTag("walk-place-add"),
                    enabled = walk.points.size > 1,
                ) {
                    Text(stringResource(R.string.walk_editor_add_place))
                }
            } else {
                Text(stringResource(R.string.walk_editor_limit))
            }
        }
        items(walk.places, key = { it.id }) { place ->
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .testTag("walk-place-${place.id}")
                    .clickable { open(Page.Place(place, place.at)) }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlaceIcon(place.kind)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(place.title(), style = MaterialTheme.typography.titleMedium)
                    if (place.note.isNotBlank()) Text(place.note, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (place.onlyForMe) {
                        Text(stringResource(R.string.walk_editor_private), style = MaterialTheme.typography.labelMedium)
                    }
                }
                WebIcon(R.drawable.ic_web_chevron_right)
            }
            Album(walk.photos.filter { it.placeId == place.id }, api, "walk-place-photo") { open(Page.Photo(it)) }
            if (walk.photos.size < 30) {
                TextButton({ pick(place) }, Modifier.testTag("walk-place-photos-${place.id}")) {
                    Text(stringResource(R.string.walk_editor_add_photo))
                }
            }
        }
    }
}

@Composable
private fun Album(
    photos: List<WalkPhoto>,
    api: ContributionApi,
    prefix: String = "walk-photo",
    show: (WalkPhoto) -> Unit,
) {
    if (photos.isEmpty()) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        itemsIndexed(photos, key = { _, photo -> photo.id }) { index, photo ->
            PhotoImage(
                photo.id,
                stringResource(R.string.walk_editor_photo, index + 1, photos.size),
                Modifier
                    .size(108.dp)
                    .clip(ButtonShape)
                    .clickable { show(photo) }
                    .testTag("$prefix-${photo.id}"),
            ) { api.image(photo.id, true) }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ConfirmRemoval(
    photo: Boolean,
    cancel: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = cancel,
        text = { Text(stringResource(if (photo) R.string.walk_editor_ask_photo else R.string.walk_editor_ask_place)) },
        confirmButton = {
            MainButton(confirm, Modifier.testTag("walk-editor-confirm"), danger = true) {
                Text(stringResource(if (photo) R.string.walk_editor_remove_photo else R.string.walk_editor_remove_place))
            }
        },
        dismissButton = {
            TextButton(cancel, Modifier.testTag("walk-editor-cancel")) { Text(stringResource(R.string.account_cancel)) }
        },
    )
}
