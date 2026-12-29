package no.turlink.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.Measurement
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import no.turlink.app.i18n.AppLocale
import no.turlink.app.ui.readWhenSeen
import no.turlink.app.ui.theme.Unfolding
import java.text.NumberFormat
import java.util.Locale

/** Optional owner settings under Sharing. A visit from Statistics brings the weight field into view. */
@Composable
internal fun Measurements(
    state: AccountUiState.SignedIn,
    showMeasurements: Boolean,
    onSetting: (SettingsPatch) -> Unit,
    onSeen: (SettingName) -> Unit,
) = Unfolding(state.shownSettings) { settings ->
    val sight = remember { BringIntoViewRequester() }
    val language = AppLocale.of(LocalConfiguration.current).tag
    val format = remember(language) { NumberFormat.getNumberInstance(Locale.forLanguageTag(language)) }
    Column(Modifier.padding(top = 14.dp)) {
        SectionHead(stringResource(R.string.account_settings_measurements))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.account_settings_measurements_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MeasurementField(
                name = SettingName.Weight,
                value = settings.weightKg?.let { format.format(it) }.orEmpty(),
                state = state,
                onSetting = onSetting,
                onSeen = onSeen,
                modifier = Modifier.bringIntoViewRequester(sight),
            )
            MeasurementField(
                name = SettingName.Height,
                value = settings.heightCm?.toString().orEmpty(),
                state = state,
                onSetting = onSetting,
                onSeen = onSeen,
            )
        }
    }
    LaunchedEffect(showMeasurements) { if (showMeasurements) sight.bringIntoView() }
}

/** Only the draft differs from the account's value. Failure restores the saved number and explains why. */
@Composable
private fun MeasurementField(
    name: SettingName,
    value: String,
    state: AccountUiState.SignedIn,
    onSetting: (SettingsPatch) -> Unit,
    onSeen: (SettingName) -> Unit,
    modifier: Modifier = Modifier,
) {
    val weight = name == SettingName.Weight
    val tag = if (weight) "profile-weight" else "profile-height"
    val focus = LocalFocusManager.current
    // Keep the draft out of saved state, and independent of other settings that finish saving during an edit.
    var draft by remember(state.user.id) { mutableStateOf<String?>(null) }
    var invalid by remember(state.user.id) { mutableStateOf(false) }
    val reason =
        when {
            draft != null -> null
            invalid -> if (weight) R.string.account_settings_weight_invalid else R.string.account_settings_height_invalid
            else -> state.refused[name]?.textRes
        }
    Column(modifier) {
        AccountField(
            value = draft ?: value,
            onValueChange = { draft = it },
            label = stringResource(if (weight) R.string.account_settings_weight else R.string.account_settings_height),
            tag = tag,
            kind = if (weight) FieldKind.Decimal else FieldKind.Integer,
            last = true,
            onDone = { focus.clearFocus() },
            modifier =
                Modifier.onFocusChanged {
                    if (!it.isFocused) {
                        val text = draft ?: return@onFocusChanged
                        draft = null
                        val edit = measurementPatch(name, text)
                        invalid = edit == null
                        if (edit != null) onSetting(edit)
                    }
                },
        )
        Unfolding(reason) { error ->
            Text(
                text = stringResource(error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .padding(top = 6.dp)
                        .testTag("$tag-error")
                        .readWhenSeen(error) { if (!invalid) onSeen(name) }
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private val kilograms = Regex("""[0-9]{1,3}(?:[.,][0-9])?""")
private val centimetres = Regex("""[0-9]{1,3}""")

/** PATCH me as on the web. Only an empty field removes a measurement. Invalid input produces no edit. */
internal fun measurementPatch(
    name: SettingName,
    input: String,
): SettingsPatch? {
    val text = input.trim()
    return when (name) {
        SettingName.Weight -> {
            if (text.isEmpty()) return SettingsPatch(weightKg = Measurement(null))
            if (!kilograms.matches(text)) return null
            val kg = text.replace(',', '.').toDouble()
            if (kg in 10.0..500.0) SettingsPatch(weightKg = Measurement(kg)) else null
        }
        SettingName.Height -> {
            if (text.isEmpty()) return SettingsPatch(heightCm = Measurement(null))
            if (!centimetres.matches(text)) return null
            val cm = text.toInt()
            if (cm in 50..280) SettingsPatch(heightCm = Measurement(cm)) else null
        }
        else -> null
    }
}
