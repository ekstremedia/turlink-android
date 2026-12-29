package no.turlink.app.warnings

import no.turlink.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * What is said of one whole warning (map-screen R52): every field NVE and MET send, the main ones where a walker needs them
 * and the rest under "More details". A port of `WarningSheet.vue`, `WarningArea.vue`, `WarningWeather.vue` and
 * `warnings/fields.ts`. NVE's rule is that a warning is not complete unless all of it is presented, so **nothing with
 * something in it may be left out**: a field nobody here knows is listed, and so is one whose place could not take what it
 * holds (a level nobody knows, a time that cannot be read, a list that is none).
 */

/** One labelled value: a fact of a warning, or a row of "More details" ([field] says where in the answer it stands). */
data class Detail(
    val field: String,
    val label: String,
    val value: String,
)

/** A heading of ours over one of the source's long texts. */
data class Passage(
    val heading: Int,
    val text: String,
)

/** One avalanche problem. */
data class Problem(
    val name: String?,
    val level: String?,
    val summary: String?,
    /** The eight directions from north, clockwise; null where what NVE sent is not eight, and then it is a fact. */
    val aspects: List<Boolean>?,
    /** The exposed of those directions, in words. */
    val aspectNames: String,
    val facts: List<Detail>,
)

/** NVE's mountain weather. */
data class Mountain(
    val lines: List<String>,
    val rows: List<Detail>,
    val saved: String?,
)

/** One of NVE's updates of a flood or landslide warning. */
data class Update(
    val time: String?,
    val text: String?,
)

/** One day's avalanche warning of one region, whole. */
data class AvalancheSaid(
    val main: String?,
    /** When the danger increases and decreases. */
    val changes: List<String>,
    /** When it holds, was published and comes next. */
    val times: List<String>,
    /** An emergency warning, where NVE has given one. */
    val emergency: String?,
    val advice: List<String>,
    val problems: List<Problem>,
    val passages: List<Passage>,
    val mountain: Mountain?,
    val municipalities: String?,
    val counties: String?,
    val forecaster: String?,
    val more: List<Detail>,
)

/** One flood or landslide warning, whole. */
data class HazardSaid(
    val main: String?,
    val changes: List<String>,
    val times: List<String>,
    val passages: List<Passage>,
    val updates: List<Update>,
    /** Causes, landslide types, counties and municipalities. */
    val facts: List<Detail>,
    val more: List<Detail>,
)

/** One weather warning of MET's, whole, under its head. */
data class MetSaid(
    /** MET's name for it. */
    val name: String?,
    /** What to do, and how serious. */
    val response: String?,
    val passages: List<Passage>,
    /** The name of the weather, what is expected to be exceeded, the certainty, the heights and the summary. */
    val facts: List<Detail>,
    val more: List<Detail>,
)

/** The highest summit in Norway: a ceiling at or above it leaves nothing out, as MET's usual 2743 m does. */
private const val SUMMIT_M = 2469.0

/** A text of the source's, or null for none. What is not a text where one was expected is written as it came. */
internal fun said(value: Any?): String? = written(value)?.trim()?.ifEmpty { null }

/** Whether there is something to show: not null, not an empty text and not an empty list. */
private fun written(value: Any?): String? =
    when (value) {
        null, JSONObject.NULL -> null
        is String -> value.ifEmpty { null }
        is Number -> JSONObject.numberToString(value)
        is JSONArray -> value.takeIf { it.length() > 0 }?.toString()?.replace("\\/", "/")
        else -> value.toString().replace("\\/", "/")
    }

/** A list of the source's, empty where there is none. */
private fun entries(value: Any?): List<Any> = (value as? JSONArray)?.let { list -> List(list.length()) { list.get(it) } }.orEmpty()

private fun objects(value: Any?): List<JSONObject> = entries(value).filterIsInstance<JSONObject>()

