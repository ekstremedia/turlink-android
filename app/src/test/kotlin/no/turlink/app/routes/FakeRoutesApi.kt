package no.turlink.app.routes

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** A [RoutesApi] that answers what a test scripts and keeps what it was asked: the boxes are the tests' evidence of what leaves the phone. */
class FakeRoutesApi : RoutesApi {
    // Written by the requests' threads while a test reads them.
    val searches: MutableList<RouteQuery> = CopyOnWriteArrayList()
    val previews: MutableList<Triple<String, String?, Int?>> = CopyOnWriteArrayList()
    val wholes: MutableList<String> = CopyOnWriteArrayList()
    val geometries: MutableList<Triple<String, String, Int?>> = CopyOnWriteArrayList()
    val reports: MutableList<Pair<String, String>> = CopyOnWriteArrayList()
    var maps = 0

    var searchReply: (RouteQuery) -> Reply = { Reply(200, searchBody(listOf(routeBody("a")))) }
    var previewReply: (String) -> Reply = { Reply(200, previewBody(routeBody(it))) }
    var wholeReply: (String) -> Reply = { Reply(404) }
    var geometryReply: (String) -> Reply = { Reply(404) }
    var mapReply: () -> Reply = { Reply(200, JSONObject("""{"tiles":"/api/routes/map/v1/{z}/{x}/{y}","minzoom":6,"maxzoom":12}""")) }

    var reportsReply: (String) -> Reply = { Reply(200, reportsBody()) }

    /** When set, the next answer to a search waits for it. */
    var hold: CompletableDeferred<Unit>? = null

    /** The same for a preview. */
    var previewHold: CompletableDeferred<Unit>? = null

    override suspend fun search(query: RouteQuery): Reply {
        searches += query
        hold?.await()
        return searchReply(query)
    }

    override suspend fun preview(
        id: String,
        revision: String?,
        part: Int?,
    ): Reply {
        previews += Triple(id, revision, part)
        previewHold?.await()
        return previewReply(id)
    }

    override suspend fun whole(
        id: String,
        revision: String,
    ): Reply {
        wholes += id
        return wholeReply(id)
    }

    override suspend fun geometry(
        id: String,
        revision: String,
        section: Int?,
    ): Reply {
        geometries += Triple(id, revision, section)
        return geometryReply(id)
    }

    override suspend fun map(): Reply {
        maps++
        return mapReply()
    }

    override suspend fun reports(
        id: String,
        revision: String,
    ): Reply {
        reports += id to revision
        return reportsReply(id)
    }
}

const val NOTICE =
    """{"attribution":"© Kartverket","licence_url":"https://creativecommons.org/licenses/by/4.0/",
    "source_url":"https://data.norge.no/x","source_updated":"2026-12-15T06:00:00Z"}"""

/** A made-up route in the middle of nowhere real: a line of 4,2 km. [change] is what differs. */
fun routeBody(
    id: String,
    change: JSONObject.() -> Unit = {},
): JSONObject =
    JSONObject(
        """{"kind":"route","id":"$id","label":"named","name":"Rute $id","activity":"walking","special_types":[],
        "grade_state":"ungraded","shape":"line","sections":1,"length_m":4210,"bounds":[10.1,60.1,10.2,60.2],
        "starts_inside":false,"marker":[10.15,60.15],"part":3,"drawing":[[0,0,240,240]],"follow":true}""",
    ).apply(change)

fun searchBody(
    rows: List<JSONObject>,
    revision: String = "7",
    total: Int? = rows.size,
    inArea: Int? = null,
    cursor: String? = null,
): JSONObject =
    JSONObject()
        .put("revision", revision)
        .put("results", JSONArray(rows))
        .put("notice", JSONObject(NOTICE))
        .apply {
            total?.let { put("total", it) }
            inArea?.let { put("in_area", it) }
            cursor?.let { put("next_cursor", it) }
        }

fun previewBody(
    result: JSONObject,
    revision: String = "7",
    sections: String? = null,
): JSONObject =
    JSONObject()
        .put("revision", revision)
        .put("result", result)
        .put("preview", JSONObject("""{"lines":[[[10.1,60.1],[10.2,60.2]]],"partial":false}"""))
        .put("notice", JSONObject(NOTICE))
        .apply { sections?.let { put("sections", JSONArray(it)) } }

/** What a walker wrote, as `GET routes/{id}/reports` has it: with no place both are null. */
fun reportBody(
    category: String = "info",
    message: String = "Brua er på plass igjen.",
    day: String = "2026-12-20",
    at: LonLatPoint? = null,
): JSONObject =
    JSONObject()
        .put("category", category)
        .put("message", message)
        .put("observed_on", day)
        .put("expires_on", JSONObject.NULL)
        .put("lon", at?.lon ?: JSONObject.NULL)
        .put("lat", at?.lat ?: JSONObject.NULL)

