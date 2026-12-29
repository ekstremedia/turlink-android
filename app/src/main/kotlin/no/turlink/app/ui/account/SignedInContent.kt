package no.turlink.app.ui.account

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.PasskeyOffer
import no.turlink.app.account.Remote
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import no.turlink.app.ui.settings.InlineRow
import no.turlink.app.ui.settings.SharingRows
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.wordsAtStart

/**
 * The profile screen (`account-profile`), laid out as the site's `Profile.vue` is on a phone: the header with the way to the map,
 * the person over the landscape, the offer of a passkey to a new account, the account's rows with the passkeys and the signed-in
 * devices folding out ([passkeys] and [signIns], told whether they are unfolded; they stay composed for their questions), the four
 * settings of Sharing, optional measurements, and at the end log out and delete. From 700 dp wide the two halves stand side by side and the lists are open.
 * A list is read again as it folds out, so that a login made since the profile opened is in it.
 */
@Composable
internal fun SignedInContent(
    state: AccountUiState.SignedIn,
    onMap: () -> Unit,
    onEdit: () -> Unit,
    onFriends: () -> Unit,
    onStats: () -> Unit,
    showMeasurements: Boolean,
    onSignOut: () -> Unit,
    onDelete: () -> Unit,
    onSetting: (SettingsPatch) -> Unit,
    onRetrySettings: () -> Unit,
    onPasskeysOpened: () -> Unit,
    onSignInsOpened: () -> Unit,
    onOfferLater: () -> Unit,
    onOfferAdd: (() -> Unit)?,
    passkeys: @Composable (unfolded: Boolean) -> Unit,
    signIns: @Composable (unfolded: Boolean) -> Unit,
    onRefusalSeen: (AccountPlace) -> Unit = {},
    onSettingSeen: (SettingName) -> Unit = {},
) {
    val wide = isWideWindow()
    var passkeysOpen by rememberSaveable { mutableStateOf(false) }
    var signInsOpen by rememberSaveable { mutableStateOf(false) }
    // A refusal is said in the list it is about, which folds out for it, as on the site.
    val passkeysRefused = state.refusalAt(AccountPlace.Passkeys).takeUnless { offersPasskey(state) }
    val signInsRefused = state.refusalAt(AccountPlace.SignIns)
    LaunchedEffect(passkeysRefused) { if (passkeysRefused != null) passkeysOpen = true }
    LaunchedEffect(signInsRefused) { if (signInsRefused != null) signInsOpen = true }

    Column(modifier = Modifier.fillMaxWidth().testTag("account-profile")) {
        AccountHeader { HeaderLink(stringResource(R.string.nav_to_map), "account-back", onClick = onMap) }
        PersonBlock(state, onEdit)
        AccountBusyBar(state.busy)
        SectionRefusal(state.refusalAt(AccountPlace.Profile), state.answers) { onRefusalSeen(AccountPlace.Profile) }
        MotionPane(
            shown = onOfferAdd.takeIf { offersPasskey(state) },
            enter = expandVertically(Motion.pane()) + Motion.fade(),
            exit = shrinkVertically(Motion.pane()) + Motion.fadeAway(),
        ) { add ->
            PasskeyOffer(state, onLater = onOfferLater, onAdd = add, onRefusalSeen = { onRefusalSeen(AccountPlace.Passkeys) })
        }

        val account: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                // On a phone these rows follow the name with no heading, as on the site.
                if (wide) SectionHead(stringResource(R.string.account_profile_account))
                InlineRow(
                    label = stringResource(R.string.account_profile_friends),
                    tag = "profile-friends",
                    value = null,
                    onClick = onFriends,
                )
                HorizontalDivider()
                InlineRow(
                    label = stringResource(R.string.nav_stats),
                    tag = "profile-stats",
                    value = null,
                    onClick = onStats,
                )
                HorizontalDivider()
                InlineRow(
                    label = stringResource(R.string.account_field_email),
                    tag = null,
                    value = state.user.email,
                    valueTag = "account-email-address",
                    onClick = onEdit,
                )
                HorizontalDivider()
                FoldRow(
                    label = stringResource(R.string.account_passkey_title),
                    tag = "account-passkeys-open",
                    count = (state.passkeys as? Remote.Loaded)?.value?.size,
                    open = passkeysOpen,
                    folds = !wide,
                ) {
                    passkeysOpen = !passkeysOpen
                    if (passkeysOpen) onPasskeysOpened()
                }
                passkeys(wide || passkeysOpen)
                HorizontalDivider()
                FoldRow(
                    label = stringResource(R.string.account_sign_ins_title),
                    tag = "account-sign-ins-open",
                    count = (state.signIns as? Remote.Loaded)?.value?.size,
                    open = signInsOpen,
                    folds = !wide,
                ) {
                    signInsOpen = !signInsOpen
                    if (signInsOpen) onSignInsOpened()
                }
                signIns(wide || signInsOpen)
            }
        }
        val sharing: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                SectionHead(stringResource(R.string.account_settings_title))
                SharingRows(state, onSetting, onRetrySettings, inline = true, onReasonSeen = onSettingSeen)
                Measurements(state, showMeasurements, onSetting, onSettingSeen)
            }
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(40.dp), modifier = Modifier.padding(top = 18.dp)) {
                account(Modifier.weight(1f))
                sharing(Modifier.weight(1f))
            }
        } else {
            account(Modifier.fillMaxWidth().padding(top = 18.dp))
            sharing(Modifier.fillMaxWidth().padding(top = 20.dp))
        }
        Actions(enabled = !state.busy, onSignOut = onSignOut, onDelete = onDelete)
    }
}

