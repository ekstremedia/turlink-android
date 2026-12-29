package no.turlink.app.map.contours

import java.io.File
import java.io.IOException

/**
 * Keeps what [from] has read on the disk, so that ground seen once needs no network again: MapLibre's own cache holds the same
 * terrain but hands none of it to the app. The archive's name carries its date, so a part of it never changes and is never asked for
 * twice. The oldest read parts are dropped when the folder passes [limit] bytes.
 */
class CachedRanges(
    private val folder: File,
    private val limit: Long,
    private val from: RangeReader,
) : RangeReader {
    private var held = -1L

    override suspend fun read(
        offset: Long,
        length: Int,
    ): ByteArray {
        val file = File(folder, "$offset-$length")
        kept(file, length)?.let { return it }
        val bytes = from.read(offset, length)
        if (bytes.size == length) keep(file, bytes)
        return bytes
    }

    private fun kept(
        file: File,
        length: Int,
    ): ByteArray? =
        try {
            file.takeIf { it.length() == length.toLong() }?.readBytes()?.also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            null
        }

    /** Written beside and then moved into place, so that a part that is half written is never read. A full disk only costs the keeping. */
    @Synchronized
    private fun keep(
        file: File,
        bytes: ByteArray,
    ) {
        try {
            folder.mkdirs()
            if (held < 0) held = folder.listFiles()?.sumOf { it.length() } ?: 0
            val half = File(folder, "${file.name}$HALF")
            half.writeBytes(bytes)
            if (half.renameTo(file)) held += bytes.size else half.delete()
            if (held > limit) trim()
        } catch (_: IOException) {
            File(folder, "${file.name}$HALF").delete()
        }
    }

    private fun trim() {
        val oldestFirst = folder.listFiles()?.sortedBy { it.lastModified() } ?: return
        for (file in oldestFirst) {
            if (held <= limit / 4 * 3) break
            val size = file.length()
            if (file.delete()) held -= size
        }
    }

    private companion object {
        const val HALF = ".part"
    }
}
