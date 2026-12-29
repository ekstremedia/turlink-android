package no.turlink.app.routes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import org.json.JSONObject

/** Where a walker's report of a route is sent (`docs/app-api.md`, "Report a route and read observations"). Status 0 is a lost network. */
interface ReportsApi {
    suspend fun send(
        token: String,
        report: JSONObject,
    ): Reply
}

/** No network: tests, and a build that has not been given one. */
object OfflineReportsApi : ReportsApi {
    override suspend fun send(
        token: String,
        report: JSONObject,
    ): Reply = Reply(0)
}

/** [ReportsApi] over HTTP, on the app's one client. Nothing here logs: a report is somebody's own words, and may name a place. */
class HttpReportsApi(
    apiBaseUrl: String,
    appVersion: String,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ReportsApi {
    private val caller = ApiCaller(apiBaseUrl, appVersion, io)

    override suspend fun send(
        token: String,
        report: JSONObject,
    ): Reply = caller.call("POST", "/route-reports", token, body = report, maxBytes = ANSWER_BYTES)

    private companion object {
        /** An id, or why not. */
        const val ANSWER_BYTES = 64L shl 10
    }
}
