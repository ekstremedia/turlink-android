package no.turlink.app.stats

import java.time.DateTimeException
import java.time.LocalDate

/** The four zoom levels of the walking calendar, using ISO date prefixes as keys. */
enum class Period(
    val length: Int,
) {
    DAY(10),
    MONTH(7),
    YEAR(4),
    ALL(0),
}

/** One slot on the ridge. A gap has no values. Only a non-hour slot with a walk has a target date. */
data class Peak(
    val date: String,
    val end: String,
    val target: String,
    val values: Values?,
)

/** The difference against the preceding month or year, through the same local date if still in progress. */
data class Comparison(
    val delta: Long,
    val previous: String,
    val until: String,
    val partial: Boolean,
)

/** Start hour of the busiest two-hour window, and weekday with the most distance (Monday is zero). */
data class Habits(
    val hour: Int,
    val weekday: Int,
)

/** Complete crossings and metres along the next Lindesnes–Nordkapp crossing. */
data class Norway(
    val count: Long,
    val distance: Long,
    val length: Long,
)

/** Calendar arithmetic follows resources/js/stats/calendar.ts. Only the viewer's today uses a time zone. */
fun today(): String = LocalDate.now().toString()

/** A walk can already be on tomorrow's date in the viewer's time zone. */
fun lastDate(
    days: List<Day>,
    now: String,
): String = maxOf(days.lastOrNull()?.date ?: now, now)

/** The zoom level of a validated key. */
fun period(key: String): Period =
    when {
        key == "all" -> Period.ALL
        key.length == 10 -> Period.DAY
        key.length == 7 -> Period.MONTH
        else -> Period.YEAR
    }

private fun firstDate(key: String): LocalDate =
    LocalDate.parse(
        when (key.length) {
            4 -> "$key-01-01"
            7 -> "$key-01"
            else -> key
        },
    )

/** Accept only complete, real calendar keys, including leading zeroes for month and day. */
internal fun validKey(key: String): Boolean =
    try {
        (key.length == 4 || key.length == 7 || key.length == 10) && firstDate(key).toString().startsWith(key)
    } catch (_: DateTimeException) {
        false
    }

private fun inRange(
    key: String,
    days: List<Day>,
    now: String,
): Boolean = key in (days.firstOrNull()?.date ?: now).take(key.length)..lastDate(days, now).take(key.length)

/** Restore a previous selection, falling back to the last month with a walk when the history has changed. */
fun initial(
    key: String,
    days: List<Day>,
    now: String,
): String {
    val requested = key.removePrefix("#")
    if (requested == "all" || (validKey(requested) && inRange(requested, days, now))) return requested
    return (days.lastOrNull()?.date ?: now).take(7)
}

/** Move by one calendar unit. Only day arrows skip empty dates. */
fun adjacent(
    key: String,
    direction: Int,
    days: List<Day>,
    now: String,
): String? {
    require(direction == -1 || direction == 1)
    if (key == "all" || days.isEmpty()) return null
    if (period(key) == Period.DAY) {
        return if (direction < 0) days.lastOrNull { it.date < key }?.date else days.firstOrNull { it.date > key }?.date
    }
    val months = if (period(key) == Period.YEAR) 12L else 1L
    val next = firstDate(key).plusMonths(months * direction).toString().take(key.length)
    return next.takeIf { inRange(it, days, now) }
}

/** Keep a selected walked date when zooming in. Otherwise prefer the latest walk in this period. */
fun changePeriod(
    to: Period,
    key: String,
    anchor: String,
    days: List<Day>,
): String {
    if (to == Period.ALL) return "all"
    val here = if (key == "all") "" else key
    if (to.length <= here.length) return here.take(to.length)
    if (anchor.startsWith(here) && days.any { it.date == anchor }) return anchor.take(to.length)
    val latest = days.lastOrNull { it.date.startsWith(here) } ?: days.lastOrNull()
    return latest?.date?.take(to.length) ?: key
}

/** Sum measured values only. Null stays null until at least one walk supplies the reading. */
fun totals(days: List<Day>): Values {
    var distance = 0L
    var time = 0L
    var steps: Long? = null
    var climb: Long? = null
    var calories: Long? = null
    for (day in days) {
        val values = day.values
        distance += values.distance
        time += values.time
        values.steps?.let { steps = (steps ?: 0L) + it }
        values.climb?.let { climb = (climb ?: 0L) + it }
        values.calories?.let { calories = (calories ?: 0L) + it }
    }
    return Values(distance, time, steps, climb, calories)
}

