package no.turlink.app.ui.warnings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import no.turlink.app.R
import no.turlink.app.links.openInBrowser
import no.turlink.app.ui.account.AccountShape
import no.turlink.app.ui.map.CloseCross
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.warnings.MET_LICENCE
import no.turlink.app.warnings.MET_WARNINGS
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.said
import no.turlink.app.warnings.sourcePage

/*
 * The warnings' dialog (map-screen R52, "The whole warning", "One weather warning", "The list"). It is put in the composition
 * once, beside whatever opens it, and draws itself while its state has something open. It comes, goes and moves between its
 * views with the app's one motion, and Back returns to the list a warning was opened from before it closes.
 */

/** The dialog of [state]. A link leaves the app for the phone's browser, and only on a press. */
@Composable
fun WarningDialog(
    state: WarningSheetState,
    openLink: ((String) -> Unit)? = null,
) {
    val open = state.trail.isNotEmpty()
    val there = remember { MutableTransitionState(false) }
    there.targetState = open
    if (!there.currentState && !there.targetState && there.isIdle) return

    val words = rememberWarningWords()
    LaunchedEffect(state, words.language) { state.speak(words.language) }
    val shown by state.shown.collectAsState()
    // What was open last is what fades away.
    val last = remember { arrayOfNulls<SheetContent>(1) }
    state.trail.lastOrNull()?.let { last[0] = SheetContent(it, state.trail.size, state.day, shown, state.texts(shown)) }
    val content = last[0] ?: return

    val context = LocalContext.current
    val follow = openLink ?: { address: String -> openInBrowser(context, address) }
    Dialog(
        onDismissRequest = state::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The window itself neither dims nor moves: the app's own motion does both.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
        }
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, contentAlignment = Alignment.Center) {
            AnimatedVisibility(there, enter = Motion.fade(), exit = Motion.fadeAway()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = SCRIM))
                        .pointerInput(state) { detectTapGestures { state.close() } },
                )
            }
            AnimatedVisibility(
                there,
                modifier = Modifier.safeDrawingPadding().padding(12.dp),
                enter = Motion.growIn(spec = Motion.pane()),
                exit = Motion.shrinkAway(spec = Motion.pane()),
            ) {
                Leaving(!open) { Sheet(state, content, words, follow) }
            }
        }
    }
}

private const val SCRIM = 0.5f

private val MaxWidth = 544.dp

@Composable
private fun Sheet(
    state: WarningSheetState,
    content: SheetContent,
    words: WarningWords,
    openLink: (String) -> Unit,
) {
    val title = content.title(words)
    Surface(
        modifier =
            Modifier
                .widthIn(max = MaxWidth)
                .fillMaxWidth()
                // A press on the card is not a press beside it.
                .pointerInput(Unit) { detectTapGestures {} }
                .semantics { paneTitle = title },
        shape = AccountShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                CloseCross(stringResource(R.string.nav_close), "map-warning-close", state::close)
            }
            AnimatedContent(
                targetState = content,
                modifier = Modifier.weight(1f, fill = false),
                contentKey = { it.visit },
                transitionSpec = {
                    // Further in comes from the right, and Back from the left.
                    val deeper = targetState.depth > initialState.depth
                    val from = if (deeper) Motion.Edge.RIGHT else Motion.Edge.LEFT
                    val to = if (deeper) Motion.Edge.LEFT else Motion.Edge.RIGHT
                    (Motion.slideIn(from) + Motion.fade()) togetherWith (Motion.slideOut(to) + Motion.fadeAway()) using
                        SizeTransform { _, _ -> Motion.pane() }
                },
                label = "warning",
            ) { one ->
                Leaving(one.visit !== content.visit) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(one.visit.scroll)
                            .testTag("map-warning")
                            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Read(state, one, words, openLink)
                    }
                }
            }
        }
    }
}

private fun SheetContent.title(words: WarningWords): String =
    when (val view = view) {
        SheetView.All -> {
            words.text(R.string.warnings_title)
        }

        is SheetView.Here -> {
            words.text(R.string.warnings_here_title)
        }

        is SheetView.One -> {
            val id = view.item.id
            when (view.item.source) {
                Source.AVALANCHE -> {
                    id.toIntOrNull()?.let { regionName(it) } ?: words.text(R.string.warnings_region, id)
                }

                Source.WEATHER -> {
                    words.eventName(listedWeather(id)?.event ?: metText(id)?.let { said(it.fields.opt("event")) })
                }

                Source.FLOOD -> {
                    words.text(R.string.warnings_flood_title)
                }

                Source.LANDSLIDE -> {
                    words.text(R.string.warnings_landslide_title)
                }
            }
        }
    }

