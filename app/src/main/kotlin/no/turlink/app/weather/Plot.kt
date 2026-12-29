package no.turlink.app.weather

import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * The drawing of one day in the forecast panel (R46): which steps of the answer it is made of, where each stands across it,
 * the temperature's line and the height of the rain. A port of `resources/js/weather/plot.ts`. Everything stands by its TIME on
 * one axis, so a day of hours, a day of MET's six hours and the day where the one becomes the other are drawn by the same
 * rules, and a day of 23 or 25 hours needs none of its own.
 */

private const val HOUR_MS = 60 * 60 * 1000L

/** Today is always the next twelve hours, so that it is not empty late in the evening. */
private const val TODAY_HOURS = 12

/** The fewest degrees the drawing's height stands for: a day that hardly changes is not drawn as a mountain. */
private const val LEAST_DEGREES = 5.0

/** The least rain, in mm an hour, that fills the bars' height: beside single hours, and on a day of six hours (6 mm each). */
private const val FULL_RAIN_HOURS = 1.6
private const val FULL_RAIN_SIX_HOURS = 1.0

/** The height the temperature's line is drawn in, in dp; the width is 100. */
const val LINE_HEIGHT = 58.0

/** One step of the forecast, an hour or six: what a bar shows and what can be picked. */
data class Block(
    val hour: Hour,
    /** When what [hour] says of symbol and rain starts and ends. */
    val from: Long,
    val to: Long,
    /** The middle of its bar and band, and their width, in percent of the drawing. */
    val x: Double,
    val width: Double,
    /** How far down the line's height its temperature is; null when that is unknown. */
    val y: Double?,
    /** The temperature at the next step, where one tells it: what six hours end at. */
    val after: Double?,
    /** The rain an hour, from 0 to 1 of the bars' height; null when unknown. */
    val bar: Double?,
)

/** A moment with a label: the time, temperature and wind of [hour] at [x], and its symbol at [sky] where there is one. */
data class Tick(
    val hour: Hour,
    val x: Double,
    val y: Double?,
    val sky: Double?,
)

/** A point of the line: [x] in percent across, [y] down the line's height. */
data class Spot(
    val x: Double,
    val y: Double,
)

/** A step of the line's curve, to [end] by its two control points. */
data class Curve(
    val first: Spot,
    val second: Spot,
    val end: Spot,
)

/** A stretch of the temperature's line whose every temperature is known. */
data class Run(
    val start: Spot,
    val curves: List<Curve>,
)

data class Plot(
    val blocks: List<Block>,
    val ticks: List<Tick>,
    /** The temperature's line, broken where a temperature is unknown. */
    val runs: List<Run>,
    /** How far down 0 degrees is, on a day that has both sides of it. */
    val zero: Double?,
)

private val Hour.end: Long get() = time + span * HOUR_MS
private val Hour.long: Boolean get() = span > 1

/** Midnight in Norway at the end of [date]. */
private fun midnightAfter(date: String): Long =
    LocalDate
        .parse(date)
        .plusDays(1)
        .atStartOfDay(Oslo)
        .toInstant()
        .toEpochMilli()

/** The hour of the day in Norway at [time]. */
private fun hourInOslo(time: Long): Int = Instant.ofEpochMilli(time).atZone(Oslo).hour

/** What a day is drawn from, and the times at the drawing's two edges. [closing] is the first step after the day: it only ends the line. */
private class Steps(
    val drawn: List<Hour>,
    val closing: Hour?,
    val today: Boolean,
    val from: Long,
    val to: Long,
)

private fun stepsOf(
    forecast: Forecast,
    date: String,
    now: Long,
): Steps? {
    val all = listOf(forecast.now) + forecast.hours
    val current = currentHour(forecast, now)
    val ahead = all.drop(all.indexOfFirst { it === current })
    val today = date == osloDate(now)
    // Another day than today begins with its first step, so a day of six hours begins an hour or two after midnight.
    val first = if (today) 0 else ahead.indexOfFirst { osloDate(it.time) == date }
    if (first < 0) return null
    val from = ahead[first].time
    val until = if (today) from + TODAY_HOURS * HOUR_MS else midnightAfter(date)
    val after = (first + 1 until ahead.size).firstOrNull { ahead[it].time >= until }
    val drawn = ahead.subList(first, after ?: ahead.size)
    val closing = after?.let { ahead[it] }
    // Where the answer ends first, the rest stays empty, and six hours that pass the end are still drawn whole.
    return Steps(drawn, closing, today, from, closing?.time ?: max(until, drawn.last().end))
}