/** Whether the offer of a passkey is on the profile: to a new account that has none yet and has not answered it. */
internal fun offersPasskey(state: AccountUiState.SignedIn): Boolean =
    state.offer == PasskeyOffer.Open && (state.passkeys as? Remote.Loaded)?.value.isNullOrEmpty()

/** The person at the foot of the band: the avatar, the name, `@username`, that the profile is private, and the pencil. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonBlock(
    state: AccountUiState.SignedIn,
    onEdit: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.Bottom,
        // No wider than this, or a short name no longer has "Private" beside it at 360 dp, as on the site.
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        // The band is 196 dp with the header's 68 inside it; the person stands at its foot.
        modifier = Modifier.fillMaxWidth().heightIn(min = 116.dp).padding(top = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(60.dp).background(MaterialTheme.colorScheme.primary, CircleShape).clearAndSetSemantics {},
        ) {
            Text(
                text = initialsOf(state.user.name),
                style = MaterialTheme.typography.titleLarge,
                fontSize = 21.sp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
        Column(verticalArrangement = Arrangement.Center, modifier = Modifier.weight(1f).heightIn(min = 60.dp)) {
            val long = state.user.name.length > 24
            Text(
                text = state.user.name,
                style = MaterialTheme.typography.headlineMedium,
                fontSize = if (long) 20.sp else 27.sp,
                lineHeight = if (long) 24.sp else 31.sp,
                modifier = Modifier.testTag("account-name").semantics { heading() },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "@${state.user.username}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 15.sp,
                    modifier = Modifier.testTag("account-username"),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    WebIcon(R.drawable.ic_web_lock_keyhole, size = 15.dp)
                    Text(stringResource(R.string.account_profile_private), style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp)
                }
            }
        }
        val edit = stringResource(R.string.account_profile_edit)
        IconButton(
            onClick = onEdit,
            enabled = !state.busy,
            // The pencil ends where the rows do, as on the site: the button's own margin reaches into the page's.
            modifier =
                Modifier
                    .padding(bottom = 8.dp)
                    .width(36.dp)
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .semantics { contentDescription = edit }
                    .testTag("account-edit-open"),
        ) {
            WebIcon(R.drawable.ic_web_pencil)
        }
    }
}

/** The one offer of a passkey (`aside.passkey-offer`), with "Not now" and the way to make one here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PasskeyOffer(
    state: AccountUiState.SignedIn,
    onLater: () -> Unit,
    onAdd: () -> Unit,
    onRefusalSeen: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp).testTag("account-passkey-offer")) {
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                WebIcon(R.drawable.ic_web_key_round, tint = MaterialTheme.colorScheme.secondary)
                Text(
                    text = stringResource(R.string.account_passkey_offer_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 19.sp,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = stringResource(R.string.account_passkey_offer_text),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                FramedButton(
                    onClick = onLater,
                    modifier = Modifier.heightIn(min = 44.dp).testTag("account-passkey-offer-later"),
                ) {
                    Text(stringResource(R.string.account_passkey_offer_later))
                }
                MainButton(
                    onClick = onAdd,
                    enabled = !state.busy,
                    modifier = Modifier.heightIn(min = 44.dp).testTag("account-passkey-offer-add"),
                ) {
                    Text(stringResource(R.string.account_passkey_add))
                }
            }
            SectionRefusal(state.refusalAt(AccountPlace.Passkeys), state.answers, onRefusalSeen)
        }
        HorizontalDivider()
    }
}

/** A heading over one half of the profile. */
@Composable
internal fun SectionHead(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontSize = 19.sp,
        modifier = Modifier.padding(vertical = 10.dp).semantics { heading() },
    )
}

/**
 * The row of a list that folds: what it lists, how many there are and a chevron that turns (`.me-fold`). Where the list is always
 * open ([folds] false) it is the list's heading and takes no press.
 */
@Composable
private fun FoldRow(
    label: String,
    tag: String,
    count: Int?,
    open: Boolean,
    folds: Boolean,
    onToggle: () -> Unit,
) {
    val turn by animateFloatAsState(if (open) 180f else 0f, Motion.small(), label = "fold")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .then(
                    if (folds) {
                        // A screen reader says whether the list is out ("expanded", "collapsed") from these actions.
                        Modifier.clickable(role = Role.Button, onClick = onToggle).semantics {
                            val press = {
                                onToggle()
                                true
                            }
                            if (open) collapse(action = press) else expand(action = press)
                        }
                    } else {
                        Modifier.semantics { heading() }
                    },
                ).testTag(tag),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        count?.let { Text("$it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (folds) {
            WebIcon(R.drawable.ic_web_chevron_down, Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 17.dp)
        }
    }
}

/** "Log out" and "Delete profile", apart from everything else. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    enabled: Boolean,
    onSignOut: () -> Unit,
    onDelete: () -> Unit,
) {
    // Its first word stands on the page's side, not the edge of its target.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().wordsAtStart().padding(top = 16.dp, bottom = 28.dp),
    ) {
        TextButton(
            onClick = onSignOut,
            enabled = enabled,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
            modifier = Modifier.testTag("account-logout"),
        ) {
            Text(stringResource(R.string.account_profile_logout), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        }
        TextButton(
            onClick = onDelete,
            enabled = enabled,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.testTag("account-delete"),
        ) {
            Text(stringResource(R.string.account_profile_delete), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        }
    }
}
