package no.turlink.app.warnings

import android.os.Looper
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Reply
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The warnings' one client, on the process's graph: made at the first use, and let go with the graph. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WarningsWiringTest {
    private var asked = 0
    private val api =
        object : WarningsApi by OfflineWarningsApi {
            override suspend fun list(etag: String?): Reply {
                asked++
                return Reply(0)
            }
        }

    private fun graph(): RecordingGraph {
        val stores = MemoryStores()
        return RecordingGraph(
            walks = stores.walks,
            queue = stores.queue,
            originals = stores.originals,
            settings = MemorySettingsStore(),
            login = { null },
            api = FakeServer(),
            warningsApi = api,
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `nothing is asked at a start or by reading the warnings, only after a need`() {
        val graph = graph()
        RecordingGraph.install(graph)
        val warnings = graph.warnings
        assertSame(warnings, graph.warnings)
        warnings.shown.value
        warnings.use(true)
        idle()
        assertTrue(asked == 0)

        warnings.need()
        idle()
        assertTrue(asked == 1)

        // "Remove everything": the client of the graph that goes asks no more.
        RecordingGraph.install(null)
        warnings.use(false)
        warnings.use(true)
        idle()
        assertTrue(asked == 1)
    }
}
