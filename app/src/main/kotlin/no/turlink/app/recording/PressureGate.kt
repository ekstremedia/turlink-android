package no.turlink.app.recording

import kotlin.math.abs

/**
 * **A single bad barometer reading does not become a height** (R44): every sample of the sensor goes through here before the
 * height is read from it. The sensor gives some five samples a second, and no real climb or descent moves 10 m between two of
 * them, so only glitches are ever held.
 *
 *  - A sample that moves the height more than [JUMP_M] from the reading before is held, and the reading before stands.
 *  - The next sample decides: it agrees when it is nearer the held one than the one before. A change that goes on or stays is
 *    so taken by its second sample.
 *  - There is no reading before when the samples are more than [MAX_APART_NS] apart by the sensor's own clock (a sleeping
 *    phone, a sensor that stalled; samples only delivered late, in a batch, keep the times they were made): a real change is
 *    never held for long. The sample is then taken as it is.
 *  - At the start there is none either, and nothing to tell a bad first sample by: nothing is given until two samples in a row
 *    are within [JUMP_M] of each other, a fifth of a second. A barometer whose samples are further apart than
 *    [MAX_APART_NS] has every sample after the first taken as it is.
 *
 * One gate serves one registration of the sensor, on its thread: a sensor that stops and starts again gets a new one, so nothing
 * from before a pause holds the readings after it.
 */
class PressureGate {
    /** The pressure the height is read from now. */
    private var used: Double? = null

    /** A sample far from [used], or the first one, waiting for the next to agree. */
    private var held: Double? = null
    private var lastAtNs: Long? = null

    /** Takes a sample of [hpa] made at [atNs] (the sensor event's time) and gives the pressure to read the height from, if any yet. */
    fun take(
        hpa: Double,
        atNs: Long,
    ): Double? {
        val apart = lastAtNs?.let { atNs - it > MAX_APART_NS } == true
        lastAtNs = atNs
        val metres = metres(hpa)
        val before = used?.let(::metres)
        val suspect = held?.let(::metres)
        val accepted =
            when {
                apart -> true
                before != null && abs(metres - before) <= JUMP_M -> true
                suspect == null -> false
                before == null -> abs(metres - suspect) <= JUMP_M
                else -> abs(metres - suspect) < abs(metres - before)
            }
        if (accepted) used = hpa
        held = hpa.takeIf { !accepted }
        return used
    }

    /** The barometric altitude; a sample that is no number is as far from every real one as can be. */
    private fun metres(hpa: Double): Double = AltitudeFilter.baroAltitude(hpa).takeIf { it.isFinite() } ?: NO_PRESSURE_M

    private companion object {
        /** A sample further than this from the reading before, in metres, waits for the next. */
        const val JUMP_M = 10.0

        /** Samples further apart than this have nothing to do with each other. */
        const val MAX_APART_NS = 2_000_000_000L

        const val NO_PRESSURE_M = -1e9
    }
}
