package no.turlink.app.weather

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * What `GET /api/weather/rain` answers (`docs/app-api.md`, "Rain in the next two hours") and what it says of the next two
 * hours, by the phone's clock: a port of `resources/js/weather/rain.ts` (R46), held to the web's cases.
 *
 * UNKNOWN TIME IS NEVER CALLED DRY. The steps are about five minutes apart and can have holes, so "dry" reaches only as far
 * as they go without one, while rain that is seen ahead is said whatever is missing around it.
 */

private const val MINUTE_MS = 60_000L

/** How long past its expiry a nowcast is still used: an old one is soon wrong. */
internal const val RAIN_KEPT_MS = 10 * MINUTE_MS

/** What a step covers. */
private const val STEP_MS = 5 * MINUTE_MS

/** What the panel's bar shows. */
internal const val AHEAD_MS = 120 * MINUTE_MS

/** Steps that reach this far count as the two hours: MET never sends a full two, and the first is some minutes old. */
private const val TWO_HOURS_MS = 90 * MINUTE_MS

/** Waiting to set out is worth saying when the rain stops within this, and then it is dry for [DRY_MS]. */
private const val WAIT_MS = 60 * MINUTE_MS
private const val DRY_MS = 30 * MINUTE_MS

/** From this many mm an hour a step is wet, moderate and heavy. */
private const val WET_FROM = 0.2
private const val MODERATE_FROM = 2.5
private const val HEAVY_FROM = 10.0

/** Whether the radar sees the cell. Neither [DOWN] (nothing from it for now) nor [NONE] (it does not reach) says anything of rain. */
enum class Radar { OK, DOWN, NONE }

/** What falls, where MET's symbol says. */
enum class RainKind { RAIN, SLEET, SNOW }

/** One step as MET gave it: [after] minutes after the first, and mm an hour, or null where it gave none. */
data class RainRate(
    val after: Double,
    val mm: Double?,
)

/** An answer of `GET /api/weather/rain`. Times are milliseconds since 1970. */
data class Rain(
    val radar: Radar,
    val expires: Long,
    val kind: RainKind? = null,
    /** The first step's time. Only with [Radar.OK]. */
    val from: Long? = null,
    val rates: List<RainRate> = emptyList(),
)

/** The body as an answer, or null when it is not one. */
fun parseRain(body: JSONObject): Rain? {
    val radar =
        when (body.opt("radar")) {
            "ok" -> Radar.OK
            "down" -> Radar.DOWN
            "none" -> Radar.NONE
            else -> return null
        }
    val expires = body.instant("expires") ?: return null
    val from = body.instant("from")
    val rates = body.opt("rates") as? JSONArray
    if (radar == Radar.OK && (from == null || rates == null)) return null
    val kind =
        when (body.opt("kind")) {
            "rain" -> RainKind.RAIN
            "sleet" -> RainKind.SLEET
            "snow" -> RainKind.SNOW
            else -> null
        }
    return Rain(radar, expires, kind, from, rates?.let(::ratesOf).orEmpty())
}

/**
 * A broken entry is left out, and one without a number for its rate has none: either way a hole in the time, never 0.
 */
