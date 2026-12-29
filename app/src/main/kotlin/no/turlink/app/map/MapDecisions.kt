package no.turlink.app.map

import androidx.annotation.StringRes
import no.turlink.app.R
import no.turlink.app.recording.Fix
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.ThemeChoice
import no.turlink.app.recording.service.Position

/** Whether the app draws dark (R25): the person's choice wins over the phone's, on every screen and in the system bars. */
object Appearance {
    fun dark(
        choice: ThemeChoice,
        systemDark: Boolean,
    ): Boolean =
        when (choice) {
            ThemeChoice.SYSTEM -> systemDark
            ThemeChoice.LIGHT -> false
            ThemeChoice.DARK -> true
        }
}

/** Who reads the person's position for the dot, and what the dot is while a walk is recorded. */
object OwnPosition {
    /**
     * The screen's own reader (2 seconds, high accuracy) runs only when there is no recording to read from: while a walk is recorded
     * the service's fixes give the dot, so the phone has one position client and not two.
     */
    fun sourceWanted(
        phase: Phase,
        granted: Boolean,
    ): Boolean = granted && phase != Phase.RECORDING

    /** The dot from a fix the recorder kept. Never stored or sent: the screen shows it to the person who is there. */
    fun fromFix(fix: Fix): Position = Position(LatLon(fix.lat, fix.lon), fix.hAcc, fix.bearing)
}

/** A line the recorder's state asks the screen to show: its text and its test id. */
data class ErrorNote(
    @StringRes val text: Int,
    val tag: String,
)

/** Which question or note the screen shows in which state (R13, R14, R34). */
object Questions {
    /** The 30-minute pause reminder is a dialog of its own; with the finish dialog open it waits, so Back closes the one in front. */
    fun reminderOpen(
        phase: Phase,
        reminder: Boolean,
        finishOpen: Boolean,
    ): Boolean = phase == Phase.PAUSED && reminder && !finishOpen

    /** Logging out ends the recording (R34: the leave question comes first while a walk exists; the trip is kept either way). */
    fun logoutAsksFirst(phase: Phase): Boolean = phase != Phase.IDLE

    /**
     * What a recorder error says. `UNAVAILABLE` is a gap that may close: the walk goes on and the note says the position is not there
     * (R13). `DENIED` is the permission, which has its own pane's id.
     */
    fun errorNote(error: RecorderError?): ErrorNote? =
        when (error) {
            RecorderError.UNAVAILABLE -> ErrorNote(R.string.map_note_no_position, "map-note-no-position")
            RecorderError.DENIED -> ErrorNote(R.string.map_note_no_permission, "map-permission-note")
            RecorderError.STORAGE -> ErrorNote(R.string.map_error_storage, "map-note-storage")
            null -> null
        }
}

/**
 * Whether to take up a walk the device holds as running (R15). The cold start from the "Resume recording" notification asks twice
 * (the activity's intent and the screen's own first look), and a service that is still starting has no recorder yet: a second start
 * inside [WINDOW_MS] is not made. With no location permission the service cannot start at all, so the screen asks for it first.
 */
class RestoreGate(
    private val now: () -> Long,
) {
    enum class Step { START, NEEDS_PERMISSION, SKIP }

    private var startedAt: Long? = null

    // Synchronised: the two looks run on the IO threads and may arrive at the same moment, and both would find the gate open.
    @Synchronized
    fun decide(
        permission: Boolean,
        recorderLive: Boolean,
        walkRunning: Boolean,
    ): Step {
        if (recorderLive || !walkRunning) return Step.SKIP
        if (!permission) return Step.NEEDS_PERMISSION
        val last = startedAt
        if (last != null && now() - last <= WINDOW_MS) return Step.SKIP
        startedAt = now()
        return Step.START
    }

    /** The system refused the start: it did not happen, so the next look may try again at once. */
    @Synchronized
    fun failed() {
        startedAt = null
    }

    companion object {
        const val WINDOW_MS = 10_000L
    }
}

/** The hidden zones are on the map only while one is being placed (R20: "only while the settings or the placing is open"). */
object ZoneDrawing {
    fun shown(placing: Boolean): Boolean = placing
}
