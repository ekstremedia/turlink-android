package no.turlink.app.ui.map

import java.text.DateFormat
import java.text.SimpleDateFormat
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

    /** Use the recorded offset for both clocks. A walk across midnight names both days. */
    fun review(
        startedAtMs: Long,
        endedAtMs: Long?,
        utcOffsetS: Int,
        languageTag: String,
    ): String {
        val clock = SimpleDateFormat("HH:mm", Locale.forLanguageTag(languageTag))
        clock.timeZone = SimpleTimeZone(utcOffsetS * MS_PER_S, "trip")
        val day = format(startedAtMs, utcOffsetS, languageTag)
        val start = "$day · ${clock.format(Date(startedAtMs))}"
        if (endedAtMs == null || endedAtMs < startedAtMs) return start
        val last = format(endedAtMs, utcOffsetS, languageTag)
        val end = clock.format(Date(endedAtMs))
        return if (day == last) "$start–$end" else "$start – $last · $end"
    }

    /** A moment the server stamped, as a medium date and the hour of the clock on this phone: "24. des. 2026, 10:15". */
    fun moment(
        atMs: Long,
        locale: Locale,
    ): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(atMs))

    private const val MS_PER_S = 1000
}
