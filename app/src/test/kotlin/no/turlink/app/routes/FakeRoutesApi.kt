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