/** The names in a list of NVE's, in one line. */
internal fun names(value: Any?): String? = objects(value).mapNotNull { said(it.opt("Name")) }.joinToString(", ").ifEmpty { null }

private fun sorted(value: Any?): List<JSONObject> = objects(value).sortedBy { it.optDouble("SortOrder", 0.0) }

private fun JSONObject.fields(): List<String> = keys().asSequence().toList()

private class Row(
    val field: String,
    val label: String,
    val value: Any?,
)

/** The fields of [of] that are not among the [placed], named by [where] they stand. */
private fun unplaced(
    of: Any?,
    placed: Set<String>,
    where: String,
): List<Row> {
    val fields = of as? JSONObject ?: return emptyList()
    return fields.fields().filterNot(placed::contains).map { Row("$where $it", "$where: $it", fields.get(it)) }
}

/** The same for each of a list. An entry that is no object at all is listed as it is. */
private fun each(
    of: Any?,
    placed: Set<String>,
    where: String,
): List<Row> =
    entries(of).flatMapIndexed { at, one ->
        val name = "$where ${at + 1}"
        if (one is JSONObject) unplaced(one, placed, name) else listOf(Row(name, name, one))
    }

/** The rows that have something in them, their values in words. */
private fun filled(rows: List<Row>): List<Detail> = rows.mapNotNull { row -> written(row.value)?.let { Detail(row.field, row.label, it) } }

/** What a place of its own can take. A field that holds something else is listed under "More details" too. */
private enum class Takes {
    /** Any value: it is written as text. */
    TEXT,
    TIME,
    LIST,
    OBJECT,
}

private fun JSONObject.takes(
    name: String,
    takes: Takes,
): Boolean {
    val value = opt(name) ?: return true
    if (value == JSONObject.NULL) return true
    return when (takes) {
        Takes.TEXT -> true
        Takes.TIME -> moment(value) != null
        Takes.LIST -> value is JSONArray
        Takes.OBJECT -> value is JSONObject
    }
}

private fun WarningWords.stamp(value: Any?): String? = moment(value)?.let(times::stamp)

private fun WarningWords.number(value: Double): String {
    val format = NumberFormat.getNumberInstance(Locale.forLanguageTag(times.tag))
    // Spanish groups thousands from five digits.
    format.isGroupingUsed = times.tag != "es" || abs(value) >= 10_000
    return format.format(value)
}

private fun WarningWords.detail(
    field: String,
    label: Int,
    value: Any?,
): Detail? = said(value)?.let { Detail(field, text(label), it) }

private fun WarningWords.changes(
    of: JSONObject,
    increase: String,
    decrease: String,
): List<String> =
    listOfNotNull(
        stamp(of.opt(increase))?.let { text(R.string.warnings_increase, it) },
        stamp(of.opt(decrease))?.let { text(R.string.warnings_decrease, it) },
    )

private fun WarningWords.holds(of: JSONObject): List<String> {
    val from = stamp(of.opt("ValidFrom"))
    val to = stamp(of.opt("ValidTo"))
    return listOfNotNull(
        if (from != null && to != null) text(R.string.warnings_valid, from, to) else null,
        stamp(of.opt("PublishTime"))?.let { text(R.string.warnings_published, it) },
        stamp(of.opt("NextWarningTime"))?.let { text(R.string.warnings_next, it) },
    )
}

/**
 * NVE's heights of an exposed slope. `ExposedHeightFill` is NVE's code list (api.nve.no/doc/snoeskredvarsel/) of which part
 * of its figure is black, the exposed one: 1 white at the bottom (above), 2 black at the bottom (below), 3 white in the
 * middle (above the upper height and below the lower), 4 black in the middle (between the two). With any other code the
 * numbers are shown as they are, unless both are 0, which is how NVE leaves them ungiven.
 */