/** A curve through the points that never swings past one of them (monotone, Fritsch and Carlson). */
private fun curve(points: List<Spot>): Run {
    val slope =
        points.indices.map { i ->
            val before = points.getOrNull(i - 1)
            val after = points.getOrNull(i + 1)
            if (before == null || after == null) {
                0.0
            } else {
                val left = (points[i].y - before.y) / (points[i].x - before.x)
                val right = (after.y - points[i].y) / (after.x - points[i].x)
                if (left * right <= 0) 0.0 else 2 * left * right / (left + right)
            }
        }
    return Run(
        points.first(),
        (1 until points.size).map { i ->
            val from = points[i - 1]
            val to = points[i]
            val third = (to.x - from.x) / 3
            Curve(Spot(from.x + third, from.y + slope[i - 1] * third), Spot(to.x - third, to.y - slope[i] * third), to)
        },
    )
}

/** [date] as a drawing, or null when the answer has no step of it. [date] is today or later by the clock at [now]. */
fun plotOf(
    forecast: Forecast,
    date: String,
    now: Long,
): Plot? {
    val day = stepsOf(forecast, date, now) ?: return null
    val steps = if (day.closing != null) day.drawn + day.closing else day.drawn

    fun across(time: Long) = (time - day.from).toDouble() / (day.to - day.from) * 100

    val known = steps.mapNotNull { it.t }
    val high = known.maxOrNull() ?: 0.0
    val low = known.minOrNull() ?: 0.0
    val give = max(0.0, LEAST_DEGREES - (high - low)) / 2

    fun down(t: Double) = (high + give - t) / (high - low + 2 * give) * LINE_HEIGHT

    // A bar's height is the rain an hour, so that six hours of it are as wide as six and no taller than they were.
    fun rate(hour: Hour) = hour.rain?.let { it / hour.span }
    val least = if (day.drawn.all { it.long }) FULL_RAIN_SIX_HOURS else FULL_RAIN_HOURS
    val full = max(least, day.drawn.maxOf { rate(it) ?: 0.0 })

    val blocks =
        day.drawn.mapIndexed { i, hour ->
            Block(
                hour = hour,
                from = hour.time,
                to = hour.end,
                // An hour stands on its mark, under its number. Six hours stand between theirs and the next.
                x = across(if (hour.long) (hour.time + hour.end) / 2 else hour.time),
                width = across(hour.end) - across(hour.time),
                y = hour.t?.let(::down),
                after = steps.getOrNull(i + 1)?.t,
                bar = rate(hour)?.let { it / full },
            )
        }

    // Marks two hours apart today and four on another day, by the clock, and one for each six hours. An hour's mark that
    // would stand close to the next one gives way to it.
    val marked =
        steps.filterIndexed { i, hour ->
            when {
                i == 0 || hour === day.closing || hour.long -> true
                day.today -> (hour.time - day.from) % (2 * HOUR_MS) == 0L
                else -> hourInOslo(hour.time) % 4 == 0
            }
        }
    val apart = (if (day.today) 2 else 3) * HOUR_MS
    val ticks =
        marked
            .filterIndexed { i, hour ->
                val next = marked.getOrNull(i + 1)
                next == null || (day.today && i == 0) || next.time - hour.time >= apart
            }.map { hour ->
                val at = across(hour.time)
                val middle = if (hour === day.closing) null else across((hour.time + hour.end) / 2)
                Tick(hour, at, hour.t?.let(::down), if (hour.long) middle else at)
            }

    val stretches = mutableListOf(mutableListOf<Spot>())
    for (hour in steps) {
        val t = hour.t
        if (t == null) stretches.add(mutableListOf()) else stretches.last().add(Spot(across(hour.time), down(t)))
    }

    return Plot(
        blocks = blocks,
        ticks = ticks,
        runs = stretches.filter { it.size > 1 }.map(::curve),
        zero = if (known.isNotEmpty() && high.roundToInt() > 0 && low.roundToInt() < 0) down(0.0) else null,
    )
}

/**
 * The block a finger at [x] percent of the drawing means: the one it is furthest inside, or else nearest to. So a press between
 * two hours takes the nearer, and one anywhere on six hours takes them.
 */
fun blockAt(
    blocks: List<Block>,
    x: Double,
): Int {
    fun outside(block: Block) = abs(block.x - x) - block.width / 2
    var best = 0
    blocks.forEachIndexed { i, block -> if (outside(block) < outside(blocks[best])) best = i }
    return best
}

/** What the blocks add up to: today's numbers, which are of the hours drawn and not of the date. */
data class Sums(
    val rain: Double?,
    val chance: Double?,
    val wind: Double?,
    val gust: Double?,
)

/** What no block tells is left out, and so is a rain of 0 while one of them does not tell: dry is only said when all of them say it. */
fun sumOf(blocks: List<Block>): Sums {
    val rain = blocks.mapNotNull { it.hour.rain }
    val total = (rain.sum() * 10).roundToInt() / 10.0
    return Sums(
        rain = total.takeIf { it > 0 || (rain.isNotEmpty() && rain.size == blocks.size) },
        chance = blocks.mapNotNull { it.hour.chance }.maxOrNull(),
        wind = blocks.mapNotNull { it.hour.wind }.maxOrNull(),
        gust = blocks.mapNotNull { it.hour.gust }.maxOrNull(),
    )
}
