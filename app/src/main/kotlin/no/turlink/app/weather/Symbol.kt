package no.turlink.app.weather

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/*
 * The weather's symbols, drawn from MET's code: a port of the web's `resources/js/weather/symbol.ts`, the web's own drawings.
 * MET's 83 codes are made of a few parts (a sun or a moon, a cloud, drops, flakes, lightning, fog), and so are these: one shape
 * for each part, put together by what the code says, so no icon file is shipped or asked for. The cloud and the moon are
 * Lucide's (ISC), which the app credits. `SymbolTest` holds every drawing to the web's `tests/unit/weather-symbols.json`.
 *
 * A drawing stands in a box of 32 by 32.
 */

/** Which colour a shape has and how it is painted. */
enum class Paint { SUN, BOLT, MOON, CLOUD, RAYS, FOG, DROP, FLAKE }

/** Where a shape of its own box is put: moved by [x], [y] and then scaled. */
data class Placed(
    val x: Double,
    val y: Double,
    val scale: Double,
)

/** One shape: a [path] in SVG's words, maybe [placed], or a [circle]. */
data class Shape(
    val paint: Paint,
    val path: String = "",
    val placed: Placed? = null,
    val circle: Circle? = null,
) {
    data class Circle(
        val x: Double,
        val y: Double,
        val r: Double,
    )
}

/** What is cut out of the shapes behind a cloud: the cloud itself and a stroke [width] round it, in the cloud's own units. */
data class Cut(
    val placed: Placed,
    val width: Double,
)

/** A symbol: the shapes [behind] a cloud, cut free of it along [cut], and the shapes in front, in the order they are drawn. */
data class Drawing(
    val front: List<Shape>,
    val behind: List<Shape> = emptyList(),
    val cut: Cut? = null,
)

/** Lucide's cloud, filled: from 2, 5 to 22, 19. */
internal const val CLOUD_PATH = "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z"

/** Lucide's moon, filled, in a box of 24 by 24. */
private const val MOON_PATH =
    "M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401"

/**
 * A code of MET's: `clearsky_night`, `heavyrainshowersandthunder_day`, `cloudy`. MET writes two of them with an `s` too many
 * (`lightssleetshowersandthunder`, `lightssnowshowersandthunder`).
 */
private val CODE =
    Regex(
        "^(?:(clearsky|fair|partlycloudy|cloudy|fog)|(lights?|heavy)?(rain|sleet|snow)(showers)?(andthunder)?)" +
            "(?:_(day|night|polartwilight))?$",
    )

private enum class Time { DAY, NIGHT, POLAR_TWILIGHT }

private enum class Fall { DROP, FLAKE }

/** What falls when it is light, ordinary and heavy: one, two or three, and sleet some of each. */
private val FALLS =
    mapOf(
        "rain" to listOf(listOf(Fall.DROP), listOf(Fall.DROP, Fall.DROP), listOf(Fall.DROP, Fall.DROP, Fall.DROP)),
        "snow" to listOf(listOf(Fall.FLAKE), listOf(Fall.FLAKE, Fall.FLAKE), listOf(Fall.FLAKE, Fall.FLAKE, Fall.FLAKE)),
        "sleet" to
            listOf(
                listOf(Fall.DROP, Fall.FLAKE),
                listOf(Fall.DROP, Fall.FLAKE, Fall.DROP),
                listOf(Fall.DROP, Fall.FLAKE, Fall.DROP, Fall.FLAKE),
            ),
    )

/** A number as the web writes it into its markup: a hundredth of a unit is finer than a screen shows. */
internal fun short(value: Double): String = plain(floor(value * 100 + 0.5) / 100, 2)

