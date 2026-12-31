package no.turlink.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillManager
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountViewModel
import no.turlink.app.contributions.ContributionModel
import no.turlink.app.contributions.ContributionScreen
import no.turlink.app.i18n.AppLocale
import no.turlink.app.links.LinkRequests
import no.turlink.app.links.SiteLink
import no.turlink.app.map.Appearance
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.RecentActivity
import no.turlink.app.sync.forwardVerdicts
import no.turlink.app.ui.account.AccountScreen
import no.turlink.app.ui.map.ExportHost
import no.turlink.app.ui.map.MapScreen
import no.turlink.app.ui.map.MapScreenModel
import no.turlink.app.ui.settings.SettingsPage
import no.turlink.app.ui.settings.SettingsScreen
import no.turlink.app.ui.social.FlyoverScreen
import no.turlink.app.ui.social.FlyoverTarget
import no.turlink.app.ui.social.FriendsInSight
import no.turlink.app.ui.social.FriendsScreen
import no.turlink.app.ui.social.InSight
import no.turlink.app.ui.social.ShareScreen
import no.turlink.app.ui.social.SharedTripScreen
import no.turlink.app.ui.social.SocialViewModel
import no.turlink.app.ui.stats.StatsScreen
import no.turlink.app.ui.theme.LocalAppDark
import no.turlink.app.ui.theme.LocalStatusGround
import no.turlink.app.ui.theme.StatusGround

/**
 * The app's screens. None needs a navigation library yet (docs/decisions.md D11): the map is the first screen (decision 34), and its
 * menu leads to the account, the settings and the friends; a trip's menu to its share sheet and its flyover; a link of the site to the
 * trip it points to. What a screen is about (a trip, a share code) is held by [SocialViewModel], never in saved state.
 */
internal enum class Screen { Map, Account, Settings, Friends, Share, SharedLink, Flyover, Stats, Contributions }

/** Back and incoming trip links can both abandon a login without submitting its password. */
internal fun Screen.cancelAbandonedLogin(
    target: Screen,
    account: AccountUiState,
    autofill: AutofillManager?,
) {
    if (this == Screen.Account && target != Screen.Account && account is AccountUiState.SignedOut) {
        autofill?.cancel()
    }
}

/** What a change of the session asks of the shell (D41). */
internal enum class SessionAsk {
    /** Nothing: the person is where they are, and no welcome is owed. */
    Nothing,

    /** Say the welcome on the map, which is already in front. */
    Welcome,

    /** Close the account screen, show the map and say the welcome. */
    OpenMapAndWelcome,
}

/**
 * Which side of a sign-in the account is on, for [askAfterSessionChange]: null while the stored login is still being read. A new
 * account has not arrived while its offer of a passkey is on the profile (D64): the map and the welcome come when it is answered.
 */
internal fun arrivedSide(account: AccountUiState): Boolean? =
    when (account) {
        AccountUiState.Starting -> null
        is AccountUiState.SignedOut -> false
        is AccountUiState.SignedIn -> !account.passkeyOffer
    }

/**
 * Whether the offer of a passkey is waiting where the person is not: they left the account screen, or had left it before the new
 * account's answer came. The offer is made once, there, so it is then answered.
 */
internal fun offerLeftBehind(
    account: AccountUiState,
    screen: Screen,
): Boolean = screen != Screen.Account && (account as? AccountUiState.SignedIn)?.passkeyOffer == true

/**
 * What a change of the session asks for. [wasSignedIn] is the side seen last (saved with the screen, so a rotation or a killed process
 * does not make a stored login look new) and [signedIn] the side now; both are null while the stored login is still being read.
 *
 * Only a change from signed out to signed in is a sign-in, since a stored login goes from unknown to signed in and a profile edit stays
 * signed in. It is welcomed on the map, and moves there only from the account screen, where the form was: on any other screen
 * (a trip link arrived meanwhile) the person is left alone, and since the answer is read once, no welcome comes later either.
 */
internal fun askAfterSessionChange(
    wasSignedIn: Boolean?,
    signedIn: Boolean?,
    screen: Screen,
): SessionAsk =
    when {
        wasSignedIn != false || signedIn != true -> SessionAsk.Nothing
        screen == Screen.Account -> SessionAsk.OpenMapAndWelcome
        screen == Screen.Map -> SessionAsk.Welcome
        else -> SessionAsk.Nothing
    }

/**
 * Which screens show what is read of others, and so when it is asked for: friends' walks while the map or the friends screen is in
 * front (D70), recent activity while the friends screen, its one place, is (D73).
 */
@Composable
internal fun SocialInSight(
    live: LiveFriends,
    activity: RecentActivity,
    screen: Screen,
) {
    FriendsInSight(live, shown = screen == Screen.Map || screen == Screen.Friends)
    InSight(activity, shown = screen == Screen.Friends, use = activity::use)
}

