package no.turlink.app.recording.service

import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.Phase
import no.turlink.app.recording.SensorKey

/** What a change of the settings asks of a walk being recorded: [restartFeed] for a new interval, [sensors] for a new set. */
data class LiveChange(
    val restartFeed: Boolean = false,
    val sensors: Set<SensorKey>? = null,
)

/**
 * Settings that change **while a walk is being recorded** take effect at once (R25: the person who chooses 2 seconds in the middle
 * of a walk gets 2 seconds, not the next walk's). While paused or idle nothing runs: the next start reads the settings itself.
 */
object LiveSettings {
    fun react(
        old: DeviceSettings,
        new: DeviceSettings,
        phase: Phase,
    ): LiveChange =
        if (phase != Phase.RECORDING) {
            LiveChange()
        } else {
            LiveChange(
                restartFeed = old.interval != new.interval,
                sensors = new.sensors.takeIf { old.sensors != new.sensors },
            )
        }
}

/** The provider's request for an interval of [intervalSeconds]: the fastest it may deliver is half of it. */
data class LocationCadence(
    val intervalMs: Long,
    val minIntervalMs: Long,
) {
    companion object {
        private const val MILLIS = 1000L

        fun of(intervalSeconds: Int): LocationCadence {
            val millis = intervalSeconds * MILLIS
            return LocationCadence(millis, millis / 2)
        }
    }
}
