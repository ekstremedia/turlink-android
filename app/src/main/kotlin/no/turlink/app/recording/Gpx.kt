package no.turlink.app.recording

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One trip as the person's file holds it: a name and the device's **originals**, hidden fixes included. */
data class GpxTrack(
    val name: String?,
    val originals: List<Original>,
)

/**
 * The GPX the person takes away: from "Download GPX" in the finish dialog and the trip list (R37), "the guest's oldest" (R9a), and the
 * export before an account is deleted (R24).
 *
 * It is written from the device's **originals** (hidden fixes included: the file is the person's own record and goes only where they
 * choose to put it) and is never given to the upload (R19). GPX 1.1, UTF-8, one `<trk>` for each trip and one `<trkseg>` for each
 * segment (a break, a pause or a restart starts a new one: a break is never bridged). A point is its position, its height
 * above sea level and its time to the millisecond in UTC. Sensor readings stay in the database.
 */
object Gpx {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun write(tracks: List<GpxTrack>): String {
        val out = StringBuilder(HEADER_SIZE)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<gpx version=\"1.1\" creator=\"TurLink https://turlink.no\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        tracks.forEach { track ->
            val segments = segmentsOf(track.originals)
            if (segments.isEmpty()) return@forEach
            out.append("  <trk>")
            val name = track.name?.trim().orEmpty()
            if (name.isNotEmpty()) out.append("<name>").append(escape(name)).append("</name>")
            out.append('\n')
            segments.forEach { segment ->
                out.append("    <trkseg>\n")
                segment.forEach { original -> point(out, original.fix) }
                out.append("    </trkseg>\n")
            }
            out.append("  </trk>\n")
        }
        out.append("</gpx>\n")
        return out.toString()
    }

    /** The originals cut into segments at each break; a point with no usable position is left out, a segment with none is not drawn. */
    private fun segmentsOf(originals: List<Original>): List<List<Original>> {
        val segments = mutableListOf<MutableList<Original>>()
        originals.forEach { original ->
            if (!original.fix.lat.isFinite() || !original.fix.lon.isFinite()) return@forEach
            if (segments.isEmpty() || original.gap) segments += mutableListOf<Original>()
            segments.last() += original
        }
        return segments
    }

    private fun point(
        out: StringBuilder,
        fix: Fix,
    ) {
        out.append("      <trkpt lat=\"${decimal(fix.lat)}\" lon=\"${decimal(fix.lon)}\">")
        val ele = fix.ele
        if (ele != null && ele.isFinite()) out.append("<ele>${decimal(ele)}</ele>")
        out.append("<time>${TIME.format(Instant.ofEpochMilli(fix.t))}</time></trkpt>\n")
    }

    /** A plain decimal (GPX's `xsd:decimal` has no exponent), in the shortest text that reads back as the same number. */
    private fun decimal(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    private fun escape(text: String): String {
        val out = StringBuilder(text.length)
        text.forEach { c ->
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                // XML 1.0 cannot hold the C0 controls but tab, line feed and carriage return: no escape can write them.
                c < ' ' && c != '\t' && c != '\n' && c != '\r' -> Unit
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** `turlink-<name>.gpx`, the typed name or else the day (the web's `fileSafe`: what a file system refuses is a space, runs of spaces are a dash). */
    fun fileName(
        name: String?,
        isoDay: String,
    ): String {
        val safe =
            (name ?: "")
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cc}]+"), " ")
                .trim()
                .replace(Regex("\\s+"), "-")
        return "turlink-${safe.ifEmpty { isoDay }}.gpx"
    }

    /** The walk's own day, `2026-12-18`, at its own offset from UTC. */
    fun isoDay(
        startedAtMs: Long,
        utcOffsetS: Int,
    ): String =
        Instant
            .ofEpochMilli(startedAtMs + utcOffsetS * MILLIS_PER_SECOND)
            .atOffset(ZoneOffset.UTC)
            .toLocalDate()
            .toString()

    private const val MILLIS_PER_SECOND = 1000L
    private const val HEADER_SIZE = 4096
}
