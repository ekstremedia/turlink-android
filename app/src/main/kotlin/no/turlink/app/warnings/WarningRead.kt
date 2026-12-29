package no.turlink.app.warnings

import org.json.JSONArray
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.math.floor

/*
 * Reads the server's answers (`docs/app-api.md`, "Warnings"): a port of the parsing in `resources/js/warnings/model.ts`. Each
 * source is read by itself: one that cannot be takes nothing from the others, and none is read as one warning fewer than were
 * sent. A value is taken only when it has the type of the contract (never `optString`, which makes "null" of a null).
 */

/** A whole warning as the source sends it: **every field is kept**, for a warning is not complete unless all of it is shown. */
sealed class WholeWarning(
    val fields: JSONObject,
) {
    /** When it stops holding, ms since the epoch; null when that cannot be read. */
    internal abstract val end: Long?
}

/** A whole avalanche warning of one region and day, under NVE's names. */
class AvalancheText(
    fields: JSONObject,
) : WholeWarning(fields) {
    val regionId: Int? = fields.number("RegionId")?.toInt()
    val regionName: String = fields.string("RegionName").orEmpty()
    val dangerLevel: Int? = fields.string("DangerLevel")?.toIntOrNull()
    val validFrom: Long? = moment(fields.opt("ValidFrom"))
    val validTo: Long? = moment(fields.opt("ValidTo"))
    override val end: Long? get() = validTo
}

/** A whole flood or landslide warning, under NVE's names. */
class HazardText(
    fields: JSONObject,
) : WholeWarning(fields) {
    val id: String = idOf(fields.opt("Id")).orEmpty()
    val level: Int? = fields.string("ActivityLevel")?.toIntOrNull()
    val validFrom: Long? = moment(fields.opt("ValidFrom"))
    val validTo: Long? = moment(fields.opt("ValidTo"))
    override val end: Long? get() = validTo
}

/** A whole warning of MET's, under the server's names; its words are in the language asked for. */
class MetText(
    fields: JSONObject,
) : WholeWarning(fields) {
    val id: String = idOf(fields.opt("id")).orEmpty()
    val level: Int = fields.number("level")?.toInt()?.takeIf { it in 2..4 } ?: 0
    val from: Long? = moment(fields.opt("from"))
    val to: Long? = moment(fields.opt("to"))

    /** One with no end holds; one whose end cannot be read does not. */
    override val end: Long? get() = if (fields.has("to")) to else Long.MAX_VALUE
}

/** `GET warnings/texts/{source}/{lang}`: the warnings that have not run out, or UNAVAILABLE. */
data class Texts<W : WholeWarning>(
    val state: SourceState,
    val fetched: Long? = null,
    val warnings: List<W> = emptyList(),
) {
    companion object {
        fun <W : WholeWarning> unavailable(): Texts<W> = Texts(SourceState.UNAVAILABLE)
    }
}

internal object WarningRead {
    private val STATES = mapOf("ok" to SourceState.OK, "old" to SourceState.OLD, "unavailable" to SourceState.UNAVAILABLE)
    private val HASH = Regex("[0-9a-f]+")

    /** `GET warnings`, or null for an answer none of whose sources can be read. */
    fun list(json: JSONObject?): WarningList? {
        val sources = json?.optJSONObject("sources") ?: return null
        val avalanche = avalanche(head(sources, Source.AVALANCHE), json)
        val flood = areas(head(sources, Source.FLOOD), json.optJSONArray(Source.FLOOD.wire))
        val landslide = areas(head(sources, Source.LANDSLIDE), json.optJSONArray(Source.LANDSLIDE.wire))
        if (avalanche == null && flood == null && landslide == null && head(sources, Source.WEATHER) == null) return null
        return WarningList(
            avalanche ?: AvalancheList(SourceState.UNAVAILABLE),
            flood ?: AreaList(SourceState.UNAVAILABLE),
            landslide ?: AreaList(SourceState.UNAVAILABLE),
            weather(sources, json.optJSONArray(Source.WEATHER.wire)),
        )
    }

    private class Head(
        val state: SourceState,
        val fetched: Long?,
        val shapes: String?,
    )

    private fun head(
        sources: JSONObject,
        source: Source,
    ): Head? {
        val said = sources.optJSONObject(source.wire) ?: return null
        val state = STATES[said.string("state")] ?: return null
        return Head(state, moment(said.opt("fetched")), said.string("shapes")?.takeIf(HASH::matches))
    }

