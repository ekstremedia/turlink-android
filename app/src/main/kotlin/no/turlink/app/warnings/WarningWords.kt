package no.turlink.app.warnings

import android.net.Uri
import no.turlink.app.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * The warnings in words (map-screen R52): a port of the words of `resources/js/warnings/model.ts`, held to the shared cases
 * where those reach (D18). The texts are the web's own (`warnings.*`), a time is Norway's, and nothing here names a place or
 * asks for anything.
 */

private val OSLO: ZoneId = ZoneId.of("Europe/Oslo")

/** MET's page about its warnings, as its own answer names it. */
const val MET_WARNINGS = "https://www.met.no/vaer-og-klima/ekstremvaervarsler-og-andre-farevarsler"

/** The licence of MET's words. */
const val MET_LICENCE = "https://creativecommons.org/licenses/by/4.0/"

/** Where a weather warning is, in MET's words, and which language they are. */
data class WarningPlace(
    val text: String,
    val language: WarningLanguage,
)

/** MET's words of [language] where it has them, else its Norwegian ones; null where it has none. */
fun weatherArea(
    area: String,
    areaEn: String?,
    language: WarningLanguage,
): WarningPlace? =
    when {
        language == WarningLanguage.EN && !areaEn.isNullOrEmpty() -> WarningPlace(areaEn, WarningLanguage.EN)
        area.isNotEmpty() -> WarningPlace(area, WarningLanguage.NB)
        else -> null
    }

/** Varsom's page of one region on one day. */
fun varsomRegion(
    language: WarningLanguage,
    name: String,
    date: LocalDate,
): String {
    val base = if (language == WarningLanguage.NB) "snoskred/varsling/varsel" else "en/snow/forecast/warning"
    return "https://www.varsom.no/$base/${Uri.encode(name)}/$date"
}

/** The source's own page of its warnings, of one day where it has a page for each. */
fun sourcePage(
    source: Source,
    language: WarningLanguage,
    date: LocalDate,
): String =
    when (source) {
        Source.AVALANCHE -> {
            val base = if (language == WarningLanguage.NB) "snoskred/varsling" else "en/snow/forecast"
            "https://www.varsom.no/$base/"
        }

        Source.WEATHER -> {
            MET_WARNINGS
        }

        Source.FLOOD, Source.LANDSLIDE -> {
            "https://www.varsom.no/flom-og-jordskred/varsling/?date=$date"
        }
    }

/** What a link to [sourcePage] says. */
fun siteName(source: Source): String = if (source == Source.WEATHER) "met.no" else "Varsom.no"

/** The times of the warnings as the app's language writes them, in Norway, as the web's `Intl` formats do. */
class WarningTimes(
    /** The app's language: `nb`, `nn`, `en` or `es`. */
    val tag: String,
) {
    private val locale = Locale.forLanguageTag(tag)

    /** `tor. 24. des., 07:00`: a moment with its date. */
    fun stamp(time: Long): String =
        format(
            when (tag) {
                "en" -> "EEE, MMM d, HH:mm"
                "es" -> "EEE, d MMM, HH:mm"
                else -> "EEE d. MMM, HH:mm"
            },
            time,
        )

    /** A moment of a weather warning's period: its weekday, and its date too where [dated]. */
    fun period(
        time: Long,
        dated: Boolean,
    ): String {
        if (dated) return stamp(time)
        val pattern =
            when (tag) {
                "nb" -> "EEE 'kl.' HH:mm"
                "es" -> "EEE, HH:mm"
                else -> "EEE HH:mm"
            }
        return format(pattern, time)
    }

    /** `06:59`. */
    fun clock(time: Long): String = format("HH:mm", time)

    /** `torsdag 24. desember`: the day a list or a level is of. */
    fun longDay(date: LocalDate): String =
        formatter(
            when (tag) {
                "en" -> "EEEE, MMMM d"
                "es" -> "EEEE, d 'de' MMMM"
                else -> "EEEE d. MMMM"
            },
        ).format(date)

    /** `lør. 26.`: the third day of the day row. */
    fun thirdDay(date: LocalDate): String = formatter(if (tag == "nb" || tag == "nn") "EEE d." else "EEE d").format(date)

    private fun format(
        pattern: String,
        time: Long,
    ): String = formatter(pattern).format(Instant.ofEpochMilli(time).atZone(OSLO))

    private fun formatter(pattern: String) = DateTimeFormatter.ofPattern(pattern, locale)
}

