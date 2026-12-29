package no.turlink.app.ui.stats

import android.content.Context
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.stats.Comparison
import no.turlink.app.stats.Coverage
import no.turlink.app.stats.Peak
import no.turlink.app.stats.Period
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** The site's units, date labels and comparisons for the ridge and the owner's single walk. */
internal class StatsWords(
    private val context: Context,
) {
    private val language = AppLocale.of(context)
    private val locale = Locale.forLanguageTag(language.tag)
    private val style = NumbersFormat.style(language.tag)
    private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
    private val short = DateTimeFormatter.ofPattern(if (language == AppLocale.EN) "MMM d" else "d MMM", locale)
    private val month = DateTimeFormatter.ofPattern(if (language == AppLocale.ES) "LLLL 'de' uuuu" else "LLLL uuuu", locale)
    private val tick = DateTimeFormatter.ofPattern("LLL uuuu", locale)
    private val measures =
        listOf(R.string.stats_distance, R.string.stats_time, R.string.stats_steps, R.string.stats_climb, R.string.stats_calories)

    fun metric(index: Int) = context.getString(measures[index])

    fun count(n: Number) = NumbersFormat.number(n.toDouble(), 0, 0, style)

    fun hour(n: Int) = (n % 24).toString().padStart(2, '0') + ":00"

    fun weekday(n: Int) = DayOfWeek.of(n + 1).getDisplayName(TextStyle.FULL, locale)

    fun lastFix(ms: Long): String =
        DateTimeFormatter
            .ofLocalizedDateTime(FormatStyle.SHORT)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    fun label(key: String): String =
        when (key.length) {
            10 -> date.format(LocalDate.parse(key))
            7 -> month.format(YearMonth.parse(key))
            4 -> key
            3 -> context.getString(R.string.stats_all)
            else -> hour(key.toInt())
        }

    fun monthTick(
        key: String,
        year: Boolean,
    ) = YearMonth.parse(key.take(7)).let {
        if (year) tick.format(it) else it.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
    }

    fun peak(
        kind: Period,
        peak: Peak,
    ): String =
        when (kind) {
            Period.ALL -> label(peak.date.take(7))
            Period.YEAR -> short.format(LocalDate.parse(peak.date)) + " – " + short.format(LocalDate.parse(peak.end))
            else -> label(peak.date)
        }

    fun format(
        measure: Int,
        value: Long?,
    ): String {
        if (value == null) return context.getString(R.string.stats_unknown)
        return when (measure) {
            0 ->
                if (value < 1000) {
                    context.getString(R.string.units_metres, count(value))
                } else {
                    context.getString(
                        R.string.units_kilometres,
                        NumbersFormat.number(value / 1000.0, 0, if (value < 10000) 2 else 1, style),
                    )
                }
            1 -> {
                val minutes = (value + 30) / 60
                when {
                    value < 60 -> context.getString(R.string.units_duration_seconds, count(value))
                    minutes < 60 -> context.getString(R.string.units_duration_minutes, count(minutes))
                    else -> context.getString(R.string.units_duration_hours, count(minutes / 60), count(minutes % 60))
                }
            }
            2 -> count(value)
            3 -> context.getString(R.string.units_metres, if (value < 0) "-" + count(abs(value)) else count(value))
            else -> context.getString(R.string.stats_kcal, count(value))
        }
    }

    fun coverage(
        metric: Int,
        coverage: Coverage?,
    ): String? {
        if (coverage == null) return null
        val known =
            when (metric) {
                2 -> coverage.steps
                3 -> coverage.climb
                else -> return null
            }
        return if (known in 1 until coverage.total) context.getString(R.string.stats_from, count(known), count(coverage.total)) else null
    }

    fun compare(
        metric: Int,
        result: Comparison,
    ): String {
        val prior =
            if (result.partial) {
                val first = result.previous + if (result.previous.length == 4) "-01-01" else "-01"
                short.format(LocalDate.parse(first)) + " – " + label(result.until)
            } else {
                label(result.previous)
            }
        if (result.delta == 0L) return context.getString(R.string.stats_same, prior)
        val message = if (result.delta > 0) R.string.stats_more else R.string.stats_less
        return context.getString(message, format(metric, abs(result.delta)), prior)
    }
}
