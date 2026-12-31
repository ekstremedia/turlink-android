package no.turlink.app.recording

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The settings of this device (decision 25, R25), as a flow the recorder, the uploader and the settings screen of 9b share. None goes
 * to the server, which has no place for them, except the layers panel's choices of a signed-in person ([no.turlink.app.map.MapChoiceSync]).
 */
interface DeviceSettingsStore {
    val settings: StateFlow<DeviceSettings>

    /** Changes the settings and keeps them. */
    fun update(change: (DeviceSettings) -> DeviceSettings)
}

/** [DeviceSettingsStore] in the app's own preferences. An unknown or damaged value is the default: the safe one, never a crash. */
class PreferencesSettingsStore(
    private val preferences: SharedPreferences,
) : DeviceSettingsStore {
    private val mutable = MutableStateFlow(read())
    override val settings: StateFlow<DeviceSettings> = mutable.asStateFlow()

    override fun update(change: (DeviceSettings) -> DeviceSettings) {
        synchronized(this) {
            val next = change(mutable.value)
            preferences.edit(commit = true) {
                putString(UPLOAD, next.upload.name)
                putString(NETWORK, next.network.name)
                putString(INTERVAL, next.interval.name)
                putStringSet(SENSORS, next.sensors.map { it.name }.toSet())
                putBoolean(SCREEN_ON, next.screenOn)
                putString(LAYER, next.layer.name)
                putString(THEME, next.theme.name)
                putBoolean(TRACKS, next.tracks)
                putBoolean(HEAT, next.heat)
                putBoolean(HEAT_FRIENDS, next.heatFriends)
                putBoolean(ROUTES, next.routes)
                putBoolean(PATHS, next.paths)
                putBoolean(CONTOURS, next.contours)
                putBoolean(HUTS, next.huts)
                putBoolean(PEAKS, next.peaks)
                putBoolean(AVALANCHE, next.avalanche)
                putBoolean(FLOOD, next.flood)
                putBoolean(LANDSLIDE, next.landslide)
                putBoolean(CREDITS_READ, next.creditsRead)
                if (next.radar == RadarMode.OFF) remove(RADAR) else putString(RADAR, next.radar.name)
            }
            mutable.value = next
        }
    }

    private fun read(): DeviceSettings {
        val defaults = DeviceSettings()
        return DeviceSettings(
            upload = preferences.getString(UPLOAD, null).asEnum(defaults.upload),
            network = preferences.getString(NETWORK, null).asEnum(defaults.network),
            interval = preferences.getString(INTERVAL, null).asEnum(defaults.interval),
            // A stored set (even an empty one: the person switched them all off) is what they chose.
            sensors =
                preferences
                    .getStringSet(SENSORS, null)
                    ?.mapNotNull { name -> SensorKey.entries.firstOrNull { it.name == name } }
                    ?.toSet() ?: defaults.sensors,
            screenOn = preferences.getBoolean(SCREEN_ON, defaults.screenOn),
            layer = preferences.getString(LAYER, null).asEnum(defaults.layer),
            theme = preferences.getString(THEME, null).asEnum(defaults.theme),
            tracks = preferences.getBoolean(TRACKS, defaults.tracks),
            heat = preferences.getBoolean(HEAT, defaults.heat),
            heatFriends = preferences.getBoolean(HEAT_FRIENDS, defaults.heatFriends),
            routes = preferences.getBoolean(ROUTES, defaults.routes),
            paths = preferences.getBoolean(PATHS, defaults.paths),
            contours = preferences.getBoolean(CONTOURS, defaults.contours),
            huts = preferences.getBoolean(HUTS, defaults.huts),
            peaks = preferences.getBoolean(PEAKS, defaults.peaks),
            avalanche = preferences.getBoolean(AVALANCHE, defaults.avalanche),
            flood = preferences.getBoolean(FLOOD, defaults.flood),
            landslide = preferences.getBoolean(LANDSLIDE, defaults.landslide),
            creditsRead = preferences.getBoolean(CREDITS_READ, defaults.creditsRead),
            radar = (preferences.all[RADAR] as? String).asEnum(defaults.radar),
        )
    }

    private inline fun <reified E : Enum<E>> String?.asEnum(default: E): E = enumValues<E>().firstOrNull { it.name == this } ?: default

    companion object {
        const val PREFS_NAME = "turlink_device_settings"
        private const val UPLOAD = "upload"
        private const val NETWORK = "network"
        private const val INTERVAL = "interval"
        private const val SENSORS = "sensors"
        private const val SCREEN_ON = "screen_on"
        private const val LAYER = "layer"
        private const val THEME = "theme"
        private const val TRACKS = "tracks"
        private const val HEAT = "heat"
        private const val HEAT_FRIENDS = "heat_friends"
        private const val ROUTES = "routes"
        private const val PATHS = "paths"
        private const val CONTOURS = "contours"
        private const val HUTS = "huts"
        private const val PEAKS = "peaks"
        private const val AVALANCHE = "avalanche"
        private const val FLOOD = "flood"
        private const val LANDSLIDE = "landslide"
        private const val CREDITS_READ = "credits_read"
        private const val RADAR = "radar"
    }
}

/** [DeviceSettingsStore] in memory: a test's, and what a preview shows. */
class MemorySettingsStore(
    initial: DeviceSettings = DeviceSettings(),
) : DeviceSettingsStore {
    private val mutable = MutableStateFlow(initial)
    override val settings: StateFlow<DeviceSettings> = mutable.asStateFlow()

    override fun update(change: (DeviceSettings) -> DeviceSettings) {
        mutable.value = change(mutable.value)
    }
}