private fun WarningWords.heights(of: JSONObject): String? {
    val one = of.optDouble("ExposedHeight1", Double.NaN)
    if (!one.isFinite()) return null
    val two = of.optDouble("ExposedHeight2", 0.0).takeIf { it.isFinite() } ?: 0.0
    val low = min(one, two)
    val high = max(one, two)
    return when (of.optDouble("ExposedHeightFill", 0.0)) {
        1.0 -> {
            text(R.string.warnings_height_above, number(one))
        }

        2.0 -> {
            text(R.string.warnings_height_below, number(one))
        }

        3.0 -> {
            text(R.string.warnings_height_outer, number(high), number(low))
        }

        4.0 -> {
            text(R.string.warnings_height_between, number(low), number(high))
        }

        else -> {
            val given = listOf(low, high).distinct()
            given
                .takeIf { heights -> heights.any { it != 0.0 } }
                ?.let { heights -> text(R.string.warnings_height_plain, heights.joinToString(", ") { number(it) }) }
        }
    }
}

private fun WarningWords.problem(problem: JSONObject): Problem {
    val exposed = said(problem.opt("ValidExpositions"))
    val aspects = exposed?.takeIf { it.length == 8 && it.all { bit -> bit == '0' || bit == '1' } }?.map { it == '1' }
    val directions = text(R.string.warnings_directions).split(',')
    val trigger = said(problem.opt("AvalTriggerSimpleName"))
    val sensitivity = said(problem.opt("AvalTriggerSensitivityName"))
    val facts =
        listOfNotNull(
            detail("AvalancheExtName", R.string.warnings_problem_avalanche, problem.opt("AvalancheExtName")),
            detail("AvalancheTypeName", R.string.warnings_problem_type, problem.opt("AvalancheTypeName")),
            detail("AvalCauseName", R.string.warnings_problem_cause, problem.opt("AvalCauseName")),
            detail("AvalProbabilityName", R.string.warnings_problem_probability, problem.opt("AvalProbabilityName")),
            // NVE often says the same twice: the sensitivity is the row that stays.
            detail("AvalTriggerSimpleName", R.string.warnings_problem_trigger, trigger.takeIf { it != sensitivity }),
            detail("AvalTriggerSensitivityName", R.string.warnings_problem_sensitivity, sensitivity),
            detail("DestructiveSizeExtName", R.string.warnings_problem_size, problem.opt("DestructiveSizeExtName")),
            detail("AvalPropagationName", R.string.warnings_problem_spread, problem.opt("AvalPropagationName")),
            detail("ExposedHeightFill", R.string.warnings_problem_height, heights(problem)),
            // What cannot be drawn as the eight directions is shown as it came.
            detail("ValidExpositions", R.string.warnings_problem_aspects, exposed.takeIf { aspects == null }),
        )
    return Problem(
        name = said(problem.opt("AvalancheProblemTypeName")),
        level = said(problem.opt("DangerLevelName")),
        summary = said(problem.opt("TriggerSenitivityPropagationDestuctiveSizeText")),
        aspects = aspects,
        aspectNames = directions.filterIndexed { at, _ -> aspects?.getOrNull(at) == true }.joinToString(", "),
        facts = facts,
    )
}

private fun WarningWords.mountain(weather: JSONObject): Mountain {
    val lines = sorted(weather.opt("MeasurementTexts")).mapNotNull { said(it.opt("Text")) }
    val measured =
        sorted(weather.opt("MeasurementTypes")).mapNotNull { type ->
            val values =
                sorted(type.opt("MeasurementSubTypes"))
                    .mapNotNull { part ->
                        said(part.opt("Value"))?.let { listOfNotNull(said(part.opt("Name")), it).joinToString(" ") }
                    }.joinToString(", ")
            values.takeIf { it.isNotEmpty() }?.let { Detail("MeasurementTypes", said(type.opt("Name")).orEmpty(), it) }
        }
    return Mountain(
        lines = lines + listOfNotNull(said(weather.opt("Comment"))),
        rows = listOfNotNull(detail("CloudCoverName", R.string.warnings_cloud, weather.opt("CloudCoverName"))) + measured,
        saved = stamp(weather.opt("LastSavedTime")),
    )
}

