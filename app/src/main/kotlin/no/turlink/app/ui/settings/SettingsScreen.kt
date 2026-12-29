package no.turlink.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.Remote
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.ScreenSlides
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.AccountBusyBar
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.AccountMessageLine
import no.turlink.app.ui.account.AccountToast
import no.turlink.app.ui.account.BackArrow
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.map.MapScreenModel
import no.turlink.app.ui.map.ZonesSection
import no.turlink.app.ui.rememberSlides
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.Unfolding

/** The settings and the pages behind its rows. Back from a page goes to [OVERVIEW], and from there to the map. */
enum class SettingsPage { OVERVIEW, ZONES, SENSORS, HELP, CREDITS, CHANGELOG }

/**
 * The settings screen (`map-settings`, D47): rows grouped by what they are for, each with what it is set to now. What the account holds
 * for new shares and friend requests (decision 26) is told apart from what stays on this device (decision 25), the hidden zones, the
 * sensors, the recording help and the credits have a [page] each, and the button that removes everything from this device (R23) is last.
 */
@Composable
fun SettingsScreen(
    viewModel: AccountViewModel,
    device: MapScreenModel,
    activeLocale: AppLocale,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    onBack: () -> Unit,
    onOpenAccount: () -> Unit,
    onAddZone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by device.settings.collectAsStateWithLifecycle()
    val zones by device.zones.collectAsStateWithLifecycle()
    val deviceUi by device.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { device.refresh() }
    BackHandler(enabled = page != SettingsPage.OVERVIEW) { onPage(SettingsPage.OVERVIEW) }
    // The account's settings show who is signed in, and the line of a wipe: keep them out of the recents.
    SecureWindow()

    // Kept here, above the pages, so that Back from one finds the overview where it was left.
    val overviewScroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        ScreenSlides(
            slides = rememberSlides(page, SettingsPage::ordinal, { if (it == SettingsPage.OVERVIEW) 0 else 1 }),
            modifier = Modifier.fillMaxSize(),
        ) { shown ->
            SettingsFrame(
                scroll = if (shown == SettingsPage.OVERVIEW) overviewScroll else rememberScrollState(),
                onBack = { if (shown == SettingsPage.OVERVIEW) onBack() else onPage(SettingsPage.OVERVIEW) },
            ) {
                when (shown) {
                    SettingsPage.OVERVIEW ->
                        SettingsOverview(
                            state = state,
                            activeLocale = activeLocale,
                            settings = settings,
                            zoneCount = zones.size,
                            onChangeAccount = viewModel::updateSettings,
                            onChangeDevice = device::update,
                            onRetry = viewModel::loadAccount,
                            onRemoveEverything = viewModel::removeEverything,
                            onOpen = onPage,
                            onOpenAccount = onOpenAccount,
                            onReasonSeen = viewModel::settingSeen,
                        )
                    SettingsPage.ZONES ->
                        ZonesSection(
                            zones = zones,
                            cleaningId = deviceUi.cleaning,
                            signedIn = state is AccountUiState.SignedIn,
                            onAdd = onAddZone,
                            onResize = device::resizeZone,
                            onRemove = device::deleteZone,
                            onClean = device::cleanZone,
                        )
                    SettingsPage.SENSORS -> SensorsPage(settings, device::update)
                    SettingsPage.HELP -> RecordingHelpPage()
                    SettingsPage.CREDITS -> CreditsContent()
                    SettingsPage.CHANGELOG -> ChangelogContent(activeLocale)
                }
            }
        }
        (state as? AccountUiState.SignedIn)?.let { SavedToast(it, viewModel::clearNotice) }
    }
}

/** "Saved", said at the foot of the screen as on the site: the row that was saved can be far down the page. */
@Composable
private fun BoxScope.SavedToast(
    signedIn: AccountUiState.SignedIn,
    onShown: (AccountMessage) -> Unit,
) {
    TurLinkForestTheme {
        AccountToast(
            message = signedIn.notice.takeIf { it == AccountMessage.SettingSaved },
            saves = signedIn.saves,
            onNoticeShown = onShown,
            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding(),
        )
    }
}

/** The page's surface, its back button and its scrolling. */
@Composable
private fun SettingsFrame(
    scroll: ScrollState,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    TurLinkForestTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackArrow("settings-back", onBack)
                content()
            }
        }
    }
}

