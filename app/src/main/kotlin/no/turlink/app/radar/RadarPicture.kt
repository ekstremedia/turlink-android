package no.turlink.app.radar

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.util.Collections
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** What a pixel says, by its opacity (`docs/app-api.md`, "The radar"). A stronger one is more opaque, and nothing at all is dry. */
private const val UNKNOWN = 1
private const val STRONG = 128

/**
 * What is not seen is known by blocks of 5 km, so a place on the edge of one may be seen all the same: the middle of the map counts as
 * unseen when this many pixels to every side of it are.
 */
private const val EDGE = 3

/**
 * One of the server's pictures as it came, about 45 kB, and the one way into it (R54). Unpacked, a picture of the whole country is 11 MB
 * and an hour of frames takes about 150 MB. Decode two rows at a time to leave memory for the recorder.
 *
 * The system decoder restarts at the top for each requested region. A single forward pass avoids repeated work.
 * [of] accepts only non-interlaced indexed images with at most eight bits per pixel, as specified by the server.
 *
 * Everything here is work for a thread beside the main one.
 */
class RadarPicture private constructor(
    private val png: ByteArray,
    val width: Int,
    val height: Int,
    private val depth: Int,
    /** Red, green, blue and opacity (`0xAARRGGBB`) of each number in the palette. */
    private val palette: IntArray,
    /** Where the packed pixels lie in [png]: offset and length. */
    private val packed: List<Pair<Int, Int>>,
) {
    /**
     * Gives [row] every row of [part] from the top: its number in the part, and the palette's numbers of its pixels, which are
     * written over by the next. Throws [IOException] where the picture is broken.
     */
    fun rows(
        part: Part,
        row: (y: Int, numbers: ByteArray) -> Unit,
    ) {
        require(part.x >= 0 && part.y >= 0 && part.x + part.width <= width && part.y + part.height <= height) { "$part is outside" }
        val size = (width * depth + 7) / 8
        var line = ByteArray(size)
        var before = ByteArray(size)
        val numbers = ByteArray(part.width)
        val inflater = Inflater()
        try {
            val parts = packed.map { (at, length) -> ByteArrayInputStream(png, at, length) as InputStream }
            val stream = InflaterInputStream(SequenceInputStream(Collections.enumeration(parts)), inflater, CHUNK)
            for (y in 0 until part.y + part.height) {
                val filter = stream.read()
                var got = 0
                while (got < size) {
                    val more = stream.read(line, got, size - got)
                    if (more <= 0) throw EOFException()
                    got += more
                }
                undo(filter, line, before)
                if (y >= part.y) {
                    unpack(line, part.x, numbers)
                    row(y - part.y, numbers)
                }
                val old = before
                before = line
                line = old
            }
        } finally {
            inflater.end()
        }
    }

    /** The palette's numbers of the pixels from [from] on. */
    private fun unpack(
        line: ByteArray,
        from: Int,
        into: ByteArray,
    ) {
        val mask = (1 shl depth) - 1
        val each = 8 / depth
        for (i in into.indices) {
            val x = from + i
            into[i] = ((line[x / each].toInt() shr (8 - depth * (x % each + 1))) and mask).toByte()
        }
    }

    /** The colour of [number]. One that the palette does not have is not known, which cannot be seen, and never dry. */
    fun colour(number: Int): Int = if (number in palette.indices) palette[number] else UNKNOWN shl 24

    /** How many numbers a pixel can have. */
    val numbers: Int get() = 1 shl depth

    /**
     * What of [view] is wet or not seen, and whether [middle] is, by the pixels of [part]: a port of `read` in
     * `resources/js/radar/model.ts`. A pixel outside the pictures is not seen, and [leaves] says that the map shows some.
     */
    fun read(
        part: Part,
        view: Part?,
        middle: Pixel,
        leaves: Boolean,
    ): RadarSeen {
        val opacity = IntArray(numbers) { colour(it) ushr 24 }
        var wet = false
        var near = false
        var blind = leaves || view == null
        var dark = true
        var unseen = false
        rows(part) { y, pixels ->
            val down = y + part.y
            val inRow = view != null && down >= view.y && down < view.y + view.height
            val closeRow = abs(down - middle.y) <= EDGE
            for (i in pixels.indices) {
                val here = opacity[pixels[i].toInt() and 255]
                val dim = here in 1 until STRONG
                val x = i + part.x
                if (closeRow && abs(x - middle.x) <= EDGE && (!dim || here == UNKNOWN)) dark = false
                if (here == 0) continue
                val inView = inRow && x >= view.x && x < view.x + view.width
                if (!dim) {
                    near = true
                    if (inView) wet = true
                } else if (inView) {
                    blind = true
                    if (here != UNKNOWN) unseen = true
                }
            }
        }
        return RadarSeen(wet, near, blind, dark, unseen)
    }

    companion object {
        private const val CHUNK = 16 * 1024
        private const val HEAD = 8
        private const val PALETTE_COLOURS = 3

        /** Larger than any the server makes: more would be memory and time for nothing. */
        private const val MOST_SIDE = 8_192
        private val SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

        /** [png] as a picture, or null where it is not one of ours. Its pixels are not looked at yet. */
        fun of(png: ByteArray): RadarPicture? {
            if (png.size < HEAD || !SIGNATURE.indices.all { png[it] == SIGNATURE[it] }) return null
            val bytes = ByteBuffer.wrap(png)
            var size: IntArray? = null
            var colours: IntArray? = null
            val packed = ArrayList<Pair<Int, Int>>()
            var at = HEAD
            while (at + 12 <= png.size) {
                val length = bytes.getInt(at)
                val data = at + 8
                if (length < 0 || length > png.size - data - 4) return null
                when (String(png, at + 4, 4, Charsets.ISO_8859_1)) {
                    "IHDR" -> size = header(bytes, data, length) ?: return null
                    "PLTE" ->
                        colours =
                            IntArray(length / 3) { i ->
                                val red = png[data + i * 3].toInt() and 255
                                val green = png[data + i * 3 + 1].toInt() and 255
                                val blue = png[data + i * 3 + 2].toInt() and 255
                                (255 shl 24) or (red shl 16) or (green shl 8) or blue
                            }
                    "tRNS" ->
                        colours?.let { all ->
                            for (i in 0 until minOf(length, all.size)) {
                                all[i] = (all[i] and 0xFFFFFF) or ((png[data + i].toInt() and 255) shl 24)
                            }
                        }
                    "IDAT" -> packed += data to length
                }
                at = data + length + 4
            }
            val (width, height, depth) = size ?: return null
            if (packed.isEmpty()) return null
            return RadarPicture(png, width, height, depth, colours ?: return null, packed)
        }

        /** Width, height and bits a pixel, or null where it is no palette of ours. */
        private fun header(
            bytes: ByteBuffer,
            at: Int,
            length: Int,
        ): IntArray? {
            if (length < 13) return null
            val width = bytes.getInt(at)
            val height = bytes.getInt(at + 4)
            val depth = bytes.get(at + 8).toInt()
            val ours = bytes.get(at + 9).toInt() == PALETTE_COLOURS && bytes.get(at + 12).toInt() == 0
            if (!ours || width !in 1..MOST_SIDE || height !in 1..MOST_SIDE || depth !in intArrayOf(1, 2, 4, 8)) return null
            return intArrayOf(width, height, depth)
        }

        /** Takes a row's filter off (PNG, 9.2). A pixel is at most a byte, so the one to the left is the byte before. */
        private fun undo(
            filter: Int,
            line: ByteArray,
            before: ByteArray,
        ) {
            when (filter) {
                0 -> Unit
                1 -> for (x in 1 until line.size) line[x] = (line[x] + line[x - 1]).toByte()
                2 -> for (x in line.indices) line[x] = (line[x] + before[x]).toByte()
                3 ->
                    for (x in line.indices) {
                        val left = if (x > 0) line[x - 1].toInt() and 255 else 0
                        line[x] = (line[x] + (left + (before[x].toInt() and 255)) / 2).toByte()
                    }
                4 ->
                    for (x in line.indices) {
                        val left = if (x > 0) line[x - 1].toInt() and 255 else 0
                        val up = before[x].toInt() and 255
                        val corner = if (x > 0) before[x - 1].toInt() and 255 else 0
                        line[x] = (line[x] + nearest(left, up, corner)).toByte()
                    }
                else -> throw IOException("a filter that is none: $filter")
            }
        }

        /** Paeth's choice: the one of the three that is closest to what they add up to. */
        private fun nearest(
            left: Int,
            up: Int,
            corner: Int,
        ): Int {
            val sum = left + up - corner
            val a = abs(sum - left)
            val b = abs(sum - up)
            val c = abs(sum - corner)
            return if (a <= b && a <= c) {
                left
            } else if (b <= c) {
                up
            } else {
                corner
            }
        }
    }
}
