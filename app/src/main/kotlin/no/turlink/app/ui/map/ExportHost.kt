package no.turlink.app.ui.map

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext

/**
 * Writes the person's own GPX where the person says: the system's document picker (`CreateDocument`) gives the place, and nothing is
 * written until it does. Composed at the root of the app, so that an export asked for on any screen (the map's finder, the finish
 * dialog, the guest warning, the account's delete screen) finds a launcher. The file is the originals, hidden fixes included, and
 * goes nowhere but the chosen document (R19, R24).
 */
@Composable
fun ExportHost(model: MapScreenModel) {
    val context = LocalContext.current
    // The file waits in the model, which outlives a recreation of the activity (a rotation while the picker is open). Without it the
    // picker would give a document and no text to put in it. If the process itself died meanwhile the request is lost: the document
    // the picker made is then removed, never left empty, and the person is told.
    val saver =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
            if (uri == null) {
                model.takeExport()
                return@rememberLauncherForActivityResult
            }
            val request = model.takeExport()
            if (request == null) {
                discard(context, uri)
                model.exported(false)
            } else {
                model.exported(write(context, uri, request.text))
            }
        }
    LaunchedEffect(model) {
        model.exports.collect { saver.launch(it.fileName) }
    }
}

/** Removes the empty document the picker made for a request that is gone; a provider that cannot delete leaves it, nothing more. */
private fun discard(
    context: Context,
    uri: Uri,
) {
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
}

private fun write(
    context: Context,
    uri: Uri,
    text: String,
): Boolean =
    runCatching {
        val stream = context.contentResolver.openOutputStream(uri)
        stream?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
    }.getOrDefault(false)
