package no.turlink.app.ui.map

import no.turlink.app.recording.Cut
import no.turlink.app.recording.Walk
import no.turlink.app.stats.Values
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.TrimReason
import no.turlink.app.trips.WalkStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** R45. A device recording can contain private stretches that do not contribute to the server summary. */
class SavedWalkNoteTest {
    private val saved = SavedWalk("walk", "a1")
    private val walk = Walk("walk", "a1", 0, running = false, distanceM = 1200.0, runMs = 400_000)
    private val event = SyncEvent.Finished("a1", "walk", WalkStats(true, Values(800, 200, 0, null)))
    private val sent = walk.copy(created = true, endSent = true)

    private fun note(
        row: Walk,
        savedWalk: SavedWalk = saved,
        offer: TrimOffer? = null,
    ) = savedNote(MapUi(savedWalk = savedWalk, trimOffer = offer), listOf(TripRow(row, false)))

    @Test
    fun `local numbers and walking totals never mix, including while SQLite refreshes`() {
        val finished = saved.finished(event)
        assertEquals(LocalRecording(1200.0, 400_000), note(walk)?.local)
        assertNull(note(walk, finished)?.totals)
        assertNull(note(sent, finished)?.local)
        assertEquals(event.stats.totals, note(sent, finished)?.totals)
        val offer = TrimOffer("walk", TrimReason.DRIVE)
        assertEquals(offer, note(sent, finished, offer)?.offer)
        assertEquals(event.stats.totals, note(sent, finished, offer)?.totals)
    }

    @Test
    fun `another upload, another owner and a cut never resurrect saved totals`() {
        assertNull(saved.finished(event.copy(uuid = "other")).stats)
        assertNull(saved.finished(event.copy(owner = "a2")).stats)
        assertNull(note(sent.copy(owner = "a2"), saved.finished(event)))
        assertNull(note(sent.copy(cut = Cut(null, 5, 0, 400)), saved.finished(event)))
        assertNull(note(sent.copy(running = true), saved.finished(event)))
        assertNull(note(sent))
    }
}