/**
 * Fields with a place of their own, and what that place takes. The codes whose names are shown (`RegionTypeId`,
 * `ExtremWeatherId`) and those read together with another (the heights and the position) are not here: see [avalanche].
 */
private val AVALANCHE_PLACED =
    mapOf(
        "RegionName" to Takes.TEXT,
        "ValidFrom" to Takes.TIME,
        "ValidTo" to Takes.TIME,
        "PublishTime" to Takes.TIME,
        "NextWarningTime" to Takes.TIME,
        "DangerIncreaseTime" to Takes.TIME,
        "DangerDecreaseTime" to Takes.TIME,
        "MainText" to Takes.TEXT,
        "AvalancheDanger" to Takes.TEXT,
        "AvalancheProblems" to Takes.LIST,
        "AvalancheAdvices" to Takes.LIST,
        "SnowSurface" to Takes.TEXT,
        "CurrentWeaklayers" to Takes.TEXT,
        "LatestAvalancheActivity" to Takes.TEXT,
        "LatestObservations" to Takes.TEXT,
        "MountainWeather" to Takes.OBJECT,
        "CountyList" to Takes.LIST,
        "MunicipalityList" to Takes.LIST,
        "Author" to Takes.TEXT,
    )

/**
 * What has its place inside a problem, an advice and the mountain weather: the texts and names that are shown, the codes of
 * those names, the numbers that only order them, and NVE's pictures, which are not loaded.
 */
private val PROBLEM =
    setOf(
        "AvalancheProblemId",
        "AvalancheProblemTypeId",
        "AvalancheProblemTypeName",
        "DangerLevel",
        "DangerLevelName",
        "TriggerSenitivityPropagationDestuctiveSizeText",
        "ValidExpositions",
        "ExposedHeight1",
        "ExposedHeight2",
        "ExposedHeightFill",
        "AvalancheExtId",
        "AvalancheExtName",
        "AvalancheTypeId",
        "AvalancheTypeName",
        "AvalCauseId",
        "AvalCauseName",
        "AvalProbabilityId",
        "AvalProbabilityName",
        "AvalTriggerSimpleId",
        "AvalTriggerSimpleName",
        "AvalTriggerSensitivityId",
        "AvalTriggerSensitivityName",
        "DestructiveSizeExtId",
        "DestructiveSizeExtName",
        "AvalPropagationId",
        "AvalPropagationName",
    )
private val ADVICE = setOf("AdviceID", "Text", "ImageUrl")
private val WEATHER = setOf("CloudCoverId", "CloudCoverName", "Comment", "LastSavedTime", "MeasurementTexts", "MeasurementTypes")
private val MEASURED_TEXT = setOf("SortOrder", "Text")
private val MEASURED = setOf("Id", "SortOrder", "Name", "MeasurementSubTypes")
private val MEASURED_PART = setOf("Id", "SortOrder", "Name", "Value")

/** What is shown of each in a list of names, with the numbers those names are kept by. */
private val NAMED = setOf("Id", "Name")
private val UPDATE = setOf("Id", "WarningId", "EventId", "Version", "DateTime", "Text")

private fun inside(all: JSONObject): List<Row> {
    val weather = all.opt("MountainWeather") as? JSONObject
    return each(all.opt("AvalancheProblems"), PROBLEM, "AvalancheProblems") +
        each(all.opt("AvalancheAdvices"), ADVICE, "AvalancheAdvices") +
        unplaced(weather, WEATHER, "MountainWeather") +
        each(weather?.opt("MeasurementTexts"), MEASURED_TEXT, "MeasurementTexts") +
        each(weather?.opt("MeasurementTypes"), MEASURED, "MeasurementTypes") +
        objects(weather?.opt("MeasurementTypes")).flatMapIndexed { at, type ->
            each(type.opt("MeasurementSubTypes"), MEASURED_PART, "MeasurementTypes ${at + 1}, MeasurementSubTypes")
        } +
        each(all.opt("CountyList"), NAMED, "CountyList") +
        each(all.opt("MunicipalityList"), NAMED, "MunicipalityList")
}