/** Everything under the dialog's title: what the view reads, and under it that no warning is not safety, and whose it is. */
@Composable
private fun Read(
    state: WarningSheetState,
    content: SheetContent,
    words: WarningWords,
    openLink: (String) -> Unit,
) {
    val view = content.view
    val region =
        (view as? SheetView.One)
            ?.item
            ?.takeIf { it.source == Source.AVALANCHE }
            ?.id
            ?.toIntOrNull()
    if (view != SheetView.All) BackToAll(words) { state.show(SheetView.All) }
    if (view == SheetView.All || region != null) {
        DayRow(content.day, content.now, words) { state.day = it }
    }
    for (source in content.sources) {
        val since = content.oldSince(source) ?: continue
        val time = words.times.stamp(since)
        val text = if (view is SheetView.One) words.text(R.string.warnings_old, time) else words.old(source, time)
        Quiet(text, Modifier.testTag("map-warning-old"))
    }
    when (view) {
        SheetView.All -> {
            AllWarnings(content, words, state::show, openLink)
        }

        is SheetView.Here -> {
            WarningsHere(content, view.items, words, state::show)
        }

        is SheetView.One -> {
            val (source, id) = view.item
            when (source) {
                Source.AVALANCHE -> {
                    if (region != null) RegionWarning(content, region, words, openLink)
                }

                Source.WEATHER -> {
                    WeatherDanger(content, id, words)
                }

                Source.FLOOD, Source.LANDSLIDE -> {
                    AreaDanger(content, source, id, words, openLink)
                    if (content.hazard(source).state != SourceState.UNAVAILABLE) English(words)
                }
            }
        }
    }
    Foot(content, words, openLink)
}

@Composable
private fun BackToAll(
    words: WarningWords,
    onClick: () -> Unit,
) {
    Row(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).testTag("map-warning-all"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp))
        Body(words.text(R.string.warnings_all), weight = FontWeight.Medium)
    }
}

/** Where the warnings on screen are read at their source. */
private fun SheetContent.varsom(
    words: WarningWords,
    nve: List<Source>,
): String {
    val item = (view as? SheetView.One)?.item
    return when (item?.source) {
        Source.AVALANCHE -> item.id.toIntOrNull()?.let { regionPage(words, it) } ?: sourcePage(item.source, words.language, onDay)
        Source.FLOOD, Source.LANDSLIDE -> hazardPage(words, item.source, item.id)
        else -> sourcePage(nve.singleOrNull() ?: Source.FLOOD, words.language, onDay)
    }
}

@Composable
private fun Foot(
    content: SheetContent,
    words: WarningWords,
    openLink: (String) -> Unit,
) {
    val sources = content.sources
    val nve = sources.filter { it != Source.WEATHER }
    val met = Source.WEATHER in sources
    Part {
        Text(words.text(R.string.warnings_safe), style = bodyStyle.copy(fontSize = 15.sp), fontWeight = FontWeight.Bold)
        Column {
            if (nve.isNotEmpty()) {
                Link(words.text(R.string.warnings_read_on_varsom), {
                    openLink(content.varsom(words, nve))
                }, Modifier.testTag("map-warning-varsom"))
            }
            if (met) {
                val own =
                    (content.view as? SheetView.One)
                        ?.item
                        ?.id
                        ?.let { content.metText(it) }
                        ?.let { said(it.fields.opt("web")) }
                        ?.takeIf { it.startsWith("https://") }
                Link(words.text(R.string.warnings_weather_read), {
                    openLink(own ?: MET_WARNINGS)
                }, Modifier.testTag("map-warning-met"))
            }
        }
        for (source in sources) {
            Quiet(words.text(CREDITS.getValue(source)))
        }
        // MET's licence: a link to it, and what was changed.
        if (met) {
            Column {
                Quiet(words.text(R.string.warnings_weather_changed))
                Link(words.text(R.string.warnings_weather_licence), { openLink(MET_LICENCE) })
            }
        }
    }
}

private val CREDITS =
    mapOf(
        Source.AVALANCHE to R.string.map_warnings_credit,
        Source.FLOOD to R.string.map_warnings_credit_flood,
        Source.LANDSLIDE to R.string.map_warnings_credit_landslide,
        Source.WEATHER to R.string.warnings_weather_credit,
    )
