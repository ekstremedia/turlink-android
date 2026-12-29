package no.turlink.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.ApiResult
import no.turlink.app.account.RegistrationApproval
import no.turlink.app.account.RegistrationTerms
import no.turlink.app.account.suggestedUsername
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
    onRegister: (name: String, username: String, email: String, password: String, approval: RegistrationApproval) -> Unit,
    onLogin: () -> Unit,
    loadTerms: suspend () -> ApiResult<RegistrationTerms>,
    language: String,
    onTerms: () -> Unit,
    onPrivacy: () -> Unit,
    suggest: suspend (String) -> String? = { null },
    isCurrent: () -> Boolean = { true },
    header: @Composable () -> Unit = {},
) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var usernameEdited by rememberSaveable { mutableStateOf(false) }
    var nameFocused by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var email by rememberSaveable { mutableStateOf("") }
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    // Fetch again after a refusal. A different language, version or a server refusal of the agreement requires a new choice.
    var acceptedVersion by remember(language) { mutableStateOf<String?>(null) }
    var requirements by remember(language, retry, state.completedAttempts) { mutableStateOf<ApiResult<RegistrationTerms>?>(null) }
    LaunchedEffect(language, retry, state.completedAttempts) {
        val latest = loadTerms()
        if (state.message == AccountMessage.Terms || (latest as? ApiResult.Ok)?.value?.version != acceptedVersion) {
            acceptedVersion = null
        }
        requirements = latest
    }
    val terms = (requirements as? ApiResult.Ok)?.value
    val failure = requirements?.let(AccountMessage::of)

    // A fast blur can precede the terms response. Check at most once, only on a site that offers the lookup.
    LaunchedEffect(pending, terms?.usernameSuggestions, state.busy, isCurrent()) {
        val candidate = pending ?: return@LaunchedEffect
        if (terms == null) return@LaunchedEffect
        if (terms.usernameSuggestions && !state.busy && isCurrent()) {
            val alternative = suggest(candidate)
            if (alternative != null && pending == candidate && !usernameEdited && username == candidate && isCurrent()) {
                username = alternative
            }
        }
        pending = null
    }

    // The keyboard can deliver Done just after the checkbox changed, before a new composition.
    fun approval(): RegistrationApproval? {
        if (state.busy || name.isBlank() || username.isBlank() || email.isBlank() || password.isEmpty()) return null
        return terms?.approve(language, accepted = terms.version == acceptedVersion)
    }

    fun submit() {
        if (!isCurrent()) return
        val approved = approval() ?: return
        pending = null
        onRegister(name, username, email, password, approved)
    }

    AccountForm(tag = "account-register", header = header) {
        AccountHeading(
            title = stringResource(R.string.account_register_title),
            intro = stringResource(R.string.account_register_intro),
            tag = "account-register-title",
        )
        AccountField(
            value = name,
            onValueChange = {
                pending = null
                name = it
            },
            label = stringResource(R.string.account_field_name),
            tag = "account-field-name",
            kind = FieldKind.Name,
            modifier =
                Modifier.onFocusChanged { focus ->
                    if (nameFocused && !focus.isFocused && !usernameEdited && username.isEmpty() && isCurrent()) {
                        username = suggestedUsername(name)
                        pending = username.takeIf { it.isNotEmpty() }
                    }
                    nameFocused = focus.isFocused
                },
            icon = R.drawable.ic_web_user_round,
            placeholder = stringResource(R.string.account_placeholder_name),
        )
        AccountField(
            value = username,
            onValueChange = {
                // Clearing the field is also a choice, including after a configuration change.
                pending = null
                usernameEdited = true
                username = it
            },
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
            AccountBusyBar(state.busy || requirements == null, over = FormGap)
            AccountMessageLine(failure ?: state.message, over = FormGap)
        }

        if (failure != null) {
            TextButton(
                onClick = { retry++ },
                modifier = Modifier.testTag("account-terms-retry"),
            ) { Text(stringResource(R.string.account_retry)) }
        }
        terms?.version?.let { version ->
            TermsAndPrivacy(
                version = version,
                accepted = acceptedVersion == version,
                enabled = !state.busy,
                onAccept = { accepted -> acceptedVersion = if (accepted) version else null },
                onTerms = onTerms,
                onPrivacy = onPrivacy,
            )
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
            onClick = ::submit,
            enabled = approval() != null,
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

/** Open the site's localized legal notices without changing the agreement. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TermsAndPrivacy(
    version: String,
    accepted: Boolean,
    enabled: Boolean,
    onAccept: (Boolean) -> Unit,
    onTerms: () -> Unit,
    onPrivacy: () -> Unit,
) {
    Column {
        FlowRow {
            TextButton(onClick = onTerms, modifier = Modifier.testTag("account-terms")) {
                Text(stringResource(R.string.nav_about_terms))
            }
            TextButton(onClick = onPrivacy, modifier = Modifier.testTag("account-privacy")) {
                Text(stringResource(R.string.nav_about_privacy))
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("account-terms-accept")
                    .toggleable(value = accepted, enabled = enabled, role = Role.Checkbox, onValueChange = onAccept),
        ) {
            Checkbox(checked = accepted, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(end = 12.dp))
            Text(stringResource(R.string.legal_accept, version), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
