package no.turlink.app.stats

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * GET stats. Reject the whole response if a bucket cannot be read. Keeping a partial answer
 * would quietly change totals, arrows and comparisons, including when reopened offline.
 */
fun parseOverview(json: JSONObject): Overview {
    var previous = ""
    val days = json.getJSONArray("days")
    val calendar =
        List(days.length()) { i ->
            val row = days.getJSONArray(i).tuple(4)
            val date = date(row.opt(0))
            checkField(date > previous)
            previous = date
            Day(date, values(row.getJSONArray(1)), count(row.opt(2)), coverage(row.getJSONArray(3)))
        }
    val months =
        json.getJSONObject("months").readMap { month, obj ->
            checkField(month.length == 7 && validKey(month))
            val hours = obj.getJSONArray(month).tuple(24)
            List(24) { number(hours.opt(it)) }
        }
    val coverage =
        json.getJSONObject("coverage").readMap { key, obj ->
            checkField(key == "all" || ((key.length == 4 || key.length == 7) && validKey(key)))
            coverage(obj.getJSONArray(key))
        }
    val records = json.getJSONObject("records")
    return Overview(
        days = calendar,
        months = months,
        coverage = coverage,
        records =
            Records(
                distance = records.best("distance", ::uuid),
                height = records.best("height", ::uuid),
                climb = records.best("climb", ::date),
                steps = records.best("steps", ::date),
                streak = records.streak(),
            ),
        unfinished = json.unfinished(),
    )
}

/** GET stats/months/{month}. Check both the echoed month and every date before associating the reply with a request. */
fun parseDetail(
    json: JSONObject,
    expectedMonth: String,
): Detail {
    checkField(expectedMonth.length == 7 && validKey(expectedMonth) && json.opt("month") == expectedMonth)
    val days =
        json.getJSONObject("days").readMap { key, obj ->
            checkField(date(key).startsWith(expectedMonth))
            val day = obj.getJSONObject(key)
            val hours = day.getJSONArray("hours")
            val walks = day.getJSONArray("walks")
            val readings = mutableMapOf<Int, Values>()
            var previous = -1
            for (i in 0 until hours.length()) {
                val row = hours.getJSONArray(i).tuple(2)
                val hour = count(row.opt(0))
                checkField(hour in (previous + 1)..23)
                readings[hour] = values(row.getJSONArray(1))
                previous = hour
            }
            DayDetail(readings, List(walks.length()) { walk(walks.getJSONObject(it)) })
        }
    return Detail(expectedMonth, days)
}

private fun walk(json: JSONObject): Walk =
    Walk(
        uuid = uuid(json.opt("uuid")),
        name = if (json.opt("name") === JSONObject.NULL) null else json.opt("name") as? String ?: invalid(),
        distanceM = number(json.opt("distance_m")),
        wholeM = number(json.opt("whole_m")),
        beganEarlier = json.opt("began_earlier") as? Boolean ?: invalid(),
    )

private fun JSONObject.unfinished(): Unfinished? {
    if (opt("unfinished") === JSONObject.NULL) return null
    val row = getJSONObject("unfinished")
    return Unfinished(
        uuid = uuid(row.opt("uuid")),
        distanceM = number(row.opt("distance_m")),
        lastFixMs = number(row.opt("last_fix_ms"), signed = true),
        count = count(row.opt("count")).also { checkField(it > 0) },
    )
}

private fun JSONObject.best(
    key: String,
    target: (Any?) -> String,
): Best? {
    if (opt(key) === JSONObject.NULL) return null
    val row = getJSONArray(key).tuple(2)
    // A walk can be entirely below sea level.
    return Best(number(row.opt(0), signed = key == "height"), target(row.opt(1)))
}

private fun JSONObject.streak(): Streak? {
    if (opt("streak") === JSONObject.NULL) return null
    val row = getJSONArray("streak").tuple(3)
    val result = Streak(count(row.opt(0)), date(row.opt(1)), date(row.opt(2)))
    checkField(result.weeks > 0 && result.start <= result.end)
    return result
}

private fun values(row: JSONArray): Values {
    checkField(row.length() in 4..5)
    return Values(
        distance = number(row.opt(0)),
        time = number(row.opt(1)),
        steps = if (row.isNull(2)) null else number(row.opt(2)),
        climb = if (row.isNull(3)) null else number(row.opt(3)),
        calories = if (row.length() == 5) number(row.opt(4)) else null,
    )
}

private fun coverage(row: JSONArray): Coverage {
    row.tuple(3)
    val counts = Coverage(count(row.opt(0)), count(row.opt(1)), count(row.opt(2)))
    checkField(counts.steps <= counts.total && counts.climb <= counts.total)
    return counts
}

private val uuidPattern = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

private fun uuid(value: Any?): String = (value as? String)?.takeIf(uuidPattern::matches) ?: invalid()

private fun date(value: Any?): String = (value as? String)?.takeIf { it.length == 10 && validKey(it) } ?: invalid()

// Android's JSON getters also accept numeric strings and truncate fractions. Neither is a counted walk.
private fun number(
    value: Any?,
    signed: Boolean = false,
): Long {
    val n =
        when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> invalid()
        }
    checkField(signed || n >= 0)
    return n
}

private fun count(value: Any?): Int = number(value).also { checkField(it <= Int.MAX_VALUE) }.toInt()

private fun JSONArray.tuple(size: Int): JSONArray = also { checkField(length() == size) }

private inline fun <T> JSONObject.readMap(read: (String, JSONObject) -> T): Map<String, T> =
    keys().asSequence().associateWith { read(it, this) }

private fun checkField(condition: Boolean) {
    if (!condition) invalid()
}

private fun invalid(): Nothing = throw JSONException("Invalid walking statistics")
