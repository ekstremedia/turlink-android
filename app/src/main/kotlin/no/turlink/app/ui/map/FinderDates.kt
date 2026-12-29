package no.turlink.app.ui.map

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.SimpleTimeZone

/**
 * The day a finder row shows: the trip's own, at its own offset from UTC when it began (as the trip's name has it, `TripNames.day`),
 * and not the phone's zone: a walk from the other side of the world is on the day it was walked.
 */
object FinderDates {
    /** [startedAtMs] as a medium date in [languageTag]'s format, read at [utcOffsetS] seconds from UTC. */
    fun format(
        startedAtMs: Long,
        utcOffsetS: Int,
        languageTag: String,
    ): String {
        val format = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.forLanguageTag(languageTag))
        format.timeZone = SimpleTimeZone(utcOffsetS * MS_PER_S, "trip")
        return format.format(Date(startedAtMs))
    }

    /** A moment the server stamped, as a medium date and the hour of the clock on this phone: "24. des. 2026, 10:15". */
    fun moment(
        atMs: Long,
        locale: Locale,
    ): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(atMs))

    private const val MS_PER_S = 1000
}
