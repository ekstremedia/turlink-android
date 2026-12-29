package no.turlink.app.ui.account

import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.Passkey
import no.turlink.app.account.Remote
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.KeptRows
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.fieldColors
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The passkeys on the profile (`account-passkeys`): the account's passkeys, with the buttons that add one (made on this device by
 * Credential Manager), rename one and remove one, there while the row above is [unfolded]. Adding one with a login older than ten
 * minutes asks for the password first ([onPassword]); [onPasswordCancel] puts that question away. The questions are asked whether
 * or not the list is out, since the offer of a passkey adds one too.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PasskeysContent(
    state: AccountUiState.SignedIn,
    onAdd: () -> Unit,
    onPassword: (password: String) -> Unit,
    onPasswordCancel: () -> Unit,
    onRename: (id: Long, name: String) -> Unit,
    onRemove: (id: Long) -> Unit,
    onRetry: () -> Unit,
    unfolded: Boolean = true,
    onRefusalSeen: () -> Unit = {},
) {
    // The passkey the person is renaming or removing, until the dialog is answered.
    var renaming by remember { mutableStateOf<Passkey?>(null) }
    var removing by remember { mutableStateOf<Passkey?>(null) }

    MotionPane(
        visible = unfolded,
        enter = expandVertically(Motion.pane()) + Motion.fade(),
        exit = shrinkVertically(Motion.pane()) + Motion.fadeAway(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().testTag("account-passkeys")) {
            PasskeyRows(
                passkeys = state.passkeys,
                enabled = !state.busy,
                onRename = { renaming = it },
                onRemove = { removing = it },
                onRetry = onRetry,
            )
            TextButton(
                onClick = onAdd,
                enabled = !state.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
                modifier = Modifier.wordsAtStart().testTag("account-passkey-add"),
            ) {
                WebIcon(R.drawable.ic_web_plus, Modifier.padding(end = 8.dp), size = 17.dp)
                Text(stringResource(R.string.account_passkey_add))
            }
            // Said here, at the section, unless the offer is up and says it (the site's place).
            SectionRefusal(state.refusalAt(AccountPlace.Passkeys).takeUnless { offersPasskey(state) }, state.answers, onRefusalSeen)
        }
    }

    // A dialog is a window of its own: a page on its way out takes it along at once.
    val inFront = LocalInFront.current
    state.passwordAsk?.takeIf { inFront }?.let { ask ->
        PasswordDialog(message = ask.message, busy = state.busy, onConfirm = onPassword, onCancel = onPasswordCancel)
    }
    removing?.takeIf { inFront }?.let { passkey ->
        AppDialog(
            title = stringResource(R.string.account_passkey_remove_title),
            onDismiss = { removing = null },
            answers = {
                val yes = {
                    removing = null
                    onRemove(passkey.id)
                }
                val remove = stringResource(R.string.account_passkey_remove)
                DialogAnswer(remove, "account-passkey-remove-confirm", yes, main = true, danger = true)
                DialogAnswer(stringResource(R.string.account_cancel), "account-passkey-remove-cancel", { removing = null })
            },
        ) { Text(stringResource(R.string.account_passkey_remove_text, passkey.name)) }
    }

    renaming?.takeIf { inFront }?.let { passkey ->
        var name by remember(passkey.id) { mutableStateOf(passkey.name) }
        val finish = {
            renaming = null
            onRename(passkey.id, name)
        }
        AppDialog(
            title = stringResource(R.string.account_passkey_rename),
            onDismiss = { renaming = null },
            answers = {
                val save = stringResource(R.string.account_save)
                DialogAnswer(save, "account-passkey-rename-save", finish, main = true, enabled = name.isNotBlank())
                DialogAnswer(stringResource(R.string.account_cancel), "account-passkey-rename-cancel", { renaming = null })
            },
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.account_passkey_rename_label)) },
                singleLine = true,
                shape = ButtonShape,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth().testTag("account-passkey-name").fieldAutofill(),
            )
        }
    }
}

