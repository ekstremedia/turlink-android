package no.turlink.app.recording

import kotlin.math.abs

/**
 * One point as the height rules read it: its height above mean sea level (null, or not a number, for none) and when it was taken
 * (null for a drawn point of a track edited on the web).
 */
data class HeightFix(
    val ele: Double?,
    val timeMs: Long? = null,
)

/**
 * The known heights of one unbroken run (a segment) and the smoothed ones (map-screen R44): a port of `turlink-core`'s
 * `smooth.rs`, pinned to 1e-9 by the core's cases (`NumbersTest`). Two passes, each centred on the value it replaces: the
 * **median** of the neighbourhood, then the **mean** of those medians. The neighbourhood is as many values on each side, recorded
 * within 15 s, at most 15. A run with fewer than two times is planned or drawn: the five-point median alone, and it is shown as it is.
 *
 * Fixes can be added one at a time: only the values near the new end are worked out again (the core's `splice`), so a fix costs
 * the same after ten hours as after a minute. The result is bit for bit that of working out the whole run at once.
 */
class SmoothRun {
    private var raw = DoubleArray(INITIAL_CAPACITY)
    private var times = LongArray(INITIAL_CAPACITY)
    private var medians = DoubleArray(INITIAL_CAPACITY)
    private var filtered = DoubleArray(INITIAL_CAPACITY)
    private val window = DoubleArray(2 * REACH + 1)

    /** Fixes with a time, with a height or not: two of them make the run a recorded one. */
    private var timed = 0

    /** The number of known heights. */
    var size = 0
        private set

    private val recorded get() = timed >= 2

    /** The heights before this index are final: no later [add] changes them (unless [add] says the rule changed). */
    val settled get() = maxOf(0, size - 2 * MARGIN)

    /** The height to show: smoothed on a recorded run, the point's own on a planned or drawn one. */
    fun shown(index: Int): Double = if (recorded) filtered[index] else raw[index]

    /** The height ascent is counted on: the filtered one, on a planned run too. */
    fun counted(index: Int): Double = filtered[index]

    /** Takes the next point of the run. True when the run became a recorded one with it, so that every height may have changed. */
    fun add(fix: HeightFix): Boolean {
        val wasRecorded = recorded
        val known = push(fix)
        val changed = recorded != wasRecorded
        if (changed) {
            refresh(0, 0)
        } else if (known) {
            refresh(maxOf(0, size - 1 - MARGIN), maxOf(0, size - 1 - 2 * MARGIN))
        }
        return changed
    }

    /** Stores the point; true when it has a height. */
    private fun push(fix: HeightFix): Boolean {
        if (fix.timeMs != null) timed++
        val height = fix.ele?.takeIf { it.isFinite() } ?: return false
        if (size == raw.size) {
            raw = raw.copyOf(size * 2)
            times = times.copyOf(size * 2)
            medians = medians.copyOf(size * 2)
            filtered = filtered.copyOf(size * 2)
        }
        raw[size] = height
        times[size] = fix.timeMs ?: NO_TIME
        size++
        return true
    }

    private fun refresh(
        from: Int,
        valueFrom: Int,
    ) {
        for (index in from until size) medians[index] = medianAt(index)
        for (index in valueFrom until size) {
            if (!recorded) {
                filtered[index] = medians[index]
                continue
            }
            val reach = reach(index)
            val middle = medians[index]
            // As differences from the middle one, from the earliest: the core's order, which the last digit depends on.
            var sum = 0.0
            for (near in index - reach..index + reach) sum += medians[near] - middle
            filtered[index] = middle + sum / (2 * reach + 1)
        }
    }

    /** How many values on each side of [index] were recorded within the window: as many on one side as on the other. */
    private fun reach(index: Int): Int {
        val at = times[index]
        if (at == NO_TIME) return 0
        val most = minOf(REACH, index, size - 1 - index)
        var reach = 0
        while (reach < most && near(at, times[index - reach - 1]) && near(at, times[index + reach + 1])) reach++
        return reach
    }

    private fun near(
        at: Long,
        other: Long,
    ) = other != NO_TIME && abs(at - other) <= WINDOW_MS

