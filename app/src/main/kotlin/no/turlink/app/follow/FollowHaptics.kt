package no.turlink.app.follow

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** The buzzes of following (R27): the patterns are data, so a test can say how many there are. */
object FollowHaptics {
    /** Pause, buzz: one short buzz. */
    val STRAYED = longArrayOf(0, 400)

    /** A short one: all is well again. */
    val RETURNED = longArrayOf(0, 120)

    /** Two buzzes: the goal is told apart from leaving the route, in the pocket. */
    val REACHED = longArrayOf(0, 300, 200, 300)

    /** The buzz for an event, which is only there for whoever asked to be told. */
    fun pattern(event: FollowEvent): LongArray? =
        when (event) {
            FollowEvent.STRAYED -> STRAYED
            FollowEvent.RETURNED -> RETURNED
            FollowEvent.REACHED -> REACHED
            // A failure is a notification and a toast, not a buzz in the pocket: nothing is wrong with the walk.
            FollowEvent.FAILED -> null
        }

    /** How many buzzes a pattern has: the odd entries are the buzzes. */
    fun buzzes(pattern: LongArray): Int = pattern.indices.count { it % 2 == 1 }

    /** Buzzes for [event], if the device can. Never an error: a phone with no vibrator simply says nothing. */
    fun play(
        context: Context,
        event: FollowEvent,
    ) {
        val pattern = pattern(event) ?: return
        val vibrator =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
            }.getOrNull() ?: return
        if (!vibrator.hasVibrator()) return
        runCatching { vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1)) }
    }
}
