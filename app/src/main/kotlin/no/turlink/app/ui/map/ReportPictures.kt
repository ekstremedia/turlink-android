package no.turlink.app.ui.map

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.contributions.PublicPhotos
import no.turlink.app.contributions.editor.preparePicture
import no.turlink.app.routes.MAX_REPORT_PHOTOS
import no.turlink.app.routes.ReportDraft
import no.turlink.app.routes.ReportPhoto
import no.turlink.app.routes.RouteReporting
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton

/** The system grants access to the chosen files only. Keep no URI or capture time on the draft. */
@Composable
internal fun ReportPictures(
    draft: ReportDraft,
    reporting: RouteReporting,
) {
    val resolver = LocalContext.current.contentResolver
    var picking by remember { mutableStateOf<ReportDraft?>(null) }
    val picker =
        rememberLauncherForActivityResult(PickMultipleVisualMedia(MAX_REPORT_PHOTOS)) { files ->
            val original = picking ?: return@rememberLauncherForActivityResult
            picking = null
            reporting.attach(original, files.size) { i ->
                withContext(Dispatchers.IO) {
                    val picture = preparePicture(resolver, files[i], emptyList())
                    ReportPhoto(picture.jpeg, picture.gps?.let { LonLatPoint(it.lon, it.lat) })
                }
            }
        }
    FramedButton(
        onClick = {
            picking = draft
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        },
        enabled = !draft.busy && draft.photos.size < MAX_REPORT_PHOTOS,
        modifier = Modifier.heightIn(min = 48.dp).testTag("route-report-photos"),
    ) { Text(stringResource(R.string.routes_community_photo_limit)) }
    Text(stringResource(R.string.routes_community_no_gps), style = MaterialTheme.typography.bodySmall)
    if (draft.photos.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        draft.photos.forEachIndexed { index, photo ->
            key(photo) {
                val label = stringResource(R.string.routes_community_remove_photo, index + 1)
                Box(
                    Modifier
                        .size(80.dp)
                        .clip(ButtonShape)
                        .testTag("route-report-remove-$index")
                        .clickable(enabled = !draft.busy, role = Role.Button, onClickLabel = label) { reporting.remove(photo) },
                ) {
                    PhotoImage("local", label, Modifier.size(80.dp)) { photo.jpeg }
                    Surface(Modifier.align(Alignment.TopEnd), shape = ButtonShape) { Text(" × ") }
                }
            }
        }
    }
}

/** The public report endpoints are anonymous, separate from the public route gallery and never cached. */
@Composable
internal fun PublishedReportPhotos(ids: List<String>) {
    if (ids.isEmpty()) return
    var selected by remember(ids) { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ids.forEachIndexed { index, id ->
            PhotoImage(
                id,
                stringResource(R.string.walk_editor_photo, index + 1, ids.size),
                Modifier.size(72.dp).clip(ButtonShape).testTag("route-report-photo-$id").clickable(role = Role.Button) {
                    selected = if (selected == id) null else id
                },
            ) { PublicPhotos.reportImage(id, true) }
        }
    }
    selected?.let { id ->
        PhotoImage(
            id,
            stringResource(R.string.walk_editor_photo, ids.indexOf(id) + 1, ids.size),
            Modifier.fillMaxWidth().height(240.dp),
            full = true,
        ) {
            PublicPhotos.reportImage(id, false)
        }
    }
}
