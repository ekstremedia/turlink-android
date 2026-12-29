package no.turlink.app.recording.service

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the processor awake while a live sharing stands, or while its Stop has not got through and friends may still see the
 * walk, and only then (D72, which adds this one exception to D26).
 *
 * The server's lease is 60 s and is renewed from the service's beat, a coroutine `delay`: its clock stops while the processor
 * sleeps. A recording's fixes wake it for a moment every few seconds, which does not promise a beat in time, and a paused walk
 * has no fixes at all. Without the lock the sharing would lapse with the screen off; with it friends keep seeing the walk, as
 * the person chose. It costs battery for as long as the walk is shared.
 *
 * The lock always has a time limit, so that a service that stops beating cannot keep the phone awake.
 */
internal class SharingAwake(
    context: Context,
) {
    private val lock =
        context
            .getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            ?.apply { setReferenceCounted(false) }

    /** True while the lock is held. */
    val held: Boolean get() = lock?.isHeld == true

    /** Takes or extends the lock while [needed] ([no.turlink.app.sync.SharingState.awake]), and lets it go otherwise. */
    fun keep(needed: Boolean) {
        if (needed) lock?.acquire(TIMEOUT_MS) else release()
    }

    fun release() {
        if (lock?.isHeld == true) lock.release()
    }

    private companion object {
        const val TAG = "turlink:live-sharing"

        /** Well past a beat and its requests, and short enough to end by itself. */
        const val TIMEOUT_MS = 90_000L
    }
}
