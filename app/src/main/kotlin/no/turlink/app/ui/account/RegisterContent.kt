package no.turlink.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.WebIcon

/**
 * The registration screen (`account-register`): a name, a username, an email address and a password.
 * The rules are the server's (`docs/app-api.md`, "Register"); it answers a text key for each refusal
 * and the screen shows the translated line. It stands in the site's panel under [header].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RegisterContent(
    state: AccountUiState.SignedOut,
    onRegister: (name: String, username: String, email: String, password: String) -> Unit,
    onLogin: () -> Unit,
    header: @Composable () -> Unit = {},
) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember { mutableStateOf("") }
    val canSubmit = !state.busy && name.isNotBlank() && username.isNotBlank() && email.isNotBlank() && password.isNotEmpty()
    val submit = { if (canSubmit) onRegister(name, username, email, password) }

    AccountForm(tag = "account-register", header = header) {
        AccountHeading(
            title = stringResource(R.string.account_register_title),
            intro = stringResource(R.string.account_register_intro),
            tag = "account-register-title",
        )
        AccountField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.account_field_name),
            tag = "account-field-name",
            kind = FieldKind.Name,
            icon = R.drawable.ic_web_user_round,
            placeholder = stringResource(R.string.account_placeholder_name),
        )
        AccountField(
            value = username,
            onValueChange = { username = it },
            label = stringResource(R.string.account_field_username),
            tag = "account-field-username",
            kind = FieldKind.Username,
            icon = R.drawable.ic_web_at_sign,
            placeholder = stringResource(R.string.account_placeholder_username),
        )
        AccountField(
            value = email,
            onValueChange = { email = it },
            label = stringResource(R.string.account_field_email),
            tag = "account-field-email",
            kind = FieldKind.Email,
            icon = R.drawable.ic_web_mail,
            placeholder = stringResource(R.string.account_placeholder_email),
        )
        // The bar and the line stand in one place with the last field, so that they open without a step in the spacing.
        Column {
            AccountField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(R.string.account_field_password),
                tag = "account-field-password",
                kind = FieldKind.Password,
                icon = R.drawable.ic_web_lock_keyhole,
                placeholder = stringResource(R.string.account_placeholder_new_password),
                last = true,
                onDone = { submit() },
            )
            AccountBusyBar(state.busy, over = FormGap)
            AccountMessageLine(state.message, over = FormGap)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            WebIcon(R.drawable.ic_web_shield_check, tint = MaterialTheme.colorScheme.tertiary, size = 17.dp)
            Text(
                text = stringResource(R.string.account_register_private),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MainButton(
            onClick = submit,
            enabled = canSubmit,
            modifier = Modifier.accountButton().testTag("account-submit"),
        ) {
            Text(stringResource(R.string.account_register_submit), fontWeight = FontWeight.Bold)
        }

        // One line where it fits, as on the site.
        FlowRow(
            horizontalArrangement = Arrangement.Center,
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.account_register_have_account),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onLogin,
                enabled = !state.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
                modifier = Modifier.testTag("account-login-open"),
            ) {
                Text(stringResource(R.string.nav_login))
            }
        }
    }
}
