package no.turlink.app.radar

import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.tan

/*
 * What `GET radar` answers (`docs/app-api.md`, "The radar"; R54) and where its pictures lie: a port of
 * `resources/js/radar/model.ts`, held to the web's own cases (`RadarCasesTest`). Every picture is the whole of mainland Norway in Web
 * Mercator, so a place is a pixel, and what is on the screen is a part of one. NOTHING UNKNOWN IS CALLED DRY: a pixel the radar does
 * not see, and everything outside the pictures, is not seen.
 */

/** How new the newest picture is. */
enum class RadarState(
    val wire: String,
) {
    /** At most twenty minutes old. */
    OK("ok"),

    /** At most forty: shown, with its age. */
    OLD("old"),

    /** Older, or there is none: nothing is drawn, and nothing is said of the rain. */
    UNAVAILABLE("unavailable"),
}

/** One picture: when it is from, in ms since the epoch, and its address as the server gave it. */
data class RadarTime(
    val at: Long,
    val url: String,
)

/** A Norwegian radar that is out. Without [at] nobody knows where it stands. */
data class RadarOut(
    val name: String,
    val at: LonLatPoint? = null,
)

/** The answer. */
data class RadarList(
    /** What the server said of it as it answered: [stateAt] is what holds now. */
    val state: RadarState,
    /** Oldest first. */
    val pictures: List<RadarTime>,
    /** What every picture covers. */
    val bounds: Box,
    /** When it is worth asking again, in ms since the epoch. */
    val next: Long,
    val out: List<RadarOut>,
) {
    val newest: RadarTime? get() = pictures.lastOrNull()

    /** How new it is at [now]: what the server said, or worse when time has gone since. */
    fun stateAt(now: Long): RadarState {
        val age = now - (newest ?: return RadarState.UNAVAILABLE).at
        return when {
            age > GONE_MS -> RadarState.UNAVAILABLE
            age > OLD_MS -> RadarState.OLD
            else -> state
        }
    }

    companion object {
        /** The newest picture is old, and then none of now at all, past these (the server's own limits). */
        const val OLD_MS = 20 * 60_000L
        const val GONE_MS = 40 * 60_000L

        /** The body as an answer, or null when it is not one. */
        fun of(body: JSONObject?): RadarList? {
            if (body == null) return null
            val state = RadarState.entries.find { it.wire == body.opt("state") } ?: return null
            val next = millis(body.opt("next")) ?: return null
            val edges = body.optJSONArray("bounds")?.takeIf { it.length() == 4 }?.let(::numbers) ?: return null
            val bounds = Box(edges[0], edges[1], edges[2], edges[3]).takeIf(::onTheMap) ?: return null
            return RadarList(
                state = state,
                pictures =
                    objects(body.optJSONArray("pictures")).mapNotNull { one ->
                        val at = millis(one.opt("time"))
                        val url = one.opt("url") as? String
                        if (at == null || url == null) null else RadarTime(at, url)
                    },
                bounds = bounds,
                next = next,
                out =
                    objects(body.optJSONArray("out")).mapNotNull { one ->
                        val name = one.opt("name") as? String ?: return@mapNotNull null
                        val at = one.optJSONArray("at")?.takeIf { it.length() == 2 }?.let(::numbers)
                        RadarOut(name, at?.let { LonLatPoint(it[0], it[1]) })
                    },
            )
        }

        /** A box the right way round, and within what Web Mercator can show. */
        private fun onTheMap(box: Box) =
            box.west < box.east && box.south < box.north && box.west >= -180 && box.east <= 180 && box.south > -85 && box.north < 85

        private fun objects(array: JSONArray?) = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }

        /** All of [array] as numbers, or null when one of them is none. */
        private fun numbers(array: JSONArray): List<Double>? =
            (0 until array.length()).map { array.optDouble(it) }.takeIf { all -> all.all(Double::isFinite) }

        private fun millis(time: Any?): Long? =
            try {
                (time as? String)?.let { Instant.parse(it).toEpochMilli() }
            } catch (_: DateTimeParseException) {
                null
            }
    }
}

