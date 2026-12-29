package no.turlink.app.ui.map

import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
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

    @Before
    fun map() {
        MapLibre.getInstance(app)
        HttpRequestUtil.setOkHttpClient(null)
        drawing.clear()
        compose.setContent {
            Behind(behind) { MapScreen(model, AccountUiState.SignedOut(), {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, {}) }
        }
        compose.waitForIdle()
    }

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

    /** Asks [server] for letters as MapLibre does, and waits until MapLibre is told that they failed. */
    private fun letters(server: LoopbackHttpServer) {
        val failed = CountDownLatch(1)
        val letters = Request.Builder().url("${server.url}$LETTERS").build()
        (client() as PatientCalls).newCall(letters).enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = failed.countDown()

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) = response.close().also { failed.countDown() }
            },
        )
        assertTrue(failed.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun `MapLibre looks one zoom out for a moment when it is to ask again, and makes its tiles anew when there are names for them`() {
        LoopbackHttpServer().use { server ->
            surface()
            server.answer = ScriptedAnswer(503)
            letters(server)
            MapRetry.shared.networkBack()
            compose.waitUntil(10_000) { drawing.size == 4 }
            assertEquals("the letters fail still", listOf("keeps true", "zoom -1.0", "zoom 0.0", "keeps true"), drawing)

            drawing.clear()
            server.answer = ScriptedAnswer(200, "letters")
            MapRetry.shared.networkBack()
            compose.waitUntil(10_000) { drawing.size == 4 }
            assertEquals("they are here", listOf("keeps false", "zoom -1.0", "zoom 0.0", "keeps true"), drawing)
        }
    }

    /** MapLibre's own part, which is not there in a test: what it was told. */
    @Implements(className = "org.maplibre.android.maps.NativeMapView", isInAndroidSdk = false)
    class Drawing {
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
        val drawing = CopyOnWriteArrayList<String>()
        val PLACE = LatLng(61.62, 8.28)
    }
}