/** NVE writes "not given" where there is no emergency warning: that is no warning to head the page with. */
private val NO_EMERGENCY = setOf("Ikke gitt", "Not given")

/** One of NVE's avalanche warnings, every field of it. */
fun WarningWords.avalanche(text: AvalancheText): AvalancheSaid {
    val all = text.fields
    val emergency = said(all.opt("EmergencyWarning"))?.takeIf { it !in NO_EMERGENCY }
    val tendency =
        when (val value = all.opt("IsTendency")) {
            true -> text(R.string.warnings_yes)
            false -> text(R.string.warnings_no)
            else -> value
        }
    val zone = said(all.opt("UtmZone"))
    val position = zone?.let { listOfNotNull(it, said(all.opt("UtmEast")), said(all.opt("UtmNorth"))).joinToString(" ") }
    val heights = heights(all)
    val known =
        listOf(
            Row("RegionId", text(R.string.warnings_field_region), all.opt("RegionId")),
            Row("RegionTypeName", text(R.string.warnings_field_region_type), all.opt("RegionTypeName")),
            Row("RegId", text(R.string.warnings_field_warning), all.opt("RegId")),
            Row("PreviousWarningRegId", text(R.string.warnings_field_previous), all.opt("PreviousWarningRegId")),
            Row("UtmZone", text(R.string.warnings_field_position), position),
            Row("IsTendency", text(R.string.warnings_field_tendency), tendency),
            Row("ExtremWeatherName", text(R.string.warnings_field_extreme), all.opt("ExtremWeatherName")),
            Row("EmergencyWarning", text(R.string.warnings_emergency), all.opt("EmergencyWarning").takeIf { emergency == null }),
            Row("ExposedHeightFill", text(R.string.warnings_problem_height), heights),
            Row("LangKey", text(R.string.warnings_field_language), all.opt("LangKey")),
        )
    // The level and NVE's name of it are said in our words at the top, where it is a level we know.
    val levelSaid = text.dangerLevel in 0..5
    val placed =
        buildSet {
            addAll(AVALANCHE_PLACED.filter { (name, takes) -> all.takes(name, takes) }.keys)
            addAll(known.map { it.field })
            if (levelSaid) addAll(listOf("DangerLevel", "DangerLevelName"))
            if (said(all.opt("RegionTypeName")) != null) add("RegionTypeId")
            // With no extreme weather NVE gives no name, and its number says only that.
            add("ExtremWeatherId")
            if (position != null) addAll(listOf("UtmEast", "UtmNorth"))
            addAll(listOf("ExposedHeight1", "ExposedHeight2"))
        }
    val rest = all.fields().filterNot(placed::contains).map { Row(it, it, all.get(it)) }
    val passages =
        listOf(
            R.string.warnings_assessment to "AvalancheDanger",
            R.string.warnings_weak_layers to "CurrentWeaklayers",
            R.string.warnings_snow_surface to "SnowSurface",
            R.string.warnings_activity to "LatestAvalancheActivity",
            R.string.warnings_observations to "LatestObservations",
        )
    return AvalancheSaid(
        main = said(all.opt("MainText")),
        changes = changes(all, "DangerIncreaseTime", "DangerDecreaseTime"),
        times = holds(all),
        emergency = emergency,
        advice = objects(all.opt("AvalancheAdvices")).mapNotNull { said(it.opt("Text")) },
        problems = objects(all.opt("AvalancheProblems")).map { problem(it) },
        passages = passages.mapNotNull { (heading, field) -> said(all.opt(field))?.let { Passage(heading, it) } },
        mountain = (all.opt("MountainWeather") as? JSONObject)?.let { mountain(it) },
        municipalities = names(all.opt("MunicipalityList")),
        counties = names(all.opt("CountyList")),
        forecaster = said(all.opt("Author")),
        more = filled(known + rest + inside(all)),
    )
}

