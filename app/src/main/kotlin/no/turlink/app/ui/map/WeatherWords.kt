package no.turlink.app.ui.map

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.weather.Block
import no.turlink.app.weather.Compass
import no.turlink.app.weather.Day
import no.turlink.app.weather.Outlook
import no.turlink.app.weather.Plot
import no.turlink.app.weather.Rain
import no.turlink.app.weather.RainKind
import no.turlink.app.weather.Shown
import no.turlink.app.weather.StartWait
import no.turlink.app.weather.SunState
import no.turlink.app.weather.WeatherFormat
import no.turlink.app.weather.comesFrom
import no.turlink.app.weather.currentHour
import no.turlink.app.weather.daysFrom
import no.turlink.app.weather.osloDate
import no.turlink.app.weather.outlook
import no.turlink.app.weather.sumOf
import no.turlink.app.weather.sunToday
import no.turlink.app.weather.symbolKind

/** What the chip says: what is seen on it, and [said] for a screen reader, which begins with exactly that. */
internal data class ChipSaid(
    val sym: String?,
    val degrees: String,
    /** The radar's sentence, in the mm's place: never both. */
    val next: String?,
    val rain: String?,
    val since: String?,
    val said: String,
)

/** The panel's top: the weather now, where it is for and today's sun. */
internal data class NowSaid(
    val sym: String?,
    val degrees: String?,
    val words: String?,
    val feels: String?,
    val place: String,
    /** The line where the sun neither rises nor sets today. */
    val sunLine: String?,
    val sunTimes: List<SunTime>,
)

/** When the sun rises ([up]) or sets today: [at] is seen, [said] is read. */
internal data class SunTime(
    val at: String,
    val said: String,
    val up: Boolean,
)

/** One day's tab. */
internal data class DayTab(
    val day: Day,
    /** "Today", or the date in words. */
    val name: String,
    val short: String,
    val high: String?,
    val low: String?,
    val said: String,
)

/** What is read off the chosen day: the day as a whole, or the step that is picked. */
internal data class Reading(
    val title: String,
    /** What stands to the right of the title. */
    val words: String?,
    val rain: String?,
    val wet: Boolean,
    val wind: String?,
    /** All of it in one line, for a screen reader. */
    val said: String,
)

