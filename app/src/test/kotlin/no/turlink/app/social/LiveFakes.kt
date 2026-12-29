package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Made-up ids and places for the tests of friends' live walks: nobody's, and nowhere anybody has walked. */
internal fun liveUuid(n: Int) = "00000000-0000-4000-8000-%012d".format(n)

internal fun liveSource(n: Int) = "11111111-1111-4111-8111-%012d".format(n)

/** A walk as `GET live` has it; [age] is how old the position was at [server] (null for no visible position). */
internal fun liveWalk(
    n: Int = 1,
    epoch: Long = 1,
    version: Long = 1,
    age: Long? = 0,
    server: Long = 1_000_000,
    lease: Long = 30_000,
    lon: Double = 8.30,
    lat: Double = 61.63,
    name: String = "Kari Eksempel $n",
    friendship: Long = n.toLong(),
): JSONObject =
    JSONObject()
        .put("friendship_id", friendship)
        .put("uuid", liveUuid(n))
        .put("source", liveSource(n))
        .put("name", name)
        .put("username", "kari$n")
        .put("epoch", epoch)
        .put("projection_version", version)
        .put("position", if (age == null) JSONObject.NULL else JSONObject().put("lon", lon).put("lat", lat).put("t", server - age))
        .put("server_ms", server)
        .put("valid_until_ms", server + lease)

internal fun liveList(vararg walks: JSONObject) = Reply(200, JSONObject().put("walks", JSONArray(walks.toList())))

/** One chunk of a trail; each segment is a list of longitude and latitude. */
internal fun liveChunk(
    vararg segments: List<Pair<Double, Double>>,
    join: Boolean = false,
): JSONObject =
    JSONObject().put("join", join).put(
        "segments",
        JSONArray(segments.map { line -> JSONArray(line.map { JSONArray().put(it.first).put(it.second) }) }),
    )

internal val LINE = listOf(8.28 to 61.61, 8.29 to 61.62, 8.30 to 61.63)

/** `GET live/{uuid}` or `…/changes` for [walk]. */
internal fun liveDetail(
    walk: JSONObject = liveWalk(),
    chunks: List<JSONObject> = listOf(liveChunk(LINE)),
    reset: Boolean = true,
    replaceLast: Boolean = false,
): Reply =
    Reply(
        200,
        JSONObject(walk.toString()).put("chunks", JSONArray(chunks)).put("reset", reset).put("replace_last", replaceLast),
    )

/** A [LiveApi] that answers what the test says and keeps what was asked. */
internal class FakeLiveApi : LiveApi {
    /** Written by the requests' threads while a test reads it. */
    val calls: MutableList<String> = CopyOnWriteArrayList()
    var list: () -> Reply = { liveList(liveWalk()) }
    var detail: (uuid: String) -> Reply = { liveDetail() }
    var news: (held: LiveWalk) -> Reply = { Reply(0) }

    /** While set, a list's answer waits for it. */
    var listGate: CompletableDeferred<Unit>? = null

    /** While set, a trail's answer waits for it. */
    var detailGate: CompletableDeferred<Unit>? = null

    override suspend fun walks(token: String): Reply {
        calls += "list"
        val answer = list()
        listGate?.await()
        return answer
    }

    override suspend fun walk(
        token: String,
        uuid: String,
    ): Reply {
        calls += "walk $uuid"
        detailGate?.await()
        return detail(uuid)
    }

    override suspend fun changes(
        token: String,
        held: LiveWalk,
    ): Reply {
        calls += "changes ${held.grant.uuid} ${held.grant.epoch} ${held.projectionVersion}"
        detailGate?.await()
        return news(held)
    }
}