private val HAZARD_PLACED =
    mapOf(
        "Area" to Takes.TEXT,
        "ValidFrom" to Takes.TIME,
        "ValidTo" to Takes.TIME,
        "PublishTime" to Takes.TIME,
        "NextWarningTime" to Takes.TIME,
        "DangerIncreaseDateTime" to Takes.TIME,
        "DangerDecreaseDateTime" to Takes.TIME,
        "MainText" to Takes.TEXT,
        "WarningText" to Takes.TEXT,
        "AdviceText" to Takes.TEXT,
        "ConsequenceText" to Takes.TEXT,
        "LevelMeaningText" to Takes.TEXT,
        "CauseText" to Takes.TEXT,
        "CauseList" to Takes.LIST,
        "LandSlideTypeList" to Takes.LIST,
        "CountyList" to Takes.LIST,
        "MunicipalityList" to Takes.LIST,
        "MicroBlogPostList" to Takes.LIST,
    )

/** One of NVE's flood or landslide warnings, every field of it. [area] is the one the head says, the list's or its own. */
fun WarningWords.hazard(
    text: HazardText,
    area: String?,
): HazardSaid {
    val all = text.fields
    val known =
        listOf(
            Row("Id", text(R.string.warnings_field_warning), all.opt("Id")),
            Row(
                "FirstPublishTime",
                text(R.string.warnings_field_first_published),
                stamp(all.opt("FirstPublishTime")) ?: all.opt("FirstPublishTime"),
            ),
            Row("CreatedTime", text(R.string.warnings_field_created), stamp(all.opt("CreatedTime")) ?: all.opt("CreatedTime")),
            Row("LangKey", text(R.string.warnings_field_language), all.opt("LangKey")),
        )
    val placed =
        buildSet {
            addAll(HAZARD_PLACED.filter { (name, takes) -> all.takes(name, takes) }.keys)
            addAll(known.map { it.field })
            // Its own words for where, when the head says others.
            if (said(all.opt("Area"))?.let { it != area } == true) remove("Area")
            if (text.level in 2..4) add("ActivityLevel")
        }
    val rest = all.fields().filterNot(placed::contains).map { Row(it, it, all.get(it)) }
    val inLists =
        listOf("CountyList", "MunicipalityList", "CauseList", "LandSlideTypeList").flatMap { each(all.opt(it), NAMED, it) }
    val passages =
        listOf(
            R.string.warnings_area_warning to "WarningText",
            R.string.warnings_advice to "AdviceText",
            R.string.warnings_area_consequence to "ConsequenceText",
            R.string.warnings_area_meaning to "LevelMeaningText",
            R.string.warnings_area_cause to "CauseText",
        )
    return HazardSaid(
        main = said(all.opt("MainText")),
        changes = changes(all, "DangerIncreaseDateTime", "DangerDecreaseDateTime"),
        times = holds(all),
        passages = passages.mapNotNull { (heading, field) -> said(all.opt(field))?.let { Passage(heading, it) } },
        updates =
            objects(all.opt("MicroBlogPostList")).map {
                Update(stamp(it.opt("DateTime")) ?: said(it.opt("DateTime")), said(it.opt("Text")))
            },
        facts =
            listOfNotNull(
                detail("CauseList", R.string.warnings_area_causes, names(all.opt("CauseList"))),
                detail("LandSlideTypeList", R.string.warnings_area_types, names(all.opt("LandSlideTypeList"))),
                detail("CountyList", R.string.warnings_counties, names(all.opt("CountyList"))),
                detail("MunicipalityList", R.string.warnings_municipalities, names(all.opt("MunicipalityList"))),
            ),
        more = filled(known + rest + inLists + each(all.opt("MicroBlogPostList"), UPDATE, "MicroBlogPostList")),
    )
}

