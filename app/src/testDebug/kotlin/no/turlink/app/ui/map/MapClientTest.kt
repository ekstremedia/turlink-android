package no.turlink.app.ui.map

import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.children
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.map.MapRetry
import no.turlink.app.map.PatientCalls
import no.turlink.app.sync.Connection
import no.turlink.app.ui.Behind
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.RenderingStats
import org.maplibre.android.module.http.HttpRequestUtil
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The map screen itself, with MapLibre's drawing standing still: that MapLibre asks for its map with [PatientCalls] and does what that
 * says, and that the app's one [MapRetry] is told of the network and of the map being in front.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["org.maplibre.android"], shadows = [MapClientTest.Drawing::class])
class MapClientTest : MapPaneHarness() {
    private var behind by mutableStateOf(false)

    /** Another is another map, as after the phone was turned. */
    private var number by mutableIntStateOf(0)
    private val asked = mutableListOf<Call>()

    @Before
    fun map() {
        MapLibre.getInstance(app)
        HttpRequestUtil.setOkHttpClient(null)
        drawing.clear()
        frames = ALL
        compose.setContent {
            key(number) {
                Behind(
                    behind,
                ) { MapScreen(model, AccountUiState.SignedOut(), {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}) }
            }
        }
        compose.waitForIdle()
    }

    @After
    fun letGo() = asked.forEach(Call::cancel)

    /** What MapLibre has been given to ask with. */
    private fun client(): Any? =
        Class
            .forName("org.maplibre.android.module.http.HttpRequestImpl")
            .getDeclaredField("client")
            .apply { isAccessible = true }
            .get(null)

    /** The phone gives the map something to draw on, and MapLibre begins. */
    private fun surface() {
        fun View.map(): MapView? = this as? MapView ?: (this as? ViewGroup)?.children?.firstNotNullOfOrNull { it.map() }
        val screen: View = compose.activity.window.decorView
        val created = MapView::class.java.getDeclaredMethod("onSurfaceCreated")
        created.isAccessible = true
        created.invoke(checkNotNull(screen.map()))
        compose.waitForIdle()
    }

    @Test
    fun `MapLibre asks for its map with what asks again for what failed`() {
        assertTrue("${client()}", client() is PatientCalls)
    }

    @Test
    fun `what failed is asked for at once when the map comes in front again, and when the network is back`() {
        val opened = MapRetry.shared.mark()
        compose.runOnUiThread { behind = true }
        compose.waitForIdle()
        assertEquals("behind a screen there is no reason to ask", opened, MapRetry.shared.mark())
        compose.runOnUiThread { behind = false }
        compose.waitForIdle()
        assertEquals("in front again", opened + 1, MapRetry.shared.mark())

        connection.value = Connection(online = true, metered = false)
        compose.waitForIdle()
        assertEquals("the network is back", opened + 2, MapRetry.shared.mark())
    }

