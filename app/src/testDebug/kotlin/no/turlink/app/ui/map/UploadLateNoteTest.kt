package no.turlink.app.ui.map

import android.os.Looper
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import kotlinx.coroutines.runBlocking
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.recording.Fix
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.RecorderState
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadNetwork
import no.turlink.app.recording.Walk
import no.turlink.app.sync.Connection
import no.turlink.app.sync.LateUpload
import no.turlink.app.sync.Login
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * What the map says about sending a finished trip (R46): the real model, upload and panes. Time is the main looper's and the
 * graph's clock, moved together: nothing waits for real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class UploadLateNoteTest : MapPaneHarness() {
    private val note = "map-note-upload-late"
    private val wifi = Connection(online = true, metered = false)
    private val mobile = Connection(online = true, metered = true)

    private fun finished(uuid: String = "w1") =
        runBlocking {
            stores.walks.putWalk(
                Walk(uuid = uuid, owner = "a1", startedAtMs = TestClock.START, endedAtMs = TestClock.START + 1_000, running = false),
            )
            stores.queue.append(uuid, QueueEntry(0, Fix(t = TestClock.START, lat = 61.6, lon = 8.3)))
        }

    /** Signed in, on [network], with the map in front and the finished trip just saved; the server gives no answer until [send]. */
    private fun saved(network: Connection = wifi) {
        nothingGoesUp()
        login = Login("tok-a1", "a1")
        connection.value = network
        finished()
        screen()
        change { model.setOwner("a1") }
    }

    private fun pass(minutes: Long) {
        clock.advance(Duration.ofMinutes(minutes).toMillis())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(minutes))
        compose.waitForIdle()
    }

    private fun send() {
        server.clearFailures()
        runBlocking { RecordingGraph.current()!!.uploader.flush() }
        compose.waitForIdle()
    }

    @Test
    fun `a saved trip that goes up at once is never said to be waiting`() {
        saved()
        // Its last point is still on the phone: this is where the old count was made, and never made again.
        gone(note)
        send()
        gone(note)
        pass(minutes = 11)
        gone(note)
    }

    @Test
    fun `a trip still not sent after ten minutes is said so without reopening, and no longer once it is sent`() {
        saved()
        pass(minutes = 9)
        gone(note)
        pass(minutes = 1)
        here(note)

        send()
        pass(minutes = 1)
        gone(note)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a note as wide as the map stands one inset from its edge, as every pane`() {
        RuntimeEnvironment.setFontScale(2f)
        saved()
        pass(minutes = 10)
        val left = compose.onNodeWithTag(note, useUnmergedTree = true).getUnclippedBoundsInRoot().left
        assertEquals(12f, left.value, 0.5f)
    }

    @Test
    fun `waiting for Wi-Fi is not nagged about, and the ten minutes count from the Wi-Fi`() {
        model.update { it.copy(network = UploadNetwork.WIFI) }
        saved(mobile)
        pass(minutes = 60)
        gone(note)

        change { connection.value = wifi }
        pass(minutes = 9)
        gone(note)
        pass(minutes = 1)
        here(note)

        change { connection.value = mobile }
        pass(minutes = 1)
        gone(note)
    }

    @Test
    fun `with uploading off nothing is said`() {
        saved()
        change { model.update { it.copy(upload = UploadMode.NEVER) } }
        pass(minutes = 60)
        gone(note)
    }

    @Test
    fun `it keeps to itself while a walk is recorded or another note shows`() {
        saved()
        pass(minutes = 10)
        here(note)

        change { state = recording() }
        pass(minutes = 1)
        gone(note)
        change { state = RecorderState() }
        here(note)

        change { model.say(R.string.map_error_upload_failed, tag = "map-note-upload-failed") }
        here("map-note-upload-failed")
        pass(minutes = 1)
        gone(note)
        change {
            model.noteSeen(
                model.ui.value.note!!
                    .key,
            )
        }
        pass(minutes = 1)
        here(note)
    }

    @Test
    fun `leaving the account takes the note away, and the next sign-in waits anew`() {
        saved()
        pass(minutes = 10)
        here(note)

        change {
            login = null
            model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        }
        pass(minutes = 30)
        gone(note)

        change {
            login = Login("tok-a1", "a1")
            model.setOwner("a1")
        }
        pass(minutes = 9)
        gone(note)
        pass(minutes = 1)
        here(note)
    }

    @Test
    fun `back from the background the time the phone slept through counts`() {
        saved()
        // The phone sleeps: the clock goes on, and the model's own timer does not.
        clock.advance(LateUpload.LATE_MS)
        compose.waitForIdle()
        gone(note)

        change { model.lookAtUploads() }
        here(note)
    }
}
