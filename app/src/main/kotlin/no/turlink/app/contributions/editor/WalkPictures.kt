package no.turlink.app.contributions.editor

import no.turlink.app.contributions.WalkPlace
import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.trips.Route
import no.turlink.app.trips.RoutePoint
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** The visible pin is independent of the original camera position, even when it is moved by hand. */
internal data class PhotoPin(
    val at: LatLon,
    val method: String,
    val along: Double? = null,
)

/** An unreadable zone is never permission to send a position. */
internal class HiddenPicture : Exception()

/** Check both positions just before a write. A hidden camera position still matters after the user moves the pin. */
internal fun checkPositions(
    zones: List<Zone>,
    vararg places: LatLon?,
) {
    if (!Zones.usable(zones) ||
        places.filterNotNull().any {
            it.lat !in -90.0..90.0 || it.lon !in -180.0..180.0 || Zones.insideAny(zones, it, Geodesy)
        }
    ) {
        throw HiddenPicture()
    }
}

/** The same measured, segmented line as Follow, without starting guidance. */
internal fun photoLine(points: List<WalkPoint>): Route? = Route.of(points.map { RoutePoint(it.at.lat, it.at.lon, it.start) })

/** At a pause both ends have the same distance along the walk. Keep the end nearest the tap. */
internal fun Route.photoPinAt(at: LatLon): PhotoPin {
    val along = locate(at.lat, at.lon, null).alongM
    return PhotoPin(atBy(along, at), "manual", along)
}

/** Prefer a camera position. A distant camera must never be overridden by a coincidental time match. */
internal fun guessPin(
    line: Route?,
    source: LatLon?,
    gps: Boolean,
): PhotoPin? {
    if (line == null || source == null) return null
    val pin = line.photoPinAt(source)
    if (Geodesy.between(source, pin.at) > 100) return null
    return pin.copy(method = if (gps) "gps" else "time")
}

/** A shutter time can only identify a real fix in a continuous minute of the walk. */
internal fun recordedAt(
    points: List<WalkPoint>,
    time: Long?,
): LatLon? {
    if (time == null) return null
    var before: WalkPoint? = null
    for (point in points) {
        if (point.time == time) return point.at
        if (!point.start && before != null && before.time < time && time < point.time && point.time - before.time <= 60_000) {
            return if (time - before.time <= point.time - time) before.at else point.at
        }
        before = point
    }
    return null
}

private val cameraFormat = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

/** EXIF records wall time. Use the device zone at capture only if the camera did not write an offset. */
internal fun capturedAt(
    text: String?,
    offset: String?,
    zone: ZoneId = ZoneId.systemDefault(),
): Long? {
    if (text == null || (offset != null && !Regex("[+-](?:0[0-9]|1[0-4]):[0-5][0-9]").matches(offset))) return null
    return try {
        val date = LocalDateTime.parse(text, cameraFormat)
        val instant = if (offset != null) date.toInstant(ZoneOffset.of(offset)) else date.atZone(zone).toInstant()
        instant.toEpochMilli().takeIf { it in -5364662400000L..(System.currentTimeMillis() + 86_400_000) }
    } catch (_: DateTimeException) {
        null
    }
}

/** Only this marker is replaced. Private markers are never marked for display near a hidden end. */
internal fun WalkPlace.body(): JSONObject =
    JSONObject()
        .put("kind", kind)
        .put("lat", at.lat)
        .put("lon", at.lon)
        .put("name", name.trim())
        .put("note", note.trim())
        .put("only_for_me", onlyForMe)
        .put("show_near_ends", !onlyForMe && showNearEnds)

/** Clearing a pin sends all three nulls. Any surviving camera position is never rewritten. */
internal fun pinBody(pin: PhotoPin?): JSONObject =
    JSONObject()
        .put("lat", pin?.at?.lat ?: JSONObject.NULL)
        .put("lon", pin?.at?.lon ?: JSONObject.NULL)
        .put("method", pin?.method ?: JSONObject.NULL)

/** Only one private photo is ever prepared at a time. The original file never leaves the device. */
internal class NewPicture(
    val jpeg: ByteArray,
    val gps: LatLon?,
    val takenAt: Long?,
    val source: LatLon?,
) {
    /** A marker attachment uses its exact coordinates, including when the marker lies off the line. */
    fun body(
        revision: String,
        pin: PhotoPin?,
        place: WalkPlace?,
    ): JSONObject {
        val chosen = if (place != null) PhotoPin(place.at, "manual") else pin
        return pinBody(chosen)
            .put("revision", revision)
            .putOpt("place_id", place?.id)
            .putOpt("taken_at_ms", takenAt)
            .putOpt("gps", gps?.let { JSONObject().put("lat", it.lat).put("lon", it.lon) })
            .put(
                "image",
                java.util.Base64
                    .getEncoder()
                    .encodeToString(jpeg),
            )
    }
}
