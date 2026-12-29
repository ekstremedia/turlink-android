package no.turlink.app.ui.account

import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.Remote
import no.turlink.app.account.SignIn
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.KeptRows
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** This device and the four used last (the server's order), until "Show all". */
private const val FIRST_ROWS = 5

/**
 * The signed-in devices on the profile (`account-sign-ins`), there while the row above is [unfolded]: the apps and browsers signed in
 * to the account, as on the site's profile. "Log out" on a
 * row works at once, since it only takes access away and a person who has lost a phone is in a hurry. "Log out everywhere else" keeps
 * this device, and first says how many it ends. This device has no button here: its "Log out" is the profile's, which sends first (R23).
 */
@Composable
internal fun SignInsContent(
    state: AccountUiState.SignedIn,
    onEnd: (id: String) -> Unit,
    onEndOthers: () -> Unit,
    onRetry: () -> Unit,
    unfolded: Boolean = true,
    onRefusalSeen: () -> Unit = {},
) {
    // How many "Log out everywhere else" ends, while the question is open: it must not count down behind it.
    var asked by remember { mutableIntStateOf(0) }

    MotionPane(
        visible = unfolded,
        enter = expandVertically(Motion.pane()) + Motion.fade(),
        exit = shrinkVertically(Motion.pane()) + Motion.fadeAway(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().testTag("account-sign-ins")) {
            Trading(state.signIns, kind = { it::class.java.name }) { signIns ->
                when (signIns) {
                    Remote.Loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("sign-ins-loading"))
                    Remote.Unavailable ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.account_sign_ins_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).testTag("sign-ins-unavailable"),
                            )
                            TextButton(onClick = onRetry, modifier = Modifier.wordsAtEnd().testTag("sign-ins-retry")) {
                                Text(stringResource(R.string.account_retry))
                            }
                        }
                    is Remote.Loaded -> Column { SignInRows(signIns.value, !state.busy, onEnd = onEnd, onEndOthers = { asked = it }) }
                }
            }
            SectionRefusal(state.refusalAt(AccountPlace.SignIns), state.answers, onRefusalSeen)
        }
    }

    // A dialog is a window of its own: a page on its way out takes it along at once.
    if (asked > 0 && LocalInFront.current) {
        EndOthersDialog(
            count = asked,
            onConfirm = {
                asked = 0
                onEndOthers()
            },
            onCancel = { asked = 0 },
        )
    }
}

/** The rows, and under them "Show all" and "Log out everywhere else" when there is something for them to do. */
@Composable
private fun SignInRows(
    signIns: List<SignIn>,
    enabled: Boolean,
    onEnd: (id: String) -> Unit,
    onEndOthers: (count: Int) -> Unit,
) {
    if (signIns.isEmpty()) {
        Text(
            text = stringResource(R.string.account_sign_ins_none),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("sign-ins-empty"),
        )
        return
    }
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all) signIns else signIns.take(FIRST_ROWS)
    KeptRows(shown, id = { it.id }) { signIn -> SignInRow(signIn, signIns, enabled) { onEnd(signIn.id) } }
    Unfolding(shown.size < signIns.size) {
        TextButton(onClick = { all = true }, modifier = Modifier.wordsAtStart().testTag("account-sign-ins-all")) {
            Text(stringResource(R.string.account_sign_ins_show_all, signIns.size))
        }
    }
    val others = signIns.count { !it.current }
    Unfolding(others > 0) {
        TextButton(
            onClick = { onEndOthers(others) },
            enabled = enabled,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
            modifier = Modifier.wordsAtStart().testTag("account-sign-ins-end-others"),
        ) {
            Text(stringResource(R.string.account_sign_ins_end_others))
        }
    }
}

/** One device or browser: its name, the days that tell it from the others, and its "Log out" unless it is this one. */
@Composable
private fun SignInRow(
    signIn: SignIn,
    all: List<SignIn>,
    enabled: Boolean,
    onEnd: () -> Unit,
) {
    val name = signIn.name ?: stringResource(if (signIn.isBrowser) R.string.account_browser_unknown else R.string.account_sign_ins_unnamed)
    val locale = LocalConfiguration.current.locales[0]
    val dates = remember(signIn, all, locale) { SignInDates.of(signIn, all, locale, ZoneId.systemDefault()) }
    val detail =
        listOfNotNull(
            if (signIn.current) stringResource(R.string.account_sign_ins_this_device) else null,
            dates.signedIn?.let { stringResource(R.string.account_sign_ins_signed_in, it) },
            dates.used?.let { stringResource(R.string.account_sign_ins_used, it) },
        ).joinToString(" · ")
    // Several rows have the same word on their button: a screen reader hears which device, and what is known of it.
    val endLabel = stringResource(R.string.account_sign_ins_end_named, name) + ". " + detail

    Column(modifier = Modifier.testTag("account-sign-in-${signIn.id}")) {
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(text = detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!signIn.current) {
                TextButton(
                    onClick = onEnd,
                    enabled = enabled,
                    modifier =
                        Modifier
                            .wordsAtEnd()
                            .semantics { contentDescription = endLabel }
                            .testTag("account-sign-in-end-${signIn.id}"),
                ) {
                    Text(stringResource(R.string.account_profile_logout))
                }
            }
        }
    }
}

/** "Log out everywhere else": how many it ends, and what becomes of a walk one of them is recording. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EndOthersDialog(
    count: Int,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AppDialog(
        title = stringResource(R.string.account_sign_ins_end_others),
        onDismiss = onCancel,
        answers = {
            val end = stringResource(R.string.account_profile_logout)
            DialogAnswer(end, "account-sign-ins-end-others-confirm", onConfirm, main = true, danger = true)
            DialogAnswer(stringResource(R.string.account_cancel), "account-sign-ins-end-others-cancel", onCancel)
        },
    ) {
        Text(pluralStringResource(R.plurals.account_sign_ins_others, count, count))
        Text(stringResource(R.string.account_sign_ins_recording))
    }
}

/**
 * The days a row says, as the site's list does: a browser says when it signed in, and so does any row that shares its name with another
 * (with as much of the time as tells them apart). An app with a name of its own says only its last use, or its login until it has one.
 */
internal data class SignInDates(
    val signedIn: String?,
    val used: String?,
) {
    companion object {
        /** The dates of [signIn] among [all], in the words of [locale] and the clock of [zone]. */
        fun of(
            signIn: SignIn,
            all: List<SignIn>,
            locale: Locale,
            zone: ZoneId,
        ): SignInDates {
            fun write(
                at: Instant,
                time: FormatStyle?,
            ): String =
                if (time == null) {
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                } else {
                    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, time)
                }.withLocale(locale).withZone(zone).format(at)

            val twins = all.filter { it.id != signIn.id && it.name == signIn.name && it.isBrowser == signIn.isBrowser }
            val used = signIn.lastUsedAt?.let { write(it, null) }
            if (!signIn.isBrowser && twins.isEmpty() && used != null) return SignInDates(null, used)

            val signedIn =
                signIn.createdAt?.let { at ->
                    val styles = listOf(null, FormatStyle.SHORT, FormatStyle.MEDIUM)
                    val telling =
                        styles.firstOrNull { style ->
                            twins.none {
                                it.createdAt?.let { twin -> write(twin, style) } ==
                                    write(at, style)
                            }
                        }
                    write(at, telling)
                }
            // A last use on the day of the login says nothing more.
            val sameDay = signIn.createdAt?.let { write(it, null) } == used
            return SignInDates(signedIn, used.takeUnless { sameDay })
        }
    }
}