    private fun avalanche(
        head: Head?,
        json: JSONObject,
    ): AvalancheList? {
        if (head == null) return null
        if (head.state == SourceState.UNAVAILABLE) return AvalancheList(SourceState.UNAVAILABLE)
        val rows = json.optJSONArray(Source.AVALANCHE.wire)?.objects() ?: return null
        val days = rows.map { it?.let(::day) ?: return null }
        return AvalancheList(head.state, head.fetched, head.shapes, days.mapNotNull { it.orElse })
    }

    /** A day that was read, or one whose date says no day: it is left out, and that day is then unknown. */
    private class Day(
        val orElse: ForecastDay?,
    )

    private fun day(row: JSONObject): Day? {
        val date = row.string("date") ?: return null
        val levels = row.optJSONObject("levels") ?: return null
        val day =
            try {
                LocalDate.parse(date)
            } catch (_: DateTimeException) {
                return Day(null)
            }
        val read = HashMap<Int, Int>()
        for (name in levels.keys()) {
            val region = name.toIntOrNull() ?: continue
            // A level nobody here knows is unknown, never calm.
            read[region] = whole(levels.opt(name))?.toInt()?.takeIf { it in 0..5 } ?: continue
        }
        return Day(ForecastDay(day, moment(row.opt("to")) ?: Long.MIN_VALUE, read, moment(row.opt("from"))))
    }

    /** One warning that cannot be read is a list that cannot be: never one warning fewer. */
    private fun areas(
        head: Head?,
        rows: JSONArray?,
    ): AreaList<AreaWarning>? {
        if (head == null) return null
        if (head.state == SourceState.UNAVAILABLE) return AreaList(SourceState.UNAVAILABLE)
        val warnings = (rows?.objects() ?: return null).map { it?.let(::area) ?: return null }
        return AreaList(head.state, head.fetched, head.shapes, warnings)
    }

    private fun area(row: JSONObject): AreaWarning? {
        val id = whole(row.opt("id")) ?: return null
        val level = whole(row.opt("level"))?.toInt()?.takeIf { it in 2..4 } ?: return null
        val from = moment(row.opt("from")) ?: return null
        val to = moment(row.opt("to")) ?: return null
        return AreaWarning(id.toString(), level, from, to, row.string("area").orEmpty())
    }

    /** As a hazard's, one warning that cannot be read is a list that cannot be. An event or a level nobody here knows can. */
    private fun weather(
        sources: JSONObject,
        rows: JSONArray?,
    ): AreaList<WeatherWarning>? {
        if (!sources.has(Source.WEATHER.wire)) return null
        val unavailable = AreaList<WeatherWarning>(SourceState.UNAVAILABLE)
        val head = head(sources, Source.WEATHER)
        if (head == null || head.state == SourceState.UNAVAILABLE) return unavailable
        val warnings = (rows?.objects() ?: return unavailable).map { it?.let(::met) ?: return unavailable }
        return AreaList(head.state, head.fetched, head.shapes, warnings)
    }