/** "Confirm it's you": the password, asked for before a passkey is added, with the line of the last answer that was refused. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PasswordDialog(
    message: AccountMessage?,
    busy: Boolean,
    onConfirm: (password: String) -> Unit,
    onCancel: () -> Unit,
) {
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember { mutableStateOf("") }
    val submit = { if (!busy && password.isNotEmpty()) onConfirm(password) }
    AppDialog(
        title = stringResource(R.string.account_confirm_title),
        onDismiss = onCancel,
        answers = {
            val confirm = stringResource(R.string.account_confirm_submit)
            val ready = !busy && password.isNotEmpty()
            DialogAnswer(confirm, "account-passkey-password-confirm", submit, main = true, enabled = ready)
            DialogAnswer(stringResource(R.string.account_cancel), "account-passkey-password-cancel", onCancel)
        },
    ) {
        Text(stringResource(R.string.account_confirm_text))
        AccountField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.account_field_password),
            tag = "account-passkey-password",
            kind = FieldKind.Password,
            last = true,
            onDone = submit,
        )
        AccountMessageLine(message)
    }
}

/** The list of passkeys in each of its states: loading, unavailable, empty, or one row per passkey. */
@Composable
private fun PasskeyRows(
    passkeys: Remote<List<Passkey>>,
    enabled: Boolean,
    onRename: (Passkey) -> Unit,
    onRemove: (Passkey) -> Unit,
    onRetry: () -> Unit,
) {
    // None, and some, are two things in one place too: the last row fades as the words of an empty list come.
    Trading(passkeys, kind = { it::class to (it as? Remote.Loaded)?.value?.isEmpty() }) { shown ->
        when (shown) {
            Remote.Loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("passkeys-loading"))
            Remote.Unavailable ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.account_passkeys_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).testTag("passkeys-unavailable"),
                    )
                    TextButton(onClick = onRetry, modifier = Modifier.wordsAtEnd().testTag("passkeys-retry")) {
                        Text(stringResource(R.string.account_retry))
                    }
                }
            is Remote.Loaded ->
                if (shown.value.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                        Text(
                            text = stringResource(R.string.account_passkey_none),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("passkeys-empty"),
                        )
                        Text(
                            text = stringResource(R.string.account_passkey_intro),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    KeptRows(shown.value, id = { it.id }, divided = true) { passkey ->
                        PasskeyRow(
                            passkey = passkey,
                            enabled = enabled,
                            onRename = { onRename(passkey) },
                            onRemove = { onRemove(passkey) },
                        )
                    }
                }
        }
    }
}

/** One passkey: its name, when it was last used (until it has been, when it was added), and the pencil and the bin. */
@Composable
private fun PasskeyRow(
    passkey: Passkey,
    enabled: Boolean,
    onRename: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .padding(vertical = 4.dp)
                .testTag("account-passkey-${passkey.id}"),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = passkey.name, style = MaterialTheme.typography.bodyLarge)
            val dates =
                passkey.lastUsedAt?.let { stringResource(R.string.account_passkey_used, formatDate(it)) }
                    ?: listOfNotNull(
                        passkey.createdAt?.let { stringResource(R.string.account_passkey_added, formatDate(it)) },
                        stringResource(R.string.account_passkey_never_used),
                    ).joinToString(" · ")
            Text(text = dates, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The buttons have no words: a screen reader hears which passkey each is for.
        val renameLabel = stringResource(R.string.account_passkey_rename_named, passkey.name)
        val removeLabel = stringResource(R.string.account_passkey_remove_named, passkey.name)
        IconButton(
            onClick = onRename,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = renameLabel }.testTag("account-passkey-rename-${passkey.id}"),
        ) {
            WebIcon(R.drawable.ic_web_pencil, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(
            onClick = onRemove,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = removeLabel }.testTag("account-passkey-remove-${passkey.id}"),
        ) {
            WebIcon(R.drawable.ic_web_trash_2, tint = MaterialTheme.colorScheme.error)
        }
    }
}

/** A day in the app's language and the device's time zone, such as "17. des. 2026". */
@Composable
private fun formatDate(instant: Instant): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(instant, locale) {
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .withZone(ZoneId.systemDefault())
            .format(instant)
    }
}
