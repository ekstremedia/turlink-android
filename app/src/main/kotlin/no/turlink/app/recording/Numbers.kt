package no.turlink.app.recording

import kotlin.math.floor

/**
 * The numbers of the walk so far (map-screen R36): ascent, height and the height profile, on the smoothed heights of R44 and ported
 * from `turlink-core` (`crates/turlink-core/src/heights.rs`) so that what the phone shows for a set of fixes is what the server
 * stores for them. `NumbersTest` pins the port against the core's own cases (`ascent.json`, copied by
 * `scripts/sync-core-cases.sh`), which a cargo test writes and never rewrites.
 */
object Numbers {
    /** The smallest change in metres that counts towards ascent: a change counts only once the height is this far from the last that counted. */
    const val ASCENT_THRESHOLD_M = 3.0

    /** The most samples the height profile is drawn from (decision 36). */
    const val PROFILE_MAX_SAMPLES = 300

    /**
     * The heights to show for one unbroken run, one for each point and null where a point has none (the core's `smooth_heights`):
     * smoothed on a recorded run, the points' own on a planned or drawn one. The points themselves are not changed.
     */
    fun smoothed(run: List<HeightFix>): List<Double?> {
        val smooth = SmoothRun.of(run)
        var known = 0
        return run.map { fix -> if (fix.ele?.isFinite() == true) smooth.shown(known++) else null }
    }

    /**
     * The ascent in metres of runs, a run being one unbroken segment (a pause or a break starts a new one), on the filtered
     * heights: a point with no height is skipped and does not break its run, a run of fewer than two heights counts for nothing,
     * and the runs are added. Null when no run has two heights, as the server's `ascent_m` is left out then.
     */
    fun ascent(runs: List<List<HeightFix>>): Double? {
        var total: Double? = null
        for (run in runs) {
            val smooth = SmoothRun.of(run)
            if (smooth.size < 2) continue
            val climb = Climb()
            for (index in 0 until smooth.size) climb.step(smooth.counted(index))
            total = (total ?: 0.0) + climb.ascent
        }
        return total
    }

    /** Whole metres, rounded half up (3.5 is 4, -0.5 is 0), and never minus zero. */
    fun wholeMetres(metres: Double): Long = floor(metres + 0.5).toLong()

    /**
     * The heights the profile is drawn from: all of them up to 300, else 300 of them, the `k`-th (0 to 299) being sample number
     * `round(k * (n - 1) / 299)`, so the first and the last are always in. Whole-number arithmetic, half up: 299 is odd, so no `k`
     * lands exactly on a half.
     */
    fun <T> profileSamples(heights: List<T>): List<T> {
        val n = heights.size
        if (n <= PROFILE_MAX_SAMPLES) return heights.toList()
        val last = PROFILE_MAX_SAMPLES - 1
        return List(PROFILE_MAX_SAMPLES) { k -> heights[((2L * k * (n - 1) + last) / (2L * last)).toInt()] }
    }

    /** What the profile's place shows: "Waiting for elevation" until two samples have a height, then the samples to draw. */
    sealed interface Profile {
        data object Waiting : Profile

        data class Drawn(
            val samples: List<Double>,
        ) : Profile
    }

    /** The profile of the walk's [heights] (the known ones, in the order they were taken). */
    fun profile(heights: List<Double>): Profile = if (heights.size < 2) Profile.Waiting else Profile.Drawn(profileSamples(heights))

    /** The height numbers of a walk as of its latest kept fix ([WalkHeights]); [fixes] is how many it was made from. */
    data class Heights(
        val fixes: Int = 0,
        val ascentM: Double? = null,
        val heightM: Double? = null,
        val profile: Profile = Profile.Waiting,
    )

    /** The four numbers of the finish dialog, three of them also in the walk's bar, unformatted (R36); [NumbersFormat] writes them. */
    data class Live(
        val timeMs: Long,
        val distanceM: Double,
        val ascentM: Double?,
        val heightM: Double?,
        val profile: Profile,
    )

    /**
     * The numbers of a walk as the recorder holds it: whole walk, hidden stretches included (R19: they are computed on the device
     * and never leave it). The height is the latest kept fix's, a dash (null) when that fix has none.
     */
    fun live(
        walk: Walk,
        heights: Heights,
        now: Long,
    ): Live =
        Live(
            timeMs = walk.runningMs(now),
            distanceM = walk.distanceM,
            ascentM = heights.ascentM,
            heightM = heights.heightM,
            profile = heights.profile,
        )
}

/** The climb over heights taken one by one: the sum of the rises that are each at least the threshold from the height that last counted. */
internal class Climb(
    var ascent: Double = 0.0,
    private var reference: Double = Double.NaN,
) {
    fun step(height: Double) {
        if (reference.isNaN()) {
            reference = height
        } else if (height - reference >= Numbers.ASCENT_THRESHOLD_M) {
            ascent += height - reference
            reference = height
        } else if (reference - height >= Numbers.ASCENT_THRESHOLD_M) {
            reference = height
        }
    }

    fun copy() = Climb(ascent, reference)
}
