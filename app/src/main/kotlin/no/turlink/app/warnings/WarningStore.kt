package no.turlink.app.warnings

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/*
 * The copy of the warnings that the phone keeps through a walk (map-screen R52, "Kept through a walk"): a port of
 * `resources/js/warnings/kept.ts`. One copy, replaced whole, so that its list, shapes and texts never come from two writes.
 *
 * It holds NVE's and MET's public warnings as our server answered them and **nothing else**: no position, route, zone or walk,
 * and no time of the phone's (the site keeps when the list came; here that would say when a person was out, and nothing needs
 * it). Storage that is full, blocked or broken leaves the warnings as they are without it, and never reaches the recording.
 */

/** The shapes of one source as answered, by the hash they were asked by. */
class KeptShapes(
    val hash: String,
    val json: String,
)

/** The whole warnings of one source as answered, with the `fetched` of the list they were asked under. */
class KeptTexts(
    /**
     * The language they are in, each source's own: the app that reads them may be in another by then, and after a change of
     * the app's language some may still be in the old one.
     */
    val language: WarningLanguage,
    val listed: Long?,
    val body: JSONObject,
)

class KeptWarnings(
    /** `GET warnings` as it was answered. */
    val list: JSONObject,
    val shapes: Map<Source, KeptShapes>,
    val texts: Map<Source, KeptTexts>,
    /** The newest `fetched` of [list], which the file is dated by; null where no source says. */
    val dated: Long?,
)

/** Where the copy is. Every call but [shut] works off the caller's thread and never throws for what the storage does. */
interface WarningStore {
    /** The copy, or null where there is none. One that cannot be read is removed. */
    suspend fun read(): KeptWarnings?

    /** Replaces the copy. Where it cannot be written, none is left: an older one must not stand in for this one. */
    suspend fun write(kept: KeptWarnings)

    suspend fun forget()

    /**
     * "Remove everything from this device": the copy goes now, also one that is being written, and this store writes no more.
     * Blocks while a write is on its way, so not on the main thread while there is one.
     */
    fun shut()
}

/** A [WarningStore] that keeps nothing. What a graph has before a real one is given. */
object NoWarningStore : WarningStore {
    override suspend fun read(): KeptWarnings? = null

    override suspend fun write(kept: KeptWarnings) = Unit

    override suspend fun forget() = Unit

    override fun shut() = Unit
}

/** The copy's name in the folder no backup takes. "Remove everything" empties that folder too. */
internal const val KEPT_WARNINGS_FILE = "kept-warnings.json"

/** The device's store. The folder is asked for off the main thread, at the first use. */
internal fun deviceWarningStore(app: Context) = FileWarningStore({ File(app.noBackupFilesDir, KEPT_WARNINGS_FILE) })

/** [WarningStore] in one file, replaced by a rename so that a kill leaves the old copy or the new one, never half of one. */
class FileWarningStore(
    private val at: () -> File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** For a test that has something happen while a write is on its way. */
    private val beforeReplace: () -> Unit = {},
) : WarningStore {
    private val lock = Any()
    private var shut = false

    /** The digest of what the file holds, as far as this store wrote it: the same again is not written again. */
    private var written: ByteArray? = null

    override suspend fun read(): KeptWarnings? =
        withContext(io) {
            synchronized(lock) {
                if (shut) return@synchronized null
                val file = at()
                beside(file).delete()
                if (!file.exists()) return@synchronized null
                val kept =
                    try {
                        if (file.length() > MAX_BYTES) null else decode(JSONObject(file.readText()))
                    } catch (_: IOException) {
                        null
                    } catch (_: JSONException) {
                        null
                    }
                if (kept == null) remove(file)
                kept
            }
        }

    override suspend fun write(kept: KeptWarnings) {
        withContext(io) {
            val bytes = encode(kept).toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            synchronized(lock) {
                if (shut) return@synchronized
                val file = at()
                if (digest.contentEquals(written) && file.isFile) return@synchronized
                val next = beside(file)
                try {
                    FileOutputStream(next).use {
                        it.write(bytes)
                        it.fd.sync()
                    }
                    beforeReplace()
                    Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    // The file's own time says no more than the answers in it do.
                    kept.dated?.let(file::setLastModified)
                    written = digest
                } catch (_: IOException) {
                    remove(file)
                } catch (_: SecurityException) {
                    remove(file)
                }
            }
        }
    }

    override suspend fun forget() {
        withContext(io) {
            synchronized(lock) { if (!shut) remove(at()) }
        }
    }

    override fun shut() {
        synchronized(lock) {
            shut = true
            remove(at())
        }
    }

    private fun beside(file: File) = File(file.path + ".tmp")

    private fun remove(file: File) {
        written = null
        beside(file).delete()
        file.delete()
    }

    private fun encode(kept: KeptWarnings): String {
        val shapes = JSONObject()
        for ((source, one) in kept.shapes) shapes.put(source.wire, JSONObject().put("hash", one.hash).put("json", one.json))
        val texts = JSONObject()
        for ((source, one) in kept.texts) {
            val entry = JSONObject().put("language", one.language.wire).put("listed", one.listed).put("body", one.body)
            texts.put(source.wire, entry)
        }
        return JSONObject()
            .put("v", VERSION)
            .put("list", kept.list)
            .put("shapes", shapes)
            .put("texts", texts)
            .toString()
    }

    /** Null, or a [JSONException], for anything that is not what [encode] writes. */
    private fun decode(json: JSONObject): KeptWarnings? {
        if (json.optInt("v") != VERSION) return null
        val shapes = json.getJSONObject("shapes")
        val texts = json.getJSONObject("texts")
        return KeptWarnings(
            list = json.getJSONObject("list"),
            shapes =
                Source.entries.filter { shapes.has(it.wire) }.associateWith {
                    val one = shapes.getJSONObject(it.wire)
                    KeptShapes(one.getString("hash"), one.getString("json"))
                },
            texts =
                Source.entries.filter { texts.has(it.wire) }.associateWith {
                    val one = texts.getJSONObject(it.wire)
                    // A text whose language cannot be told is never shown as any.
                    val language = WarningLanguage.entries.firstOrNull { of -> of.wire == one.getString("language") } ?: return null
                    KeptTexts(language, if (one.has("listed")) one.getLong("listed") else null, one.getJSONObject("body"))
                },
            dated = null,
        )
    }

    private companion object {
        const val VERSION = 1

        /** Far more than every answer at its cap: a file this large is not ours. */
        const val MAX_BYTES = 64L shl 20
    }
}