    private fun met(row: JSONObject): WeatherWarning? {
        val id = row.string("id")?.takeIf { it.isNotEmpty() } ?: return null
        val from = moment(row.opt("from"))
        val to = moment(row.opt("to"))
        // Absent is not said; anything else that is no time cannot be read.
        if ((from == null && row.has("from")) || (to == null && row.has("to"))) return null
        return WeatherWarning(
            id = id,
            event = row.string("event").orEmpty(),
            level = whole(row.opt("level"))?.toInt()?.takeIf { it in 2..4 } ?: 0,
            from = from,
            to = to,
            area = row.string("area").orEmpty(),
            areaEn = row.string("area_en")?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * The avalanche regions, or null for an answer that holds none or one that cannot be read: a region left out would make
     * its places read as outside every region.
     */
    fun regions(json: JSONObject?): List<Region>? {
        val features = json?.optJSONArray("features")?.objects()?.takeIf { it.isNotEmpty() } ?: return null
        return features.map { feature ->
            val number = whole(feature?.opt("id"))?.toInt() ?: return null
            val area = areaOf(feature?.optJSONObject("geometry")) ?: return null
            val properties = feature?.optJSONObject("properties")
            Region(number, properties?.string("name").orEmpty(), properties?.string("type").orEmpty(), area)
        }
    }

    /**
     * The outlines of one source's warnings by warning id, or null for an answer that holds none. Two of one id are one area
     * with the polygons of both. A warning with one that cannot be read has none at all, and then counts everywhere.
     */
    fun outlines(json: JSONObject?): Map<String, Area>? {
        val features = json?.optJSONArray("features")?.objects() ?: return null
        val areas = LinkedHashMap<String, Area>()
        val unread = HashSet<String>()
        for (feature in features) {
            val id = idOf(feature?.opt("id")) ?: continue
            val area = areaOf(feature?.optJSONObject("geometry"))
            if (area == null) unread += id else areas[id] = areas[id]?.plus(area) ?: area
        }
        // A part of an area is never shown as the whole of it.
        areas.keys.removeAll(unread)
        return areas.takeIf { it.isNotEmpty() }
    }

    /**
     * A `MultiPolygon`, or null when any of it cannot be read or has nothing inside: a part left out would make a warned place
     * read as not warned.
     */
    private fun areaOf(geometry: JSONObject?): Area? {
        if (geometry?.string("type") != "MultiPolygon") return null
        val polygons = geometry.optJSONArray("coordinates")?.takeIf { it.length() > 0 } ?: return null
        return Area(
            List(polygons.length()) { at ->
                val rings = polygons.optJSONArray(at)?.takeIf { it.length() > 0 } ?: return null
                List(rings.length()) { ringOf(rings.optJSONArray(it)) ?: return null }
            },
        )
    }

    /** One ring, closed. */
    private fun ringOf(points: JSONArray?): Path? {
        if (points == null || points.length() < MIN_RING) return null
        val count = points.length()
        val xy = DoubleArray((count + 1) * 2)
        for (at in 0 until count) {
            val point = points.optJSONArray(at) ?: return null
            xy[at * 2] = finite(point.opt(0)) ?: return null
            xy[at * 2 + 1] = finite(point.opt(1)) ?: return null
        }
        val open = xy[0] != xy[(count - 1) * 2] || xy[1] != xy[(count - 1) * 2 + 1]
        if (!open) return Path(xy.copyOf(count * 2))
        xy[count * 2] = xy[0]
        xy[count * 2 + 1] = xy[1]
        return Path(xy)
    }

    private const val MIN_RING = 3

    fun avalancheTexts(
        json: JSONObject?,
        now: Long,
    ): Texts<AvalancheText> = texts(json, now, ::AvalancheText)

    fun hazardTexts(
        json: JSONObject?,
        now: Long,
    ): Texts<HazardText> = texts(json, now, ::HazardText)

    fun metTexts(
        json: JSONObject?,
        now: Long,
    ): Texts<MetText> = texts(json, now, ::MetText)

    private fun <W : WholeWarning> texts(
        json: JSONObject?,
        now: Long,
        make: (JSONObject) -> W,
    ): Texts<W> {
        val state = STATES[json?.string("state")]
        if (json == null || state == null || state == SourceState.UNAVAILABLE) return Texts.unavailable()
        val warnings =
            json
                .optJSONArray("warnings")
                ?.objects()
                .orEmpty()
                .mapNotNull { row -> row?.let(make)?.takeIf { one -> one.end?.let { it >= now } == true } }
        return if (warnings.isEmpty()) Texts.unavailable() else Texts(state, moment(json.opt("fetched")), warnings)
    }
}

private fun JSONArray.objects(): List<JSONObject?> = List(length()) { optJSONObject(it) }

private fun JSONObject.string(name: String): String? = opt(name) as? String

private fun JSONObject.number(name: String): Number? = opt(name) as? Number

/** A whole number, or null. */
private fun whole(value: Any?): Long? {
    val number = (value as? Number)?.toDouble() ?: return null
    return number.takeIf { it == floor(it) }?.toLong()
}

private fun finite(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

/** A warning's id as a string: NVE's are numbers, MET's are texts. */
private fun idOf(value: Any?): String? = (value as? String)?.takeIf { it.isNotEmpty() } ?: whole(value)?.toString()

/** A time of the server's (`2026-12-24T12:00:00.000Z`), ms since the epoch, or null. */
internal fun moment(value: Any?): Long? =
    try {
        // Not `Instant.parse`: on Android before 12 it takes no offset.
        (value as? String)?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (_: DateTimeException) {
        null
    }
