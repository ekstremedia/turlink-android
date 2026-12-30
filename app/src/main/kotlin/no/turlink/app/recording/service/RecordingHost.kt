package no.turlink.app.recording.service

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import no.turlink.app.recording.Recorder
import no.turlink.app.recording.RecorderState

/**
 * The meeting place of the recording service and the screens: the service makes the [Recorder] (it lives as long as the service,
 * so the recording survives the activity), and the map screen reads its [state] and gives it commands. With no service there is no
 * recorder and the state is the idle one.
 *
 * It also holds whether the map is on the screen ([visible]): the service then leaves the questions of the recording (still
 * recording, a long pause) to the screen's dialogs and posts a notification only when the person is not looking.
 */
object RecordingHost {
    private val current = MutableStateFlow<Recorder?>(null)

    /** The recorder of the running service, or null. */
    val recorder: StateFlow<Recorder?> = current.asStateFlow()

    /** What the recorder shows; the idle state while no service runs. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: Flow<RecorderState> = current.flatMapLatest { it?.state ?: flowOf(RecorderState()) }

    private val refusals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * The service could not write the walk that it was to begin or take up (the storage is full), and has ended. The map says so: no
     * recorder is left whose state could.
     */
    val noRoom: SharedFlow<Unit> = refusals.asSharedFlow()

    internal fun tellNoRoom() {
        refusals.tryEmit(Unit)
    }

    private val onScreen = MutableStateFlow(false)

    /** Whether the map is in front of the person (see [trackLifecycle]). */
    val visible: StateFlow<Boolean> = onScreen.asStateFlow()

    fun setVisible(value: Boolean) {
        onScreen.value = value
    }

    /**
     * Says the map is in front while [lifecycle] is started, and **not any more once the returned function is called**. The lifecycle
     * is the map's own, not the activity's: the map stays composed under Settings, the account and the sign-in, with its lifecycle
     * held at created (R43), so this says false there too. No dialog of the map is shown then, so the service must post the question
     * as a notification.
     */
    fun trackLifecycle(lifecycle: Lifecycle): () -> Unit {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) setVisible(true)
                if (event == Lifecycle.Event.ON_STOP) setVisible(false)
            }
        lifecycle.addObserver(observer)
        setVisible(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        return {
            lifecycle.removeObserver(observer)
            setVisible(false)
        }
    }

    internal fun attach(recorder: Recorder) {
        current.value = recorder
    }

    /** Only the recorder that is current is taken away: a service that ends late must not remove the one that replaced it. */
    internal fun detach(recorder: Recorder) {
        current.compareAndSet(recorder, null)
    }
}
