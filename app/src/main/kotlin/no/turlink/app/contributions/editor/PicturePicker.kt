package no.turlink.app.contributions.editor

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.LatLon
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** Only URI grants returned by the system picker are used. No library permission or retained URI is needed. */
internal fun preparePicture(
    resolver: ContentResolver,
    uri: Uri,
    points: List<WalkPoint>,
): NewPicture {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val tags =
        try {
            resolver.openInputStream(uri)?.use { ExifInterface(it) }
        } catch (_: IOException) {
            null
        }
    val gps = tags?.cameraPosition()
    val time =
        capturedAt(tags?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), tags?.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
    val source = gps ?: recordedAt(points, time)
    val picture =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(width.toLong() * height in 1..64_000_000L)
            val scale = minOf(1.0, 2048.0 / maxOf(width, height))
            decoder.setTargetSize(maxOf(1, (width * scale).roundToInt()), maxOf(1, (height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    return try {
        val bytes = ByteArrayOutputStream()
        check(picture.compress(Bitmap.CompressFormat.JPEG, 92, bytes))
        NewPicture(bytes.toByteArray(), gps, time, source)
    } finally {
        picture.recycle()
    }
}

private fun ExifInterface.cameraPosition(): LatLon? {
    val fix = latLong ?: return null
    if (getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF) !in setOf("N", "S") ||
        getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF) !in setOf("E", "W")
    ) {
        return null
    }
    return LatLon(fix[0], fix[1]).takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
}