/** Walk the sorted dates once. Clip Monday weeks at year boundaries and open a week's last walked date. */
fun peaks(
    key: String,
    days: List<Day>,
    detail: Detail?,
    now: String,
): List<Peak> {
    val kind = period(key)
    if (kind == Period.DAY) {
        val hours = detail?.days?.get(key)?.hours
        return List(24) { Peak(it.toString(), "", "", hours?.get(it)) }
    }
    var at = if (kind == Period.ALL) firstDate((days.firstOrNull()?.date ?: now).take(7)) else firstDate(key)
    val end =
        when (kind) {
            Period.ALL -> firstDate(lastDate(days, now).take(7)).plusMonths(1)
            Period.YEAR -> at.plusYears(1)
            else -> at.plusMonths(1)
        }
    val result = mutableListOf<Peak>()
    var i = 0
    val first = at.toString()
    while (i < days.size && days[i].date < first) i++
    while (at < end) {
        val date = at.toString()
        at =
            when (kind) {
                Period.ALL -> at.plusMonths(1)
                Period.YEAR -> minOf(end, at.plusDays(8L - at.dayOfWeek.value))
                else -> at.plusDays(1)
            }
        val last = at.minusDays(1).toString()
        val from = i
        while (i < days.size && days[i].date <= last) i++
        val bucket = days.subList(from, i)
        val values =
            if (bucket.isEmpty()) {
                null
            } else if (bucket.size == 1) {
                bucket.first().values
            } else {
                totals(bucket)
            }
        result.add(Peak(date, last, bucket.lastOrNull()?.date.orEmpty(), values))
    }
    return result
}

/** Compare like periods only, excluding incomplete sensor counts and periods with fewer than two starts. */
fun comparison(
    key: String,
    days: List<Day>,
    measure: Int,
    now: String,
): Comparison? {
    if (key.length != 4 && key.length != 7) return null
    val previous = adjacent(key, -1, days, now) ?: return null
    val partial = now.startsWith(key)
    // Subtracting on the calendar clamps March 31 and leap day to the prior February's last day.
    val until =
        when {
            !partial -> firstDate(key).minusDays(1)
            key.length == 4 -> LocalDate.parse(now).minusYears(1)
            else -> LocalDate.parse(now).minusMonths(1)
        }.toString()
    val currentDays = days.filter { it.date.startsWith(key) }
    val previousDays = days.filter { it.date.startsWith(previous) && it.date <= until }
    if (!currentDays.comparable(measure) || !previousDays.comparable(measure)) return null
    return Comparison(totals(currentDays)[measure]!! - totals(previousDays)[measure]!!, previous, until, partial)
}

private fun List<Day>.comparable(measure: Int): Boolean =
    sumOf { it.starts.toLong() } >= 2 &&
        all {
            it.values[measure] != null &&
                (measure != 2 || it.coverage.steps == it.coverage.total) &&
                (measure != 3 || it.coverage.climb == it.coverage.total)
        }

/** Use the month's clock or a single day's hours. The two-hour window can wrap around midnight. */
fun habits(
    key: String,
    days: List<Day>,
    months: Map<String, List<Long>>,
    detail: Detail?,
): Habits? {
    if (days.sumOf { it.starts.toLong() } < 5) return null
    val hours = LongArray(24)
    if (period(key) == Period.DAY) {
        detail
            ?.days
            ?.get(key)
            ?.hours
            ?.forEach { (hour, values) -> hours[hour] = values.distance }
    } else {
        for ((month, clock) in months) {
            if (key == "all" || month.startsWith(key)) clock.forEachIndexed { h, distance -> hours[h] += distance }
        }
    }
    if (hours.none { it > 0 }) return null
    val weekdays = LongArray(7)
    for (day in days) weekdays[LocalDate.parse(day.date).dayOfWeek.value - 1] += day.values.distance
    val hour = hours.indices.maxBy { hours[it] + hours[(it + 1) % 24] }
    return Habits(hour, weekdays.indices.maxBy { weekdays[it] })
}

/** Reset progress to zero at every full crossing. */
fun norway(metres: Long): Norway {
    val length = 2_518_000L
    return Norway(metres / length, metres % length, length)
}
