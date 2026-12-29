package no.turlink.app.ui.map

import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.Fix
import no.turlink.app.recording.Original
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.Walk
import no.turlink.app.sync.Login
import no.turlink.app.trips.TrimReason
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The offer to trim the walk just saved (R45), and what the account's list of trips does to this device's copies (R44). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp")
class TrimOfferTest : MapPaneHarness() {
    private val walk = Walk("u1", "a1", 0, endedAtMs = 700_000, running = false, putSent = true, created = true)

    /** Fifteen minutes on foot, then four in a car: 20 m and 150 m each ten seconds. Made up. */
    private fun driveHome(hiddenFrom: Int = Int.MAX_VALUE) =
        List(115) { i ->
            val metres = 20.0 * minOf(i, 90) + 150.0 * maxOf(0, i - 90)
            Original(i, Fix(i * 10_000L, 60 + metres / 111_195, 10.0), hidden = i >= hiddenFrom)
        }

    private fun signedIn(
        walk: Walk = this.walk,
        originals: List<Original> = driveHome(),
    ) {
        login = Login("tok", "a1")
        // The server has it, though the list of these tests leaves it out.
        server.missed += walk.uuid
        runBlocking {
            stores.walks.putWalk(walk)
            originals.forEach { stores.originals.append(walk.uuid, it) }
        }
        model.setOwner("a1")
    }

    private fun until(what: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            what()
        }

    private fun judged(uuid: String) = model.offerTrimOf(uuid).let { job -> until { job.isCompleted } }

    @Test
    fun `a walk that ends in a drive is offered the trimmer, whose button waits until it is sent`() {
        nothingGoesUp()
        // Its last point waits too: a walk with none left to send would be deleted from the server.
        runBlocking { stores.queue.append(walk.uuid, QueueEntry(0, driveHome().last().fix)) }
        signedIn()
        screen()
        model.offerTrimOf("u1")
        until { model.ui.value.trimOffer != null && model.trips.value.isNotEmpty() }
        assertEquals(TrimOffer("u1", TrimReason.DRIVE), model.ui.value.trimOffer)
        compose.waitForIdle()
        here("map-note-trim")
        drawn("map-note-trim-open").assertIsNotEnabled()

        runBlocking { stores.walks.updateWalk("u1") { it.copy(endSent = true) } }
        model.refresh()
        until {
            model.trips.value
                .single()
                .walk.endSent
        }
        compose.waitForIdle()
        drawn("map-note-trim-open").assertIsEnabled()

        press("map-note-trim-close")
        compose.waitForIdle()
        gone("map-note-trim")
    }

    @Test
    fun `nothing is offered of a drive inside a hidden zone, to a guest, or where nothing is sent`() {
        signedIn(originals = driveHome(hiddenFrom = 90))
        judged("u1")
        assertNull(model.ui.value.trimOffer)

        runBlocking {
            stores.walks.putWalk(walk.copy(uuid = "g1", owner = "guest"))
            driveHome().forEach { stores.originals.append("g1", it) }
            stores.walks.putWalk(walk.copy(uuid = "u2"))
            driveHome().forEach { stores.originals.append("u2", it) }
        }
        judged("g1")
        assertNull(model.ui.value.trimOffer)
        RecordingGraph.current()!!.settings.update { it.copy(upload = UploadMode.NEVER) }
        judged("u2")
        assertNull(model.ui.value.trimOffer)
        RecordingGraph.current()!!.settings.update { it.copy(upload = UploadMode.AFTER) }
        model.offerTrimOf("u2")
        until { model.ui.value.trimOffer != null }
    }

    @Test
    fun `a trip cut on the web is cut here when the map comes in front, and one deleted there goes`() {
        runBlocking {
            stores.walks.putWalk(walk.copy(uuid = "old", endSent = true))
        }
        server.listed = listOf("u1")
        server.summaries["u1"] =
            JSONObject("""{"uuid":"u1","started_at_ms":0,"ended_at_ms":900000,"totals":{"distance_m":1800,"duration_s":900}}""")
        server.delete("old")
        signedIn(walk.copy(endSent = true))
        until { runBlocking { stores.walks.walk("old") == null && stores.walks.walk("u1")?.cut != null } }
        val kept = runBlocking { stores.walks.walk("u1")!! }
        assertEquals(90, kept.cut!!.toN)
        assertNull(kept.cut!!.fromN)
        // Every fix it recorded is still here.
        assertEquals(115, runBlocking { stores.originals.originals("a1", "u1") }.size)
        until { model.trips.value.map { it.walk.uuid } == listOf("u1") }
    }
}
