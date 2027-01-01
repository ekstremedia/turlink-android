package no.turlink.app.ui.map

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import no.turlink.app.R
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.trips.HeatStatus
import no.turlink.app.trips.Review
import no.turlink.app.trips.ReviewTrip
import no.turlink.app.trips.Trimming
import no.turlink.app.ui.LocalInFront

/** Use the last visible area for search while the keyboard or a full panel covers the map. */
@Composable
internal fun FinderCoverage(
    visible: Boolean,
    rooms: FootRoom,
    bars: MapBars,
    ui: MapUi,
    report: (Int) -> Unit,
) {
    val height =
        with(LocalDensity.current) {
            if (visible && ui.finder && !ui.coversMap()) (rooms.sheetHeight(ui, fontScale) + FootMargin + bars.bare).roundToPx() else null
        }
    LaunchedEffect(height) { height?.let(report) }
}

/** Back always goes to the foremost control, including a pending report pin. */
@Composable
internal fun routeBackSteps(
    model: MapScreenModel,
    ui: MapUi,
    wide: Boolean,
    pairOpen: Boolean,
    reviewing: Boolean,
    trimming: Boolean,
): Modifier {
    val placing = ui.placing != null
    val full = ui.fullscreen
    // Full screen goes before what it has taken away (R38). A zone's controls it has not taken, so while one is placed full screen
    // stays: a finder, list or review hidden under those controls is still closed first, then the placing.
    val liveState = model.live.state.collectAsState()
    val friendOpen by remember { derivedStateOf { liveState.value.focusedWalk?.position != null } }
    return mapBack(
        moving = ui.routesView.selection || ui.finder,
        wide = wide,
        enabled =
            ui.menu ||
                ui.weather ||
                pairOpen ||
                friendOpen ||
                ui.finder ||
                ui.routeSelected ||
                ui.mine ||
                placing ||
                full ||
                ui.layers ||
                reviewing,
    ) {
        when {
            ui.menu -> model.setMenu(false)
            ui.layers -> model.setLayers(false)
            pairOpen -> model.closePair()
            // The forecast panel closes where Escape closes it on the web: after the layers menu, before the rest (R38).
            ui.weather -> model.closeWeather()
            // A friend's open card, before what lies under it.
            friendOpen -> model.live.dismiss()
            full && !placing -> model.setFullscreen(false)
            // One step back at a time: the report's wait for a press on the map, from a route to the list, and then out.
            ui.finder && model.reports.stopPicking() -> {}
            ui.finder || ui.routeSelected -> model.cards.back(wide)
            ui.mine -> model.setMine(false)
            // The trimmer goes first and cuts nothing; while the server is asked there is nothing to go back from.
            trimming -> model.trimmer.cancel()
            reviewing -> model.backReview()
            placing -> model.cancelPlacing()
        }
    }
}

/** Keep walk actions bound to this account and this exact review, even while sheets animate out. */
@Composable
internal fun reviewControls(
    model: MapScreenModel,
    actions: PaneActions,
    review: Review?,
    reviewed: ReviewTrip?,
    signedIn: Boolean,
    sameOwner: Boolean,
    reviewing: Boolean,
): ReviewActions {
    val reviewTitle = reviewed?.let { rowTitle(it.name, it.startedAtMs, it.utcOffsetS) }.orEmpty()
    val reviewActions =
        ReviewActions(
            onClose = model::closeReview,
            onProgress = model.browse::setProgress,
            onPlay = model.browse::togglePlay,
            onFollow = actions.onFollow,
            onEdit = {
                if (!signedIn) {
                    actions.onOpenAccount()
                } else if (sameOwner) {
                    reviewed?.let { actions.onContribution(it.uuid, true) }
                }
            },
            onSuggest =
                if (signedIn && sameOwner) {
                    { trip -> actions.onContribution(trip.uuid, false) }
                } else {
                    null
                },
            onRecord = {
                model.closeReview()
                actions.onRecord()
            },
            onGpx = model::exportReviewed,
            onRename = { model.askRename(TripAsk(it.uuid, it.name.orEmpty())) },
            onDelete = { model.askDelete(TripAsk(it.uuid, reviewTitle)) },
            onShare = { actions.onShareTrip(it.uuid, reviewTitle) },
            onOpenPage = { actions.onOpenPage(it.uuid, reviewTitle) },
            onTrim = { model.trim(it.uuid) },
            onStats = { model.browse.walkStats() },
        )
    if (LocalInFront.current && signedIn && sameOwner && reviewing && review?.walkStats != null) {
        WalkStatsDialog(
            review.walkStats,
            onRetry = { model.browse.walkStats() },
            onChange = { model.browse.walkStats(it) },
            onProfile = {
                model.browse.closeWalkStats()
                actions.onOpenAccount()
            },
            onClose = model.browse::closeWalkStats,
        )
    }

    return reviewActions
}

/** The list keeps its last unobstructed ground while the input method covers the map. */
@Composable
internal fun finderKeyboardVisible(): Boolean {
    val keyboard = WindowInsets.ime
    val screen = LocalDensity.current
    return remember(keyboard, screen) { derivedStateOf { keyboard.getBottom(screen) > 0 } }.value
}

/** A report, a review or recording can displace the weather panel on a phone. */
@Composable
internal fun CloseUnavailableWeather(
    model: MapScreenModel,
    open: Boolean,
    forecastGone: Boolean,
    recording: Boolean,
    wide: Boolean,
) {
    LaunchedEffect(open, forecastGone) { if (open && forecastGone) model.closeWeather() }
    // The end of a recorded walk takes the panel with it on a phone.
    var walked by remember { mutableStateOf(recording) }
    LaunchedEffect(recording) {
        if (walked && !recording && !wide) model.closeWeather()
        walked = recording
    }
}

/** The same trimming actions drive the confirmation and the controls under the review. */
@Composable
internal fun trimControls(
    model: MapScreenModel,
    trimming: Trimming?,
    language: String,
): TrimActions {
    val trimActions =
        TrimActions(
            onMove = model.trimmer::move,
            onCancel = model.trimmer::cancel,
            onAsk = model.trimmer::ask,
            onSave = model.trimmer::save,
            onRetry = model.trimmer::retry,
        )
    trimming?.takeIf { it.asking }?.let { TrimConfirmDialog(it, language, trimActions) }
    return trimActions
}

/** Keep the heat layer, prompt and read errors together in Layers (R30). */
internal fun heatControls(
    settings: DeviceSettings,
    status: HeatStatus,
    signedIn: Boolean,
    heatSignIn: Boolean,
): HeatMenu =
    HeatMenu(
        on = settings.heat && signedIn,
        friends = settings.heatFriends,
        signedIn = signedIn,
        note =
            when (status) {
                HeatStatus.TOO_WIDE -> R.string.map_layers_heat_too_wide
                HeatStatus.FAILED -> R.string.map_layers_heat_failed
                else -> null
            }.takeIf { settings.heat },
        askSignIn = heatSignIn && !signedIn,
    )
