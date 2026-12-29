package no.turlink.app.ui.account

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import no.turlink.app.BuildConfig
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountPlace
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.CredentialManagerPasskeyClient
import no.turlink.app.account.PasskeyClient
import no.turlink.app.i18n.AppLocale
import no.turlink.app.links.openIfAvailable
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.ScreenSlides
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.keptWhile
import no.turlink.app.ui.rememberSlides
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.TurLinkForestTheme

/** The places of the account area besides its first screen, which is the login or the profile. */
internal enum class AccountPage { Root, Register, Edit, Delete }

/**
 * The page to show after the session changed side. [wasSignedIn] is what was seen last (saved with
 * the page, so it survives a turn of the screen and a killed process) and [signedIn] what is seen
 * now; both are null while the stored login is still being read.
 *
 * A login, a logout or a deleted account starts again at the first screen. Not knowing yet (the
 * start after the process was killed) is not a logout: the saved page is kept, and the first answer
 * only says which side it was on.
 */
internal fun pageAfterSessionChange(
    page: AccountPage,
    wasSignedIn: Boolean?,
    signedIn: Boolean?,
): AccountPage = if (signedIn != null && wasSignedIn != null && signedIn != wasSignedIn) AccountPage.Root else page

/**
 * The account area: the login (or the registration) when nobody is signed in, otherwise the profile
 * with its edit and delete screens. Drawn as the site's account pages are ([TurLinkForestTheme]).
 *
 * This is the one place that touches the activity, for the passkey sheet. The screens it shows are
 * plain functions of [AccountUiState] and the callbacks given here. [isCurrent] checks the live
 * destination in case an action arrives after Back or an incoming link but before recomposition.
 */
