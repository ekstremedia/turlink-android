package no.turlink.app.warnings

import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/*
 * Made-up answers of our own server for the warnings (`docs/app-api.md`, "Warnings"), as the web's
 * `tests/unit/warnings-support.ts`: two square avalanche regions, two days, and warnings with square areas.
 */

/** Noon UTC on a winter's day; the first day of [answerList] ends eleven hours later. */
internal const val NOW_TEXT = "2026-12-24T12:00:00.000Z"
internal val NOW = at(NOW_TEXT)

internal val TODAY: LocalDate = LocalDate.parse("2026-12-24")
internal val TOMORROW: LocalDate = LocalDate.parse("2026-12-25")
internal val AFTER: LocalDate = LocalDate.parse("2026-12-26")

internal fun at(time: String): Long = Instant.parse(time).toEpochMilli()

internal fun json(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply { pairs.forEach { (key, value) -> put(key, value) } }

internal fun array(vararg values: Any?): JSONArray = JSONArray(values.toList())

internal fun dayJson(
    date: String,
    before: String,
    vararg levels: Pair<String, Any>,
) = json("date" to date, "from" to "${before}T23:00:00.000Z", "to" to "${date}T22:59:59.000Z", "levels" to json(*levels))

/** A flood or landslide warning of the day of [NOW], 07:00 to 06:59 in Norway. */
internal fun areaJson(
    id: Int,
    level: Int = 2,
    area: String = "Deler av Østlandet",
) = json("id" to id, "level" to level, "from" to "2026-12-24T06:00:00.000Z", "to" to "2026-12-25T05:59:00.000Z", "area" to area)

/** One of MET's in brief: a yellow forest fire warning that holds through the day of [NOW]. */
internal fun metJson(
    id: String,
    vararg more: Pair<String, Any?>,
) = json(
    "id" to id,
    "event" to "forestFire",
    "level" to 2,
    "from" to "2026-12-24T06:00:00.000Z",
    "to" to "2026-12-24T18:00:00.000Z",
    "area" to "Deler av Østlandet",
    "area_en" to "Parts of Østlandet",
).apply { more.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) } }

/** The list: avalanche with its shapes' hash, each hazard `ok` with its warnings and, with any, a hash. */
internal fun answerList(
    hash: String = "aaa",
    flood: List<JSONObject> = emptyList(),
    landslide: List<JSONObject> = emptyList(),
): JSONObject =
    json(
        "sources" to
            json(
                "avalanche" to json("state" to "ok", "fetched" to NOW_TEXT, "shapes" to hash),
                "flood" to json("state" to "ok", "fetched" to NOW_TEXT, "shapes" to "f10d".takeIf { flood.isNotEmpty() }),
                "landslide" to json("state" to "ok", "fetched" to NOW_TEXT, "shapes" to "511de".takeIf { landslide.isNotEmpty() }),
            ),
        "flood" to JSONArray(flood),
        "landslide" to JSONArray(landslide),
        "avalanche" to
            array(
                dayJson("2026-12-24", "2026-12-23", "3003" to 3, "3028" to 2),
                dayJson("2026-12-25", "2026-12-24", "3003" to 2),
            ),
    )

/** [answerList] with MET's part. */
internal fun withMet(
    warnings: List<JSONObject>,
    source: JSONObject = json("state" to "ok", "fetched" to NOW_TEXT, "shapes" to "e7"),
    list: JSONObject = answerList(),
): JSONObject {
    list.getJSONObject("sources").put("weather", source)
    return list.put("weather", JSONArray(warnings))
}

/** A square ring of [side] degrees with its south-west corner at `[lon, lat]`. */
internal fun ringJson(
    lon: Double,
    lat: Double,
    side: Double = 1.0,
): JSONArray = lineJson(lon to lat, lon + side to lat, lon + side to lat + side, lon to lat + side, lon to lat)

internal fun lineJson(vararg points: Pair<Double, Double>): JSONArray = JSONArray(points.map { array(it.first, it.second) })

internal fun multiPolygon(vararg polygons: JSONArray) = json("type" to "MultiPolygon", "coordinates" to JSONArray(polygons.toList()))

internal fun feature(
    id: Any,
    geometry: JSONObject,
    name: String? = null,
) = json(
    "type" to "Feature",
    "id" to id,
    "properties" to if (name == null) json() else json("name" to name, "type" to "A"),
    "geometry" to geometry,
)

internal fun collection(vararg features: JSONObject) = json("type" to "FeatureCollection", "features" to JSONArray(features.toList()))

/** The two regions: 10 to 11 and 12 to 13 degrees east, 60 to 61 north. */
internal fun shapesJson() =
    collection(
        feature(3003, multiPolygon(array(ringJson(10.0, 60.0))), "Nordenskiöld Land"),
        feature(3028, multiPolygon(array(ringJson(12.0, 60.0))), "Jotunheimen"),
    )

/** The areas of hazard or MET warnings: squares of one degree at `id to (lon to lat)`. */
internal fun outlinesJson(vararg at: Pair<Any, Pair<Double, Double>>) =
    collection(*at.map { (id, corner) -> feature(id, multiPolygon(array(ringJson(corner.first, corner.second)))) }.toTypedArray())

/** An area of one polygon: an outer ring and its holes. */
internal fun areaOf(vararg rings: JSONArray): Area = WarningRead.outlines(collection(feature(1, multiPolygon(array(*rings)))))!!["1"]!!

internal fun square(
    lon: Double,
    lat: Double,
    side: Double = 1.0,
): Area = areaOf(ringJson(lon, lat, side))

internal fun regions(): List<Region> = WarningRead.regions(shapesJson())!!

internal fun warnedLine(vararg points: Pair<Double, Double>): WarnedLine = WarnedLine(points.map { LonLatPoint(it.first, it.second) })

internal fun days(): List<ForecastDay> = WarningRead.list(answerList())!!.avalanche.days

internal fun flood(
    id: Int,
    level: Int = 2,
    area: String = "Deler av Østlandet",
) = AreaWarning(id.toString(), level, at("2026-12-24T06:00:00.000Z"), at("2026-12-25T05:59:00.000Z"), area)

internal fun met(
    id: String,
    level: Int = 2,
    from: String? = "2026-12-24T06:00:00.000Z",
    to: String? = "2026-12-24T18:00:00.000Z",
) = WeatherWarning(id, "forestFire", level, from?.let(::at), to?.let(::at), "Deler av Østlandet")

internal fun shownAvalanche() = ShownAvalanche(SourceState.OK, fetched = NOW, days = days(), regions = regions(), areas = true)

internal fun <W : BriefWarning> shownAreas(
    warnings: List<W> = emptyList(),
    outlines: Map<String, Area>? = null,
) = ShownAreas(SourceState.OK, fetched = NOW, warnings = warnings, outlines = outlines, areas = true)

internal fun shownAll(
    avalanche: ShownAvalanche = shownAvalanche(),
    flood: ShownAreas<AreaWarning> = shownAreas(),
    landslide: ShownAreas<AreaWarning> = shownAreas(),
    weather: ShownAreas<WeatherWarning>? = null,
) = ShownWarnings(WarningsSite.ON, avalanche, flood, landslide, weather, NOW)
