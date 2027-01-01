package no.turlink.app.recording

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The device's own settings (decision 25): kept across a restart, never a crash on a damaged value. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceSettingsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("test_settings", Context.MODE_PRIVATE)

    @Before
    fun clear() {
        prefs.edit().clear().commit()
    }

    @Test
    fun `a new device has the defaults`() {
        assertEquals(DeviceSettings(), PreferencesSettingsStore(prefs).settings.value)
        assertEquals(UploadMode.LIVE, DeviceSettings().upload)
        assertEquals(UploadNetwork.ANY, DeviceSettings().network)
        assertEquals(FixInterval.FIVE, DeviceSettings().interval)
        assertEquals(SensorKey.entries.toSet(), DeviceSettings().sensors)
    }

    @Test
    fun `a change is kept for the next start and seen by whoever watches`() {
        val store = PreferencesSettingsStore(prefs)
        val changed = DeviceSettings(UploadMode.AFTER, UploadNetwork.WIFI, FixInterval.TWO, setOf(SensorKey.STEPS), screenOn = true)
        store.update { changed }
        assertEquals(changed, store.settings.value)
        assertEquals(changed, PreferencesSettingsStore(prefs).settings.value)
    }

    @Test
    fun `every sensor switched off is what was chosen, not the default`() {
        val store = PreferencesSettingsStore(prefs)
        store.update { it.copy(sensors = emptySet()) }
        assertEquals(emptySet<SensorKey>(), PreferencesSettingsStore(prefs).settings.value.sensors)
    }

    @Test
    fun `a damaged value is the default for that setting and the rest is kept`() {
        prefs
            .edit()
            .putString("upload", "SOMETIMES")
            .putString("network", "WIFI")
            .putStringSet("sensors", setOf("STEPS", "WARP"))
            .commit()
        val read = PreferencesSettingsStore(prefs).settings.value
        assertEquals(UploadMode.LIVE, read.upload)
        assertEquals(UploadNetwork.WIFI, read.network)
        assertEquals(setOf(SensorKey.STEPS), read.sensors)
    }

    @Test
    fun `the map's own choices default to Outdoor, the system's theme and My tracks on (R25, R41)`() {
        val fresh = PreferencesSettingsStore(prefs).settings.value
        assertEquals(MapLayer.OUTDOOR, fresh.layer)
        assertEquals(ThemeChoice.SYSTEM, fresh.theme)
        assertEquals(true, fresh.tracks)
    }

    /** R42: an OK on Satellite's credits lasts. */
    @Test
    fun `the credits have not been read on a new device, and stay read`() {
        val store = PreferencesSettingsStore(prefs)
        assertEquals(false, store.settings.value.creditsRead)
        store.update { it.copy(creditsRead = true) }
        assertEquals(true, PreferencesSettingsStore(prefs).settings.value.creditsRead)
    }

    @Test
    fun `the layer, the theme and My tracks are kept for the next start, and a damaged one is the default`() {
        val store = PreferencesSettingsStore(prefs)
        store.update { it.copy(layer = MapLayer.SATELLITE, theme = ThemeChoice.DARK, tracks = false) }
        val again = PreferencesSettingsStore(prefs).settings.value
        assertEquals(MapLayer.SATELLITE, again.layer)
        assertEquals(ThemeChoice.DARK, again.theme)
        assertEquals(false, again.tracks)

        prefs
            .edit()
            .putString("layer", "STREETS")
            .putString("theme", "NEON")
            .commit()
        val damaged = PreferencesSettingsStore(prefs).settings.value
        assertEquals(MapLayer.OUTDOOR, damaged.layer)
        assertEquals(ThemeChoice.SYSTEM, damaged.theme)
        assertEquals(false, damaged.tracks)
    }

    @Test
    fun `the heatmap and its friends switch are off to begin with and are kept (R30)`() {
        assertEquals(false, PreferencesSettingsStore(prefs).settings.value.heat)
        assertEquals(false, PreferencesSettingsStore(prefs).settings.value.heatFriends)
        PreferencesSettingsStore(prefs).update { it.copy(heat = true, heatFriends = true) }
        val again = PreferencesSettingsStore(prefs).settings.value
        assertEquals(true, again.heat)
        assertEquals(true, again.heatFriends)
    }

    @Test
    fun `the warnings' layers are off to begin with and each is kept (R52)`() {
        val fresh = PreferencesSettingsStore(prefs).settings.value
        assertEquals(listOf(false, false, false), listOf(fresh.avalanche, fresh.flood, fresh.landslide))

        PreferencesSettingsStore(prefs).update { it.copy(avalanche = true, landslide = true) }
        val read = PreferencesSettingsStore(prefs).settings.value
        assertEquals(listOf(true, false, true), listOf(read.avalanche, read.flood, read.landslide))
    }

    @Test
    fun `R54 radar keeps only an open or hidden choice, and missing or damaged choices are off`() {
        fun read() = PreferencesSettingsStore(prefs).settings.value.radar
        val store = PreferencesSettingsStore(prefs)
        assertEquals(RadarMode.OFF, read())
        store.update { it.copy(radar = RadarMode.OPEN) }
        assertEquals(RadarMode.OPEN, read())
        store.update { it.copy(radar = RadarMode.HIDDEN) }
        assertEquals(RadarMode.HIDDEN, read())
        store.update { it.copy(radar = RadarMode.OFF) }
        assertEquals(false, prefs.contains("radar"))
        assertEquals(RadarMode.OFF, read())
        prefs.edit().putString("radar", "unknown").commit()
        assertEquals(RadarMode.OFF, read())
        prefs.edit().putBoolean("radar", true).commit()
        assertEquals(RadarMode.OFF, read())
    }

    @Test
    fun `the memory store follows the same contract`() {
        val store = MemorySettingsStore()
        store.update { it.copy(upload = UploadMode.NEVER) }
        assertEquals(UploadMode.NEVER, store.settings.value.upload)
    }

    @Test
    fun `the map details start with paths and contour lines off and the rest on, and are kept (R35)`() {
        val fresh = PreferencesSettingsStore(prefs).settings.value
        assertEquals(true, fresh.routes)
        assertEquals(listOf(false, false, true, true), listOf(fresh.paths, fresh.contours, fresh.huts, fresh.peaks))

        PreferencesSettingsStore(prefs).update { it.copy(routes = false, paths = true, contours = true, huts = false, peaks = false) }
        val read = PreferencesSettingsStore(prefs).settings.value
        assertEquals(false, read.routes)
        assertEquals("what was chosen stays", listOf(true, true, false, false), listOf(read.paths, read.contours, read.huts, read.peaks))
    }
}
