package no.turlink.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountSettings
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.LinkLifetime
import no.turlink.app.account.Remote
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import no.turlink.app.ui.readWhenSeen
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.wordsAtEnd

/**
 * The account's settings (decision 26) in each state of having them: the four rows of the settings screen and of "Sharing" on the
 * profile ([inline], the site's rows and words). Each saves itself where it stands (`AccountViewModel.updateSettings`), so none is
 * ever locked, and one that was not saved says why under itself (`{id}-error`); [onReasonSeen] hears when that line has been on
 * the screen.
 */
@Composable
internal fun SharingRows(
    state: AccountUiState.SignedIn,
    onChange: (SettingsPatch) -> Unit,
    onRetry: () -> Unit,
    inline: Boolean = false,
    onReasonSeen: (SettingName) -> Unit = {},
) = Trading(state.settings, kind = { it::class.java.name }) { settings ->
    when (settings) {
        Remote.Loading ->
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("settings-loading"))
        Remote.Unavailable ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.map_settings_account_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).testTag("settings-unavailable"),
                )
                TextButton(onClick = onRetry, modifier = Modifier.wordsAtEnd().testTag("settings-retry")) {
                    Text(stringResource(R.string.account_retry))
                }
            }
        is Remote.Loaded -> state.shownSettings?.let { Column { Rows(it, state, onChange, inline, onReasonSeen) } }
    }
}

@Composable
private fun Rows(
    shown: AccountSettings,
    state: AccountUiState.SignedIn,
    onChange: (SettingsPatch) -> Unit,
    inline: Boolean,
    onReasonSeen: (SettingName) -> Unit,
) {
    // The lists keep the values these rows opened with, whatever is chosen now, so that each can be chosen again.
    val first = remember { shown }

    @Composable
    fun row(
        name: SettingName,
        tag: String,
        content: @Composable () -> Unit,
    ) {
        Column {
            content()
            Unfolding(state.refused[name]) {
                Text(
                    text = stringResource(it.textRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(bottom = 6.dp)
                            .testTag("$tag-error")
                            .readWhenSeen(it) { onReasonSeen(name) }
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }

    row(SettingName.HideEnds, "map-setting-share-hide-ends") {
        PickerRow(
            label = stringResource(R.string.account_settings_hide_ends),
            options = hideEndsOptions(shown.hideEndsMeters, "map-setting-share-hide-ends", kept = first.hideEndsMeters),
            current = shown.hideEndsMeters,
            tag = "map-setting-share-hide-ends",
            inline = inline,
        ) { onChange(SettingsPatch(hideEndsMeters = it)) }
    }
    if (inline) HorizontalDivider()
    row(SettingName.LinkDays, "map-setting-share-days") {
        val days = (shown.linkLifetime as? LinkLifetime.Days)?.days
        PickerRow(
            label = stringResource(R.string.account_settings_link_days),
            options = linkDaysOptions(days, "map-setting-share-days", kept = (first.linkLifetime as? LinkLifetime.Days)?.days),
            current = days,
            tag = "map-setting-share-days",
            inline = inline,
        ) { onChange(SettingsPatch(linkLifetime = it?.let(LinkLifetime::Days) ?: LinkLifetime.Never)) }
    }
    if (inline) HorizontalDivider()
    row(SettingName.ShareGpx, "map-setting-share-gpx") {
        SwitchRow(
            label = stringResource(if (inline) R.string.account_settings_gpx else R.string.account_edit_gpx_allow),
            checked = shown.shareGpx,
            enabled = true,
            tag = "map-setting-share-gpx",
            onChange = { onChange(SettingsPatch(shareGpx = it)) },
        )
    }
    if (inline) HorizontalDivider()
    row(SettingName.FriendRequests, "map-setting-friend-requests") {
        SwitchRow(
            label = stringResource(if (inline) R.string.account_settings_friends else R.string.map_settings_accept_friend_requests),
            checked = shown.acceptFriendRequests,
            enabled = true,
            tag = "map-setting-friend-requests",
            onChange = { onChange(SettingsPatch(acceptFriendRequests = it)) },
        )
    }
}
