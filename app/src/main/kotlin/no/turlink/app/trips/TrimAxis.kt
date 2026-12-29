package no.turlink.app.trips

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Where the fixes of a track lie on the trimmer's slider (map-screen R44). It runs over time, because a drive home is most of the kilometres
 * and little of the time; over distance for a track without times. A port of the web's `record/trim-axis.ts`.
 *
 * Only places on a screen are worked out here. Every number the trimmer shows is [TrimTrack]'s.
 */
class TrimAxis private constructor(
    val by: By,
    /** One for each fix, never going back: milliseconds, metres, or (a track that neither lasts nor moves) the fix's number. */
    private val at: DoubleArray,
) {
    enum class By { TIME, DISTANCE, INDEX }

    /** The last fix's place: how long the slider is. */
    val total: Double = at.lastOrNull() ?: 0.0

    /** Where the fix [index] stands, 0 to 1. */
    fun share(index: Int): Double = if (total > 0) at[index] / total else 0.0

    /** The fix nearest to [share] of the way along, the earlier of two that are as near. */
    fun nearest(share: Double): Int {
        val value = share * total
        var low = 0
        var high = at.lastIndex
        while (low < high) {
            val middle = (low + high) / 2
            if (at[middle] < value) low = middle + 1 else high = middle
        }
        return if (low > 0 && value - at[low - 1] <= at[low] - value) low - 1 else low
    }

    companion object {
        fun of(fixes: List<TrimFix>): TrimAxis {
            // A fix without a time stands where the last timed one did, and a clock that ran backwards does not move the slider.
            var latest: Long? = null
            val time =
                added(fixes.size) { i ->
                    latest = fixes[i - 1].t ?: latest
                    val before = latest
                    val t = fixes[i].t
                    if (t == null || before == null) 0.0 else (t - before).toDouble()
                }
            if ((time.lastOrNull() ?: 0.0) > 0) return TrimAxis(By.TIME, time)
            val distance = added(fixes.size) { legM(fixes[it - 1], fixes[it]) }
            if ((distance.lastOrNull() ?: 0.0) > 0) return TrimAxis(By.DISTANCE, distance)
            return TrimAxis(By.INDEX, added(fixes.size) { 1.0 })
        }

        /** The places from [step], the way from the fix before: a step back or an unknown one stands still. */
        private fun added(
            size: Int,
            step: (Int) -> Double,
        ) = DoubleArray(size).also { at ->
            for (i in 1 until size) at[i] = at[i - 1] + step(i).let { if (it > 0) it else 0.0 }
        }
    }
}

/** The profile behind the trimmer's handles: the speed where the track has times, else the height. */
class TrimProfile private constructor(
    val of: Of,
    /** The unbroken runs of the line: each point's place along the slider and its height in the box, both 0 to 1 (0 is the top). */
    val runs: List<List<Pair<Float, Float>>>,
) {
    enum class Of { SPEED, HEIGHT, NONE }

    companion object {
        /** The most points: about one to a pixel of the slider. */
        const val COLUMNS = 300

        /** The speed that fills the box at least, so that a walk's noise is not stretched over it, and the climb that does. */
        private const val SPEED_FLOOR_MS = 3.0
        private const val HEIGHT_FLOOR_M = 10.0

        /** The lowest value keeps a little room under it and the highest over it. */
        private const val BOTTOM = 0.94
        private const val SPAN = 0.86

        /** Fixes in one column are one point, their mean. A fix with no value is left out, and the line stops at a break. */
        fun of(
            fixes: List<TrimFix>,
            axis: TrimAxis,
        ): TrimProfile {
            val of = if (axis.by == TrimAxis.By.TIME) Of.SPEED else Of.HEIGHT
            val runs = mutableListOf<List<Pair<Double, Double>>>()
            var run = mutableListOf<Pair<Double, Double>>()
            var column = -1
            var places = 0.0
            var values = 0.0
            var count = 0

            fun point() {
                if (count > 0) run += places / count to values / count
                places = 0.0
                values = 0.0
                count = 0
            }

            fun stop() {
                point()
                if (run.isNotEmpty()) runs += run
                run = mutableListOf()
            }
            fixes.forEachIndexed { i, fix ->
                if (fix.gap) stop()
                val value = (if (of == Of.SPEED) speedAt(fixes, i) else fix.ele)?.takeIf { it.isFinite() } ?: return@forEachIndexed
                val place = axis.share(i)
                val here = floor(place * (COLUMNS - 1)).toInt()
                if (here != column) point()
                column = here
                places += place
                values += value
                count++
            }
            stop()
            if (runs.isEmpty()) return TrimProfile(Of.NONE, emptyList())
            val low = if (of == Of.SPEED) 0.0 else runs.minOf { one -> one.minOf { it.second } }
            val high = runs.maxOf { one -> one.maxOf { it.second } }
            val span = max(if (of == Of.SPEED) SPEED_FLOOR_MS else HEIGHT_FLOOR_M, high - low)
            return TrimProfile(
                of,
                runs.map { one -> one.map { (x, value) -> x.toFloat() to (BOTTOM - SPAN * (value - low) / span).toFloat() } },
            )
        }

        /** The speed at a fix as the core reads it: the recorded one, else the leg's distance over its time. */
        private fun speedAt(
            fixes: List<TrimFix>,
            index: Int,
        ): Double? {
            val fix = fixes[index]
            if (fix.gap || index == 0) return null
            val before = fixes[index - 1]
            val millis = (fix.t ?: return null) - (before.t ?: return null)
            if (millis <= 0) return null
            return fix.speed?.takeIf { it.isFinite() && it >= 0 } ?: (legM(before, fix) / (millis / 1000.0))
        }
    }
}

/** Metres in a degree of latitude; a leg is short enough to be measured flat. */
private const val METRES_PER_DEGREE = 111_195.0

/** Metres between two fixes that are joined: nothing across a break. */
private fun legM(
    before: TrimFix,
    fix: TrimFix,
): Double {
    if (fix.gap) return 0.0
    val north = (fix.lat - before.lat) * METRES_PER_DEGREE
    val east = (fix.lon - before.lon) * METRES_PER_DEGREE * cos(fix.lat * PI / 180)
    return hypot(north, east).takeIf { it.isFinite() } ?: 0.0
}

/** The two ends of a cut, as the numbers of the new first and last fix, both kept. **Null is an end that is not cut** (R44). */
data class TrimEnds(
    val from: Int? = null,
    val to: Int? = null,
) {
    enum class End { FROM, TO }

    val cut: Boolean get() = from != null || to != null

    /** The fix the handle of [end] stands at, in a track whose last fix is [last]. */
    fun at(
        end: End,
        last: Int,
    ): Int {
        val start = (from ?: 0).coerceIn(0, max(0, last - 1))
        return if (end == End.FROM) start else (to ?: last).coerceIn(min(start + 1, last), last)
    }

    /** How far the handle of [end] may go: one fix stays between them. */
    fun limits(
        end: End,
        last: Int,
    ): IntRange = if (end == End.FROM) 0..max(0, at(End.TO, last) - 1) else min(at(End.FROM, last) + 1, last)..last

    /** With the handle of [end] at [index], or as near as it may go. Put back where it began, it is an end that is not cut again. */
    fun moved(
        end: End,
        index: Int,
        last: Int,
    ): TrimEnds {
        val next = index.coerceIn(limits(end, last))
        return if (end == End.FROM) copy(from = next.takeIf { it != 0 }) else copy(to = next.takeIf { it != last })
    }
}
