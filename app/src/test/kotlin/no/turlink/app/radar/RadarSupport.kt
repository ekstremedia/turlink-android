package no.turlink.app.radar

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/*
 * A made-up precipitation radar, as the web's `tests/unit/radar-pictures.ts`: a list as our server answers it, and a small picture with
 * the palette of `src/support/radar/picture.rs`. No test asks MET or a real server.
 */

/** 03:12 in Norway on 26 December: the newest picture is from 03:05, seven minutes ago. */
internal val NOW: Long = Instant.parse("2026-12-26T02:12:00Z").toEpochMilli()
internal const val MINUTE = 60_000L

/** What a pixel says; the numbers are the palette's. */
internal enum class Sky(
    val colour: Int,
) {
    DRY(0),
    LIGHT(0xBF3D9BE0.toInt()),
    MODERATE(0xD11A54A6.toInt()),
    HEAVY(0xE07A1F9C.toInt()),
    UNSEEN(0x2E6B7076),
    UNKNOWN(0x01FFFFFF),
}

/** The address of the picture from [ago] minutes before [NOW]. */
internal fun urlAt(ago: Int): String =
    "/api/radar/${Instant.ofEpochMilli(NOW - ago * MINUTE).toString().replace("-", "").replace(":", "")}.png"

/** The list with a picture for each of [ago], in minutes before [NOW], the oldest first. */
internal fun radarJson(
    ago: List<Int> = (67 downTo 7 step 5).toList(),
    state: String = "ok",
    next: Long = NOW + 4 * MINUTE,
    out: JSONArray? = null,
): JSONObject =
    JSONObject()
        .put("state", state)
        .put(
            "pictures",
            JSONArray(
                ago.map { JSONObject().put("time", Instant.ofEpochMilli(NOW - it * MINUTE).toString()).put("url", urlAt(it)) },
            ),
        ).put("bounds", JSONArray(listOf(4.1, 57.498099, 31.516582, 71.6)))
        .put("next", Instant.ofEpochMilli(next).toString())
        .apply { if (out != null) put("out", out) }

/** A picture [width] by [height] as the server writes them. [filter] is the way each row is packed, 0 to 4; [depth] bits a pixel. */
internal fun radarPng(
    width: Int,
    height: Int,
    depth: Int = 4,
    filter: (row: Int) -> Int = { 0 },
    pixel: (x: Int, y: Int) -> Sky,
): ByteArray {
    val size = (width * depth + 7) / 8
    val rows = ByteArrayOutputStream()
    var before = ByteArray(size)
    for (y in 0 until height) {
        val line = ByteArray(size)
        for (x in 0 until width) {
            val at = x * depth / 8
            line[at] = (line[at].toInt() or (pixel(x, y).ordinal shl (8 - depth - x * depth % 8))).toByte()
        }
        val way = filter(y)
        rows.write(way)
        for (i in line.indices) {
            val left = if (i > 0) line[i - 1].toInt() and 255 else 0
            val up = before[i].toInt() and 255
            val corner = if (i > 0) before[i - 1].toInt() and 255 else 0
            val sum = left + up - corner
            val guess =
                when (way) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    // The standard's words: the nearest, and of two as near the left one, then the one above.
                    else -> listOf(left, up, corner).minBy { kotlin.math.abs(sum - it) }
                }
            rows.write(line[i] - guess)
        }
        before = line
    }
    val packed = ByteArrayOutputStream()
    DeflaterOutputStream(packed, Deflater()).use { it.write(rows.toByteArray()) }
    val colours = Sky.entries.map { it.colour }
    val file = ByteArrayOutputStream()
    file.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
    file.chunk("IHDR") {
        writeInt(width)
        writeInt(height)
        write(byteArrayOf(depth.toByte(), 3, 0, 0, 0))
    }
    file.chunk("PLTE") { colours.forEach { write(byteArrayOf((it shr 16).toByte(), (it shr 8).toByte(), it.toByte())) } }
    file.chunk("tRNS") { colours.forEach { write(it ushr 24) } }
    // In two parts, as a longer one may come.
    val data = packed.toByteArray()
    file.chunk("IDAT") { write(data, 0, data.size / 2) }
    file.chunk("IDAT") { write(data, data.size / 2, data.size - data.size / 2) }
    file.chunk("IEND") {}
    return file.toByteArray()
}

private fun ByteArrayOutputStream.chunk(
    name: String,
    data: DataOutputStream.() -> Unit,
) {
    val body = ByteArrayOutputStream()
    DataOutputStream(body).apply {
        writeBytes(name)
        data()
    }
    val bytes = body.toByteArray()
    DataOutputStream(this).apply {
        writeInt(bytes.size - 4)
        write(bytes)
        writeInt(CRC32().apply { update(bytes) }.value.toInt())
    }
}
