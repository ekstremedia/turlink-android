package no.turlink.app.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import no.turlink.app.R
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton

/**
 * The screen that deletes the account (`account-delete-page`): what is lost, and the password that
 * confirms it (`docs/app-api.md`, "Delete the account"). Nothing is sent until the final button,
 * and nothing is removed from the device unless the server did delete the account.
 *
 * A GPX export of the device's originals is offered before the password (R24, `account-export-before-delete`): the file is
 * written where the person chooses, and nothing of it is sent anywhere.
 */
@Composable
internal fun DeleteAccountContent(
    state: AccountUiState.SignedIn,
    onDelete: (password: String) -> Unit,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    header: @Composable () -> Unit = {},
    onRefusalSeen: () -> Unit = {},
) {
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember { mutableStateOf("") }
    val canSubmit = !state.busy && password.isNotEmpty()

    AccountForm(tag = "account-delete-page", header = header) {
        AccountHeading(
            title = stringResource(R.string.account_delete_title),
            intro = stringResource(R.string.account_delete_text),
            tag = "account-delete-title",
        )
        // The originals of this device as one GPX file, before the account and what the device holds for it are gone (R24).
        Text(
            text = stringResource(R.string.map_export_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FramedButton(
            onClick = onExport,
            modifier = Modifier.accountButton().testTag("account-export-before-delete"),
        ) {
            Text(stringResource(R.string.account_export_before_delete))
        }
        Text(
            text = stringResource(R.string.account_delete_confirm_password),
            style = MaterialTheme.typography.bodyLarge,
        )
        Column {
            AccountField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(R.string.account_field_password),
                tag = "account-delete-password",
                kind = FieldKind.Password,
                icon = R.drawable.ic_web_lock_keyhole,
                last = true,
                onDone = { if (canSubmit) onDelete(password) },
            )
            AccountBusyBar(state.busy, over = FormGap)
            // Only what this form was answered: a list on the profile has its own place for a refusal.
            AccountMessageLine(
                state.message.takeIf { state.messageAt == AccountPlace.Profile },
                over = FormGap,
                onSeen = onRefusalSeen,
            )
        }

        MainButton(
            onClick = { onDelete(password) },
            enabled = canSubmit,
            danger = true,
            modifier = Modifier.accountButton().testTag("account-delete-confirm"),
        ) {
            Text(stringResource(R.string.account_profile_delete), fontWeight = FontWeight.Bold)
        }
        TextButton(
            onClick = onCancel,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
            modifier = Modifier.accountButton().testTag("account-delete-cancel"),
        ) {
            Text(stringResource(R.string.account_cancel))
        }
    }
}
