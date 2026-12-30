package no.turlink.app.account

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.service.RecordingService
import no.turlink.app.sync.UploadScheduler
import no.turlink.app.weather.WeatherMemory
import java.io.File
import java.nio.file.Files

/**
 * What the app keeps on the device besides the login, and the two ways to remove it. Both block:
 * call them off the main thread.
 */
interface LocalData {
    /**
     * Removes what the device holds for the account [userId] that was just deleted (map-screen R24: "delete means everywhere,
     * originals included"): its walks with their originals and queues, its discards and its small answers. Another account's walks
     * and the guest's stay, locked to their owners (R23); the hidden zones are the device's and stay. False when the storage is so
     * full that nothing could be deleted: it is done when there is room ([no.turlink.app.recording.Owed]).
     */
    fun eraseAccountData(userId: Long): Boolean

    /** A changed weight makes earlier active calorie estimates obsolete. */
    suspend fun forgetStatistics(userId: Long) = Unit

    /**
     * "Remove everything from this device" (map-screen R23): the database, every preference, every
     * cache, the key that sealed the login, and the files the app wrote, for every account and for
     * none. The language the person chose is left: the system keeps it, not the app.
     */
    fun eraseEverything()
}

/** Any name will do: only the folder `getDatabasePath` puts it in is wanted. */
private const val DATABASE_FOLDER_PROBE = "turlink.db"

