package no.turlink.app.weather

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * What is read out of an answer and how its numbers and times are written (R46): ports of `resources/js/weather/box.ts`,
 * `format.ts` and `symbolWords` of `model.ts`. An answer can be kept over midnight, so all of it is chosen by the clock and by
 * the date in Europe/Oslo. Every time is Norway's, on a 24-hour clock. A value that is unknown stays unknown (null).
 */

/** The date in Oslo at [time], as the answer writes its dates (`YYYY-MM-DD`). */
fun osloDate(time: Long): String =
    Instant
        .ofEpochMilli(time)
        .atZone(Oslo)
        .toLocalDate()
        .toString()

/** A tab for each, today among them. */
const val TABS = 7

/** The days from today on, seven at most. */
fun daysFrom(
    forecast: Forecast,
    now: Long,
): List<Day> {
    val today = osloDate(now)
    return forecast.days.filter { it.date >= today }.take(TABS)
}

/** The sun of today, or null when the answer's is another day's. */
fun sunToday(
    forecast: Forecast,
    now: Long,
): Sun? = forecast.sun?.takeIf { it.date == osloDate(now) }

/** An eighth of the compass. */
enum class Compass { N, NE, E, SE, S, SW, W, NW }

/** The eighth of the compass a wind of [dir] degrees comes FROM. */
fun comesFrom(dir: Double): Compass = Compass.entries[(dir / 45).roundToInt().mod(8)]

/** How far an arrow that points north is turned to point where the wind GOES: a north wind points down. */
fun arrowTurn(dir: Double): Double = (dir + 180).mod(360.0)

/** The kinds of weather there are words for, as MET names them without `_day`, `_night` and thunder. */
val SYMBOL_KINDS: List<String> =
    listOf("clearsky", "fair", "partlycloudy", "cloudy", "fog") +
        listOf("rain", "sleet", "snow").flatMap { kind ->
            listOf("", "showers").flatMap { showers -> listOf("light", "", "heavy").map { "$it$kind$showers" } }
        }

/** MET's symbol code as the parts that have words: the kind of weather and whether it thunders; null for a code with none. */
fun symbolKind(sym: String?): Pair<String, Boolean>? {
    if (sym.isNullOrEmpty()) return null
    // MET writes two of its codes with an `s` too many.
    val code = sym.replace(Regex("_(day|night|polartwilight)$"), "").replace(Regex("^lightss"), "lights")
    val dry = code.removeSuffix("andthunder")
    return if (dry in SYMBOL_KINDS) dry to (dry != code) else null
}

/**
 * The numbers, times and dates of the weather in the language [tag] (`nb`, `nn`, `en`, `es`), written as the web writes them.
 * The words around them are the app's strings.
 */
class WeatherFormat(
    private val tag: String,
) {
    private val locale = Locale.forLanguageTag(tag)
    private val norwegian = tag == "nb" || tag == "nn"
    private val comma = tag != "en"

    /** Whole degrees or any whole number; a rounded -0 is 0. Norwegian writes the true minus sign. */
    fun whole(value: Double): String = number(value, 0)

    /** A number with at most one decimal, as rain in mm. */
    fun tenths(value: Double): String = number(value, 1)

    fun degrees(value: Double?): String? = value?.let { "${whole(it)}°" }

    private fun number(
        value: Double,
        decimals: Int,
    ): String {
        var text =
            if (decimals == 0) {
                // The web rounds whole degrees by `Math.round`: a half upwards, also under zero.
                floor(value + 0.5).toLong().toString()
            } else {
                BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).toPlainString()
            }
        if (text.contains('.')) text = text.trimEnd('0').trimEnd('.')
        val negative = text.startsWith('-') && text.any { it in '1'..'9' }
        val digits = text.removePrefix("-")
        val head = digits.substringBefore('.')
        val tail = digits.substringAfter('.', "")
        // Thousands are grouped as `NumbersFormat` groups them: Spanish from five digits.
        val grouped =
            if (head.length >= if (tag == "es") 5 else 4) {
                val between =
                    if (tag == "en") {
                        ","
                    } else if (tag == "es") {
                        "."
                    } else {
                        "\u00a0"
                    }
                head
                    .reversed()
                    .chunked(3)
                    .joinToString(between)
                    .reversed()
            } else {
                head
            }
        val sign =
            if (!negative) {
                ""
            } else if (norwegian) {
                "\u2212"
            } else {
                "-"
            }
        return sign + grouped + if (tail.isEmpty()) "" else (if (comma) "," else ".") + tail
    }

    /** `14:05` in Norway. */
    fun clock(time: Long): String = CLOCK.format(Instant.ofEpochMilli(time).atZone(Oslo))

    /** `14` in Norway. */
    fun hourOf(time: Long): String = HOUR.format(Instant.ofEpochMilli(time).atZone(Oslo))

    /** [time] on its own when it is of today, else with its weekday, as the web stamps an old answer. */
    fun stamp(
        time: Long,
        now: Long,
    ): String {
        if (osloDate(time) == osloDate(now)) return clock(time)
        val day = formatter("EEE").format(Instant.ofEpochMilli(time).atZone(Oslo))
        return when (tag) {
            "nb" -> "$day kl. ${clock(time)}"
            "es" -> "$day, ${clock(time)}"
            else -> "$day ${clock(time)}"
        }
    }

    /** A date of the answer in words: `fredag 13. mars`, `Friday, March 13`, capitalised. */
    fun longDate(date: String): String {
        val pattern =
            when (tag) {
                "en" -> "EEEE, MMMM d"
                "es" -> "EEEE, d 'de' MMMM"
                else -> "EEEE d. MMMM"
            }
        return capital(formatter(pattern).format(LocalDate.parse(date)))
    }

    /** The weekday alone: `fredag`. */
    fun weekday(date: String): String = capital(formatter("EEEE").format(LocalDate.parse(date)))

    /** The short weekday of a tab, without the full stop some languages end it with, which a tab has no room for. */
    fun shortDay(date: String): String = formatter("EEE").format(LocalDate.parse(date)).removeSuffix(".")

    fun lower(text: String): String = text.lowercase(locale)

    fun capital(text: String): String = text.replaceFirstChar { it.titlecase(locale) }

    private fun formatter(pattern: String) = DateTimeFormatter.ofPattern(pattern, locale)

    private companion object {
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        val HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH", Locale.ROOT)
    }
}

/** Yr has no Spanish. */
private fun yrLanguage(tag: String) = if (tag == "nb" || tag == "nn") tag else "en"

/** Yr's daily table for a cleared cell, otherwise its home page. */
internal fun yrAddress(
    tag: String,
    cell: WeatherCell?,
): String {
    if (cell == null) return "https://www.yr.no/${yrLanguage(tag)}"
    val path =
        when (tag) {
            "nb" -> "nb/v%C3%A6rvarsel/daglig-tabell"
            "nn" -> "nn/v%C3%AArvarsel/dagleg-tabell"
            else -> "en/forecast/daily-table"
        }
    return "https://www.yr.no/$path/${cell.lat},${cell.lon}"
}

/** Yr's precipitation map opens at country level whenever the forecast's cell is withheld. */
internal fun radarAddress(
    tag: String,
    cell: WeatherCell?,
): String {
    val language = yrLanguage(tag)
    val path = if (language == "en") "en/map/radar" else "$language/kart/radar"
    return "https://www.yr.no/$path" + (cell?.let { "/${it.lat},${it.lon}" } ?: "")
}

/** MET's page, where the credit links. */
const val MET_ADDRESS = "https://www.met.no/en"