private val MET_PLACED =
    setOf(
        "title",
        "name",
        "description",
        "instruction",
        "consequences",
        "response",
        "seriousness",
        "trigger_level",
        "incident",
        "certainty",
        "area",
    )

private val CERTAINTIES =
    mapOf(
        "Observed" to R.string.warnings_weather_observed,
        "Likely" to R.string.warnings_weather_likely,
        "Possible" to R.string.warnings_weather_possible,
    )

private fun WarningWords.metHeights(all: JSONObject): String? {
    val altitude = all.optDouble("altitude", 0.0).takeIf { it.isFinite() } ?: 0.0
    val ceiling = all.optDouble("ceiling", SUMMIT_M).takeIf { it.isFinite() } ?: SUMMIT_M
    return when {
        altitude > 0 && ceiling < SUMMIT_M -> text(R.string.warnings_height_between, number(altitude), number(ceiling))
        altitude > 0 -> text(R.string.warnings_height_above, number(altitude))
        ceiling < SUMMIT_M -> text(R.string.warnings_height_below, number(ceiling))
        else -> null
    }
}

/** The beginning and the end of a weather warning, as far as MET says them, and that it has not said when it ends. */
fun WarningWords.metTimes(
    from: Long?,
    to: Long?,
    ending: Long?,
): List<String> {
    val start = from?.let(times::stamp)
    val end = to?.let(times::stamp)
    return listOfNotNull(
        when {
            start != null && end != null -> text(R.string.warnings_valid, start, end)
            start != null -> text(R.string.warnings_weather_from, start)
            end != null -> text(R.string.warnings_weather_until, end)
            else -> null
        },
        if (end == null) text(R.string.warnings_weather_no_end_long) else null,
        ending?.takeIf { it != to }?.let { text(R.string.warnings_weather_ending, times.stamp(it)) },
    )
}

/** One of MET's warnings, every field of it that the head does not say. */
fun WarningWords.met(text: MetText): MetSaid {
    val all = text.fields
    val certainty = said(all.opt("certainty"))?.let { code -> CERTAINTIES[code]?.let { text(it) } ?: code }
    val heights = metHeights(all)
    val web = said(all.opt("web"))
    val placed =
        buildSet {
            addAll(MET_PLACED)
            // Said by the head and its times, where they can be read.
            if (said(all.opt("event")).let { it == null || eventName(it) != text(R.string.warnings_weather_one) }) add("event")
            if (all.optInt("level", -1) in listOf(0, 2, 3, 4)) add("level")
            listOf("from", "to", "ending").forEach { if (all.takes(it, Takes.TIME)) add(it) }
            if (heights != null) addAll(listOf("altitude", "ceiling"))
            if (web?.startsWith("https://") == true) add("web")
            add("id")
        }
    val rest = all.fields().filterNot(placed::contains).map { Row(it, it, all.get(it)) }
    val passages =
        listOf(
            R.string.warnings_weather_description to "description",
            R.string.warnings_advice to "instruction",
            R.string.warnings_area_consequence to "consequences",
        )
    return MetSaid(
        name = said(all.opt("name")),
        response = listOfNotNull(said(all.opt("response")), said(all.opt("seriousness"))).joinToString(" · ").ifEmpty { null },
        passages = passages.mapNotNull { (heading, field) -> said(all.opt(field))?.let { Passage(heading, it) } },
        facts =
            listOfNotNull(
                detail("incident", R.string.warnings_weather_incident, all.opt("incident")),
                detail("trigger_level", R.string.warnings_weather_trigger, all.opt("trigger_level")),
                detail("certainty", R.string.warnings_weather_certainty, certainty),
                detail("altitude", R.string.warnings_problem_height, heights),
                detail("title", R.string.warnings_weather_summary, all.opt("title")),
            ),
        more = filled(listOf(Row("id", text(R.string.warnings_field_warning), all.opt("id"))) + rest),
    )
}
