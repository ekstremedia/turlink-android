package no.turlink.app.ui.account

import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.account.AccountUiState
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.wordsAtEnd

/** Which action this form accepted before the next composition, including edits that abandon a submission. */
private enum class LoginAction { Idle, Password, Other }

/**
 * The login screen (`account-login`), as the site's: the e-mail address and the password in one box, the way to a forgotten
 * password, "Log in", and a passkey as the other way in under it. The way to the registration is the header's one link; [header]
 * draws the header around it.
 *
 * The password form is always there, so a device without passkeys still gets in. A new [visit]
 * clears the abandoned form even when the registration page never drew. [onForgot] opens the site's page for a forgotten password, and
 * is null while the site has none.
 */
@Composable
internal fun SignInContent(
    state: AccountUiState.SignedOut,
    onPasskey: (() -> Boolean)?,
    onPassword: (email: String, password: String) -> Boolean,
    onRegister: () -> Unit,
    onForgot: (() -> Unit)? = null,
    visit: Int = 0,
    isCurrent: () -> Boolean = { true },
    header: @Composable (link: @Composable () -> Unit) -> Unit = { it() },
) {
    var email by rememberSaveable(visit) { mutableStateOf("") }
    // Not saveable: a password must not be written into the saved instance state.
    var password by remember(visit) { mutableStateOf("") }
    val autofill = LocalAutofillManager.current
    // Close the form synchronously against queued actions. A refusal can arrive before a busy frame ever draws.
    var action by remember(visit, state.completedAttempts) { mutableStateOf(LoginAction.Idle) }
    val allowAutofill = action == LoginAction.Password || (action == LoginAction.Idle && !state.busy)

    // Done can follow a field edit before the button recomposes.
    fun canSubmit() = action == LoginAction.Idle && !state.busy && email.isNotBlank() && password.isNotEmpty()

    val submit = {
        if (canSubmit() && isCurrent()) {
            action = LoginAction.Password
            if (!onPassword(email, password)) action = LoginAction.Idle
        }
    }

    // Compose can commit when the last hinted field leaves, even if the person never submitted it.
    fun abandonPassword() {
        action = LoginAction.Other
        autofill?.cancel()
    }

    fun chooseAlternative(proceed: () -> Unit) {
        if (action != LoginAction.Idle || state.busy || !isCurrent()) return
        abandonPassword()
        proceed()
    }

    val wide = isWideWindow()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().testTag("account-login")) {
        header {
            HeaderLink(stringResource(R.string.nav_register), "account-register-open", enabled = !state.busy) {
                chooseAlternative(onRegister)
            }
        }
        Column(
            modifier =
                Modifier
                    .widthIn(max = if (wide) 400.dp else 480.dp)
                    .fillMaxWidth()
                    .padding(top = if (wide) 44.dp else 22.dp, bottom = 24.dp),
        ) {
            val size = if (wide) 60.sp else 44.sp
            Text(
                text = stringResource(R.string.account_login_title),
                style = MaterialTheme.typography.headlineLarge,
                fontSize = size,
                lineHeight = size * 1.04f,
                letterSpacing = (-0.05).em,
                modifier =
                    Modifier
                        .padding(bottom = if (wide) 30.dp else 24.dp)
                        .testTag("account-login-title")
                        .semantics { heading() },
            )

            AccountFieldGroup(
                first = {
                    AccountField(
                        value = email,
                        onValueChange = {
                            if (action == LoginAction.Password && it != email) abandonPassword()
                            email = it
                        },
                        label = stringResource(R.string.account_field_email),
                        tag = "account-field-email",
                        kind = FieldKind.Email,
                        loginHint = if (allowAutofill) ContentType.Username + ContentType.EmailAddress else null,
                        grouped = true,
                    )
                },
                second = {
                    // A new visit must also reset the editor's remembered password visibility.
                    key(visit) {
                        AccountField(
                            value = password,
                            onValueChange = {
                                if (action == LoginAction.Password && it != password) abandonPassword()
                                password = it
                            },
                            label = stringResource(R.string.account_field_password),
                            tag = "account-field-password",
                            kind = FieldKind.Password,
                            loginHint = if (allowAutofill) ContentType.Password else null,
                            last = true,
                            grouped = true,
                            onDone = { submit() },
                        )
                    }
                },
            )

            AccountBusyBar(state.busy)
            AccountMessageLine(state.message, contactEmail = state.contactEmail)

            Box(contentAlignment = Alignment.CenterEnd, modifier = Modifier.fillMaxWidth().heightIn(min = 14.dp)) {
                MotionPane(
                    shown = onForgot,
                    enter = expandVertically(Motion.pane()) + Motion.fade(),
                    exit = shrinkVertically(Motion.pane()) + Motion.fadeAway(),
                ) { open ->
                    // The form stays as it is: the person comes back to it from the browser.
                    TextButton(
                        onClick = open,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                        modifier = Modifier.wordsAtEnd().testTag("account-forgot"),
                    ) {
                        Text(stringResource(R.string.account_login_forgot), fontSize = 15.sp, fontWeight = FontWeight.Normal)
                    }
                }
            }

            MainButton(
                onClick = submit,
                enabled = canSubmit(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("account-submit"),
            ) {
                Text(stringResource(R.string.account_login_submit), fontSize = 17.sp)
            }
            TextButton(
                onClick = {
                    if (onPasskey != null) {
                        chooseAlternative { if (!onPasskey()) action = LoginAction.Idle }
                    }
                },
                enabled = !state.busy,
                shape = AccountShape,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
                modifier =
                    Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("account-login-passkey"),
            ) {
                WebIcon(R.drawable.ic_web_key_round, Modifier.padding(end = 10.dp))
                Text(stringResource(R.string.account_login_passkey), fontSize = 16.sp)
            }
        }
    }
}