    /** Asks for [url] as MapLibre does. What it returns opens when MapLibre is told how that went. */
    private fun ask(url: String): CountDownLatch {
        val told = CountDownLatch(1)
        val call = (client() as PatientCalls).newCall(Request.Builder().url(url).build())
        asked += call
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = told.countDown()

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) = response.close().also { told.countDown() }
            },
        )
        return told
    }

    /** Asks [server] for letters, and waits until MapLibre is told that they failed. */
    private fun letters(server: LoopbackHttpServer) = assertTrue(ask("${server.url}$LETTERS").await(10, TimeUnit.SECONDS))

    @Test
    fun `one map after another holds four pieces of an archive between them, for MapLibre cancels none of a map that is gone`() {
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(503)
            val first = List(4) { ask("${server.url}$GROUND") }
            compose.waitUntil(10_000) { server.requests.size == 4 }
            compose.runOnUiThread { number++ }
            compose.waitForIdle()
            val second = List(4) { ask("${server.url}$GROUND") }
            compose.waitUntil(10_000) { (first + second).count { it.count == 0L } == 4 }
        }
    }

    /** Has the network come back, and lets the longest time pass that the map is waited for. */
    private fun round() {
        drawing.clear()
        MapRetry.shared.networkBack()
        compose.waitUntil(10_000) { drawing.size >= 2 }
        compose.mainClock.advanceTimeBy(12_000)
        compose.waitForIdle()
    }

    @Test
    fun `pieces that the map did not get to look for are looked for in the next round`() {
        LoopbackHttpServer().use { server ->
            surface()
            server.answer = ScriptedAnswer(503)
            val pieces = List(5) { ask("${server.url}$GROUND") }
            compose.waitUntil(10_000) { pieces.any { it.count == 0L } }
            frames = 0
            round()
            assertEquals("nothing is drawn", PIECES, drawing)
            frames = ALL
            round()
            assertEquals("now it is", PIECES, drawing)
        }
    }

    @Test
    fun `names that the map did not get to draw are brought in the next round`() {
        LoopbackHttpServer().use { server ->
            surface()
            server.answer = ScriptedAnswer(503)
            letters(server)
            server.answer = ScriptedAnswer(200, "letters")
            // It goes behind a screen while the tiles are on their way.
            frames = 3
            round()
            assertEquals("they are not drawn", NAMES, drawing)
            frames = ALL
            round()
            assertEquals("now they are", NAMES, drawing)
        }
    }

    @Test
    fun `names are brought in the next round too when the map drew, but not all of its view in time`() {
        LoopbackHttpServer().use { server ->
            surface()
            server.answer = ScriptedAnswer(503)
            letters(server)
            ask("${server.url}$GROUND")
            server.respond = { if (it.path == GROUND) ScriptedAnswer(503) else ScriptedAnswer(200, "letters") }
            frames = 3
            drawing.clear()
            MapRetry.shared.networkBack()
            compose.waitUntil(10_000) { drawing.size >= 2 }
            compose.mainClock.advanceTimeBy(9_000)
            // It is in front still when the time is up, and draws what it has.
            frames = 2
            compose.mainClock.advanceTimeBy(3_000)
            compose.waitForIdle()
            assertEquals("some tiles are not here yet", NAMES, drawing)
            assertEquals("it has drawn", 0, frames)
            frames = ALL
            round()
            assertEquals("now they are", NAMES, drawing)
        }
    }

    @Test
    fun `MapLibre looks one zoom out for a moment when it is to ask again, and makes its tiles anew when there are names for them`() {
        LoopbackHttpServer().use { server ->
            surface()
            server.answer = ScriptedAnswer(503)
            letters(server)
            MapRetry.shared.networkBack()
            compose.waitUntil(10_000) { drawing.size == 4 }
            assertEquals("the letters fail still", PIECES, drawing)

            drawing.clear()
            server.answer = ScriptedAnswer(200, "letters")
            MapRetry.shared.networkBack()
            compose.waitUntil(10_000) { drawing.size == 4 }
            assertEquals("they are here", NAMES, drawing)
        }
    }

    /** MapLibre's own part, which is not there in a test: what it was told. */
    @Implements(className = "org.maplibre.android.maps.NativeMapView", isInAndroidSdk = false)
    class Drawing {
        @RealObject
        private lateinit var map: Any

        /** Draws a frame as soon as one is asked for, with all that it is to have if [ALL] are drawn. */
        @Implementation
        fun triggerRepaint() {
            if (frames == 0) return
            if (frames != ALL) frames--
            val full = frames == ALL
            val told =
                map.javaClass
                    .getDeclaredField("stateCallback")
                    .apply { isAccessible = true }
                    .get(map)
            val frame = told.javaClass.getMethod("onDidFinishRenderingFrame", Boolean::class.java, RenderingStats::class.java)
            frame.invoke(told, full, RenderingStats())
        }

        @Implementation
        fun setTileLodZoomShift(shift: Double) {
            drawing += "zoom $shift"
        }

        @Implementation
        fun setTileCacheEnabled(enabled: Boolean) {
            drawing += "keeps $enabled"
        }

        @Implementation
        fun getCameraPosition(): CameraPosition =
            CameraPosition
                .Builder()
                .target(PLACE)
                .zoom(14.0)
                .build()

        @Implementation
        fun latLngForPixel(at: PointF): LatLng = PLACE
    }

    private companion object {
        const val LETTERS = "/map/glyphs/Noto%20Sans%20Regular/0-255.pbf"
        const val GROUND = "/tiles/basemap-2026-12.pmtiles"

        val PIECES = listOf("keeps true", "zoom -1.0", "zoom 0.0", "keeps true")

        /** The round that has the tiles made anew. */
        val NAMES = listOf("keeps false", "zoom -1.0", "zoom 0.0", "keeps true")
        val drawing = CopyOnWriteArrayList<String>()

        const val ALL = Int.MAX_VALUE

        /** How many frames the map draws before it goes behind a screen, where it draws none. */
        var frames = ALL
        val PLACE = LatLng(61.62, 8.28)
    }
}
