package no.turlink.app.recording.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.turlink.app.recording.Asked
import no.turlink.app.recording.Phase
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecorderStoppedException

/** What [RecordingSession] needs from outside: the upload, the notification shade and the service itself. Faked on the JVM. */
interface SessionPorts {
    /** One bounded round of the upload for a finished walk (the force of [no.turlink.app.sync.Uploader.flush]). */
    suspend fun flushUpload()

    /** Brings the system's rounds in line with the settings and what is waiting. */
    suspend fun scheduleUpload()

    /** Throws the walk being recorded away (the discard of the library: the server's delete is written down with it). */
    suspend fun discardRecording()

    /** "Stop" to "Still recording?": the walk ends where the movement ended ([no.turlink.app.recording.RecordingGraph.stopWhereStill]). */
    suspend fun stopWhereStill()

    /** The walk could not be begun or taken up, since the device takes no writes (storage full): the screen says so. */
    fun couldNotStart()

    fun showPrompt(kind: NotificationKind)

    fun cancelPrompt(kind: NotificationKind)

    /** Takes the service down: its notification goes and it stops. */
    fun endService()

    /** Whether the map is in front of the person (it then shows the questions as dialogs). */
    fun screenInFront(): Boolean
}

/**
 * The foreground service's decisions, without Android (so that they are tested on the JVM): when a walk is taken up, when the service
 * ends, what a notification button does, and which question is a notification. The service ([RecordingService]) only wires it to the
 * platform.
 *
 * Every entry takes the same lock, but for a Continue that takes a waiting Discard back, and **a walk is recovered at most once**
 * ([restoreOnce]): the cold start from the "Resume recording" notification asks twice (the activity's intent and the screen), and a
 * second recovery that finds the live walk must neither end the service nor send the walk.
 */
class RecordingSession(
    private val recorder: Recorder,
    private val ports: SessionPorts,
) {
    private val lock = Mutex()
    private var restored = false

    /** True from the moment a walk is taken up: after that, an idle recorder means the walk is over and the service ends. */
    var began = false
        private set

    private var promptedStill = false
    private var promptedReminder = false

    /**
     * Takes a walk up or starts one. A walk the device holds as running is recovered first, whatever the start: a Record pressed next
     * to a stranded walk keeps that one (R13: at most one running walk). With [restore] and no walk the service ends at once.
     *
     * With no room to write the walk there is none to keep: the service ends, and the screen says why ([SessionPorts.couldNotStart]).
     */
    suspend fun begin(restore: Boolean) =
        lock.withLock {
            orNoRoom {
                if (restoreOnce()) {
                    began = true
                } else if (restore) {
                    end()
                } else {
                    // BUSY means a walk is going already (the screen pressed Record twice): that walk is the one this service keeps.
                    recorder.start()
                    began = recorder.state.value.phase != Phase.IDLE
                }
            }
        }

    /** Runs [work]; a write that fails before there is a walk ends the service, one that fails during a walk is said on the map. */
    private suspend fun orNoRoom(work: suspend () -> Unit) {
        try {
            work()
        } catch (error: CancellationException) {
            throw error
        } catch (_: RecorderStoppedException) {
            // The service is on its way down already.
        } catch (_: Exception) {
            if (recorder.state.value.phase != Phase.IDLE) {
                recorder.couldNotWrite()
                return
            }
            // Nothing was written, so nothing is sent: the walk that could not be taken up stays as it is on the device.
            ports.couldNotStart()
            ports.endService()
        }
    }

    /**
     * A button of a notification. After a process death the service is new and its recorder knows no walk: the walk is recovered
     * before the button acts (R15), and with no walk at all the service ends at once instead of showing "Recording 0:00".
     */
    suspend fun command(action: NotifyAction) {
        // The Stop that throws a short walk away keeps the lock while it waits for the upload, and Continue is there to take it back.
        if (action == NotifyAction.CONTINUE && recorder.state.value.asked == Asked.DISCARD) return recorder.continueAfterPause()
        lock.withLock {
            orNoRoom {
                if (restoreOnce()) {
                    began = true
                    act(action)
                } else {
                    end()
                }
            }
        }
    }

    private suspend fun act(action: NotifyAction) {
        when (action) {
            NotifyAction.PAUSE -> recorder.pause()
            NotifyAction.STOP -> stopFromNotification()
            NotifyAction.CONTINUE -> recorder.continueAfterPause()
            NotifyAction.STILL_STOP -> {
                ports.stopWhereStill()
                ports.scheduleUpload()
            }
            NotifyAction.STILL_CONTINUE -> recorder.stillContinue()
            NotifyAction.FINISH, NotifyAction.RESUME, NotifyAction.OPEN -> Unit
        }
    }

    /**
     * Whether this service holds a walk. The device's running walk is recovered the first time only: the recovery of a walk that is
     * live already says "none" (the recorder finds nothing to recover), and that must not be read as "there is no walk".
     */
    private suspend fun restoreOnce(): Boolean {
        if (!restored) {
            recorder.recover()
            // Only one that could be written: the next start may find room, and the service of this one still there.
            restored = true
        }
        return recorder.state.value.phase != Phase.IDLE
    }

    /** Stop from the notification: a walk with at least two fixes is saved as it stands, a shorter one is thrown away (R13). */
    private suspend fun stopFromNotification() {
        val state = recorder.state.value
        when {
            state.phase == Phase.RESUME -> recorder.stopFromResume()
            (state.walk?.nextN ?: 0) >= 2 -> recorder.stop()
            else -> ports.discardRecording()
        }
        ports.scheduleUpload()
    }

    /** The recorder went idle: when a walk had begun, it is over. */
    suspend fun idled() {
        if (began && recorder.state.value.phase == Phase.IDLE) end()
    }

    /** The walk is over: its prompts go, the upload gets one bounded round, the schedule is set, and the service ends. */
    suspend fun end() {
        ports.cancelPrompt(NotificationKind.STILL)
        ports.cancelPrompt(NotificationKind.REMINDER)
        // A walk that is running is never sent by the end of another (the flush is forced, whatever the upload mode says).
        if (recorder.state.value.phase != Phase.IDLE) return
        ports.flushUpload()
        ports.scheduleUpload()
        // A new walk may have begun while the last one was being sent: the service then stays for it.
        if (recorder.state.value.phase != Phase.IDLE) return
        ports.endService()
    }

    /** The questions of the recording go to the notification shade only when the screen does not show them as dialogs. */
    suspend fun prompts(state: RecorderState) {
        val away = !ports.screenInFront()
        if (state.still && away && !promptedStill) {
            promptedStill = true
            ports.showPrompt(NotificationKind.STILL)
        } else if (!state.still && promptedStill) {
            promptedStill = false
            ports.cancelPrompt(NotificationKind.STILL)
        }
        if (state.reminder && away && !promptedReminder) {
            promptedReminder = true
            ports.showPrompt(NotificationKind.REMINDER)
            // Written down as given only now that it was shown.
            recorder.reminded()
        } else if (!state.reminder && promptedReminder) {
            promptedReminder = false
            ports.cancelPrompt(NotificationKind.REMINDER)
        }
    }
}
