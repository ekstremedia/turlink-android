package no.turlink.app.links

import no.turlink.app.map.MapDetails
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * A `/map` fragment can include `#zoom/lat/lon[/bearing[/pitch]]`, layer names, `r=` for a public route,
 * `walk=` for a shared trip and `find`. See the server's `docs/map-screen.md`.
 * A port of the web's `resources/js/map/view-link.ts`; its test cases are this one's too.
 *
 * The defaults belong to the format and never to anybody's settings, so that a link means the same everywhere. Unknown words are
 * ignored. A fragment comes from **anyone**: nothing of it is believed beyond what is bounded here.
 */
data class ViewLink(
    /** The view, or null where the fragment holds no valid camera. */
    val view: LinkedView? = null,
    /** The share code of `walk=`: a secret that opens a trip. */
    val walk: String? = null,
    val find: Boolean = false,
    /** A public route that is named with no view, as in the mail that says it is published: the map goes to where it is. */
    val route: String? = null,
) {
    /** The walk's code is a secret and a place may be somebody's home: neither is ever printed. */
    override fun toString() = "ViewLink"

    companion object {
        /**
         * The details of a link that names none: the **format's**, which the web and the app share, and not what either starts with
         * (the app's contour lines are off at first, a link without `-contours` shows them).
         */
        internal val FORMAT_DETAILS = MapDetails(paths = false, contours = true, huts = true, peaks = true)

        /** Reads a fragment, with or without its `#`. */
        fun read(fragment: String): ViewLink {
            var camera: LinkedView? = null
            var cameraSeen = false
            var satellite = false
            var details = FORMAT_DETAILS
            var route: String? = null
            var walk: String? = null
            var find = false
            for (word in fragment.removePrefix("#").split('&')) {
                val code = WALK.matchEntire(word)?.groupValues?.get(1)
                when {
                    word == "find" -> find = true
                    code != null -> walk = code
                    word.startsWith("r=") -> route = decodeRouteId(word.substring(2))
                    // Key=value words are never cameras, even if a later one holds a "/". Only the first camera is looked at.
                    '=' !in word && '/' in word -> {
                        if (!cameraSeen) {
                            cameraSeen = true
                            camera = camera(word)
                        }
                    }
                    word == "satellite" -> satellite = true
                    word == "outdoor" -> satellite = false
                    word == "paths" -> details = details.copy(paths = true)
                    word == "-paths" -> details = details.copy(paths = false)
                    word == "contours" -> details = details.copy(contours = true)
                    word == "-contours" -> details = details.copy(contours = false)
                    word == "huts" -> details = details.copy(huts = true)
                    word == "-huts" -> details = details.copy(huts = false)
                    word == "peaks" -> details = details.copy(peaks = true)
                    word == "-peaks" -> details = details.copy(peaks = false)
                }
            }
            return ViewLink(camera?.copy(satellite = satellite, details = details, route = route), walk, find)
        }

        /**
         * The fragment that names [view], with its `#`, leaving out what is the format's default. It can carry a camera, the layers and
         * a public route's id and nothing else: there is no way to give it a share code, a walk or a position. Never a fifth number: the
         * app has no 3D, and the web would turn it on.
         */
        fun write(view: LinkedView): String {
            val zoom = rounded(view.zoom.coerceIn(0.0, MAX_ZOOM), 2)
            val precision = coordinatePrecision(zoom)
            val bearing = northward(rounded(view.bearing, 1))
            var camera =
                "${decimal(zoom, 2)}/${decimal(view.lat.coerceIn(-MAX_LAT, MAX_LAT), precision)}/" +
                    decimal(view.lon.coerceIn(-MAX_LON, MAX_LON), precision)
            if (bearing != 0.0) camera += "/${decimal(bearing, 1)}"
            val words =
                listOfNotNull(
                    camera,
                    "satellite".takeIf { view.satellite },
                    "paths".takeIf { view.details.paths },
                    "-contours".takeUnless { view.details.contours },
                    "-huts".takeUnless { view.details.huts },
                    "-peaks".takeUnless { view.details.peaks },
                    view.route?.let(::encodeRouteId)?.let { "r=$it" },
                )
            return words.joinToString("&", prefix = "#")
        }

        /** Decimals of latitude and longitude at [zoom]: about half a pixel, MapLibre's own formula. */
        internal fun coordinatePrecision(zoom: Double): Int = max(0, ceil((zoom * ln(2.0) + ln(512.0 / 360 / 0.5)) / ln(10.0)).toInt())

        /** A UUID as 22 characters of base 62, or null for what is no UUID. */
        internal fun encodeRouteId(uuid: String): String? {
            if (!UUID_SHAPE.matches(uuid)) return null
            var value = BigInteger(uuid.replace("-", ""), 16)
            val code = CharArray(ROUTE_CODE_LENGTH)
            for (at in code.indices.reversed()) {
                val (rest, digit) = value.divideAndRemainder(RADIX)
                code[at] = BASE62[digit.toInt()]
                value = rest
            }
            return String(code)
        }

        /** The UUID, in lower case, that [code] names; null for a wrong length or character, or a number past 128 bits. */
        internal fun decodeRouteId(code: String): String? {
            if (code.length != ROUTE_CODE_LENGTH) return null
            var value = BigInteger.ZERO
            for (letter in code) {
                val digit = BASE62.indexOf(letter)
                if (digit < 0) return null
                value = value * RADIX + digit.toBigInteger()
            }
            if (value.bitLength() > UUID_BITS) return null
            val hex = value.toString(16).padStart(32, '0')
            return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
        }

        /** `zoom/lat/lon[/bearing[/pitch]]`, or null where a number is not one or is out of its range. The tilt is checked, not kept. */
        private fun camera(word: String): LinkedView? {
            val parts = word.split('/')
            if (parts.size !in 3..5) return null
            val numbers = parts.map { it.takeIf(DECIMAL::matches)?.toDouble()?.takeIf(Double::isFinite) ?: return null }
            val (zoom, lat, lon) = numbers
            if (zoom !in 0.0..MAX_ZOOM || lat !in -MAX_LAT..MAX_LAT || lon !in -MAX_LON..MAX_LON) return null
            if (numbers.size == 5 && numbers[4] !in 0.0..MAX_PITCH) return null
            val bearing = if (numbers.size >= 4) northward(numbers[3]) else 0.0
            return LinkedView(plain(zoom), plain(lat), plain(lon), bearing)
        }

        /** A bearing within (-180, 180], 0 for north up. */
        private fun northward(bearing: Double): Double {
            val wrapped = (bearing % 360 + 360) % 360
            return plain(if (wrapped > 180) wrapped - 360 else wrapped)
        }

        /** 0 for -0, which a data class would tell apart. */
        private fun plain(value: Double) = if (value == 0.0) 0.0 else value

        /** Rounded as the web rounds (a half goes up), to [decimals] places. */
        private fun rounded(
            value: Double,
            decimals: Int,
        ): Double {
            val factor = 10.0.pow(decimals)
            return plain(floor(value * factor + 0.5) / factor)
        }

        /** [value] in [decimals] places at most, without trailing zeros, never in scientific notation or a locale's comma. */
        private fun decimal(
            value: Double,
            decimals: Int,
        ): String {
            val number = rounded(value, decimals)
            if (number == 0.0) return "0"
            val text = BigDecimal.valueOf(number).setScale(decimals, RoundingMode.HALF_UP).toPlainString()
            return if ('.' in text) text.trimEnd('0').trimEnd('.') else text
        }

        private const val MAX_ZOOM = 22.0
        private const val MAX_LAT = 90.0
        private const val MAX_LON = 180.0
        private const val MAX_PITCH = 85.0

        /** In ASCII's order. 62^22 is past 2^128, so every UUID fits. */
        private const val BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        private val RADIX = BigInteger.valueOf(62)
        private const val ROUTE_CODE_LENGTH = 22
        private const val UUID_BITS = 128

        internal val UUID_SHAPE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val WALK = Regex("walk=([A-Za-z0-9]{22})")

        /** A plain decimal: no exponent, no hex, no trailing dot, no space. */
        private val DECIMAL = Regex("-?(?:\\d+(?:\\.\\d+)?|\\.\\d+)")
    }
}

/** A view of the map as a link names it. Flat: the app has no 3D. */
data class LinkedView(
    val zoom: Double,
    val lat: Double,
    val lon: Double,
    val bearing: Double = 0.0,
    val satellite: Boolean = false,
    val details: MapDetails = ViewLink.FORMAT_DETAILS,
    /** The public route or outing that is previewed, as a UUID in lower case. */
    val route: String? = null,
)