@Composable
fun AccountScreen(
    viewModel: AccountViewModel,
    onBack: () -> Unit,
    onExport: () -> Unit,
    isCurrent: () -> Boolean = { true },
    onOpenFriends: () -> Unit = {},
    onStats: () -> Unit = {},
    showMeasurements: Boolean = false,
    /** What makes a passkey on this device; the sheet needs the activity, and a test has no sheet. */
    passkeyClient: (Activity) -> PasskeyClient = ::CredentialManagerPasskeyClient,
) {
    val live by viewModel.state.collectAsStateWithLifecycle()
    // A sign-in leaves for the map: what is on its way out keeps what it showed.
    val state = keptWhile(live, !LocalInFront.current)
    val activity = LocalActivity.current
    val passkeys = remember(activity) { activity?.let(passkeyClient) }
    var page by rememberSaveable { mutableStateOf(AccountPage.Root) }
    // Registration and Back can both run before Compose draws either page.
    var loginVisit by remember { mutableIntStateOf(0) }

    /** Moves to [target] and takes the last line off the screen: a refusal is about the screen it came from. */
    fun go(target: AccountPage) {
        viewModel.clearMessage()
        if (target == AccountPage.Register) loginVisit++
        page = target
    }

    // Whatever page was open, a login, a logout or a deleted account starts again at the first screen.
    // `null` while the stored login is still being read: that is not "signed out", and after the
    // process was killed the saved page must survive it. What was seen last is saved with the page.
    val signedIn: Boolean? =
        when (state) {
            AccountUiState.Starting -> null
            is AccountUiState.SignedOut -> false
            is AccountUiState.SignedIn -> true
        }
    var wasSignedIn: Boolean? by rememberSaveable { mutableStateOf(signedIn) }
    LaunchedEffect(signedIn) {
        page = pageAfterSessionChange(page, wasSignedIn, signedIn)
        if (signedIn != null) wasSignedIn = signedIn
    }
    // The profile says how many passkeys and devices there are, so both lists are read when it opens: again after a way back.
    LaunchedEffect(page, signedIn) {
        if (page == AccountPage.Root && signedIn == true) {
            viewModel.loadPasskeys()
            viewModel.loadSignIns()
        }
    }
    LaunchedEffect(signedIn) { if (signedIn == false) viewModel.askAboutPasswordReset() }
    val offersPasswordReset by viewModel.offersPasswordReset.collectAsStateWithLifecycle()
    // A saved profile goes back to the profile, where the line says so.
    val saved = (state as? AccountUiState.SignedIn)?.message == AccountMessage.ProfileSaved
    LaunchedEffect(saved) { if (saved && page == AccountPage.Edit) page = AccountPage.Root }
    BackHandler(enabled = page != AccountPage.Root) { go(AccountPage.Root) }
    val context = LocalContext.current
    val language = AppLocale.of(LocalConfiguration.current).tag
    val openInBrowser =
        remember(context) {
            { address: String ->
                // A phone without a browser stays where it is.
                context.openIfAvailable(Intent(Intent.ACTION_VIEW, address.toUri()))
            }
        }
    val openPasswordReset = { openInBrowser(ApiEndpoint.passwordResetUrl(BuildConfig.API_BASE_URL, language)) }
    // Only the address of the page: the browser's own login is what it is changed with (nothing of this one travels there).
    val openPasswordChange = { openInBrowser(ApiEndpoint.profileEditUrl(BuildConfig.API_BASE_URL, language)) }
    // Password forms and a person's details: not in the recent-apps overview.
    SecureWindow()

    // Kept above the pages, so that Back from one finds the first screen where it was left.
    val rootScroll = rememberScrollState()
    // What is shown, worked out here and not only by the effect above: a login or a logout must not move to a page of the old side first.
    val pages =
        rememberSlides(
            Paged(pageAfterSessionChange(page, wasSignedIn, signedIn), state, loginVisit),
            key = { it.page.ordinal },
            depth = { if (it.page == AccountPage.Root) 0 else 1 },
        )
    TurLinkForestTheme {
        // Above the pages: two of them are on the screen during a slide.
        val photo = rememberLandPhoto(LocalLook.current.land)
        ScreenSlides(
            slides = pages,
            modifier = Modifier.fillMaxSize(),
        ) { shown ->
            val scroll = if (shown.page == AccountPage.Root) rootScroll else rememberScrollState()
            // The page as it is at the press, not as drawn: Back can follow a move before the new page is composed.
            val back = { if (page != AccountPage.Root) go(AccountPage.Root) else onBack() }
            val header: @Composable () -> Unit = { AccountHeader(onBack = back) }
            val signedInState = shown.state as? AccountUiState.SignedIn
            val profile = signedInState != null && shown.page == AccountPage.Root
            AccountFrame(
                land =
                    when {
                        profile -> Land.Band
                        signedInState == null && shown.page != AccountPage.Register -> Land.Login
                        else -> Land.Panel
                    },
                photo = photo,
                scroll = scroll,
                floating = {
                    if (profile) {
                        AccountToast(
                            // Refusals are said in the page, at their section, where they cover no button.
                            message = signedInState.notice,
                            saves = signedInState.saves,
                            onNoticeShown = viewModel::clearNotice,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                },
            ) {
                when (val current = shown.state) {
                    // The stored login is read in a few milliseconds; an empty screen beats a flash of the form.
                    AccountUiState.Starting -> header()
                    is AccountUiState.SignedOut ->
                        if (shown.page == AccountPage.Register) {
                            RegisterContent(
                                state = current,
                                onRegister = { name, username, email, password, approval ->
                                    if (isCurrent() && page == AccountPage.Register && shown.visit == loginVisit) {
                                        viewModel.register(name, username, email, password, approval)
                                    }
                                },
                                loadTerms = viewModel::registrationTerms,
                                language = language,
                                onTerms = { openInBrowser(ApiEndpoint.termsUrl(BuildConfig.API_BASE_URL, language)) },
                                onPrivacy = { openInBrowser(ApiEndpoint.privacyUrl(BuildConfig.API_BASE_URL, language)) },
                                onLogin = { go(AccountPage.Root) },
                                header = header,
                            )
                        } else {
                            val visit = shown.visit
                            SignInContent(
                                state = current,
                                onPasskey = passkeys?.let { client -> { viewModel.signInWithPasskey(client) } },
                                onPassword = viewModel::signInWithPassword,
                                onRegister = { go(AccountPage.Register) },
                                onForgot = openPasswordReset.takeIf { offersPasswordReset },
                                visit = visit,
                                isCurrent = { isCurrent() && page == AccountPage.Root && visit == loginVisit },
                                header = { link -> AccountHeader(onBack = back, link = link) },
                            )
                        }
                    is AccountUiState.SignedIn ->
                        when (shown.page) {
                            AccountPage.Edit ->
                                EditProfileContent(
                                    state = current,
                                    onSave = viewModel::updateProfile,
                                    onCancel = { go(AccountPage.Root) },
                                    onChangePassword = openPasswordChange,
                                    header = header,
                                    onRefusalSeen = { viewModel.refusalSeen(AccountPlace.Profile) },
                                )
                            AccountPage.Delete ->
                                DeleteAccountContent(
                                    state = current,
                                    onDelete = viewModel::deleteAccount,
                                    onExport = onExport,
                                    onCancel = { go(AccountPage.Root) },
                                    header = header,
                                    onRefusalSeen = { viewModel.refusalSeen(AccountPlace.Profile) },
                                )
                            else ->
                                SignedInContent(
                                    state = current,
                                    onMap = back,
                                    onEdit = { go(AccountPage.Edit) },
                                    onFriends = onOpenFriends,
                                    onStats = onStats,
                                    showMeasurements = showMeasurements,
                                    onSignOut = viewModel::signOut,
                                    onDelete = { go(AccountPage.Delete) },
                                    onSetting = { edit ->
                                        // A field can lose focus as the old account leaves the screen.
                                        val owner = (viewModel.state.value as? AccountUiState.SignedIn)?.user?.id
                                        if (owner == current.user.id) viewModel.updateSettings(edit)
                                    },
                                    onRetrySettings = viewModel::loadAccount,
                                    onPasskeysOpened = viewModel::loadPasskeys,
                                    // A device that is logged out may still hold a passkey, and the line says so.
                                    onSignInsOpened = {
                                        viewModel.loadPasskeys()
                                        viewModel.loadSignIns()
                                    },
                                    onOfferLater = viewModel::dismissPasskeyOffer,
                                    onOfferAdd = passkeys?.let { client -> { viewModel.addPasskey(client, inOffer = true) } },
                                    passkeys = { unfolded ->
                                        PasskeysContent(
                                            state = current,
                                            onAdd = { passkeys?.let { viewModel.addPasskey(it) } },
                                            onPassword = { password -> passkeys?.let { viewModel.addPasskey(it, password) } },
                                            onPasswordCancel = viewModel::cancelPasswordAsk,
                                            onRename = viewModel::renamePasskey,
                                            onRemove = viewModel::removePasskey,
                                            onRetry = viewModel::loadPasskeys,
                                            unfolded = unfolded,
                                            onRefusalSeen = { viewModel.refusalSeen(AccountPlace.Passkeys) },
                                        )
                                    },
                                    signIns = { unfolded ->
                                        SignInsContent(
                                            state = current,
                                            onEnd = viewModel::endSignIn,
                                            onEndOthers = viewModel::endOtherSignIns,
                                            onRetry = viewModel::loadSignIns,
                                            unfolded = unfolded,
                                            onRefusalSeen = { viewModel.refusalSeen(AccountPlace.SignIns) },
                                        )
                                    },
                                    onRefusalSeen = viewModel::refusalSeen,
                                    onSettingSeen = viewModel::settingSeen,
                                )
                        }
                }
            }
        }
    }
}

/** What one page of the account area is shown with: a page on its way out keeps it. Holds no password and is never saved. */
private data class Paged(
    val page: AccountPage,
    val state: AccountUiState,
    /** Which visit of the login form this is. */
    val visit: Int,
)
