package no.turlink.app.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import no.turlink.app.R
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Unfolding

/**
 * The edit screen (`account-edit`): the name, the username and the email address, starting from what
 * the account has now. Only what changed is sent; the account's settings are on their own screen.
 * A new email address asks for the password, in a field that opens under it (`docs/app-api.md`).
 * The password itself is changed on the site: [onChangePassword] opens its page in the browser.
 */
@Composable
internal fun EditProfileContent(
    state: AccountUiState.SignedIn,
    onSave: (name: String, username: String, email: String, password: String) -> Unit,
    onCancel: () -> Unit,
    onChangePassword: () -> Unit,
    header: @Composable () -> Unit = {},
    onRefusalSeen: () -> Unit = {},
) {
    var name by rememberSaveable { mutableStateOf(state.user.name) }
    var username by rememberSaveable { mutableStateOf(state.user.username) }
    var email by rememberSaveable { mutableStateOf(state.user.email) }
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember { mutableStateOf("") }
    val newAddress = email.isNotBlank() && !email.trim().equals(state.user.email, ignoreCase = true)
    val canSubmit =
        !state.busy && name.isNotBlank() && username.isNotBlank() && email.isNotBlank() && (!newAddress || password.isNotEmpty())
    val submit = { if (canSubmit) onSave(name, username, email, password) }

    AccountForm(tag = "account-edit", header = header) {
        AccountHeading(
            title = stringResource(R.string.account_edit_title),
            intro = stringResource(R.string.account_edit_intro),
            tag = "account-edit-title",
        )
        AccountField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.account_field_name),
            tag = "account-field-name",
            kind = FieldKind.Name,
            icon = R.drawable.ic_web_user_round,
        )
        AccountField(
            value = username,
            onValueChange = { username = it },
            label = stringResource(R.string.account_field_username),
            tag = "account-field-username",
            kind = FieldKind.Username,
            icon = R.drawable.ic_web_at_sign,
        )
        // One place in the column for them all, so that the password and the lines open without a step in the spacing.
        Column {
            AccountField(
                value = email,
                onValueChange = { email = it },
                label = stringResource(R.string.account_field_email),
                tag = "account-field-email",
                kind = FieldKind.Email,
                icon = R.drawable.ic_web_mail,
                last = !newAddress,
                onDone = { submit() },
            )
            Unfolding(newAddress) {
                AccountField(
                    value = password,
                    onValueChange = { password = it },
                    label = stringResource(R.string.account_edit_password),
                    tag = "account-field-current-password",
                    kind = FieldKind.Password,
                    icon = R.drawable.ic_web_lock_keyhole,
                    modifier = Modifier.padding(top = FormGap),
                    last = true,
                    onDone = { submit() },
                )
            }
            AccountBusyBar(state.busy, over = FormGap)
            // Only what this form was answered: a list on the profile has its own place for a refusal. One that came after the form
            // was left, and has not been seen, is said here again.
            AccountMessageLine(
                state.refusalAt(AccountPlace.Profile) ?: state.message.takeIf { state.messageAt == AccountPlace.Profile },
                over = FormGap,
                onSeen = onRefusalSeen,
            )
        }

        MainButton(
            onClick = submit,
            enabled = canSubmit,
            modifier = Modifier.accountButton().testTag("account-submit"),
        ) {
            Text(stringResource(R.string.account_edit_submit), fontWeight = FontWeight.Bold)
        }
        TextButton(
            onClick = onCancel,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
            modifier = Modifier.accountButton().testTag("account-edit-cancel"),
        ) {
            Text(stringResource(R.string.account_cancel))
        }

        HorizontalDivider()
        Text(
            text = stringResource(R.string.account_change_password_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.account_change_password_in_browser),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FramedButton(
            onClick = onChangePassword,
            modifier = Modifier.accountButton().testTag("account-password-change"),
        ) {
            Text(stringResource(R.string.account_change_password_title))
        }
    }
}