private fun ratesOf(rates: JSONArray): List<RainRate> =
    (0 until rates.length()).mapNotNull { i ->
        val step = rates.optJSONArray(i) ?: return@mapNotNull null
        val after = (step.opt(0) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return@mapNotNull null
        RainRate(after, (step.opt(1) as? Number)?.toDouble())
    }

private fun JSONObject.instant(key: String): Long? {
    val words = opt(key) as? String ?: return null
    return try {
        OffsetDateTime.parse(words).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

/** A step that has a rate: its time, and dry (0), light (1), moderate (2) or heavy (3). */
private class Step(
    val at: Long,
    val level: Int,
)

private fun levelOf(rate: Double) =
    when {
        rate < WET_FROM -> 0
        rate < MODERATE_FROM -> 1
        rate < HEAVY_FROM -> 2
        else -> 3
    }

/** The steps that have a rate, in order. One without is a hole, never 0. */
private fun stepsOf(rain: Rain): List<Step> {
    val first = rain.from ?: return emptyList()
    return rain.rates.mapNotNull { (after, mm) ->
        mm?.takeIf { it >= 0 }?.let { Step(first + (after * MINUTE_MS).toLong(), levelOf(it)) }
    }
}

/** Whether nothing is missing between the step at [i] and the one before it. */
private fun List<Step>.joined(i: Int) = i > 0 && i < size && this[i].at - this[i - 1].at <= STEP_MS

/** Whether the clock is in the step at [i], or a little before the first one, as a phone that runs behind is. */
private fun List<Step>.clockIn(
    i: Int,
    now: Long,
) = this[i].at <= now || (i == 0 && this[0].at - now <= STEP_MS)

/**
 * Which steps are wet as a sentence has it: a break or a shower of one step alone, with a step of the other kind on both
 * sides of it, is left out. Breaks first, so that rain that comes and goes reads as rain. The bar draws every step.
 */
private fun spoken(steps: List<Step>): List<Boolean> {
    val wet = steps.map { it.level > 0 }.toMutableList()
    for (lone in listOf(false, true)) {
        for (i in wet.indices) {
            val between = steps.joined(i) && steps.joined(i + 1) && wet[i - 1] != lone && wet[i + 1] != lone
            if (between && wet[i] == lone) wet[i] = !lone
        }
    }
    return wet
}

/** What there is to say of the next two hours. Only [Timed] has minutes at all. */
sealed interface Outlook {
    /** The radar does not reach the cell. */
    data object Unseen : Outlook

    /** Nothing is to be had, or nothing of the time from now. */
    data object Unavailable : Outlook

    /** Wet, and less than five minutes of it are known. */
    data object Now : Outlook

    /**
     * [minutes] until it starts or stops, to the nearest five, or how long it stays as it is. Null is "soon" for a change
     * and "the next two hours" for a state.
     */
    sealed interface Timed : Outlook {
        val minutes: Int?
    }

    /** Dry, and then rain, with nothing missing before it. */
    data class DryThen(
        override val minutes: Int?,
    ) : Timed

    /** Rain later, with nothing to be said of the time before it. */
    data class Starts(
        override val minutes: Int?,
    ) : Timed

    data class Stops(
        override val minutes: Int?,
    ) : Timed

    data class Dry(
        override val minutes: Int?,
    ) : Timed

    data class Wet(
        override val minutes: Int?,
    ) : Timed
}

/** Minutes to the nearest five, null under five. */
private fun roughly(ms: Long): Int? = if (ms < STEP_MS) null else floor(ms.toDouble() / STEP_MS + 0.5).toInt() * 5

private fun Rain?.tooOld(now: Long) = this == null || now >= expires + RAIN_KEPT_MS

/** What [rain] says at [now]; null is no answer to be had. */
fun outlook(
    rain: Rain?,
    now: Long,
): Outlook {
    if (rain == null || rain.tooOld(now)) return Outlook.Unavailable
    if (rain.radar != Radar.OK) return if (rain.radar == Radar.NONE) Outlook.Unseen else Outlook.Unavailable
    val steps = stepsOf(rain)
    val wet = spoken(steps)
    val at = steps.indexOfFirst { it.at + STEP_MS > now }
    if (at < 0) return Outlook.Unavailable

    fun until(i: Int) = roughly(steps[i].at - now)
    if (!steps.clockIn(at, now)) {
        val rains = (at until steps.size).firstOrNull { wet[it] }
        return rains?.let { Outlook.Starts(until(it)) } ?: Outlook.Unavailable
    }
    // The last step with nothing missing before it: as far as the radar is known to have looked.
    var end = at
    while (steps.joined(end + 1)) end++
    val change = (at + 1 until steps.size).firstOrNull { wet[it] != wet[at] }
    if (change != null && change <= end) return if (wet[at]) Outlook.Stops(until(change)) else Outlook.DryThen(until(change))
    // Rain beyond a hole: it is said, and nothing of what comes before it.
    if (change != null && !wet[at]) return Outlook.Starts(until(change))
    // None in the last step itself, where its time is past.
    val reach = max(0, steps[end].at - now)
    // Rounded down: never more than the steps cover.
    val minutes = if (reach >= TWO_HOURS_MS) null else (reach / STEP_MS).toInt() * 5
    if (minutes == 0) return if (wet[at]) Outlook.Now else Outlook.Unavailable
    return if (wet[at]) Outlook.Wet(minutes) else Outlook.Dry(minutes)
}

/** How long to wait before setting out; [minutes] is null under five. */
data class StartWait(
    val minutes: Int?,
)

/**
 * How long one had better wait before setting out from here: wet now, dry within an hour, and then for half an hour at least,
 * with no step missing from now to the end of that half hour. Null for nothing to say.
 */
fun startWait(
    rain: Rain?,
    now: Long,
): StartWait? {
    if (rain == null || rain.radar != Radar.OK || rain.tooOld(now)) return null
    val steps = stepsOf(rain)
    val wet = spoken(steps)
    val at = steps.indexOfFirst { it.at + STEP_MS > now }
    if (at < 0 || !steps.clockIn(at, now) || !wet[at]) return null
    var dry = at
    while (wet[dry] && steps.joined(dry + 1)) dry++
    if (wet[dry] || steps[dry].at - now > WAIT_MS) return null
    var end = dry
    while (steps.joined(end + 1) && !wet[end + 1]) end++
    return if (steps[end].at + STEP_MS - steps[dry].at >= DRY_MS) StartWait(roughly(steps[dry].at - now)) else null
}

/** A step as the bar draws it: where it begins and ends, as shares of the two hours, and its level. */
data class RainBar(
    val from: Double,
    val to: Double,
    val level: Int,
)

/** The steps of the next two hours from [now]. Where none is, nothing is known, which is not dry. */
fun rainBars(
    rain: Rain,
    now: Long,
): List<RainBar> =
    stepsOf(rain).mapNotNull { step ->
        val from = max(0.0, (step.at - now).toDouble() / AHEAD_MS)
        val to = min(1.0, (step.at + STEP_MS - now).toDouble() / AHEAD_MS)
        if (to > from) RainBar(from, to, step.level) else null
    }
