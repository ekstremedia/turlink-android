package no.turlink.app.routes

import kotlinx.coroutines.CompletableDeferred
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import java.time.LocalDate

/** An app that somebody is signed in to, and a server that takes every report unless told otherwise. */
class FakeReports(
    val mari: Owner = Owners.account(1),
) : ReportingDeps,
    ReportsApi {
    var login: Login? = Login("tok", mari)
    var walking: Boolean? = false
    var zones: List<Zone>? = emptyList()

    /** What happens while the zones are read. */
    var duringZones: () -> Unit = {}
    var reply = Reply(201, JSONObject().put("id", "x"))

    /** What a report waits for before it is answered. */
    var gate: CompletableDeferred<Unit>? = null

    /** The token and the words of each report that left the phone. */
    val sent = mutableListOf<Pair<String, JSONObject>>()
    val refusals = mutableListOf<Pair<Owner, Boolean>>()

    override val api get() = this

    val uploads = mutableListOf<ByteArray>()
    var afterUpload: () -> Unit = {}
    var uploadReply: Reply? = null

    override suspend fun upload(
        token: String,
        jpeg: ByteArray,
    ): Reply {
        uploads += jpeg
        afterUpload()
        return uploadReply ?: Reply(201, JSONObject().put("id", "12000000-0000-4000-8000-" + uploads.size.toString().padStart(12, '0')))
    }

    override suspend fun send(
        token: String,
        report: JSONObject,
    ): Reply {
        sent += token to report
        gate?.await()
        return reply
    }

    override suspend fun login() = login

    override suspend fun recording() = walking

    override suspend fun zones() = zones.also { duringZones() }

    override fun refused(
        owner: Owner,
        accountDeleted: Boolean,
    ) {
        refusals += owner to accountDeleted
    }

    override fun language() = "nn"

    override fun today(): LocalDate = LocalDate.of(2026, 7, 14)
}
