package no.turlink.app.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.map.MapStyles
import no.turlink.app.map.TileCache
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.MapLayer
import no.turlink.app.ui.Behind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The layer changed behind a screen (R43), as Settings does it over the kept map: the old layer's style leaves at once, and nothing of
 * the new one is asked for until the map is in front. The rule for Satellite: its host is asked only while the layer is on the map.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LayerStyleTest {
    @get:Rule
    val compose = createComposeRule()

    private val settings = MutableStateFlow(DeviceSettings(layer = MapLayer.OUTDOOR))
    private var behind by mutableStateOf(false)
    private lateinit var drawn: LayerStyle

    /** What was done with the tile cache and the server, in order. */
    private val done = mutableListOf<String>()

    private val cache =
        object : TileCache {
            override fun clear(done: (Boolean) -> Unit) {
                this@LayerStyleTest.done += "clear"
                done(true)
            }

            override fun limit(
                bytes: Long,
                done: (Boolean) -> Unit,
            ) {
                this@LayerStyleTest.done += if (bytes == 0L) "limit nothing" else "limit default"
                done(true)
            }
        }

    private fun map() =
        compose.setContent {
            Behind(behind) {
                drawn =
                    rememberLayerStyle(
                        settings,
                        reload = 0,
                        cache = { cache },
                        load = { layer ->
                            done += "load $layer"
                            "style of $layer"
                        },
                        onFailed = {},
                    )
            }
        }

    private fun on(change: () -> Unit) {
        compose.runOnUiThread(change)
        compose.waitForIdle()
    }

    @Test
    fun `a layer chosen behind a screen takes the old style off at once, and is asked for in front only`() {
        map()
        compose.waitForIdle()
        assertEquals("style of OUTDOOR", drawn.style?.json)

        on { behind = true }
        done.clear()
        on { settings.value = settings.value.copy(layer = MapLayer.SATELLITE) }

        assertEquals(MapLayer.SATELLITE, drawn.layer)
        assertEquals("the empty style, which names no source", MapStyles.choose(null), drawn.style)
        assertEquals("nothing of the cache or the server behind the screen", emptyList<String>(), done)

        on { behind = false }

        assertEquals("style of SATELLITE", drawn.style?.json)
        assertEquals("the cache holds nothing before the style is asked for", listOf("clear", "limit nothing", "load SATELLITE"), done)
    }

    @Test
    fun `leaving the satellite layer behind a screen takes its style off at once`() {
        settings.value = settings.value.copy(layer = MapLayer.SATELLITE)
        map()
        compose.waitForIdle()
        on { behind = true }
        done.clear()

        on { settings.value = settings.value.copy(layer = MapLayer.OUTDOOR) }

        assertEquals(MapStyles.choose(null), drawn.style)
        assertEquals(emptyList<String>(), done)
    }
}
