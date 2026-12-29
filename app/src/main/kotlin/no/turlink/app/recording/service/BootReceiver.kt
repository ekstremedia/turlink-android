package no.turlink.app.recording.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import no.turlink.app.data.db.storageNet

/**
 * After a restart of the phone: posts the one "Resume recording" notification if a walk was running (R15), and nothing else. It never
 * starts the service: a service of type `location` may not be started from the boot broadcast, and the recording does not begin again
 * without the person's tap. A walk that was paused, or none, leaves no notification.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO + storageNet()).launch {
            try {
                RecordingResume.postIfWalkRunning(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
