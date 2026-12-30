package no.turlink.app.favourites

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.routes.NOTICE
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.walkerBody
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A server of favourite routes in memory, made up: it keeps each token's ids, the newest first, and answers as `docs/app-api.md`
 * ("Favourite routes") says. A test can cut the network before a request arrives, lose the answer after it was carried out, hold the
 * next answer back, or have a status of its own answered.
 */
class FakeFavouritesApi : FavouritesApi {
    // Both are written by the requests' threads while a test reads them.
    val saved = ConcurrentHashMap<String, MutableList<String>>()

    /** What arrived, as `VERB token id`. */
    val calls: MutableList<String> = CopyOnWriteArrayList()

    /** No request arrives. */
    var offline = false

    /** No list arrives, while the other requests do. */
    var unreadable = false

    /** A request is carried out and its answer is lost: the next one, then this is false again. */
    var lose = false

    /** The next answer waits for this. */
    var hold: CompletableDeferred<Unit>? = null

    /** When set, the answer to every request that arrives, and nothing is changed. */
    var refusal: Reply? = null

    /** The ids the catalogue shows nothing of. */
    val goneIds = mutableSetOf<String>()

    /** The ids that are walkers' routes. */
    val walkers = mutableSetOf<String>()

    /** The one notice a list has for all of its rows. */
    var notice = NOTICE

    fun of(token: String): MutableList<String> = saved.getOrPut(token) { CopyOnWriteArrayList() }

    override suspend fun list(token: String): Reply {
        if (unreadable) return Reply(0)
        return answer("GET $token") {
            val rows = of(token).map { row(it) }
            val body = JSONObject().put("favourites", JSONArray(rows))
            if (rows.isNotEmpty()) body.put("notice", JSONObject(notice))
            Reply(200, body)
        }
    }

    override suspend fun save(
        token: String,
        id: String,
    ) = answer("PUT $token $id") {
        val new = id !in of(token)
        if (new) of(token).add(0, id)
        Reply(if (new) 201 else 200, JSONObject().put("favourite", row(id)).put("notice", JSONObject(notice)))
    }

    override suspend fun remove(
        token: String,
        id: String,
    ) = answer("DELETE $token $id") {
        of(token).remove(id)
        Reply(204)
    }

    override suspend fun move(
        token: String,
        ids: List<String>,
    ) = answer("POST $token ${ids.joinToString(",")}") {
        val gone = ids.filter { it in goneIds }
        of(token).addAll(0, ids.filter { it !in goneIds && it !in of(token) })
        Reply(200, JSONObject().put("gone", JSONArray(gone)))
    }

    private suspend fun answer(
        call: String,
        carryOut: () -> Reply,
    ): Reply {
        if (offline) return Reply(0)
        calls += call
        val wait = hold.also { hold = null }
        val lost = lose.also { lose = false }
        // Carried out when it arrives; what a test holds back is the answer.
        val reply = refusal ?: carryOut()
        wait?.await()
        return if (lost) Reply(0) else reply
    }

    private fun row(id: String): JSONObject {
        val row = JSONObject().put("id", id).put("saved_at", "2026-12-24T10:15:00.123Z")
        // One from a walker has neither name nor number once it is gone.
        if (id in goneIds) return row.put("gone", true).apply { if (id !in walkers) put("number", "12") }
        return row.put("result", if (id in walkers) walkers(id) else routeBody(id))
    }

    /** A search's row without what only a search says. */
    private fun walkers(id: String) = walkerBody(id) { listOf("starts_inside", "marker", "part", "walker_path").forEach(::remove) }
}