fun reportsBody(vararg reports: JSONObject): JSONObject = JSONObject().put("reports", JSONArray(reports.toList()))

fun refusal(
    status: Int,
    message: String,
    retryAfterS: Long? = null,
) = Reply(status, JSONObject().put("message", message), retryAfterS)

/** A view of about 20 km, and one well beside it. */
val HERE = Box(10.0, 60.0, 10.3, 60.2)
val THERE = Box(10.5, 60.0, 10.8, 60.2)

/** The answer of `GET routes/{id}/geometry` for a marked route that branches: `lines` in place of the one line, and their length together. */
fun linesBody(
    id: String,
    lines: List<List<LonLatPoint>>,
    totalM: Double = lines.sumOf { it.zipWithNext(RouteAreas::metresBetween).sum() },
): JSONObject =
    lineBody(id, emptyList(), totalM).apply {
        remove("line")
        put("lines", JSONArray(lines.map { line -> JSONArray(line.map { JSONArray(listOf(it.lon, it.lat)) }) }))
    }

/** The answer of `GET routes/{id}/geometry` for a marked route. */
fun lineBody(
    id: String,
    line: List<LonLatPoint>,
    totalM: Double,
    revision: String = "7",
): JSONObject =
    JSONObject()
        .put("revision", revision)
        .put("id", id)
        .put("route_id", id)
        .put("activity", "walking")
        .put("total_m", totalM)
        .put("line", JSONArray(line.map { JSONArray(listOf(it.lon, it.lat)) }))
        .put("notice", JSONObject(NOTICE))

/** The two licences a walker chooses between, by the addresses the server gives. */
const val BY = "https://creativecommons.org/licenses/by/4.0/"
const val CC0 = "https://creativecommons.org/publicdomain/zero/1.0/"

/** Whose a walker's route is, as the server says it: no source, and `TurLink` where [author] is not named. */
fun walkerNotice(
    author: String? = "Kari Eksempel",
    licence: String = BY,
): JSONObject = JSONObject().put("attribution", author ?: "TurLink").put("licence_url", licence).put("source_url", "")

/** What every answer says of a route that a made-up walker has made, in its [version]. */
private fun walkerSummary(
    id: String,
    version: String,
): JSONObject =
    JSONObject(
        """{"kind":"outing","community_revision":"$version","id":"$id","route_id":"$id","label":"named","name":"Turen $id",
        "activity":"walking","special_types":[],"grade_state":"graded","grade":"easy","shape":"line","sections":1,"finish":"one_way",
        "total_m":12470,"bounds":[10.1,60.1,10.2,60.2],"start":[10.1,60.1],"follow":true}""",
    )

/** A row of a walker's route in a search with `source: all`: it has its line with it, and never says `covers_route`. */
fun walkerBody(
    id: String,
    version: String = "41",
    elsewhere: Boolean = false,
    change: JSONObject.() -> Unit = {},
): JSONObject =
    walkerSummary(id, version)
        .put("walker_path", JSONArray("[[10.1,60.1],[10.16,60.14],[10.2,60.2]]"))
        .put("starts_inside", !elsewhere)
        .put("marker", JSONArray("[10.1,60.1]"))
        .put("part", 0)
        .put("drawing", JSONArray("[[0,240,240,0]]"))
        .apply { if (elsewhere) put("walker_elsewhere", true) }
        .apply(change)

/** `GET routes/{id}` of a walker's route. What a walker has not told is `null` there, and [told] is what differs. */
fun walkerPreviewBody(
    id: String,
    version: String = "41",
    notice: JSONObject = walkerNotice(),
    told: JSONObject.() -> Unit = {},
): JSONObject =
    JSONObject()
        .put("id", id)
        .put("revision", version)
        .put("result", walkerSummary(id, version).put("end", JSONArray("[10.2,60.2]")).put("covers_route", true))
        .put("preview", JSONObject("""{"lines":[[[10.1,60.1],[10.16,60.14],[10.2,60.2]]],"partial":false}"""))
        .put(
            "community",
            JSONObject(
                """{"author":null,"licence":"CC-BY-4.0","description":null,"places":[],"duration_s":null,"ascent_m":null,"month":null,
                "walked_on":null,"months":[],"suitable":[],"access":null,"changes":null,"credit":null}""",
            ).apply(told),
        ).put("notice", notice)

/** `GET routes/{id}/geometry` of a walker's route. */
fun walkerLineBody(
    id: String,
    version: String = "41",
): JSONObject {
    val line = listOf(LonLatPoint(10.1, 60.1), LonLatPoint(10.16, 60.14), LonLatPoint(10.2, 60.2))
    return lineBody(id, line, line.zipWithNext(RouteAreas::metresBetween).sum(), version)
        .put("finish", "one_way")
        .put("notice", walkerNotice())
}