    /** The first pass at [index]. */
    private fun medianAt(index: Int): Double {
        val end = index == 0 || index == size - 1
        if (recorded && end && size >= END_RULE_FROM && times[index] != NO_TIME) {
            // Tukey's end rule: the median of the end value itself, its neighbour, and the line through the two values beside it
            // carried on to the end. A steady slope stays; a lone bad value goes.
            val beside = windowMedian(if (index == 0) 1 else size - 2)
            val beyond = windowMedian(if (index == 0) 2 else size - 3)
            window[0] = raw[index]
            window[1] = beside
            window[2] = 3.0 * beside - 2.0 * beyond
            window.sort(0, 3)
            return window[1]
        }
        return windowMedian(index)
    }

    /** The median of the neighbourhood of [index], which is centred and so has an odd number of values. */
    private fun windowMedian(index: Int): Double {
        val fewest = minOf(MEDIAN_HALF, index, size - 1 - index)
        val half = if (recorded) maxOf(fewest, reach(index)) else fewest
        raw.copyInto(window, 0, index - half, index + half + 1)
        window.sort(0, 2 * half + 1)
        return window[half]
    }

    companion object {
        /** How far in time, to each side, a neighbourhood reaches. */
        private const val WINDOW_MS = 15_000L

        /** The most values a neighbourhood takes from each side. */
        private const val REACH = 15

        /** The fewest values on each side the median takes where there are that many: the five-point median of a planned line. */
        private const val MEDIAN_HALF = 2

        /** The fewest values for the end rule: each end needs the two medians beside it. */
        private const val END_RULE_FROM = 4

        /** How far from a new value a median can change: the reach, and the two values the end rule looks past it. */
        private const val MARGIN = REACH + 3

        private const val NO_TIME = Long.MIN_VALUE
        private const val INITIAL_CAPACITY = 16

        /** A whole run at once. */
        fun of(run: List<HeightFix>): SmoothRun =
            SmoothRun().also { smooth ->
                run.forEach { smooth.push(it) }
                smooth.refresh(0, 0)
            }
    }
}

/**
 * The height numbers of a walk being recorded, one fix at a time: the smoothed height, profile and ascent (R36, R44). What it
 * keeps is so that a fix costs a fixed amount of work however long the walk is: the runs' heights ([SmoothRun]) and the ascent
 * counted over the heights of the present run that are final.
 *
 * Not safe for more than one thread: the recorder's queue is the only caller.
 */
class WalkHeights {
    private val runs = ArrayList<SmoothRun>()
    private var fixes = 0

    /** The ascent of the runs before the present one; null while none of them has two heights. */
    private var earlier: Double? = null

    /** The climb over the first [counted] heights of the present run, which no later fix changes. */
    private var climb = Climb()
    private var counted = 0

    private var latestHasHeight = false

    /** Takes the next kept fix; [newSegment] starts a new run. */
    fun add(
        fix: HeightFix,
        newSegment: Boolean,
    ) {
        if (newSegment || runs.isEmpty()) {
            earlier = ascent()
            runs += SmoothRun()
            climb = Climb()
            counted = 0
        }
        val run = runs.last()
        if (run.add(fix)) {
            climb = Climb()
            counted = 0
        }
        while (counted < run.settled) climb.step(run.counted(counted++))
        latestHasHeight = fix.ele?.isFinite() == true
        fixes++
    }

    /** The ascent so far, or null while no run has two heights. */
    private fun ascent(): Double? {
        val run = runs.lastOrNull()
        if (run == null || run.size < 2) return earlier
        val present = climb.copy()
        for (index in counted until run.size) present.step(run.counted(index))
        return (earlier ?: 0.0) + present.ascent
    }

    /** What the screens show now. */
    fun shown(): Numbers.Heights {
        val run = runs.lastOrNull()
        return Numbers.Heights(
            fixes = fixes,
            ascentM = ascent(),
            heightM = if (latestHasHeight && run != null) run.shown(run.size - 1) else null,
            profile = Numbers.profile(Known(runs)),
        )
    }

    /** The shown heights of all the runs as one list, read in place: the profile picks 300 of them. */
    private class Known(
        private val runs: List<SmoothRun>,
    ) : AbstractList<Double>(),
        RandomAccess {
        override val size = runs.sumOf { it.size }

        override fun get(index: Int): Double {
            var at = index
            for (run in runs) {
                if (at < run.size) return run.shown(at)
                at -= run.size
            }
            throw IndexOutOfBoundsException("index $index, size $size")
        }
    }
}
