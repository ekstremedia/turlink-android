package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import org.aomedia.avif.android.AvifDecoder
import java.nio.ByteBuffer

/** A single photo. Only the visible row or page holds the decoded bitmap. A change of account or photo discards it immediately. */
@Composable
internal fun PhotoImage(
    key: String,
    description: String,
    modifier: Modifier = Modifier,
    full: Boolean = false,
    shape: Shape? = null,
    load: suspend () -> ByteArray?,
) {
    var bitmap by remember(key, full) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(key, full) { mutableStateOf(false) }
    var attempt by remember(key, full) { mutableIntStateOf(0) }
    LaunchedEffect(key, full, attempt) {
        failed = false
        bitmap =
            try {
                withContext(Dispatchers.IO) { load()?.let { decodeRoutePhoto(it, full) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        failed = bitmap == null
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val ready = bitmap
        when {
            ready != null ->
                Image(
                    ready.asImageBitmap(),
                    description,
                    // Clip the displayed picture itself, including when the frame is wider than a portrait.
                    if (full &&
                        shape != null
                    ) {
                        Modifier.aspectRatio(ready.width.toFloat() / ready.height).clip(shape)
                    } else {
                        Modifier.fillMaxSize()
                    },
                    contentScale = if (full) ContentScale.Fit else ContentScale.Crop,
                )
            failed ->
                TextButton(onClick = { attempt++ }, modifier = Modifier.testTag("route-photo-retry")) {
                    Text(stringResource(R.string.route_photos_retry))
                }
            else -> CircularProgressIndicator(Modifier.size(24.dp))
        }
    }
}

/** Both TurLink sizes are at most 2048 pixels long. Load the native codec only when Android cannot read AVIF itself. */
internal fun decodeRoutePhoto(
    bytes: ByteArray,
    full: Boolean = true,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth > PHOTO_LIMIT || bounds.outHeight > PHOTO_LIMIT) return null
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        // A draft's picked JPEG can be full resolution even when shown in an 80 dp thumbnail.
        bounds.inJustDecodeBounds = false
        bounds.inSampleSize = 1
        if (!full) {
            while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > 512) bounds.inSampleSize *= 2
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)?.let { return it }
    }
    if (bytes.size < 12 || String(bytes, 4, 4, Charsets.US_ASCII) != "ftyp") return null
    return try {
        val source =
            ByteBuffer.allocateDirect(bytes.size).apply {
                put(bytes)
                rewind()
            }
        val info = AvifDecoder.Info()
        if (!AvifDecoder.getInfo(source, bytes.size, info) || info.width !in 1..PHOTO_LIMIT || info.height !in 1..PHOTO_LIMIT) return null
        createBitmap(info.width, info.height).takeIf { AvifDecoder.decode(source, bytes.size, it, 2) }
    } catch (_: LinkageError) {
        null
    }
}

private const val PHOTO_LIMIT = 2048
