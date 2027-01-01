package no.turlink.app.routes

import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** What a call to the catalogue came to. */
sealed interface RouteOutcome<out T> {
    data class Ok<T>(
        val value: T,
    ) : RouteOutcome<T>

    data class Failed(
        val why: RouteProblem,
        /** With [RouteProblem.THROTTLED]: how long the server asked to wait. */
        val waitS: Long = 0,
        /** With [RouteProblem.NOT_FOLLOWABLE]: `catalogue.follow.{word}`. */
        val reason: String? = null,
    ) : RouteOutcome<Nothing>
}

/**
 * The only way the app asks the route catalogue. Every request passes [RouteGate] before it is sent and again after the answer, with the
 * device as it is at that moment: **nothing is asked, and no answer is used, while a walk is recorded**. A port of
 * `resources/js/routes/client.ts`; a call that is not wanted any more is a cancelled coroutine here.
 *
 * Only support for the optional paths field is remembered. No query or position is logged.
 */
class RouteClient(
    private val api: () -> RoutesApi,
    private val siteRoot: String,
    /** Where an answer is read: a line has up to 20,000 points, which is no work for the screen's thread. */
    private val reading: CoroutineContext = EmptyCoroutineContext,
    /** Whether a walk is recorded, paused or waiting to be taken up again; null when that cannot be told. */
    private val recording: suspend () -> Boolean?,
) {
    // Older catalogues reject unknown fields. A successful retry without paths fixes the format
    // for this client, including subsequent cursors. The gate applies to both attempts.
    private var includePaths = true

    /** A search of [view], or with [cursor] what comes after. [admitted] is called once the gate has let it through, as the request goes. */
    suspend fun search(
        view: Box,
        text: String?,
        activities: List<RouteActivity>,
        limit: Int,
        cursor: String? = null,
        admitted: () -> Unit = {},
    ): RouteOutcome<RoutePage> {
        val box =
            when (val gated = RouteGate.admit(view)) {
                is RouteGate.Gated.Refused -> return RouteOutcome.Failed(RouteGate.withheld(recording()) ?: gated.why)
                is RouteGate.Gated.Sent -> gated.box
            }
        val query = RouteQuery(box, text?.takeIf(String::isNotBlank), activities, limit, cursor, includePaths)
        var oldServer = false
        val result =
            ask({ RoutesJson.page(it.body) }) {
                admitted()
                search(query).also { oldServer = it.status == INVALID && cursor == null && query.paths }
            }
        if (!oldServer || (result as? RouteOutcome.Failed)?.why != RouteProblem.REJECTED) return result
        val legacy = ask({ RoutesJson.page(it.body) }) { search(query.copy(paths = false)) }
        if (legacy is RouteOutcome.Ok) includePaths = false
        return legacy
    }

    /** One route or outing to look at: in the search's [revision] with the row's [part], or without either what the id is now. */
    suspend fun preview(
        id: String,
        revision: String? = null,
        part: Int? = null,
    ): RouteOutcome<RoutePreview> =
        ask({ reply -> RoutesJson.preview(reply.body)?.takeIf { it.summary.id == id && (revision == null || it.revision == revision) } }) {
            preview(id, revision, part)
        }

    /** The line at full detail, in the [revision] of its preview. */
    suspend fun whole(
        id: String,
        revision: String,
    ): RouteOutcome<RouteWhole> = ask({ RoutesJson.whole(it.body, id, revision) }) { whole(id, revision) }

    /** The line to follow of what is looked at ([RouteLines.lookedAt]), in its revision; with [section] of that part of the route. */
    suspend fun line(
        looked: RoutePreview,
        section: Int?,
    ): RouteOutcome<RouteLine> =
        ask({ RoutesJson.line(it.body, looked.summary.id, looked.revision)?.takeIf { line -> RouteLines.isOf(line, looked) } }) {
            geometry(looked.summary.id, looked.revision, section)
        }

    /** What walkers have written about [route], in its revision. */
    suspend fun messages(route: RoutePreview): RouteOutcome<List<RouteMessage>> =
        ask({ RoutesJson.messages(it.body) }) { reports(route.summary.id, route.revision) }

    /** Where the paths' tiles are. [RouteProblem.NOT_FOUND] when there is nothing to draw. */
    suspend fun tiles(): RouteOutcome<RouteTiles> = ask({ RoutesJson.tiles(it.body, siteRoot) }) { map() }

    private suspend fun <T : Any> ask(
        read: (Reply) -> T?,
        send: suspend RoutesApi.() -> Reply,
    ): RouteOutcome<T> {
        RouteGate.withheld(recording())?.let { return RouteOutcome.Failed(it) }
        val reply = withTimeoutOrNull(DEADLINE_MS) { api().send() } ?: Reply(0)
        // A walk that began meanwhile: the answer is not used.
        RouteGate.withheld(recording())?.let { return RouteOutcome.Failed(it) }
        if (reply.status != OK) return refusal(reply)
        return withContext(reading) { read(reply) }?.let { RouteOutcome.Ok(it) } ?: RouteOutcome.Failed(RouteProblem.BAD_ANSWER)
    }

    private fun refusal(reply: Reply): RouteOutcome.Failed =
        when (reply.status) {
            0 -> RouteOutcome.Failed(RouteProblem.NO_NETWORK)
            NOT_FOUND -> RouteOutcome.Failed(RouteProblem.NOT_FOUND)
            CONFLICT ->
                when {
                    reply.message == "api.error.search_stale" -> RouteOutcome.Failed(RouteProblem.STALE)
                    reply.message == "api.error.search_too_broad" -> RouteOutcome.Failed(RouteProblem.TOO_BROAD)
                    RoutesJson.isFollowReason(reply.message) -> RouteOutcome.Failed(RouteProblem.NOT_FOLLOWABLE, reason = reply.message)
                    else -> RouteOutcome.Failed(RouteProblem.BAD_ANSWER)
                }
            TOO_LARGE, INVALID -> RouteOutcome.Failed(RouteProblem.REJECTED)
            THROTTLED -> RouteOutcome.Failed(RouteProblem.THROTTLED, reply.retryAfterS?.takeIf { it > 0 } ?: WAIT_S)
            else -> RouteOutcome.Failed(RouteProblem.UNAVAILABLE)
        }

    companion object {
        /** How long an answer is waited for. The server stops a query after 2 seconds; a line is up to 1 MiB. */
        const val DEADLINE_MS = 15_000L

        /** The wait after a `429` that does not say one. */
        private const val WAIT_S = 60L

        private const val OK = 200
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private const val TOO_LARGE = 413
        private const val INVALID = 422
        private const val THROTTLED = 429
    }
}
