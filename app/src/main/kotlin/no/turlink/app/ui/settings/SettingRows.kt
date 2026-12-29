package no.turlink.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.account.AccountShape
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.WebIcon

/** The choices the screens offer for how much of a share's ends is hidden, in metres (`docs/app-api.md`, "Settings"). */
internal val HideEndsPresets = listOf(0, 200, 500, 1000)

/** The choices for how long a new link lives, in days; "never" is offered besides them. */
internal val LinkDaysPresets = listOf(1, 7, 30, 90, 365)

/**
 * [presets], and [current] among them when the account holds a value that is not one of them (the
 * site or another app can set any in range), so that what is stored is always shown as chosen.
 */
internal fun withCurrent(
    presets: List<Int>,
    current: Int?,
): List<Int> = if (current == null || current in presets) presets else (presets + current).sorted()

/** One choice of a [PickerRow]: the value, its text and its test id. */
internal data class Option<T>(
    val value: T,
    val label: String,
    val tag: String,
)

/**
 * How much of a trip's ends to hide: the contract's four, [current] and [kept] (the value the screen opened with, so that it can
 * be chosen again); the ids are [tag] and the metres.
 */
@Composable
internal fun hideEndsOptions(
    current: Int,
    tag: String,
    kept: Int = current,
): List<Option<Int>> = withCurrent(withCurrent(HideEndsPresets, kept), current).map { Option(it, hideEndsLabel(it), "$tag-$it") }

/**
 * How long a link lives, in days, and null for ever: the contract's five, [current], [kept] and "never"; the ids are [tag] and the
 * days.
 */
@Composable
internal fun linkDaysOptions(
    current: Int?,
    tag: String,
    kept: Int? = current,
): List<Option<Int?>> =
    withCurrent(withCurrent(LinkDaysPresets, kept), current).map { Option<Int?>(it, daysLabel(it), "$tag-$it") } +
        Option(null, stringResource(R.string.account_settings_never), "$tag-never")

/** "Not hidden" or "200 m": a choice of hidden ends, as the settings and the share sheet both name it. */
@Composable
internal fun hideEndsLabel(metres: Int): String =
    if (metres == 0) stringResource(R.string.account_settings_hide_none) else stringResource(R.string.account_settings_metres, metres)

/** "1 day" or "30 days": a choice of a link's life. */
@Composable
internal fun daysLabel(days: Int): String =
    if (days == 1) stringResource(R.string.account_settings_days_one, days) else stringResource(R.string.account_settings_days_other, days)

/** The heading of a group of rows; a screen reader can jump from one to the next. */
@Composable
internal fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
}

/**
 * A row that opens something: what it is, and what it is set to now under it. The label and the value stand under each other so that
 * the rows line up in four languages and at every text size.
 */
@Composable
internal fun SettingRow(
    label: String,
    value: String?,
    tag: String,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.Center,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = role, onClick = onClick)
                .testTag(tag)
                .alpha(if (enabled) 1f else DISABLED)
                .padding(vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
    }
}

/**
 * A row of the profile (`.me-row`): the label at the start, what it is set to at the end, and a chevron. The label takes what it needs, up to most of the row; the value takes the rest and is cut short.
 */
@Composable
internal fun InlineRow(
    label: String,
    value: String?,
    tag: String?,
    enabled: Boolean = true,
    role: Role = Role.Button,
    valueTag: String? = null,
    onClick: () -> Unit,
) {
    BoxWithConstraints {
        val labelRoom = maxWidth * LABEL_SHARE
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clickable(enabled = enabled, role = role, onClick = onClick)
                    .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                    .alpha(if (enabled) 1f else DISABLED)
                    .padding(vertical = 6.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = labelRoom))
            Text(
                text = value.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).then(if (valueTag != null) Modifier.testTag(valueTag) else Modifier),
            )
            WebIcon(R.drawable.ic_web_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 17.dp)
        }
    }
}

private const val LABEL_SHARE = 0.62f

/**
 * A setting with one choice of several (`tag`): the row shows the one chosen, and a tap opens the others in a dialog. The options keep
 * the ids the chips had, so a flow taps the row and then the option.
 */
@Composable
internal fun <T> PickerRow(
    label: String,
    options: List<Option<T>>,
    current: T,
    tag: String,
    enabled: Boolean = true,
    inline: Boolean = false,
    onPick: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val chosen = options.firstOrNull { it.value == current }?.label
    if (inline) {
        InlineRow(
            label = label,
            value = chosen,
            tag = tag,
            enabled = enabled,
            role = Role.DropdownList,
            onClick = { open = true },
        )
    } else {
        SettingRow(label = label, value = chosen, tag = tag, enabled = enabled, role = Role.DropdownList, onClick = { open = true })
    }
    // A dialog is a window of its own: a screen on its way out takes it along at once.
    if (open && LocalInFront.current) {
        PickerDialog(
            title = label,
            options = options,
            current = current,
            enabled = enabled,
            onPick = {
                open = false
                onPick(it)
            },
            onDismiss = { open = false },
        )
    }
}

/** The choices of a [PickerRow]. A tap on one chooses it and closes: there is nothing to confirm. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun <T> PickerDialog(
    title: String,
    options: List<Option<T>>,
    current: T,
    enabled: Boolean,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEach { option ->
                    RadioRow(option.label, option.value == current, option.tag, enabled) { onPick(option.value) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("picker-cancel")) { Text(stringResource(R.string.account_cancel)) }
        },
        shape = AccountShape,
        // A dialog is its own window: the root's testTagsAsResourceId does not reach into it.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    )
}

/** One of several choices, as one target. */
@Composable
internal fun RadioRow(
    label: String,
    selected: Boolean,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .testTag(tag),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/** A label and a switch that toggles as one target (so a screen reader says "switch, on"). */
@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                .testTag(tag),
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        TurLinkSwitch(checked = checked, enabled = enabled)
    }
}

/** How strong a row that cannot be used now is drawn (Material's own share for disabled content). */
private const val DISABLED = 0.38f
