package no.turlink.app.ui.map

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutesApi
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.sync.Reply
import no.turlink.app.warnings.areaJson
import no.turlink.app.warnings.array
import no.turlink.app.warnings.dayJson
import org.json.JSONArray
import org.json.JSONObject

/**
 * The preview of a made-up route among the panes, with a made-up server for the warnings (R52). The routes run through the
 * western square of [WarningPanesHarness] (`west`), the eastern (`east`), well away from both (`none`), or are in two parts,
 * one in each (`parts`).
 */
abstract class RouteWarningsHarness : WarningPanesHarness() {
    private val lines =
        mapOf(
            "west" to listOf(line(10.2 to 60.2, 10.4 to 60.4)),
            "east" to listOf(line(12.2 to 60.2, 12.4 to 60.4)),
            "none" to listOf(line(8.0 to 61.6, 8.1 to 61.62)),
            "parts" to listOf(line(10.2 to 60.2, 10.4 to 60.4), line(12.2 to 60.2, 12.4 to 60.4)),
        )

    /** The whole line is not answered before this is. */
    protected var wholeGate = CompletableDeferred(Unit)

    /** What the server answers for a whole line. */
    protected var wholeStatus = 200

    /** What is a route's preview besides its line. */
    protected var summary: JSONObject.() -> Unit = {}

    private val catalogue =
        FakeRoutesApi().apply {
            previewReply = { id -> Reply(200, preview(id)) }
            wholeReply = { id ->
                val whole = JSONObject().put("id", id).put("revision", "7").put("lines", JSONArray(lines.getValue(id)))
                if (id == "parts") whole.put("section_lines", JSONArray(listOf(1, 1)))
                Reply(wholeStatus, whole.takeIf { wholeStatus == 200 })
            }
        }

    override fun routesApi(): RoutesApi =
        object : RoutesApi by catalogue {
            override suspend fun whole(
                id: String,
                revision: String,
            ): Reply {
                wholeGate.await()
                return catalogue.whole(id, revision)
            }
        }

    private fun line(vararg points: Pair<Double, Double>) = JSONArray(points.map { array(it.first, it.second) })

    private fun preview(id: String): JSONObject {
        val parts =
            JSONArray(
                lines.getValue(id).mapIndexed { at, line ->
                    JSONObject("""{"section":$at,"shape":"line","length_m":900,"follow":true}""").put("lines", JSONArray().put(line))
                },
            )
        val result =
            routeBody(id) {
                put("name", "Rute $id")
                if (id == "parts") put("shape", "sections").put("sections", 2)
                summary()
            }
        val body = previewBody(result, sections = parts.toString().takeIf { id == "parts" })
        body.getJSONObject("preview").put("lines", JSONArray(lines.getValue(id)))
        return body
    }

    /** The warnings answer for all three days, so that it can be told that a route has none. */
    protected fun threeDays() {
        made.change = { list ->
            list.getJSONArray("avalanche").put(dayJson("2026-12-26", "2026-12-25", "3003" to 0, "3028" to 0))
        }
    }

    /** One with no shape of its own among the flood warnings. */
    protected fun shapeless() {
        made.flood = made.flood + areaJson(NO_SHAPE, level = 3, area = "Hele landet")
    }

    /** The finder is opened and the route [id] looked at. */
    protected fun preview(
        id: String,
        wait: Boolean = true,
    ) {
        change {
            model.setFinder(true)
            model.routes.finder.select(RoutePick.Unlisted(id, "Rute $id", itself = true))
        }
        if (wait) {
            settle()
            idle(1000)
        }
    }

    private companion object {
        const val NO_SHAPE = 999
    }
}
