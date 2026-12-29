package no.turlink.app.warnings

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * The days the warnings are for, and what has run out when (map-screen R52): a port of the same in
 * `resources/js/warnings/model.ts`. The sources' days are Norway's, wherever the phone is. A warning past its end is dropped
 * here too, for an answer that was kept.
 */

private val OSLO: ZoneId = ZoneId.of("Europe/Oslo")

/** The date in Norway at [moment] (ms since the epoch). */
fun osloDate(moment: Long): LocalDate = Instant.ofEpochMilli(moment).atZone(OSLO).toLocalDate()

/** The date [ahead] days after the one Norway has at [now]. Counted in dates, not hours, so a change of the clocks moves nothing. */
fun dayDate(
    ahead: Int,
    now: Long,
): LocalDate = osloDate(now).plusDays(ahead.toLong())

/** The days of the list that have not run out. */
fun holding(
    days: List<ForecastDay>,
    now: Long,
): List<ForecastDay> = days.filter { it.to >= now }

/** The levels of [date], or null where the list has none that still holds: every region is then unknown. */
fun levelsOn(
    days: List<ForecastDay>,
    date: LocalDate,
    now: Long,
): Map<Int, Int>? = days.firstOrNull { it.date == date && it.to >= now }?.levels

/** When a warning stops holding; one that does not say holds. */
private fun endOf(warning: BriefWarning) = warning.to ?: Long.MAX_VALUE

/**
 * The warnings of a list that have not run out at [now]. A weather warning with no end has none while its list is current.
 * In a list that is [doubtful] (old, or not to be had again) nothing would ever call it off: it counts up to the third date
 * from the one the list was read on ([fetched] in Norway and the two dates after it), as far as a list is ever asked about.
 */
@Suppress("UNCHECKED_CAST")
fun <W : BriefWarning> running(
    warnings: List<W>,
    fetched: Long?,
    doubtful: Boolean,
    now: Long,
): List<W> {
    val last = fetched?.let { dayDate(2, it) }
    return warnings.mapNotNull { warning ->
        when {
            warning.to != null || !doubtful -> warning.takeIf { endOf(it) >= now }
            last == null || dayDate(0, now) > last -> null
            // Only one of MET's can be without an end.
            else -> (warning as? WeatherWarning)?.copy(lapses = last) as W?
        }
    }
}

/** Whether the list has anything of [source] that still holds at [now]. [failed]: no newer list can be had. */
fun holds(
    list: WarningList,
    source: Source,
    now: Long,
    failed: Boolean = false,
): Boolean {
    fun <W : BriefWarning> any(of: AreaList<W>) = running(of.warnings, of.fetched, failed || of.state != SourceState.OK, now).isNotEmpty()
    return when (source) {
        Source.AVALANCHE -> holding(list.avalanche.days, now).isNotEmpty()
        Source.FLOOD -> any(list.flood)
        Source.LANDSLIDE -> any(list.landslide)
        Source.WEATHER -> list.weather?.let { any(it) } == true
    }
}

/**
 * Whether a flood, landslide or weather warning is one of [date], a day of Norway's: it has not run out, and it holds for
 * some part of that date. One of 07:00 to 06:59 is the next day's too, for its morning: too much is safer than too little.
 * One that names no beginning or no end has none, though one that lapses counts no date after that.
 */
fun coversDay(
    warning: BriefWarning,
    date: LocalDate,
    now: Long,
): Boolean {
    val from = warning.from
    val to = warning.to
    val lapses = warning.lapses
    if (endOf(warning) < now || (from != null && date < osloDate(from))) return false
    if (lapses != null && date > lapses) return false
    return to == null || date <= osloDate(to)
}

/**
 * When a warning from an earlier day ends on [date], its last, or null. That day may have it for the morning alone, and what
 * says it of that day says until when.
 */
fun endingOn(
    warning: BriefWarning,
    date: LocalDate,
): Long? {
    val from = warning.from ?: return null
    val to = warning.to ?: return null
    return to.takeIf { osloDate(it) == date && osloDate(from) < date }
}

/**
 * Whether "no warning for [date]" may be said of a flood, landslide or weather source: it is current, and the day is at most
 * two after the one it was read on, which is as far as NVE is asked. Else it cannot be told, which is never the same.
 */
fun tellsNone(
    state: SourceState,
    fetched: Long?,
    date: LocalDate,
): Boolean = state == SourceState.OK && fetched != null && date <= dayDate(2, fetched)

/** The warnings of one day, the most serious first, and one of a colour nobody here knows last. */
fun <W : BriefWarning> warningsOn(
    warnings: List<W>,
    date: LocalDate,
    now: Long,
): List<W> =
    warnings
        .filter { coversDay(it, date, now) }
        .sortedWith(compareByDescending<W> { it.level }.thenComparator { a, b -> compareIds(a.id, b.id) })

/** NVE's ids are numbers and go by their value; MET's are texts. */
private fun compareIds(
    a: String,
    b: String,
): Int {
    val first = a.toLongOrNull()
    val second = b.toLongOrNull()
    return if (first != null && second != null) first.compareTo(second) else a.compareTo(b)
}

/** The warnings that begin after the last of the three days, which no day of the row would show. */
fun laterWarnings(
    warnings: List<WeatherWarning>,
    now: Long,
): List<WeatherWarning> {
    val last = dayDate(2, now)
    return warnings.filter { one -> endOf(one) >= now && one.from?.let { osloDate(it) > last } == true }
}

/** The warning of one region for one day of Norway's that still holds at [now], or null. */
fun warningOn(
    texts: Texts<AvalancheText>,
    region: Int,
    date: LocalDate,
    now: Long,
): AvalancheText? =
    texts.warnings.firstOrNull { text ->
        val from = text.validFrom
        val to = text.validTo
        text.regionId == region && to != null && to >= now && from != null && osloDate(from) == date
    }