/** The overview: every group and its rows. */
@Composable
internal fun SettingsOverview(
    state: AccountUiState,
    activeLocale: AppLocale,
    settings: DeviceSettings,
    zoneCount: Int,
    onChangeAccount: (SettingsPatch) -> Unit,
    onChangeDevice: ChangeDevice,
    onRetry: () -> Unit,
    onRemoveEverything: () -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onOpenAccount: () -> Unit,
    onReasonSeen: (SettingName) -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(PageGap), modifier = Modifier.testTag("map-settings")) {
        Column {
            AccountHeading(title = stringResource(R.string.map_settings_title), tag = "map-settings-title")
            StatusLines(state, onRemoveEverything)
        }

        Group(stringResource(R.string.map_settings_group_look)) {
            Where(stringResource(R.string.map_settings_device))
            PickerRow(
                label = stringResource(R.string.map_settings_language),
                options = AppLocale.entries.map { Option(it, stringResource(it.labelRes), "map-setting-language-${it.tag}") },
                current = activeLocale,
                tag = "map-setting-language",
                onPick = AppLocale::apply,
            )
            AppearanceRows(settings, onChangeDevice)
        }
        Group(stringResource(R.string.map_settings_group_sharing)) {
            Where(stringResource(R.string.map_settings_account))
            AccountRows(state, onChangeAccount, onRetry, onOpenAccount, onReasonSeen)
            Where(stringResource(R.string.map_settings_device))
            SettingRow(
                label = stringResource(R.string.map_zone_title),
                value =
                    if (zoneCount == 0) {
                        stringResource(R.string.map_settings_zones_none)
                    } else {
                        pluralStringResource(R.plurals.map_settings_zones, zoneCount, zoneCount)
                    },
                tag = "map-zones-open",
                onClick = { onOpen(SettingsPage.ZONES) },
            )
        }
        Group(stringResource(R.string.map_settings_group_recording)) {
            Where(stringResource(R.string.map_settings_device))
            RecordingRows(
                settings = settings,
                onChange = onChangeDevice,
                onOpenSensors = { onOpen(SettingsPage.SENSORS) },
                onOpenHelp = { onOpen(SettingsPage.HELP) },
            )
        }
        Group(stringResource(R.string.map_settings_group_about)) {
            SettingRow(
                label = stringResource(R.string.changelog_title),
                value = null,
                tag = "map-changelog-open",
                onClick = { onOpen(SettingsPage.CHANGELOG) },
            )
            SettingRow(
                label = stringResource(R.string.settings_credits_title),
                value = null,
                tag = "map-credits-open",
                onClick = { onOpen(SettingsPage.CREDITS) },
            )
            Text(
                text = stringResource(R.string.version_footer, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("version-footer"),
            )
        }
        HorizontalDivider()
        RemoveEverything(onRemoveEverything)
    }
}

/** What the last action on the account came to, and the way to ask again for an erase that did not finish. */
@Composable
private fun StatusLines(
    state: AccountUiState,
    onRemoveEverything: () -> Unit,
) {
    AccountBusyBar((state as? AccountUiState.SignedIn)?.busy == true, over = PageGap)
    val message = (state as? AccountUiState.SignedIn)?.message ?: (state as? AccountUiState.SignedOut)?.message
    AccountMessageLine(message, over = PageGap)
    // An erase that did not finish can be asked for again; the login is gone either way.
    Unfolding(state is AccountUiState.SignedOut && message == AccountMessage.DeviceEraseFailed) {
        FramedButton(
            onClick = onRemoveEverything,
            modifier = Modifier.padding(top = PageGap).accountButton().testTag("map-remove-all-retry"),
        ) { Text(stringResource(R.string.account_retry)) }
    }
}

/** Between the parts of the page. */
private val PageGap = 12.dp

/** Rows that belong together, under a line and a heading. */
@Composable
private fun Group(
    title: String,
    rows: @Composable () -> Unit,
) {
    Column {
        HorizontalDivider(Modifier.padding(bottom = 12.dp))
        SectionTitle(title)
        rows()
    }
}

/** Where the rows under it are kept: on the account, or on this device only. */
@Composable
private fun Where(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/** The account's settings (decision 26) in each state of having them, and the way to log in for who has none. */
@Composable
private fun AccountRows(
    state: AccountUiState,
    onChange: (SettingsPatch) -> Unit,
    onRetry: () -> Unit,
    onOpenAccount: () -> Unit,
    onReasonSeen: (SettingName) -> Unit,
) {
    when (state) {
        AccountUiState.Starting -> Unit
        is AccountUiState.SignedOut -> {
            Text(
                text = stringResource(R.string.map_settings_account_signed_out),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp).testTag("settings-signed-out"),
            )
            FramedButton(
                onClick = onOpenAccount,
                // As far from what is about this device, under it, as a row is.
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp).accountButton().testTag("settings-login"),
            ) { Text(stringResource(R.string.account_login_title)) }
        }
        is AccountUiState.SignedIn -> {
            if (state.settings is Remote.Loaded) {
                Text(
                    text = stringResource(R.string.map_settings_share_defaults),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SharingRows(state, onChange, onRetry, onReasonSeen = onReasonSeen)
        }
    }
}

/** "Remove everything from this device" (R23): last, apart from the settings, and never without the question. */
@Composable
private fun RemoveEverything(onRemoveEverything: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    FramedButton(
        onClick = { confirming = true },
        danger = true,
        modifier = Modifier.accountButton().testTag("map-remove-all"),
    ) { Text(stringResource(R.string.map_settings_remove_all)) }

    if (confirming && LocalInFront.current) {
        AppDialog(
            title = stringResource(R.string.map_settings_remove_all),
            onDismiss = { confirming = false },
            answers = {
                val yes = {
                    confirming = false
                    onRemoveEverything()
                }
                DialogAnswer(
                    stringResource(R.string.map_settings_remove_all_yes),
                    "map-remove-all-confirm",
                    yes,
                    main = true,
                    danger = true,
                )
                DialogAnswer(stringResource(R.string.account_cancel), "map-remove-all-cancel", { confirming = false })
            },
        ) {
            Text(stringResource(R.string.map_settings_remove_all_confirm))
            // The guest's favourite routes go too, and an account's do not (R23).
            Text(stringResource(R.string.map_settings_remove_all_favourites))
        }
    }
}