/** Every text of ours that a warning is said with, in the app's language. [say] reads a string resource. */
class WarningWords(
    tag: String,
    private val say: (Int, Array<out Any>) -> String,
) {
    /** NVE's and MET's language for this one. */
    val language: WarningLanguage = WarningLanguage.of(tag)
    val times = WarningTimes(tag)

    fun text(
        id: Int,
        vararg args: Any,
    ): String = say(id, args)

    /** An avalanche level in words; anything that is not one of NVE's six is unknown, never calm. */
    fun levelName(level: Int?): String = text(level?.let(LEVELS::getOrNull) ?: R.string.warnings_unknown)

    /** A flood, landslide or weather level as it is coloured. */
    fun hazardLevel(level: Int): String = text(HAZARD_LEVELS.getOrNull(level - 2) ?: R.string.warnings_unknown)

    /** A flood or landslide warning in a row's words: the hazard, the level as a number (the map's) and its name. */
    fun hazardTitle(
        hazard: Source,
        level: Int,
    ): String {
        val words = if (hazard == Source.FLOOD) R.string.warnings_flood_here else R.string.warnings_landslide_here
        return text(words, "$level", hazardLevel(level))
    }

    /** What MET's event is called. One nobody here knows is a weather warning all the same. */
    fun eventName(event: String?): String = text(EVENTS[event] ?: R.string.warnings_weather_one)

    /** What a weather warning is of, and its level as a number and its name, or that the level is unknown. */
    fun weatherTitle(
        event: String?,
        level: Int,
    ): String =
        if (level == 0) {
            text(R.string.warnings_weather_unknown_level, eventName(event))
        } else {
            text(R.string.warnings_weather_here, eventName(event), "$level", hazardLevel(level))
        }

    /**
     * "from Sat 07:00 until Sun 20:00" of a weather warning: its beginning only while it is to come, and its end, or that
     * none is given. A weekday alone says which date only for the three days of the day row: a time beyond them has its
     * date too, so that next week is not read as this one. [time] writes a moment, with its date where asked.
     */
    fun weatherPeriod(
        from: Long?,
        to: Long?,
        now: Long,
        time: (Long, Boolean) -> String = times::period,
    ): String {
        fun written(at: Long) = time(at, osloDate(at) > dayDate(2, now))
        val start = from?.takeIf { it > now }?.let { text(R.string.warnings_weather_from, written(it)) }
        val end =
            if (to != null) {
                text(R.string.warnings_weather_until, written(to))
            } else {
                text(R.string.warnings_weather_no_end)
            }
        return listOfNotNull(start, end).joinToString(" ")
    }

    /** "until 06:59" of a warning that ends on [date] and began before it, or null. */
    fun untilText(
        warning: BriefWarning,
        date: LocalDate,
    ): String? = endingOn(warning, date)?.let { text(R.string.warnings_until, times.clock(it)) }

    /** Said where a source cannot be had. */
    fun unavailable(source: Source): String =
        text(
            when (source) {
                Source.AVALANCHE -> R.string.warnings_unavailable
                Source.FLOOD -> R.string.warnings_flood_unavailable
                Source.LANDSLIDE -> R.string.warnings_landslide_unavailable
                Source.WEATHER -> R.string.warnings_weather_unavailable
            },
        )

    /** Said where what is shown of a source is old, with its time. */
    fun old(
        source: Source,
        time: String,
    ): String =
        text(
            when (source) {
                Source.AVALANCHE -> R.string.warnings_note_old
                Source.FLOOD -> R.string.warnings_flood_old
                Source.LANDSLIDE -> R.string.warnings_landslide_old
                Source.WEATHER -> R.string.warnings_weather_old
            },
            time,
        )

    private companion object {
        val LEVELS =
            listOf(
                R.string.warnings_level_0,
                R.string.warnings_level_1,
                R.string.warnings_level_2,
                R.string.warnings_level_3,
                R.string.warnings_level_4,
                R.string.warnings_level_5,
            )
        val HAZARD_LEVELS =
            listOf(R.string.warnings_hazard_level_2, R.string.warnings_hazard_level_3, R.string.warnings_hazard_level_4)
        val EVENTS =
            mapOf(
                "wind" to R.string.warnings_event_wind,
                "gale" to R.string.warnings_event_gale,
                "rain" to R.string.warnings_event_rain,
                "snow" to R.string.warnings_event_snow,
                "ice" to R.string.warnings_event_ice,
                "rainFlood" to R.string.warnings_event_rain_flood,
                "blowingSnow" to R.string.warnings_event_blowing_snow,
                "stormSurge" to R.string.warnings_event_storm_surge,
                "polarLow" to R.string.warnings_event_polar_low,
                "forestFire" to R.string.warnings_event_forest_fire,
                "icing" to R.string.warnings_event_icing,
                "lightning" to R.string.warnings_event_lightning,
            )
    }
}
