package no.turlink.app.weather

import no.turlink.app.recording.Zone
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/*
 * Made-up answers of `GET /api/weather` for the weather's tests (R46), and places in the made-up mountains the other fixtures use.
 */

internal val NOON: Long = Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()
internal const val HOUR_MS = 60 * 60 * 1000L

/** A spot to look at, its cell, and the one next to it. */
internal val SPOT = Looked(61.62, 8.28, 12.0)
internal val CELL = WeatherCell("61.62", "8.28")
internal val NEXT = Looked(61.64, 8.28, 12.0)
internal val NEXT_CELL = WeatherCell("61.64", "8.28")

/** A hidden zone on [lat], [lon]. */
internal fun zone(
    lat: Double = SPOT.lat,
    lon: Double = SPOT.lon,
    radius: Double = 200.0,
    id: Long = 1,
) = Zone(id = id, lat = lat, lon = lon, radius = radius, name = null, shiftBearing = 90.0, shiftFraction = 0.4)

internal fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

/** An hour [after] noon. */
internal fun hourJson(
    after: Int,
    sym: String = "cloudy",
    rain: Double? = null,
    span: Int = 1,
): JSONObject =
    JSONObject()
        .put("time", iso(NOON + after * HOUR_MS))
        .put("sym", sym)
        .put("t", 3.4 + after)
        .put("rain", rain)
        .put("wind", 4.0)
        .put("gust", 9.0)
        .put("dir", 0.0)
        .apply { if (span > 1) put("span", span) }

internal fun dayJson(date: String): JSONObject =
    JSONObject()
        .put("date", date)
        .put("sym", "partlycloudy_day")
        .put("tmin", -2.4)
        .put("tmax", 5.6)
        .put("rain", 1.25)
        .put("wind", 6.0)
        .put("gust", 12.0)

/** A full answer as of [NOON] and [fromNow] later: an hour and seven days. */
internal fun answer(
    expires: Long = NOON + HOUR_MS / 2,
    fetched: Long = NOON,
    stale: Boolean = false,
    hours: List<JSONObject> = (1..36).map { hourJson(it) },
): JSONObject =
    JSONObject()
        .put("updated", iso(fetched - HOUR_MS))
        .put("fetched", iso(fetched))
        .put("expires", iso(expires))
        .put("stale", stale)
        .put("height", 1117)
        .put("place", JSONObject().put("name", "Kvernvatnet").put("name_en", "Mill Lake"))
        .put("now", hourJson(0, "lightrain", rain = 0.3))
        .put("hours", JSONArray(hours))
        .put("days", JSONArray((0L..8L).map { dayJson(LocalDate.parse("2026-03-10").plusDays(it).toString()) }))
        .put(
            "sun",
            JSONObject()
                .put("date", "2026-03-10")
                .put("state", "rises_and_sets")
                .put("rise", "2026-03-10T06:52:00+01:00")
                .put("set", "2026-03-10T18:07:00+01:00"),
        )

internal fun ok(body: JSONObject = answer()) = Reply(200, body)