/** The words of the weather (R46), put together as the web puts them together. */
internal class WeatherWords(
    val format: WeatherFormat,
    private val english: Boolean,
    private val text: (Int, Array<out Any>) -> String,
) {
    private fun say(
        @StringRes id: Int,
        vararg args: Any,
    ): String = text(id, args)

    /** MET's symbol code in words, or null for a code with none. */
    fun symbol(sym: String?): String? {
        val (kind, thunder) = symbolKind(sym) ?: return null
        val words = say(SYMBOLS.getValue(kind))
        return if (thunder) say(R.string.weather_sym_thunder, words) else words
    }

    /**
     * The chip at [time], or null where that hour has no temperature. While the radar has steps the clock is read again each
     * minute, so that its sentence counts down.
     */
    fun chip(
        shown: Shown,
        time: Long = shown.at,
    ): ChipSaid? {
        val hour = currentHour(shown.forecast, time)
        val t = hour.t ?: return null
        val degrees = "${format.whole(t)}°"
        // What the radar has to say stands in the mm's place, so that the two never disagree.
        val radar = shown.heard?.rain?.let { chipSentence(it, time) }
        val next = radar?.takeIf { it.isNotEmpty() }
        val rain = if (radar == null) hour.rain?.takeIf { it != 0.0 }?.let { "${format.tenths(it)} mm" } else null
        val fetched = if (shown.old) format.clock(shown.forecast.fetched) else null
        // "from 02:58": a time on its own would read as a clock.
        val since = fetched?.let { say(R.string.weather_chip_since, it) }
        val seen = listOfNotNull(degrees, next ?: rain, since).joinToString(" ")
        val words = listOfNotNull(symbol(hour.sym), fetched?.let { say(R.string.weather_chip_old, it) }).joinToString(", ")
        val all = listOf(seen, words).filter { it.isNotEmpty() }.joinToString(". ")
        return ChipSaid(hour.sym, degrees, next, rain, since, say(R.string.weather_chip_label, all))
    }

    /** The word for what falls, "precipitation" where MET does not say: never a guess. */
    private fun falls(kind: RainKind?) =
        say(
            when (kind) {
                RainKind.RAIN -> R.string.weather_chip_kind_rain
                RainKind.SLEET -> R.string.weather_chip_kind_sleet
                RainKind.SNOW -> R.string.weather_chip_kind_snow
                null -> R.string.weather_chip_kind_precipitation
            },
        )

    /**
     * What the radar puts on the chip in the place of the hour's mm: a short sentence when rain starts or stops, empty where it
     * stays dry for the two hours, and null where the hour's mm stand.
     */
    fun chipSentence(
        rain: Rain,
        time: Long,
    ): String? {
        val radar = outlook(rain, time)
        val minutes = (radar as? Outlook.Timed)?.minutes?.let { format.whole(it.toDouble()) }
        val kind = format.capital(falls(rain.kind))
        return when (radar) {
            is Outlook.Dry -> "".takeIf { minutes == null }
            is Outlook.Stops ->
                if (minutes == null) say(R.string.weather_chip_next_stops_soon) else say(R.string.weather_chip_next_stops, minutes)
            is Outlook.DryThen, is Outlook.Starts ->
                if (minutes == null) {
                    say(R.string.weather_chip_next_soon, kind)
                } else {
                    say(R.string.weather_chip_next_starts, kind, minutes)
                }
            else -> null
        }
    }

    /** The panel's sentence on the next two hours at [time]. */
    fun panelSentence(
        rain: Rain?,
        time: Long,
    ): String = panelSentence(outlook(rain, time), rain?.kind)

    private fun panelSentence(
        radar: Outlook,
        falling: RainKind?,
    ): String {
        val word = falls(falling)
        val kind = format.capital(word)
        val min = (radar as? Outlook.Timed)?.minutes?.let { format.whole(it.toDouble()) }
        return when (radar) {
            Outlook.Unseen -> say(R.string.weather_box_next_unseen)
            Outlook.Unavailable -> say(R.string.weather_box_next_unavailable)
            Outlook.Now -> say(R.string.weather_box_next_now, kind)
            is Outlook.Dry -> if (min == null) say(R.string.weather_box_next_dry) else say(R.string.weather_box_next_dry_part, min)
            is Outlook.Wet ->
                if (min == null) say(R.string.weather_box_next_wet, kind) else say(R.string.weather_box_next_wet_part, kind, min)
            is Outlook.Stops ->
                if (min == null) say(R.string.weather_box_next_stops_soon, kind) else say(R.string.weather_box_next_stops, kind, min)
            is Outlook.Starts ->
                if (min == null) say(R.string.weather_box_next_soon, kind) else say(R.string.weather_box_next_starts, kind, min)
            // "Dry for …, then rain" only where the radar saw all the time before it.
            is Outlook.DryThen ->
                if (min == null) say(R.string.weather_box_next_soon, kind) else say(R.string.weather_box_next_dry_then, word, min)
        }
    }

    /** Every sentence the panel can have, at their longest: the room its block keeps for them. */
    fun panelSentences(): List<String> {
        val timed = listOf<(Int?) -> Outlook>(Outlook::DryThen, Outlook::Starts, Outlook::Stops, Outlook::Dry, Outlook::Wet)
        val all =
            listOf(Outlook.Unseen, Outlook.Unavailable, Outlook.Now) +
                timed.flatMap { listOf(it(null), it(110)) }
        return all.flatMap { radar -> (RainKind.entries + null).map { panelSentence(radar, it) } }.distinct()
    }

    /** The word on waiting at the start of a previewed outing (`route-preview-wait`). */
    fun waiting(wait: StartWait): String {
        val minutes = wait.minutes ?: return say(R.string.routes_follow_wait_soon)
        return say(R.string.routes_follow_wait, format.whole(minutes.toDouble()))
    }

    fun now(
        shown: Shown,
        time: Long,
    ): NowSaid {
        val forecast = shown.forecast
        val hour = currentHour(forecast, time)
        val name = forecast.place?.let { if (english) it.nameEn else it.name }
        val near = if (name != null) say(R.string.weather_box_near, name) else say(R.string.weather_box_here)
        val place =
            forecast.height?.let { "$near, ${say(R.string.weather_box_masl, format.whole(it))}" } ?: near
        val sun = sunToday(forecast, time)
        val line =
            when (sun?.state) {
                SunState.MIDNIGHT_SUN -> say(R.string.weather_box_midnight_sun)
                SunState.POLAR_NIGHT -> say(R.string.weather_box_polar_night)
                else -> null
            }
        val times =
            if (sun?.state != SunState.RISES_AND_SETS) {
                emptyList()
            } else {
                listOfNotNull(
                    sun.rise?.let { format.clock(it) }?.let { SunTime(it, say(R.string.weather_box_sunrise, it), up = true) },
                    sun.set?.let { format.clock(it) }?.let { SunTime(it, say(R.string.weather_box_sunset, it), up = false) },
                )
            }
        return NowSaid(
            sym = hour.sym,
            degrees = format.degrees(hour.t),
            words = symbol(hour.sym),
            feels = hour.feels?.let { say(R.string.weather_box_feels, format.whole(it)) },
            place = place,
            sunLine = line,
            sunTimes = times,
        )
    }

    fun tabs(
        shown: Shown,
        time: Long,
    ): List<DayTab> {
        val today = osloDate(time)
        val unknown = say(R.string.weather_box_unknown)
        return daysFrom(shown.forecast, time).map { day ->
            val first = day.date == today
            val name = if (first) say(R.string.weather_box_today) else format.longDate(day.date)
            val low = format.degrees(day.tmin)
            val high = format.degrees(day.tmax)
            val range = "${say(R.string.weather_box_low_high)} ${low ?: unknown} / ${high ?: unknown}"
            val short = if (first) name else format.shortDay(day.date)
            // The tab's name begins with exactly what is seen, and then says it in words.
            val tabbed = "$short ${high ?: unknown} ${low ?: unknown}"
            val said = listOfNotNull(tabbed, name.takeUnless { first }, symbol(day.sym), range).joinToString(", ")
            DayTab(day, name, short, high, low, said)
        }
    }

    /** The reading of the step [picked], or of the whole day [tab] with no step. */
    fun reading(
        tab: DayTab,
        plot: Plot?,
        picked: Block?,
        time: Long,
    ): Reading {
        val unknown = say(R.string.weather_box_unknown)
        if (picked == null) {
            // Today's drawing is the next twelve hours, over midnight too, so its sums are theirs and not the date's.
            val total = if (tab.day.date == osloDate(time) && plot != null) sumOf(plot.blocks) else null
            val rain = if (total != null) total.rain else tab.day.rain
            val chance = if (total != null) total.chance else tab.day.chance
            val speed = if (total != null) total.wind else tab.day.wind
            val gust = if (total != null) total.gust else tab.day.gust
            val wind = speed?.let { gusting(say(R.string.weather_box_up_to, speed(it)), gust) }
            val words = symbol(tab.day.sym)
            return Reading(
                title = tab.name,
                words = words,
                rain = fallen(rain, chance),
                wet = (rain ?: 0.0) != 0.0,
                wind = wind,
                said = said(tab.name, listOfNotNull(words), fallen(rain, chance) ?: unknown, wind ?: unknown),
            )
        }
        val hour = picked.hour
        val long = hour.span > 1
        val date = osloDate(picked.from)
        val day = if (date == osloDate(time)) say(R.string.weather_box_today) else format.weekday(date)
        val starts = format.degrees(hour.t)
        val ends = if (long) format.degrees(picked.after) else null
        val temperature =
            if (starts != null && ends != null && starts != ends) say(R.string.weather_box_span, starts, ends) else starts
        val compass = hour.dir?.let { say(FROM.getValue(comesFrom(it))) }
        val wind = hour.wind?.let { gusting(listOfNotNull(speed(it), compass).joinToString(" "), hour.gust) }
        val words = symbol(hour.sym)?.let(format::lower)
        val title =
            if (long) {
                say(R.string.weather_box_between, day, format.hourOf(picked.from), format.hourOf(picked.to))
            } else {
                say(R.string.weather_box_at, day, format.hourOf(picked.from))
            }
        val rain = fallen(hour.rain, hour.chance)
        return Reading(
            title = title,
            words = listOfNotNull(temperature ?: NumbersFormat.NONE, words).joinToString(", "),
            rain = rain,
            wet = (hour.rain ?: 0.0) != 0.0,
            wind = wind,
            said = said(title, listOfNotNull(temperature ?: unknown, words), rain ?: unknown, wind ?: unknown),
        )
    }

    private fun said(
        title: String,
        sky: List<String>,
        rain: String,
        wind: String,
    ): String {
        val parts =
            listOf(
                sky.joinToString(", "),
                "${say(R.string.weather_box_rain)} $rain",
                "${say(R.string.weather_box_wind)} $wind",
            )
        return "$title: ${parts.filter { it.isNotEmpty() }.joinToString(". ")}"
    }

    /** The rain and its chance, the word for none, or null when unknown. */
    private fun fallen(
        rain: Double?,
        chance: Double?,
    ): String? {
        if (rain == null) return null
        if (rain == 0.0) return say(R.string.weather_box_dry)
        val amount = "${format.tenths(rain)} mm"
        return if (chance == null) amount else "$amount, ${format.tenths(chance)} %"
    }

    private fun speed(wind: Double) = "${format.whole(wind)} m/s"

    private fun gusting(
        wind: String,
        gust: Double?,
    ) = if (gust == null) wind else "$wind, ${say(R.string.weather_box_gust, format.whole(gust))}"

    companion object {
        /** The words of each kind of weather MET names ([no.turlink.app.weather.SYMBOL_KINDS]). */
        internal val SYMBOLS: Map<String, Int> =
            mapOf(
                "clearsky" to R.string.weather_sym_clearsky,
                "fair" to R.string.weather_sym_fair,
                "partlycloudy" to R.string.weather_sym_partlycloudy,
                "cloudy" to R.string.weather_sym_cloudy,
                "fog" to R.string.weather_sym_fog,
                "lightrain" to R.string.weather_sym_lightrain,
                "rain" to R.string.weather_sym_rain,
                "heavyrain" to R.string.weather_sym_heavyrain,
                "lightsleet" to R.string.weather_sym_lightsleet,
                "sleet" to R.string.weather_sym_sleet,
                "heavysleet" to R.string.weather_sym_heavysleet,
                "lightsnow" to R.string.weather_sym_lightsnow,
                "snow" to R.string.weather_sym_snow,
                "heavysnow" to R.string.weather_sym_heavysnow,
                "lightrainshowers" to R.string.weather_sym_lightrainshowers,
                "rainshowers" to R.string.weather_sym_rainshowers,
                "heavyrainshowers" to R.string.weather_sym_heavyrainshowers,
                "lightsleetshowers" to R.string.weather_sym_lightsleetshowers,
                "sleetshowers" to R.string.weather_sym_sleetshowers,
                "heavysleetshowers" to R.string.weather_sym_heavysleetshowers,
                "lightsnowshowers" to R.string.weather_sym_lightsnowshowers,
                "snowshowers" to R.string.weather_sym_snowshowers,
                "heavysnowshowers" to R.string.weather_sym_heavysnowshowers,
            )

        private val FROM: Map<Compass, Int> =
            mapOf(
                Compass.N to R.string.weather_box_from_n,
                Compass.NE to R.string.weather_box_from_ne,
                Compass.E to R.string.weather_box_from_e,
                Compass.SE to R.string.weather_box_from_se,
                Compass.S to R.string.weather_box_from_s,
                Compass.SW to R.string.weather_box_from_sw,
                Compass.W to R.string.weather_box_from_w,
                Compass.NW to R.string.weather_box_from_nw,
            )
    }
}

/** The words in the language of the screen. */
@Composable
internal fun rememberWeatherWords(): WeatherWords {
    val language = AppLocale.of(LocalConfiguration.current).tag
    val resources = LocalResources.current
    return remember(language, resources) {
        WeatherWords(WeatherFormat(language), english = language == "en") { id, args -> resources.getString(id, *args) }
    }
}
