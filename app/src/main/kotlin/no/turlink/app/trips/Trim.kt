package no.turlink.app.trips

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.HeightFix
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Numbers

/** One fix of a track to trim (map-screen R44); what is not known is null. */
data class TrimFix(
    val lat: Double,
    val lon: Double,
    val ele: Double? = null,
    /** UTC milliseconds. A track without times is measured, and has no drive and no standstill. */
    val t: Long? = null,
    /** Metres per second, as the device measured it. */
    val speed: Double? = null,
    /** The first fix after a break: it is not joined to the one before. */
    val gap: Boolean = false,
)

/** The numbers of a stretch of a track, counted as the saved trip's are: nothing across a break. */
data class TrimNumbers(
    val distanceM: Double,
    /** Seconds; null when no run has two timed fixes. */
    val durationS: Double?,
    /** Null when no run has two heights. */
    val ascentM: Double?,
)

/** What cutting a track at two fixes keeps, and what each end loses. */
data class TrimMeasure(
    val kept: TrimNumbers,
    val lostStart: TrimNumbers,
    val lostEnd: TrimNumbers,
)

/** The cuts worth offering, as the fixes that become the new first and last one; both are kept. */
data class TrimCuts(
    /** A drive lies before it. */
    val from: Int? = null,
    val to: Int? = null,
    /** What lies after [to]; null with it. */
    val reason: TrimReason? = null,
)

enum class TrimReason { DRIVE, STANDSTILL }

/**
 * Where to cut the start and the end off a recorded trip, and what a cut keeps: a port of `turlink-core`'s `trim.rs` line for line,
 * whose head explains the rules. `TrimTest` pins it against the core's cases (`trim.json`). Nothing is cut here.
 *
 * The costly part of measuring (the trigonometry) is done once, so [measure] can be asked at every step of a dragged handle.
 */
