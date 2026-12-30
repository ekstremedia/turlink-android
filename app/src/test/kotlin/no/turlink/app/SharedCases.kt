package no.turlink.app

import org.json.JSONArray
import org.json.JSONObject

/** One of the files that are kept as a copy of the web repo's (`app/src/test/core-cases/`, D18), as it is there. */
internal fun sharedText(file: String): String =
    checkNotNull(object {}.javaClass.getResource("/$file")) { "no $file: run scripts/sync-core-cases.sh" }.readText()

/** What the server really answers, `tests/fixtures/api/[name].json` of the web repo: its README has the request and the status. */
internal fun serverAnswer(name: String) = JSONObject(sharedText("$name.json"))

/**
 * The web repo's shared cases that are kept as a copy here (`app/src/test/core-cases/`, D18), read as the web's
 * `tests/unit/cases.ts` reads them: a string that begins with `@` stands for the value under the file's `named`,
 * `@section.name`, which may hold more of them.
 */
internal fun readSharedCases(file: String): JSONObject = resolveSharedCases(JSONObject(sharedText(file)), file)

/** [cases] with every name replaced by what it stands for, and without `named` itself. */
internal fun resolveSharedCases(
    cases: JSONObject,
    file: String,
): JSONObject {
    val named = cases.optJSONObject("named") ?: JSONObject()

    fun resolve(value: Any): Any =
        when {
            value is JSONArray -> JSONArray((0 until value.length()).map { resolve(value.get(it)) })
            value is JSONObject -> JSONObject().also { out -> value.keys().forEach { out.put(it, resolve(value.get(it))) } }
            value is String && value.startsWith("@") -> {
                val found = named.optJSONObject(value.substring(1).substringBefore('.'))?.opt(value.substringAfter('.'))
                // A name that is misspelt must not pass as a missing value.
                resolve(checkNotNull(found) { "$file has nothing named $value" })
            }
            else -> value
        }

    val out = JSONObject()
    cases.keys().forEach { if (it != "named") out.put(it, resolve(cases.get(it))) }
    return out
}

/** One of those files, read group by group. */
internal class SharedCases(
    private val file: String,
) {
    private val groups = readSharedCases(file)

    /** The cases of [group]. Never none. */
    fun cases(group: String): List<JSONObject> {
        val all = groups.getJSONArray(group)
        check(all.length() > 0) { "$file has no $group cases" }
        return (0 until all.length()).map { all.getJSONObject(it) }
    }
}
