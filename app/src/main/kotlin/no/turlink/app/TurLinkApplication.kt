package no.turlink.app

import android.app.Application
import android.database.SQLException
import androidx.work.Configuration
import androidx.work.WorkManager

/**
 * Process entry point for the TurLink Android application.
 *
 * Intentionally performs zero network calls, zero third-party SDK initialisation, and leaves
 * MapLibre Native to initialise lazily when a map screen enters composition so cold start stays fast.
 */
class TurLinkApplication :
    Application(),
    Configuration.Provider {
    /**
     * WorkManager looks after a database of its own as it starts. When that cannot be opened or written (the storage is full) it ends
     * the app, unless somebody else takes the failure. Nothing is lost by going on: what waits to be sent is in the app's own
     * database, and the rounds are asked for again. Any other failure is a fault, and is still seen.
     */
    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setInitializationExceptionHandler { if (it.cause !is SQLException) throw it }
                .build()

    /**
     * WorkManager starts with the process, so that rounds the system dropped (a force stop) come back when the app is opened. Its own
     * initializer did this without [workManagerConfiguration], and the manifest takes that one out.
     */
    override fun onCreate() {
        super.onCreate()
        WorkManager.getInstance(this)
    }
}
