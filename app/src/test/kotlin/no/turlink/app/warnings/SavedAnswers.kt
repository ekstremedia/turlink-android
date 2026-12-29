package no.turlink.app.warnings

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * NVE's saved answers (`tests/fixtures/warnings/` of the web repo, copied by `scripts/sync-core-cases.sh`) as our own server
 * sends their warnings on: every field as NVE wrote it, its times as moments in UTC.
 */

private val TIME_FIELDS =
    setOf(
        "ValidFrom",
        "ValidTo",
        "NextWarningTime",
        "PublishTime",
        "DangerIncreaseTime",
        "DangerDecreaseTime",
        "LastSavedTime",
        "FirstPublishTime",
        "CreatedTime",
        "DangerIncreaseDateTime",
        "DangerDecreaseDateTime",
        "DateTime",
    )

/** NVE writes Norway's time with no zone. */
private val LOCAL = Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d(\.\d+)?)?""")

private fun served(
    value: Any,
    key: String = "",
): Any =
    when (value) {
        is JSONObject -> JSONObject().also { out -> value.keys().forEach { out.put(it, served(value.get(it), it)) } }
        is JSONArray -> JSONArray((0 until value.length()).map { served(value.get(it)) })
        is String ->
            if (key in TIME_FIELDS && LOCAL.matches(value)) {
                LocalDateTime
                    .parse(value)
                    .atZone(ZoneId.of("Europe/Oslo"))
                    .toInstant()
                    .toString()
            } else {
                value
            }
        else -> value
    }

/** The warnings of one saved answer. */
internal fun saved(name: String): List<JSONObject> {
    val resource = checkNotNull(object {}.javaClass.getResource("/$name.json")) { "no $name: run scripts/sync-core-cases.sh" }
    val rows = served(JSONArray(resource.readText())) as JSONArray
    return List(rows.length()) { rows.getJSONObject(it) }
}

/** The avalanche warning of 3003, Nordenskiöld Land, for the day of [NOW]: level 3, with everything NVE sends. */
internal fun savedAvalanche(language: String = "nb"): JSONObject =
    saved("forecast-$language").first { it.getInt("RegionId") == 3003 && it.getString("ValidFrom").startsWith("2026-12-23") }

/** A saved flood or landslide warning, moved to the day of [NOW], 07:00 to 06:59 in Norway. */
internal fun savedHazard(
    name: String,
    at: Int = 0,
): JSONObject = saved(name)[at].put("ValidFrom", "2026-12-24T06:00:00Z").put("ValidTo", "2026-12-25T05:59:00Z")

/** The answer of `GET warnings/texts/{source}/{lang}`. */
internal fun textsJson(
    vararg warnings: JSONObject,
    state: String = "ok",
    fetched: String = NOW_TEXT,
) = json("state" to state, "fetched" to fetched, "warnings" to JSONArray(warnings.toList()))

/** One of MET's whole warnings, with every field our server names, of the list's [metJson] `a`. */
internal fun metText(vararg more: Pair<String, Any?>): JSONObject =
    json(
        "id" to "a",
        "event" to "forestFire",
        "level" to 2,
        "from" to "2026-12-24T06:00:00.000Z",
        "to" to "2026-12-24T18:00:00.000Z",
        "ending" to "2026-12-24T21:00:00.000Z",
        "area" to "Deler av Østlandet",
        "title" to "Skogbrannfare, gult nivå, deler av Østlandet, 24 desember 07:00 UTC til 24 desember 18:00 UTC.",
        "name" to "Gul skogbrannfare",
        "description" to "Det er lokal gress- og lyngbrannfare.",
        "instruction" to "Ikke bruk åpen ild.",
        "consequences" to "Branner kan spre seg raskt.",
        "response" to "Vær oppmerksom",
        "seriousness" to "Utfordrende situasjon",
        "trigger_level" to "Vind 10 m/s og tørt i 3 døgn",
        "incident" to "Skogbrann",
        "certainty" to "Likely",
        "altitude" to 200,
        "ceiling" to 600,
        "web" to "https://www.met.no/vaer-og-klima/eksempel",
    ).apply { more.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) } }