class TrimTrack(
    private val fixes: List<TrimFix>,
) {
    /** Whether a fix is joined to the one before it: not the first, no break, both with a position. */
    private val joined = BooleanArray(fixes.size)

    /** Metres along the track to each fix. */
    private val alongM = DoubleArray(fixes.size)

    init {
        for (index in 1 until fixes.size) {
            joined[index] = !fixes[index].gap && placed(fixes[index - 1]) && placed(fixes[index])
            alongM[index] = alongM[index - 1] + if (joined[index]) metres(index - 1, index) else 0.0
        }
    }

    /** Where a drive or a standstill begins at an end of the track. */
    fun suggest(): TrimCuts {
        val pauses = pauses()
        val drives = drives()
        val walked = walkedMs(pauses, drives)
        val total = walked.lastOrNull() ?: 0

        // Whether a drive with [beyond] of walking between it and its end, and [before] on its other side, is part of that end.
        fun isEnd(
            beyond: Long,
            before: Long,
        ) = beyond < WALKING_BEYOND_MS && beyond < before

        // From each end inwards: the walking beyond a drive only grows, so the first refusal ends the search.
        val from = drives.takeWhile { isEnd(walked[it.first], total - walked[it.last]) }.lastOrNull()?.last
        val driveEnd = drives.takeLastWhile { isEnd(total - walked[it.last], walked[it.first]) }.firstOrNull()?.first
        val standstill = standstill(pauses)
        // The one that cuts more; a drive with a stop after it is a drive.
        val still = standstill != null && (driveEnd == null || standstill < driveEnd)
        // A cut that leaves fewer than two fixes keeps no trip.
        val to = (if (still) standstill else driveEnd)?.takeIf { it > (from ?: 0) }
        return TrimCuts(
            from,
            to,
            if (to == null) {
                null
            } else if (still) {
                TrimReason.STANDSTILL
            } else {
                TrimReason.DRIVE
            },
        )
    }

    /** The numbers of what is kept and lost when the track is cut to the fixes [from] to [to]; null when they are not such a pair. */
    fun measure(
        from: Int,
        to: Int,
    ): TrimMeasure? {
        if (from < 0 || from > to || to > fixes.lastIndex) return null
        return TrimMeasure(numbers(from, to), numbers(0, from), numbers(to, fixes.lastIndex))
    }

    private fun numbers(
        from: Int,
        to: Int,
    ): TrimNumbers {
        val runs = runs(from, to)
        var durationMs: Long? = null
        for (run in runs) {
            val times = run.mapNotNull { fixes[it].t }
            // One time is no span: it would read as "no time passed".
            if (times.size >= 2) durationMs = (durationMs ?: 0) + (times.max() - times.min())
        }
        return TrimNumbers(
            alongM[to] - alongM[from],
            durationMs?.let { it / 1000.0 },
            Numbers.ascent(runs.map { run -> run.map { HeightFix(fixes[it].ele, fixes[it].t) } }),
        )
    }

    /** The fixes [from] to [to], split at the breaks. */
    private fun runs(
        from: Int,
        to: Int,
    ): List<IntRange> {
        val starts = listOf(from) + (from + 1..to).filter { !joined[it] }
        return starts.mapIndexed { i, start -> start..(starts.getOrNull(i + 1)?.minus(1) ?: to) }
    }

    private fun placed(fix: TrimFix) = fix.lat.isFinite() && fix.lon.isFinite()

    private fun metres(
        from: Int,
        to: Int,
    ) = Geodesy.between(LatLon(fixes[from].lat, fixes[from].lon), LatLon(fixes[to].lat, fixes[to].lon))

    private fun millis(
        from: Int,
        to: Int,
    ): Long? {
        val (first, last) = fixes[from].t to fixes[to].t
        return if (first == null || last == null) null else last - first
    }

    /** Milliseconds from the fix before [index] to it; null when they are not joined, one has no time, or the clock ran backwards. */
    private fun legMs(index: Int): Long? = if (joined[index]) millis(index - 1, index)?.takeIf { it >= 0 } else null

    /** The drives, in order, as the fixes each begins and ends at. */
    private fun drives(): List<IntRange> {
        val drives = mutableListOf<IntRange>()
        // Where the stretch over walking pace that is being read began, how long it has been over the drive speed in a row, and whether that
        // has been long enough.
        var first: Int? = null
        var last = 0
        var fastMs = 0L
        var driven = false

        fun ends() {
            first?.takeIf { driven }?.let { drives += it..last }
            first = null
            fastMs = 0
            driven = false
        }
        for (index in 1 until fixes.size) {
            val millis = legMs(index)
            // Two fixes at the same time say nothing about speed, and must not end a drive.
            if (millis == 0L) continue
            val speed =
                millis?.let {
                    fixes[index].speed?.takeIf { speed -> speed.isFinite() && speed >= 0 }
                        ?: ((alongM[index] - alongM[index - 1]) / (it / 1000.0))
                }
            if (millis == null || speed == null || speed <= WALKING_PACE_MS) {
                ends()
                continue
            }
            if (first == null) first = index - 1
            last = index
            fastMs = if (speed > DRIVE_SPEED_MS) fastMs + millis else 0
            driven = driven || fastMs >= DRIVE_MIN_MS
        }
        ends()
        return drives
    }

    /** The pauses of every unbroken run of timed fixes, as the fixes each begins and ends at, in order. */
    private fun pauses(): List<IntRange> {
        val found = mutableListOf<IntRange>()
        var first = 0
        while (first < fixes.size) {
            var last = first
            while (last < fixes.lastIndex && legMs(last + 1) != null) last++
            if (fixes[first].t != null) pausesOf(first, last, found)
            first = last + 1
        }
        return found
    }

    /** The core's `movement::pauses` over the fixes [start] to [end], which all have a time and are in order. */
    private fun pausesOf(
        start: Int,
        end: Int,
        found: MutableList<IntRange>,
    ) {
        // The fix looked at after another: the first at least the minimum spacing later, else the last.
        fun after(from: Int): Int? {
            for (next in from + 1..end) if (millis(from, next)!! >= MIN_FIX_SPACING_MS) return next
            return end.takeIf { from < end }
        }
        var anchor = start
        while (anchor < end) {
            fun near(fix: Int) = metres(anchor, fix) <= PAUSE_RADIUS_M
            var last = anchor
            while (millis(anchor, last)!! < PAUSE_MIN_MS) last = after(last)?.takeIf(::near) ?: break
            if (millis(anchor, last)!! < PAUSE_MIN_MS) {
                anchor = after(anchor)!!
                continue
            }
            while (true) last = after(last)?.takeIf(::near) ?: break
            found += anchor..last
            anchor = last
        }
    }

    /** Milliseconds of walking from the first fix to each fix: the legs that are neither a drive nor a pause. */
    private fun walkedMs(
        pauses: List<IntRange>,
        drives: List<IntRange>,
    ): LongArray {
        val walking = BooleanArray(fixes.size) { true }
        (pauses + drives).forEach { walking.fill(false, it.first + 1, it.last + 1) }
        val walked = LongArray(fixes.size)
        for (index in 1 until fixes.size) walked[index] = walked[index - 1] + if (walking[index]) legMs(index) ?: 0 else 0
        return walked
    }

    /** The fix a standstill that lasts to the end of the track begins at. */
    private fun standstill(pauses: List<IntRange>): Int? {
        val stay = pauses.lastOrNull()?.takeIf { it.last == fixes.lastIndex } ?: return null
        var first = stay.first
        // Back over the pauses that are the same stay, broken by a fix or two that strayed.
        for (earlier in pauses.asReversed().drop(1)) {
            val sameStay =
                (earlier.last + 1..first).all { legMs(it) != null } &&
                    millis(earlier.last, first)!! < PAUSE_MIN_MS &&
                    metres(earlier.last, first) <= PAUSE_RADIUS_M
            if (!sameStay) break
            first = earlier.first
        }
        return first.takeIf { (millis(first, stay.last) ?: 0) >= STANDSTILL_MS }
    }

    /** The core's limits for walking (`trim::WALKING`) and for a pause (`movement.rs`). */
    companion object {
        const val WALKING_PACE_MS = 10.0 / 3.6
        const val DRIVE_SPEED_MS = 25.0 / 3.6
        const val DRIVE_MIN_MS = 30_000L
        const val WALKING_BEYOND_MS = 10 * 60_000L
        const val STANDSTILL_MS = 10 * 60_000L
        private const val PAUSE_RADIUS_M = 10.0
        private const val PAUSE_MIN_MS = 60_000L
        private const val MIN_FIX_SPACING_MS = 200L
    }
}