/**
 * Root Jetpack Compose shell for TurLink: the map, and the account and settings screens opened from its menu.
 *
 * Exposes `testTagsAsResourceId = true` at the root so `scripts/emu.sh ui`,
 * `scripts/emu.sh tap --id`, and Maestro flows inspect deterministic `id=` handles.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TurLinkApp() {
    val activeLocale = AppLocale.of(LocalConfiguration.current)
    // One account and one map for the whole activity: the map shows who is signed in, the others act.
    val accountViewModel: AccountViewModel = viewModel(factory = AccountViewModel.Factory)
    val mapModel: MapScreenModel = viewModel()
    val social: SocialViewModel = viewModel()
    val contributions: ContributionModel = viewModel()
    val account by accountViewModel.state.collectAsStateWithLifecycle()
    val signedInOwner = (account as? AccountUiState.SignedIn)?.let { Owners.account(it.user.id) }
    val autofill = LocalAutofillManager.current
    val mapUi by mapModel.ui.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.Map) }
    // How deep the screen in front lies: a move to a lower one is a way back, and slides the other way (R43).
    var depth by rememberSaveable { mutableIntStateOf(0) }
    // Moves each time the friends, a share sheet or a link's trip is opened anew: one that is asked for while the last of its kind is
    // still there (a second link, or a press on the map beside a sheet on its way out) is another screen.
    var visits by rememberSaveable { mutableIntStateOf(0) }
    var statsFrom by rememberSaveable { mutableStateOf(Screen.Map) }
    var showMeasurements by rememberSaveable { mutableStateOf(false) }
    // Where the flyover and the shared trip go back to: the screen they were opened from.
    var flyoverFrom by rememberSaveable { mutableStateOf(Screen.Map) }
    // A zone is placed on the map, and the person goes back to the settings from where it was asked for.
    var backToSettings by rememberSaveable { mutableStateOf(false) }
    // The settings' own page: the overview from the menu, and the zones' again after one was placed.
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.OVERVIEW) }

    // Ending a friendship on the friends screen empties what the map kept of friends' trips (D35).
    SideEffect { social.onFriendGone = { mapModel.forgetFriends() } }

    SocialInSight(mapModel.live, mapModel.activity, screen)

    // The upload's verdicts on the login go to the one writer of it (D14, D15): a refused token signs out, a deleted account erases.
    LaunchedEffect(accountViewModel) { forwardVerdicts(RecordingGraph.syncEvents, accountViewModel) }

    /**
     * Moves to [target]. A status line is about the screen it came from: it does not follow the person. The new screen slides in over
     * the old one, or on a way [back] (the map always is one) the old one slides out.
     */
    fun open(
        target: Screen,
        back: Boolean = target == Screen.Map,
    ) {
        if (target != Screen.Contributions) contributions.close()
        screen.cancelAbandonedLogin(target, accountViewModel.state.value, autofill)
        accountViewModel.clearMessage()
        if (target != screen) depth += if (back) -1 else 1
        showMeasurements = screen == Screen.Stats && target == Screen.Account && !back
        if (target == Screen.Stats) {
            statsFrom = screen
            visits++
        }
        screen = target
    }

    /** Opens the friends screen anew: nothing of an earlier visit, or of another account's, is on it. */
    fun openFriends() {
        social.freshFriends()
        mapModel.activity.fresh()
        visits++
        open(Screen.Friends)
    }

    // Leaving an account, and "Remove everything", empty what the map holds; a map kept behind a screen is then thrown away.
    LaunchedEffect(account) {
        if (account !is AccountUiState.Starting) social.retainShareFor(signedInOwner)
        mapModel.sessionNow(account, mapCovered = screen != Screen.Map)
    }
    val emptied by mapModel.emptied.collectAsStateWithLifecycle()

    // A sign-in (password or passkey, and a new account once its offer of a passkey is answered) ends on the map with the welcome (D41,
    // `map-note-welcome`). It is read from the
    // state, not from an event: an event would be lost while the passkey sheet has the screen. What was seen last is saved, so a stored
    // login at start, a rotation and a restored process all say nothing.
    val signedIn: Boolean? = arrivedSide(account)
    val offerLeft = offerLeftBehind(account, screen)
    LaunchedEffect(offerLeft) { if (offerLeft) accountViewModel.dismissPasskeyOffer() }
    var wasSignedIn: Boolean? by rememberSaveable { mutableStateOf(signedIn) }
    LaunchedEffect(signedIn) {
        val ask = askAfterSessionChange(wasSignedIn, signedIn, screen)
        if (signedIn != null) wasSignedIn = signedIn
        if (ask == SessionAsk.Nothing) return@LaunchedEffect
        val user = (accountViewModel.state.value as? AccountUiState.SignedIn)?.user ?: return@LaunchedEffect
        if (ask == SessionAsk.OpenMapAndWelcome) open(Screen.Map)
        mapModel.welcome(user.firstName())
    }

    // A link of the site opened the app (R28): it was taken from an intent that anyone can send. What it points to is shown
    // whatever screen the person was on, and with or without an account.
    LaunchedEffect(Unit) {
        LinkRequests.links.collect { link ->
            // Whatever screen it came over: what that screen held goes as Back would drop it, a link's code too.
            social.takeSiteLink(link)
            when (link) {
                is SiteLink.Trip -> {
                    mapModel.takeSiteLink(link)
                    visits++
                    if (screen == Screen.SharedLink) depth++
                    open(Screen.SharedLink)
                }
                is SiteLink.View -> {
                    open(Screen.Map)
                    mapModel.takeSiteLink(link)
                }
            }
        }
    }

    LaunchedEffect(mapUi.placing) {
        if (mapUi.placing == null && backToSettings && screen == Screen.Map) {
            backToSettings = false
            open(Screen.Settings)
        }
    }

    ExportHost(mapModel)

    // The chosen look (System, Light or Dark) is the whole app's: the map, Settings, Account, and the system bars' icons.
    val deviceSettings by mapModel.settings.collectAsStateWithLifecycle()
    val dark = Appearance.dark(deviceSettings.theme, isSystemInDarkTheme())
    val statusGround = remember { StatusGround() }
    val darkStatus = statusGround.dark ?: dark
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkStatus
            isAppearanceLightNavigationBars = !dark
        }
    }

    // What the screen in front is shown with. A process that was recreated has lost what a screen was about (the sheet's trip, a link's
    // code): the map is shown, and nothing slides.
    val front: Pair<Shown, About>? =
        when (screen) {
            Screen.Map, Screen.Account, Screen.Settings -> Shown(screen, depth) to About()
            Screen.Contributions ->
                contributions.session?.takeIf { it.owner == signedInOwner }?.let {
                    Shown(screen, depth, visits) to About(contribution = it)
                }
            Screen.Stats -> if (account is AccountUiState.SignedIn) Shown(screen, depth, visits) to About() else null
            Screen.Friends -> Shown(screen, depth, visits) to About(friends = social.friends)
            Screen.Share ->
                social.shareTarget?.forOwner(signedInOwner)?.let {
                    Shown(screen, depth, visits) to About(share = it, shares = social.shares(it))
                }
            Screen.SharedLink -> social.sharedCode?.let { Shown(screen, depth, visits) to About(code = it) }
            Screen.Flyover -> social.flyover?.let { Shown(screen, depth) to About(flyover = it) }
        }
    val lost = front == null
    LaunchedEffect(lost) { if (lost) open(Screen.Map) }

    CompositionLocalProvider(LocalAppDark provides dark, LocalStatusGround provides statusGround) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true },
        ) {
            AppStage(
                shown = front?.first ?: Shown(Screen.Map, depth),
                about = front?.second ?: About(),
                emptied = emptied,
                map = { onDrawn ->
                    MapScreen(
                        model = mapModel,
                        account = account,
                        onOpenAccount = { open(Screen.Account) },
                        onOpenSettings = {
                            settingsPage = SettingsPage.OVERVIEW
                            open(Screen.Settings)
                        },
                        onLogout = accountViewModel::signOut,
                        onOpenFriends = ::openFriends,
                        onOpenStats = { open(Screen.Stats) },
                        onContribution = { trip, edit ->
                            if (signedInOwner != null) {
                                contributions.start(signedInOwner, trip, edit)
                                visits++
                                open(Screen.Contributions)
                            }
                        },
                        onShareTrip = { uuid, title ->
                            if (signedInOwner != null) {
                                social.shareTarget = SocialViewModel.ShareTarget(uuid, title, signedInOwner)
                                visits++
                                open(Screen.Share)
                            }
                        },
                        onOpenPage = { uuid, _ ->
                            social.flyover = FlyoverTarget.Own(uuid)
                            flyoverFrom = Screen.Map
                            open(Screen.Flyover)
                        },
                        onDrawn = onDrawn,
                    )
                },
            ) { here, about ->
                when (here.screen) {
                    // The map is not one of the screens over itself.
                    Screen.Map -> Unit
                    Screen.Contributions ->
                        about.contribution?.takeIf { it.owner == signedInOwner }?.let {
                            ContributionScreen(it, activeLocale.tag) { if (screen == Screen.Contributions) open(Screen.Map) }
                        }
                    Screen.Friends -> {
                        // Back to the map; its menu's counts are read again there, for what was answered meanwhile.
                        val leave = {
                            // A friend's walk still on its way does not move a map the person went back to on their own.
                            mapModel.live.cancelShow()
                            mapModel.refreshBadges()
                            open(Screen.Map)
                        }
                        about.friends?.let { friends ->
                            FriendsScreen(
                                model = friends,
                                presses = social.viewModelScope,
                                live = mapModel.live,
                                recent = mapModel.activity,
                                sharing = mapModel.ownSharing,
                                onShown = { if (screen == Screen.Friends) leave() },
                                onBack = leave,
                                // An answer that comes after the screen was left takes the person nowhere.
                                onSignedOut = { if (screen == Screen.Friends) open(Screen.Account) },
                            )
                        }
                    }
                    Screen.Share -> {
                        // About survives Back during the slide. A lost session must suppress that copy immediately too.
                        val target = about.share?.forOwner(signedInOwner)
                        val shares = about.shares
                        if (target != null && shares != null) {
                            ShareScreen(
                                model = shares,
                                presses = social.viewModelScope,
                                title = target.title,
                                onBack = {
                                    social.leaveShare()
                                    open(Screen.Map)
                                },
                                onOpenFriends = {
                                    social.leaveShare()
                                    openFriends()
                                },
                            )
                        }
                    }
                    Screen.SharedLink -> {
                        about.code?.let { code ->
                            SharedTripScreen(
                                code = code,
                                loader = remember { social.sharedTrips() },
                                kept = social.sharedRead(code),
                                onRead = { load -> social.keepSharedRead(code, load) },
                                onWalkSame = {
                                    // The map asks for the permission, then follows the cut trip of this code.
                                    mapModel.askWalkShared(code)
                                    social.leaveShared()
                                    open(Screen.Map)
                                },
                                onGpx = { trip ->
                                    mapModel.exportSharedGpx(code, trip.name, trip.trip.startedAtMs, trip.trip.utcOffsetS)
                                },
                                onFlyover = {
                                    social.flyover = FlyoverTarget.Link(code)
                                    flyoverFrom = Screen.SharedLink
                                    open(Screen.Flyover)
                                },
                                onBack = {
                                    social.leaveShared()
                                    open(Screen.Map)
                                },
                            )
                        }
                    }
                    Screen.Flyover -> {
                        about.flyover?.let { target ->
                            FlyoverScreen(
                                target = target,
                                viewCode = social::viewCode,
                                onClose = {
                                    social.closeFlyover()
                                    val toLink = flyoverFrom == Screen.SharedLink && social.sharedCode != null
                                    open(if (toLink) Screen.SharedLink else Screen.Map, back = true)
                                },
                            )
                        }
                    }
                    Screen.Stats -> {
                        val user = (account as? AccountUiState.SignedIn)?.user
                        if (user != null) {
                            val recorder by mapModel.recorder.collectAsStateWithLifecycle()
                            StatsScreen(
                                owner = Owners.account(user.id),
                                canReview = recorder.phase == Phase.IDLE,
                                onBack = { open(statsFrom, back = true) },
                                onMap = { open(Screen.Map) },
                                onMeasurements = { open(Screen.Account) },
                                onWalk = { uuid, finished ->
                                    open(Screen.Map)
                                    if (finished) mapModel.openWalkStats(uuid) else mapModel.openReview(uuid)
                                },
                            )
                        }
                    }
                    Screen.Account -> {
                        // A sign-in leaves for the map: the form stays as it was on its way out, not the profile it would turn into.
                        Behind(askAfterSessionChange(wasSignedIn, signedIn, screen) == SessionAsk.OpenMapAndWelcome) {
                            BackHandler { open(Screen.Map) }
                            AccountScreen(
                                viewModel = accountViewModel,
                                onBack = { open(Screen.Map) },
                                onExport = mapModel::exportAll,
                                isCurrent = { screen == Screen.Account },
                                onOpenFriends = ::openFriends,
                                onStats = { open(Screen.Stats) },
                                showMeasurements = showMeasurements,
                            )
                        }
                    }
                    Screen.Settings -> {
                        // A back press on one of the settings' pages is the settings' own (it goes to the overview first).
                        BackHandler { open(Screen.Map) }
                        SettingsScreen(
                            viewModel = accountViewModel,
                            device = mapModel,
                            activeLocale = activeLocale,
                            page = settingsPage,
                            onPage = { settingsPage = it },
                            onBack = { open(Screen.Map) },
                            onOpenAccount = { open(Screen.Account) },
                            onAddZone = {
                                backToSettings = true
                                mapModel.startPlacing()
                                open(Screen.Map)
                            },
                        )
                    }
                }
            }
        }
    }
}