/** A part of a picture, in its pixels. */
data class Part(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val pixels: Long get() = width.toLong() * height

    /** Whether all of [inner] is in this one. */
    fun holds(inner: Part): Boolean =
        inner.x >= x && inner.y >= y && inner.x + inner.width <= x + width && inner.y + inner.height <= y + height
}

/** A pixel of a picture, which may lie outside it. */
data class Pixel(
    val x: Int,
    val y: Int,
)

private const val RAD = PI / 180

private fun mercator(lat: Double) = asinh(tan(lat * RAD))

private fun latitude(y: Double) = atan(sinh(y)) / RAD

/** The pixels of a picture [width] by [height] over [bounds]. */
class RadarGrid(
    val bounds: Box,
    val width: Int,
    val height: Int,
) {
    private val top = mercator(bounds.north)
    private val bottom = mercator(bounds.south)

    private fun x(lon: Double) = (lon - bounds.west) / (bounds.east - bounds.west) * width

    private fun y(lat: Double) = (top - mercator(lat)) / (top - bottom) * height

    /** The whole pixels [box] touches, and [more] of its own size on each side; null where the pictures do not reach. */
    fun part(
        box: Box,
        more: Double = 0.0,
    ): Part? {
        val (left, right) = x(box.west) to x(box.east)
        val (up, down) = y(box.north) to y(box.south)
        val wide = (right - left) * more
        val high = (down - up) * more
        val x0 = max(0.0, floor(left - wide)).toInt()
        val y0 = max(0.0, floor(up - high)).toInt()
        val x1 = min(width.toDouble(), ceil(right + wide)).toInt()
        val y1 = min(height.toDouble(), ceil(down + high)).toInt()
        return if (x1 <= x0 || y1 <= y0) null else Part(x0, y0, x1 - x0, y1 - y0)
    }

    /** The pixel a place is in, which may be outside the picture. */
    fun at(place: LonLatPoint) = Pixel(floor(x(place.lon)).toInt(), floor(y(place.lat)).toInt())

    /** Whether [box] reaches outside the pictures. */
    fun leaves(box: Box): Boolean = box.west < bounds.west || box.south < bounds.south || box.east > bounds.east || box.north > bounds.north

    /** What [part] covers on the map. */
    fun box(part: Part): Box {
        fun lon(at: Int) = bounds.west + at.toDouble() / width * (bounds.east - bounds.west)

        fun lat(at: Int) = latitude(top - at.toDouble() / height * (top - bottom))
        return Box(lon(part.x), lat(part.y + part.height), lon(part.x + part.width), lat(part.y))
    }
}

/** How far a radar sees precipitation. */
private const val REACH_KM = 240.0

/** What is near the middle of the map: the switch in the forecast goes by it. */
private const val NEAR_KM = 60.0

/** Kilometres in a degree of latitude. */
private const val DEGREE_KM = 111.2

/** The box around [box] and all that is near [middle]. */
fun withNear(
    box: Box,
    middle: LonLatPoint,
): Box {
    val high = NEAR_KM / DEGREE_KM
    val wide = high / cos(middle.lat * RAD)
    return Box(
        west = min(box.west, middle.lon - wide),
        south = min(box.south, middle.lat - high),
        east = max(box.east, middle.lon + wide),
        north = max(box.north, middle.lat + high),
    )
}

/** The radars that are out and would have seen some of [box]. */
fun outIn(
    out: List<RadarOut>,
    box: Box,
): List<RadarOut> =
    out.filter { radar ->
        val at = radar.at ?: return@filter true
        val lon = at.lon.coerceIn(box.west, box.east)
        val lat = at.lat.coerceIn(box.south, box.north)
        val high = (lat - at.lat) * DEGREE_KM
        val wide = (lon - at.lon) * DEGREE_KM * cos((lat + at.lat) / 2 * RAD)
        hypot(high, wide) <= REACH_KM
    }

/** What a picture says of what the map shows. */
data class RadarSeen(
    /** Precipitation in view. */
    val wet: Boolean,
    /** Precipitation in view or near the middle. */
    val near: Boolean,
    /** Something in view is not seen, or nobody knows whether it is. */
    val blind: Boolean,
    /** Neither the middle of the map nor anything close to it is seen. */
    val middle: Boolean,
    /** Something in view is known not to be seen: the only one of the two that is said. */
    val unseen: Boolean = false,
)
