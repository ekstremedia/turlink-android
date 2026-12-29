package no.turlink.app.weather

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/*
 * What `GET /api/weather` answers (`docs/app-api.md`, "Weather") and how a kept answer is read: a port of
 * `resources/js/weather/model.ts`. A key with no value is absent, and nothing here makes a missing number a 0. An answer can be
 * kept for hours, also over midnight, so which of its hours is the current one is found by the clock, every time.
 */

/** The time zone of every time the weather says: the answer's days and sun are Norway's, also on Svalbard. */
val Oslo: ZoneId = ZoneId.of("Europe/Oslo")

/** How long after it expired a forecast is still shown (R46). */
const val KEPT_AFTER_MS = 6 * 60 * 60 * 1000L

/** The weather from [time] on. A number that is unknown is null. */
data class Hour(
    val time: Long,
    val sym: String? = null,
    val t: Double? = null,
    val feels: Double? = null,
    val rain: Double? = null,
    val chance: Double? = null,
    val wind: Double? = null,
    val gust: Double? = null,
    /** Where the wind comes from, degrees clockwise from north. */
    val dir: Double? = null,
    /** The hours that [sym], [rain] and [chance] cover, when it is not one. */
    val span: Int = 1,
)

/** One date in Norway, `YYYY-MM-DD`, as the answer writes it. */
data class Day(
    val date: String,
    val sym: String? = null,
    val tmin: Double? = null,
    val tmax: Double? = null,
    val rain: Double? = null,
    val chance: Double? = null,
    val wind: Double? = null,
    val gust: Double? = null,
)

/** The sun of one date at the cell: it rises and sets, or does neither. */
data class Sun(
    val date: String,
    val state: SunState,
    val rise: Long? = null,
    val set: Long? = null,
)

/** What the sun does on a date. */
enum class SunState { RISES_AND_SETS, MIDNIGHT_SUN, POLAR_NIGHT }

/** What is near the cell, by its local name and its English one. */
data class NearPlace(
    val name: String,
    val nameEn: String,
)

/** An answer of `GET /api/weather`. Times are milliseconds since 1970. The answer's `icons` are not read: the app draws its own. */
data class Forecast(
    val place: NearPlace? = null,
    val height: Double? = null,
    val updated: Long,
    val fetched: Long,
    val expires: Long,
    val stale: Boolean = false,
    val now: Hour,
    val hours: List<Hour> = emptyList(),
    val days: List<Day> = emptyList(),
    val sun: Sun? = null,
)

/** The hour the clock is in: the last of `now` and `hours` that has begun. */
fun currentHour(
    forecast: Forecast,
    now: Long,
): Hour {
    var current = forecast.now
    for (hour in forecast.hours) {
        if (hour.time > now) break
        current = hour
    }
    return current
}

/** When the next hour of the answer begins, or null when it has none left. */
fun nextHourAt(
    forecast: Forecast,
    now: Long,
): Long? = if (forecast.now.time > now) forecast.now.time else forecast.hours.firstOrNull { it.time > now }?.time

/** The body as an answer, or null when it is not one. */
fun parseForecast(body: JSONObject): Forecast? {
    val now = body.optJSONObject("now")?.let(::parseHour) ?: return null
    val hours = body.optJSONArray("hours") ?: return null
    val days = body.optJSONArray("days") ?: return null
    val expires = body.time("expires") ?: return null
    val fetched = body.time("fetched") ?: return null
    return Forecast(
        place = body.optJSONObject("place")?.let(::parsePlace),
        height = body.number("height"),
        updated = body.time("updated") ?: fetched,
        fetched = fetched,
        expires = expires,
        stale = body.optBoolean("stale", false),
        now = now,
        hours = hours.objects().mapNotNull(::parseHour),
        days = days.objects().mapNotNull(::parseDay),
        sun = body.optJSONObject("sun")?.let(::parseSun),
    )
}

private fun parseHour(json: JSONObject): Hour? {
    val time = json.time("time") ?: return null
    return Hour(
        time = time,
        sym = json.words("sym"),
        t = json.number("t"),
        feels = json.number("feels"),
        rain = json.number("rain"),
        chance = json.number("chance"),
        wind = json.number("wind"),
        gust = json.number("gust"),
        dir = json.number("dir"),
        span = json.number("span")?.toInt()?.coerceAtLeast(1) ?: 1,
    )
}

private fun parseDay(json: JSONObject): Day? {
    val date = json.words("date") ?: return null
    return Day(
        date = date,
        sym = json.words("sym"),
        tmin = json.number("tmin"),
        tmax = json.number("tmax"),
        rain = json.number("rain"),
        chance = json.number("chance"),
        wind = json.number("wind"),
        gust = json.number("gust"),
    )
}

private fun parseSun(json: JSONObject): Sun? {
    val date = json.words("date") ?: return null
    val state =
        when (json.words("state")) {
            "rises_and_sets" -> SunState.RISES_AND_SETS
            "midnight_sun" -> SunState.MIDNIGHT_SUN
            "polar_night" -> SunState.POLAR_NIGHT
            else -> return null
        }
    return Sun(date, state, json.time("rise"), json.time("set"))
}

private fun parsePlace(json: JSONObject): NearPlace? {
    val name = json.words("name") ?: return null
    return NearPlace(name, json.words("name_en") ?: name)
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

/** A finite number, or null where the key is absent or holds something else. */
private fun JSONObject.number(key: String): Double? = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

private fun JSONObject.words(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

private fun JSONObject.time(key: String): Long? =
    words(key)?.let {
        try {
            OffsetDateTime.parse(it).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }
