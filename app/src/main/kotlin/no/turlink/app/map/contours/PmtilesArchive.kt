package no.turlink.app.map.contours

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/** Reads [length] bytes of an archive from [offset]: an HTTP range request, or a test's bytes. */
fun interface RangeReader {
    suspend fun read(
        offset: Long,
        length: Int,
    ): ByteArray
}

/**
 * The part of the PMTiles v3 format the contour lines need: one tile's bytes by its place. MapLibre reads our archives itself but
 * hands no elevation to the app, so the app looks the same tiles up once more. Directories are kept, tiles are not.
 */
class PmtilesArchive(
    private val reader: RangeReader,
) {
    private class Entry(
        val tileId: Long,
        val offset: Long,
        val length: Int,
        val runLength: Long,
    )

    private class Header(
        val root: List<Entry>,
        val leavesAt: Long,
        val dataAt: Long,
        val gzipDirectories: Boolean,
        val maxZoom: Int,
    )

    @Volatile
    private var header: Header? = null

    private val leaves = LinkedHashMap<Long, List<Entry>>(16, 0.75f, true)

    private suspend fun header(): Header {
        header?.let { return it }
        val bytes = reader.read(0, HEADER_BYTES)
        if (bytes.size < HEADER_BYTES || String(bytes, 0, MAGIC.length, Charsets.US_ASCII) != MAGIC || bytes[VERSION_AT] != VERSION) {
            throw IOException("not a PMTiles 3 archive")
        }
        val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val gzip = bytes[COMPRESSION_AT].toInt() == GZIP
        // A tile that is compressed once more (tileCompression) is not what a terrain archive of pictures holds.
        val root = entries(reader.read(fields.getLong(ROOT_AT), fields.getLong(ROOT_AT + 8).toInt()), gzip)
        return Header(root, fields.getLong(LEAVES_AT), fields.getLong(DATA_AT), gzip, bytes[MAX_ZOOM_AT].toInt()).also { header = it }
    }

    /** The deepest zoom the archive has tiles for. */
    suspend fun maxZoom(): Int = header().maxZoom

    /** The bytes of the tile at [z]/[x]/[y], or null where the archive has none. */
    suspend fun tile(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? {
        val head = header()
        val id = tileId(z, x, y)
        var directory = head.root
        repeat(DEPTH) {
            val entry = find(directory, id) ?: return null
            if (entry.runLength == 0L) {
                directory = leaf(head, entry)
            } else {
                return if (id - entry.tileId < entry.runLength) reader.read(head.dataAt + entry.offset, entry.length) else null
            }
        }
        return null
    }

    private suspend fun leaf(
        head: Header,
        entry: Entry,
    ): List<Entry> {
        synchronized(leaves) { leaves[entry.offset] }?.let { return it }
        val read = entries(reader.read(head.leavesAt + entry.offset, entry.length), head.gzipDirectories)
        synchronized(leaves) {
            leaves[entry.offset] = read
            if (leaves.size > KEPT_LEAVES) leaves.remove(leaves.keys.first())
        }
        return read
    }

    /** The last entry that begins at or before [id]. */
    private fun find(
        directory: List<Entry>,
        id: Long,
    ): Entry? {
        val at = directory.binarySearchBy(id) { it.tileId }
        return if (at >= 0) directory[at] else directory.getOrNull(-at - 2)
    }

    private fun entries(
        bytes: ByteArray,
        gzip: Boolean,
    ): List<Entry> {
        val plain = if (gzip) GZIPInputStream(ByteArrayInputStream(bytes)).readBytes() else bytes
        var at = 0

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (at >= plain.size) throw IOException("a directory ends in the middle of a number")
                val byte = plain[at++].toInt()
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
        }
        val count = varint().toInt()
        if (count < 0 || count > plain.size) throw IOException("a directory with an impossible number of entries")
        var last = 0L
        val ids = LongArray(count) { varint().let { delta -> (last + delta).also { last = it } } }
        val runs = LongArray(count) { varint() }
        val lengths = IntArray(count) { varint().toInt() }
        var next = 0L
        return List(count) { i ->
            val written = varint()
            // Zero says "right after the one before".
            val offset = if (written == 0L && i > 0) next else written - 1
            next = offset + lengths[i]
            Entry(ids[i], offset, lengths[i], runs[i])
        }
    }

    companion object {
        /** A tile's number: the tiles of the zooms above it, then its place along the Hilbert curve of its own zoom. */
        fun tileId(
            z: Int,
            x: Int,
            y: Int,
        ): Long {
            var id = ((1L shl z) * (1L shl z) - 1) / 3
            var tx = x.toLong()
            var ty = y.toLong()
            var side = (1L shl z) / 2
            while (side > 0) {
                val rx = if (tx and side > 0) 1L else 0L
                val ry = if (ty and side > 0) 1L else 0L
                id += side * side * ((3 * rx) xor ry)
                if (ry == 0L) {
                    if (rx == 1L) {
                        tx = side - 1 - tx
                        ty = side - 1 - ty
                    }
                    tx = ty.also { ty = tx }
                }
                side /= 2
            }
            return id
        }

        private const val MAGIC = "PMTiles"
        private const val VERSION: Byte = 3
        private const val HEADER_BYTES = 127
        private const val VERSION_AT = 7
        private const val ROOT_AT = 8
        private const val LEAVES_AT = 40
        private const val DATA_AT = 56
        private const val COMPRESSION_AT = 97
        private const val MAX_ZOOM_AT = 101
        private const val GZIP = 2

        /** A root, and at most this many directories under one another. */
        private const val DEPTH = 4
        private const val KEPT_LEAVES = 16
    }
}
