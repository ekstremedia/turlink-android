package no.turlink.app.ui.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.SharingState
import no.turlink.app.sync.validLivePassword
import no.turlink.app.ui.account.AccountField
import no.turlink.app.ui.account.FieldKind
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton

/** A password is transient. Restoring a protected choice after rotation requires a fresh password. */
@Composable
internal fun LiveLinkForm(
    working: Boolean,
    requiresPassword: Boolean,
    onProtected: (Boolean) -> Unit,
    onCreate: (String?) -> Unit,
) {
    val focus = LocalFocusManager.current
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().testTag("live-public"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.friends_public_info), style = MaterialTheme.typography.bodyMedium)
        Choice(stringResource(R.string.friends_public_protected), "live-public-protected", requiresPassword) {
            password = ""
            onProtected(it)
        }
        if (requiresPassword) {
            AccountField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(R.string.friends_public_password),
                tag = "live-public-password",
                kind = FieldKind.Password,
                last = true,
                onDone = { focus.clearFocus() },
            )
            Text(stringResource(R.string.friends_public_password_help), style = MaterialTheme.typography.bodySmall)
        }
        MainButton(
            onClick = {
                focus.clearFocus()
                onCreate(if (requiresPassword) password else null)
                password = ""
            },
            enabled = !working && (!requiresPassword || validLivePassword(password)),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("live-public-confirm"),
        ) { Text(stringResource(R.string.friends_public_create)) }
    }
}

/** Only the link goes to the chosen app or to the sensitive clipboard. Keep the code out of visible and saved text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveLinkActions(
    state: SharingState,
    sharing: OwnSharing,
) {
    val link = state.link
    val context = LocalContext.current
    val title = stringResource(R.string.share_sheet_chooser)
    val label = stringResource(R.string.share_sheet_url)
    var notice by remember(link) { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxWidth().testTag("live-public"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(if (state.protectedLink) R.string.friends_public_private_active else R.string.friends_public_active))
        if (link == null) {
            Text(stringResource(R.string.friends_public_lost), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }

        // Stop, expiry or a change of account can land between the last frame and a tap.
        fun currentUrl(): String? {
            val now = sharing.state.value
            if (!now.running || now.block != null || now.phase != SharePhase.SHARING) return null
            if (now.uuid != state.uuid || now.link !== link || !now.publicLink || now.protectedLink != state.protectedLink) return null
            return ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL) + "/w#" + link.code
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FramedButton(
                onClick = {
                    val url = currentUrl() ?: return@FramedButton
                    notice = if (LinkActions.send(context, url, title)) null else R.string.friends_public_error
                },
                modifier = Modifier.heightIn(min = 52.dp).testTag("live-public-share"),
            ) { Text(stringResource(R.string.share_sheet_send)) }
            FramedButton(
                onClick = {
                    val url = currentUrl() ?: return@FramedButton
                    notice = if (LinkActions.copy(context, url, label)) R.string.share_sheet_copied else R.string.friends_public_error
                },
                modifier = Modifier.heightIn(min = 52.dp).testTag("live-public-copy"),
            ) { Text(stringResource(R.string.share_sheet_copy)) }
        }
        notice?.let {
            Text(
                stringResource(it),
                modifier = Modifier.testTag("live-public-notice").semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (it ==
                R.string.share_sheet_copied
            ) {
                Text(stringResource(R.string.share_sheet_copy_note), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
