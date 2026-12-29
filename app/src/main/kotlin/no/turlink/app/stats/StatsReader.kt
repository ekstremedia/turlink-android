package no.turlink.app.stats

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.recording.Owner
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.Reply
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** GET stats and GET stats/months/{month}. Neither a token nor a share code goes into a file. */
internal class StatsReader(
    private val login: LoginSource,
    private val files: StatsFiles,
    private val request: suspend (token: String, path: String) -> Reply,
) {
    /** An offline fallback is labelled as such and can be retried even while it shows good data. */
    data class Read<T>(
        val value: T? = null,
        val offline: Boolean = false,
        val unavailable: Boolean = false,
    )

    suspend fun overview(owner: Owner) = read(owner, null, ::parseOverview)

    suspend fun month(
        owner: Owner,
        month: String,
    ): Read<Detail> {
        require(month.length == 7 && validKey(month))
        return read(owner, month) { parseDetail(it, month) }
    }

    private suspend fun <T> read(
        owner: Owner,
        month: String?,
        parse: (JSONObject) -> T,
    ): Read<T> =
        withContext(Dispatchers.IO) {
            val turn = files.turn()
            val token = login.current()?.takeIf { it.owner == owner }?.token ?: return@withContext Read()
            val reply = request(token, if (month == null) "/stats" else "/stats/months/$month")
            if (login.current()?.token != token || turn != files.turn()) return@withContext Read()
            // A refusal is never a reason to display a private copy. The graph handles both kinds of 401.
            if (reply.status in 400..499) return@withContext Read(unavailable = reply.status == 404)
            val fresh = reply.body?.takeIf { reply.status == 200 }
            val parsed = fresh?.let { decode(it, parse) }
            ensureActive()
            if (parsed != null) {
                files.keep(turn, owner, month, fresh, parsed)
                Read(parsed)
            } else {
                val cached = files.get(turn, owner, month)?.let { decode(it, parse) }
                Read(cached, offline = cached != null)
            }
        }

    private fun <T> decode(
        body: JSONObject,
        parse: (JSONObject) -> T,
    ): T? =
        try {
            parse(body)
        } catch (_: JSONException) {
            null
        }
}

/** The app's usual private, bounded client. Created only when the owner first opens Statistics. */
internal fun statsReader(
    login: LoginSource,
    files: StatsFiles,
    heard: suspend (String, Reply) -> Reply,
): StatsReader {
    val api = ApiCaller(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME, Dispatchers.IO)
    return StatsReader(login, files) { token, path -> heard(token, api.call("GET", path, token, maxBytes = MAX_BYTES)) }
}

private const val MAX_BYTES = 4L * 1024 * 1024

/**
 * Private copies under noBackupFilesDir. Only one overview per owner. Discard the affected
 * month when a refresh changes its days, including exclusions, cuts and a change of calorie estimates.
 * A delete or a device wipe retires outstanding writes before sweeping the files (R23, R24).
 */
internal class StatsFiles(
    private val root: () -> File?,
) {
    private var generation = 0L
    private var closed = false

    @Synchronized fun turn() = generation

    private fun folder(owner: Owner) = root()?.let { File(it, owner) }

    @Synchronized fun forget(owner: Owner) {
        generation++
        folder(owner)?.deleteRecursively()
    }

    @Synchronized fun shut() {
        generation++
        closed = true
    }

    @Synchronized fun get(
        turn: Long,
        owner: Owner,
        month: String?,
    ): JSONObject? {
        if (turn != generation || closed) return null
        val file = File(folder(owner) ?: return null, month ?: "overview")
        return try {
            if (file.length() in 1..MAX_BYTES) JSONObject(file.readText()) else null
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    @Synchronized fun keep(
        turn: Long,
        owner: Owner,
        month: String?,
        body: JSONObject,
        parsed: Any,
    ) {
        if (turn != generation || closed) return
        val directory = folder(owner) ?: return
        val pending = File(directory, "pending")
        try {
            directory.mkdirs()
            if (parsed is Overview) {
                val old =
                    get(turn, owner, null)?.let {
                        try {
                            parseOverview(it)
                        } catch (_: JSONException) {
                            null
                        }
                    }
                val before = old?.days?.groupBy { it.date.take(7) }
                val after = parsed.days.groupBy { it.date.take(7) }
                directory.listFiles()?.filter { it.name.length == 7 }?.forEach {
                    if (before == null || before[it.name] != after[it.name]) it.delete()
                }
            }
            pending.writeText(body.toString())
            val target = File(directory, month ?: "overview")
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // A full disk must not take the live answer away.
            pending.delete()
        }
    }
}
