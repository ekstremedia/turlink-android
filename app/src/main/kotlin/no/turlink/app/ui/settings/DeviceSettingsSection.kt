package no.turlink.app.ui.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.links.openIfAvailable
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.FixInterval
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.SensorKey
import no.turlink.app.recording.ThemeChoice
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadNetwork
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.theme.FramedButton

/** A change of the device's settings, made on what they are when it is carried out. */
internal typealias ChangeDevice = ((DeviceSettings) -> DeviceSettings) -> Unit

/** The sensors a person can switch off. Detected activity is left out: the app does not collect it (docs/decisions.md D25). */
private val SensorSwitches =
    listOf(
        SensorKey.PRESSURE to R.string.map_settings_sensor_pressure,
        SensorKey.STEPS to R.string.map_settings_sensor_steps,
        SensorKey.BATTERY to R.string.map_settings_sensor_battery,
        SensorKey.NET to R.string.map_settings_sensor_net,
        SensorKey.COMPASS to R.string.map_settings_sensor_compass,
        SensorKey.SATELLITES to R.string.map_settings_sensor_satellites,
    )

/** How the app and the map look on this device (decision 25, R25): the theme and the map's layer. */
@Composable
internal fun AppearanceRows(
    settings: DeviceSettings,
    onChange: ChangeDevice,
) {
    PickerRow(
        label = stringResource(R.string.map_settings_theme),
        options =
            listOf(
                Option(ThemeChoice.SYSTEM, stringResource(R.string.map_settings_theme_system), "map-setting-theme-system"),
                Option(ThemeChoice.LIGHT, stringResource(R.string.map_settings_theme_light), "map-setting-theme-light"),
                Option(ThemeChoice.DARK, stringResource(R.string.map_settings_theme_dark), "map-setting-theme-dark"),
            ),
        current = settings.theme,
        tag = "map-setting-theme",
    ) { theme -> onChange { it.copy(theme = theme) } }
    PickerRow(
        label = stringResource(R.string.map_settings_layer),
        options =
            listOf(
                Option(MapLayer.OUTDOOR, stringResource(R.string.map_layers_outdoor), "map-setting-layer-outdoor"),
                Option(MapLayer.SATELLITE, stringResource(R.string.map_layers_satellite), "map-setting-layer-satellite"),
            ),
        current = settings.layer,
        tag = "map-setting-layer",
    ) { layer -> onChange { it.copy(layer = layer) } }
}

/**
 * What this device does with a recording (decision 25, R25): when it uploads and over which network, how often the position is read,
 * the way to the sensors, whether the screen stays on, and the way to the help. Everything here stays on the device.
 */
@Composable
internal fun RecordingRows(
    settings: DeviceSettings,
    onChange: ChangeDevice,
    onOpenSensors: () -> Unit,
    onOpenHelp: () -> Unit,
) {
    Column(modifier = Modifier.testTag("map-settings-device")) {
        PickerRow(
            label = stringResource(R.string.map_settings_upload),
            options =
                listOf(
                    Option(UploadMode.LIVE, stringResource(R.string.map_settings_upload_live), "map-setting-upload-live"),
                    Option(UploadMode.AFTER, stringResource(R.string.map_settings_upload_after), "map-setting-upload-after"),
                    Option(UploadMode.NEVER, stringResource(R.string.map_settings_upload_never), "map-setting-upload-never"),
                ),
            current = settings.upload,
            tag = "map-setting-upload",
        ) { mode -> onChange { it.copy(upload = mode) } }
        PickerRow(
            label = stringResource(R.string.map_settings_network),
            options =
                listOf(
                    Option(UploadNetwork.ANY, stringResource(R.string.map_settings_network_any), "map-setting-network-any"),
                    Option(UploadNetwork.WIFI, stringResource(R.string.map_settings_network_wifi), "map-setting-network-wifi"),
                ),
            current = settings.network,
            tag = "map-setting-network",
        ) { network -> onChange { it.copy(network = network) } }
        PickerRow(
            label = stringResource(R.string.map_settings_interval),
            options =
                FixInterval.entries.sortedBy { it.seconds }.map {
                    Option(it, stringResource(R.string.map_settings_interval_option, it.seconds), "map-setting-interval-${it.seconds}")
                },
            current = settings.interval,
            tag = "map-setting-interval",
        ) { interval -> onChange { it.copy(interval = interval) } }
        SettingRow(
            label = stringResource(R.string.map_settings_sensors),
            value =
                stringResource(
                    R.string.map_settings_sensors_on,
                    SensorSwitches.count { it.first in settings.sensors },
                    SensorSwitches.size,
                ),
            tag = "map-setting-sensors",
            onClick = onOpenSensors,
        )
        SwitchRow(
            label = stringResource(R.string.map_settings_screen_on),
            checked = settings.screenOn,
            enabled = true,
            tag = "map-setting-screen",
            onChange = { on -> onChange { it.copy(screenOn = on) } },
        )
        SettingRow(
            label = stringResource(R.string.map_settings_help),
            value = stringResource(R.string.map_settings_help_when),
            tag = "map-setting-help",
            onClick = onOpenHelp,
        )
    }
}

/** The page of the sensors (`map-sensors`): one switch for each that a point can carry. */
@Composable
internal fun SensorsPage(
    settings: DeviceSettings,
    onChange: ChangeDevice,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("map-sensors")) {
        AccountHeading(title = stringResource(R.string.map_settings_sensors))
        SensorSwitches.forEach { (key, label) ->
            SwitchRow(
                label = stringResource(label),
                checked = key in settings.sensors,
                enabled = true,
                tag = "map-setting-sensor-${key.pointKey}",
                onChange = { on -> onChange { it.copy(sensors = if (on) it.sensors + key else it.sensors - key) } },
            )
        }
    }
}

/** The page of recording help (`map-recording-help`): the battery savers that stop a recording, and the way to the phone's list of them. */
@Composable
internal fun RecordingHelpPage() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("map-recording-help")) {
        AccountHeading(title = stringResource(R.string.map_settings_help))
        Text(stringResource(R.string.map_settings_battery_note), style = MaterialTheme.typography.bodyLarge)
        FramedButton(
            onClick = { openBatterySettings(context) },
            modifier = Modifier.accountButton().fillMaxWidth().testTag("map-battery-open"),
        ) { Text(stringResource(R.string.map_settings_battery_open)) }
    }
}

/** The system's list of apps that are not battery-restricted: the page that lets the person exempt TurLink. It needs no permission. */
private fun openBatterySettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.openIfAvailable(intent)
}