private fun plain(
    value: Double,
    decimals: Int,
): String {
    if (value == floor(value)) return value.toLong().toString()
    return BigDecimal
        .valueOf(value)
        .setScale(decimals, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}

private fun rounded(value: Double) = short(value).toDouble()

/** A part moved and scaled. The scale has a decimal more, because it multiplies. */
private fun placed(
    x: Double,
    y: Double,
    scale: Double,
) = Placed(rounded(x), rounded(y), floor(scale * 1000 + 0.5) / 1000)

/**
 * The sun round [x], [y], or at night the moon there. [sun] is the disc's radius; [moon] is its size in the same measure, where
 * 7.2 draws Lucide's moon as it is. In polar twilight the sun has no rays.
 */
private fun light(
    time: Time,
    x: Double,
    y: Double,
    sun: Double,
    moon: Double,
): List<Shape> {
    if (time == Time.NIGHT) {
        val scale = moon / 7.2
        return listOf(Shape(Paint.MOON, MOON_PATH, placed(x - 12 * scale, y - 12 * scale, scale)))
    }
    val disc = Shape(Paint.SUN, circle = Shape.Circle(rounded(x), rounded(y), rounded(sun)))
    if (time == Time.POLAR_TWILIGHT) return listOf(disc)
    val rays =
        (0 until 8).joinToString("") { eighth ->
            val dx = cos(eighth * PI / 4)
            val dy = sin(eighth * PI / 4)
            val near = sun + 2.3
            val far = sun + 4.3
            "M${short(x + dx * near)} ${short(y + dy * near)}L${short(x + dx * far)} ${short(y + dy * far)}"
        }
    return listOf(disc, Shape(Paint.RAYS, rays))
}

/** A cloud with its top left corner at [x], [y]. */
private fun cloud(
    x: Double,
    y: Double,
    scale: Double,
) = Shape(Paint.CLOUD, CLOUD_PATH, placed(x - 2 * scale, y - 5 * scale, scale))

/** A cloud in front of [behind], which is cut free of it with a margin, so that the two are told apart on any ground. */
private fun cloudBefore(
    behind: List<Shape>,
    x: Double,
    y: Double,
    scale: Double,
    front: List<Shape> = emptyList(),
) = Drawing(
    front = listOf(cloud(x, y, scale)) + front,
    behind = behind,
    cut = Cut(placed(x - 2 * scale, y - 5 * scale, scale), rounded(3.6 / scale)),
)

private fun drop(x: Double) = Shape(Paint.DROP, "M${short(x + 1)} 23.4l-2 4.2")

private fun flake(x: Double) = Shape(Paint.FLAKE, "M${short(x)} 23.2v5M${short(x - 2.2)} 24.45l4.4 2.5M${short(x + 2.2)} 24.45l-4.4 2.5")

private fun bolt(x: Double) = Shape(Paint.BOLT, "M${short(x + 1)} 20.5l-4 5.6h3.2l-1.2 4.4 4.8-6h-3.2l1.6-4Z")

/** The drawing of MET's symbol [code], or null for a code we have none for. */
fun drawSymbol(code: String?): Drawing? {
    val parts = CODE.matchEntire(code.orEmpty())?.groupValues ?: return null
    val (_, sky, amount, kind, showers) = parts
    val thunder = parts[5].isNotEmpty()
    val time =
        when (parts[6]) {
            "night" -> Time.NIGHT
            "polartwilight" -> Time.POLAR_TWILIGHT
            else -> Time.DAY
        }

    when (sky) {
        "clearsky" -> return Drawing(light(time, 16.0, 16.0, 7.2, 10.0))
        "fair" -> return cloudBefore(light(time, 17.5, 13.0, 6.2, 8.5), 3.0, 17.0, 0.72)
        "partlycloudy" -> return cloudBefore(light(time, 21.5, 10.0, 5.0, 7.0), 2.5, 10.5, 1.14)
        "cloudy" -> return Drawing(listOf(cloud(3.0, 7.0, 1.3)))
        "fog" -> return Drawing(listOf(cloud(5.0, 2.5, 1.1), Shape(Paint.FOG, "M5 23h22M9 28h14")))
    }

    val middle = if (showers.isNotEmpty()) 13.5 else 16.0
    val falls =
        FALLS.getValue(kind)[
            if (amount == "heavy") {
                2
            } else if (amount.isNotEmpty()) {
                0
            } else {
                1
            },
        ]

    fun fall(
        what: Fall,
        x: Double,
    ) = if (what == Fall.DROP) drop(x) else flake(x)

    val below =
        if (thunder) {
            // Lightning stands in the middle, with room for one of what falls on each side of it.
            listOf(bolt(middle)) + falls.take(2).mapIndexed { i, what -> fall(what, middle + if (i > 0) 7.0 else -6.5) }
        } else {
            val gap = if (falls.size < 4) 6.0 else 5.2
            falls.mapIndexed { i, what -> fall(what, middle + (i - (falls.size - 1) / 2.0) * gap) }
        }
    // Showers have the sun or the moon behind their cloud, which then stands a little to the left.
    return if (showers.isNotEmpty()) {
        cloudBefore(light(time, 21.5, 7.6, 4.0, 6.0), 3.0, 5.2, 1.03, below)
    } else {
        Drawing(listOf(cloud(4.0, 3.0, 1.2)) + below)
    }
}