/** [LocalData] on the device's own storage. */
class AndroidLocalData(
    context: Context,
    /** The database's own erase (says whether it kept discards). A parameter so that a test can make it fail the way a bad read does. */
    private val eraseDatabase: (Context) -> Boolean = TurLinkDatabase::erase,
) : LocalData {
    private val app = context.applicationContext

    override suspend fun forgetStatistics(userId: Long) {
        RecordingGraph.get(app).forgetStatistics(Owners.account(userId))
    }

    override fun eraseAccountData(userId: Long): Boolean {
        // The recording in progress is stopped and thrown away before the data goes (a fix written after would make the walk again),
        // exactly as the upload's own `account_deleted` path does; and the rounds asked for are asked again only if another account
        // still has something to send (the work is not per account).
        val graph = RecordingGraph.get(app)
        val owner = Owners.account(userId)
        // A delayed deletion response for a previous account must leave the current account's route alone.
        val active = runBlocking { graph.login.current()?.owner }
        if (active == null || active == owner) stopFollowing()
        val gone = runBlocking { graph.removeOwner(owner) }
        UploadScheduler.cancelAll(app)
        runBlocking { graph.scheduleUpload(app) }
        return gone
    }

    /**
     * A route being followed is followed from a copy the erase takes away: the service stops and the bar goes first, so that a
     * restart of it does not find a route flagged in a database that is gone (D35).
     */
    private fun stopFollowing() {
        FollowHost.clear()
        runCatching { app.stopService(Intent(app, FollowService::class.java)) }
    }

    override fun eraseEverything() {
        // The weather asks and writes nothing while the erase is under way (R46): it would read zones that are going, or write
        // back a cell that has just gone.
        val weather = WeatherMemory.of(app)
        weather.erasing()
        var swept = false
        try {
            // No graph is made until it is over: the upload's worker, or a service that starts meanwhile, waits and gets the new one.
            RecordingGraph.whileErasing { erase() }
            swept = true
        } catch (error: Exception) {
            // An erase that did not finish (the database could not be read) has stopped the upload's rounds: the discards it holds
            // are still owed to the server, so the rounds are asked for again before the failure is told (and may be retried).
            runCatching { runBlocking { RecordingGraph.get(app).scheduleUpload(app) } }
            throw error
        } finally {
            // After the sweep, so that the bare record that something had been asked is not swept with the rest.
            weather.erased(swept)
        }
    }

    private fun erase() {
        // The trips the person discarded and the server has not yet heard of stay, as bare uuids (map-screen R13, R23; D16): the
        // database is made again with only those, and its files are the one thing the folder sweep below leaves.
        // The upload stops asking for rounds, and the recording's wiring is dropped: it holds the database that is closed now.
        UploadScheduler.cancelAll(app)
        stopFollowing()
        // The walk being recorded is stopped and thrown away first, whoever's it is, and the service that records it is stopped: a fix
        // written after the database is gone would make the walk again, and the feed would go on reading the position.
        RecordingGraph.current()?.let { graph -> runBlocking { graph.dropRecording() } }
        app.stopService(Intent(app, RecordingService::class.java))
        RecordingGraph.install(null)
        // Again: the recording that was just dropped ends its service, which may have asked for a round on its way. From here on
        // the graph it holds asks for none.
        UploadScheduler.cancelAll(app)
        val keptDiscards = eraseDatabase(app)
        val databases = app.getDatabasePath(DATABASE_FOLDER_PROBE).parentFile
        val preferences = File(app.dataDir, "shared_prefs")
        // Through the framework, so that the copy a running process holds in memory goes too and does
        // not write itself back to the file on its next edit.
        preferences
            .list()
            .orEmpty()
            .map(FileEraser::preferenceName)
            .distinct()
            .forEach { app.deleteSharedPreferences(it) }
        KeystoreSessionStore.deleteKey()
        val internal =
            listOfNotNull(
                // What is left of the preferences (a backup copy the framework keeps beside a file), and
                // of the databases (the journals, and any file another version of the app made).
                preferences,
                databases,
                app.cacheDir,
                app.codeCacheDir,
                app.noBackupFilesDir,
                app.filesDir,
                // Chromium's profile of the embedded web view (the 3D flyover).
                File(app.dataDir, "app_webview"),
            )
        // Every volume the app may write to, not only the first one.
        val external = app.externalCacheDirs.orEmpty().filterNotNull() + app.getExternalFilesDirs(null).orEmpty().filterNotNull()
        (internal + external).forEach {
            FileEraser.clear(it, keep = { file ->
                isLanguageRecord(file) ||
                    (keptDiscards && isDatabaseFile(file, databases))
            })
        }
    }

    /** The files of the database (with its journal and write-ahead log) that [TurLinkDatabase.erase] made again for the discards. */
    private fun isDatabaseFile(
        file: File,
        databases: File?,
    ): Boolean = file.parentFile == databases && file.name.startsWith(DATABASE_FOLDER_PROBE)

    /**
     * AppCompat's record of the app's language on Android 12 and older (the newer system keeps it
     * itself). The language is a choice of the person's, not data about them.
     */
    private fun isLanguageRecord(file: File): Boolean = file.name.startsWith("androidx.appcompat.app.AppCompatDelegate")
}

/** Deleting what is in a folder, the way [AndroidLocalData] needs it, with nothing of Android in it. */
object FileEraser {
    /**
     * The name `deleteSharedPreferences` wants for a file of the `shared_prefs` folder: without the
     * `.xml`, and without the `.bak` of the backup copy the framework keeps beside a file while it
     * writes (`name.xml.bak`), which would otherwise be asked for as a preferences file of that name.
     */
    fun preferenceName(fileName: String): String = fileName.removeSuffix(".bak").removeSuffix(".xml")

    /**
     * Deletes everything inside [directory] except the files [keep] names (and the folders that hold
     * them), but not the folder itself. A link is removed, never followed: what it points at is not
     * the app's to delete. A folder that is missing, or null, or not a folder, is nothing to do.
     */
    fun clear(
        directory: File?,
        keep: (File) -> Boolean = { false },
    ) {
        if (directory == null || !directory.isDirectory) return
        directory.listFiles().orEmpty().forEach { child ->
            when {
                Files.isSymbolicLink(child.toPath()) -> child.delete()
                child.isDirectory -> {
                    clear(child, keep)
                    // Only an empty folder goes: one with a kept file in it stays.
                    child.delete()
                }
                !keep(child) -> child.delete()
            }
        }
    }
}
