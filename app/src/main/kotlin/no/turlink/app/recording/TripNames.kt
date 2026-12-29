package no.turlink.app.recording

import java.time.Instant
import java.time.ZoneOffset

/**
 * A walk's name on this device (R16). The person's own typed name wins and is never replaced; then the server's (an account's trip
 * that has ended); else the day, as the server would write it (`18. des.` in Bokmål, `18 Dec` in English), at the walk's own offset
 * from UTC. A guest's trip is always named by the date alone.
 */
object TripNames {
    /** The day of [startedAtMs] at [utcOffsetS]. [months] is the twelve month names joined with `|` (`trip.name.months`), [pattern] puts the day and the month together. */
    fun day(
        startedAtMs: Long,
        utcOffsetS: Int,
        months: String,
        pattern: (day: Int, month: String) -> String,
    ): String {
        val date = Instant.ofEpochMilli(startedAtMs + utcOffsetS * MILLIS_PER_SECOND).atOffset(ZoneOffset.UTC).toLocalDate()
        val month = months.split('|').getOrNull(date.monthValue - 1).orEmpty()
        return pattern(date.dayOfMonth, month)
    }

    /** [walk]'s name: typed, else the server's, else [dayName] (computed only when it is needed). */
    fun of(
        walk: Walk,
        dayName: () -> String,
    ): String =
        walk.typedName?.takeIf { it.isNotBlank() }
            ?: walk.name?.takeIf { it.isNotBlank() }
            ?: dayName()

    private const val MILLIS_PER_SECOND = 1000L
}
