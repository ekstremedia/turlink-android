package no.turlink.app.radar

import android.content.Context
import android.net.ConnectivityManager

/** The phone's own Data Saver, which is what the web calls the browser's (R54): it counts only where the data costs something. */
object DataSaver {
    /** Whether the phone holds back this app's data now. An app the person has let through is not held back. */
    fun on(context: Context): Boolean {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return saves(manager.isActiveNetworkMetered, manager.restrictBackgroundStatus)
    }

    /** Pure, so that the rule is tested. */
    fun saves(
        metered: Boolean,
        status: Int,
    ): Boolean = metered && status == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
}
