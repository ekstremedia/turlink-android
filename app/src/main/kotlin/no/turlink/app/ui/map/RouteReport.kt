package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.routes.ReportDraft
import no.turlink.app.routes.ReportKind
import no.turlink.app.routes.ReportTrouble
import no.turlink.app.routes.RouteReporting
import no.turlink.app.routes.RouteVersion
import no.turlink.app.ui.account.AccountShape
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** What a route's panel needs to take a report: what is being written, whether this person may, and the way to the login if not. */
internal class ReportSlot(
    val reporting: RouteReporting,
    val signedIn: Boolean,
    val onSignIn: () -> Unit,
)

/** What stands under the messages of a route. */
private enum class ReportStep { SIGN_IN, ASK, WRITE, THANKS }

/**
 * The way to report the route [of], last in the row of messages (`route-messages`; the web's `RouteMessages.vue`): the button, the form in
 * its place, and the thanks when it has been received. A guest gets the way to the login.
 */
@Composable
internal fun RouteReport(
    of: RouteVersion,
    slot: ReportSlot,
    day: (String) -> String,
) {
    val reporting = slot.reporting
    val state by reporting.state.collectAsState()
    val draft = state.draft?.takeIf { it.of == of && slot.signedIn }
    val step =
        when {
            state.thanked == of -> ReportStep.THANKS
            !slot.signedIn -> ReportStep.SIGN_IN
            draft == null -> ReportStep.ASK
            else -> ReportStep.WRITE
        }
    // A form on its way out keeps what it held. A plain holder: it changes only along with what is read here.
    val held = remember { arrayOfNulls<ReportDraft>(1) }
    if (draft != null) held[0] = draft
    val sight = remember { BringIntoViewRequester() }
    // The form is many times as tall as what it changes places with. When it goes, the panel would be left at its foot, where nothing
    // tells what became of the report; when it comes, most of it would be under the edge. Only at a change that is seen: a row that
    // scrolls back into sight is composed anew, and is not to pull the panel to itself.
    val before = remember { arrayOf(step) }
    LaunchedEffect(step) {
        val was = before[0].also { before[0] = step }
        if (was == step || (was != ReportStep.WRITE && step != ReportStep.WRITE)) return@LaunchedEffect
        if (was == ReportStep.WRITE) {
            withFrameNanos {}
            sight.bringIntoView()
        }
        delay(Motion.PANE_MS.toLong())
        sight.bringIntoView()
    }
    AnimatedContent(
        step,
        // The air over it is a part of it, so that it is not brought right up to the panel's head.
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(sight).padding(top = 6.dp),
        transitionSpec = { trade() },
        label = "the report",
    ) { shown ->
        Leaving(shown != step) {
            when (shown) {
                ReportStep.THANKS ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.routes_community_sent),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("route-report-sent"),
                        )
                        Choice(stringResource(R.string.routes_community_report), "route-report-open") { reporting.write(of) }
                    }
                ReportStep.SIGN_IN ->
                    Column { Choice(stringResource(R.string.routes_community_signin), "route-report-signin", onPress = slot.onSignIn) }
                ReportStep.ASK ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SmallPrint(stringResource(R.string.routes_community_review))
                        Choice(stringResource(R.string.routes_community_report), "route-report-open") { reporting.write(of) }
                    }
                ReportStep.WRITE -> held[0]?.let { ReportForm(it, reporting, day) }
            }
        }
    }
}

/** One thing in another's place: they fade, and the row eases its own height ([RouteFold]). */
private fun AnimatedContentTransitionScope<*>.trade(): ContentTransform =
    fadeIn(Motion.small()) togetherWith fadeOut(Motion.small()) using SizeTransform(clip = false) { _, _ -> snap() }

/** What is written changes at every key. Each part is handed only what it shows, so that the others are not made again for a letter. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportForm(
    draft: ReportDraft,
    reporting: RouteReporting,
    day: (String) -> String,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sending = draft.sending
    var typing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Kinds(draft.kind, sending, reporting::choose)
        SeenOn(draft.seenOn, sending, day, reporting::today, reporting::seen)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Words(draft.text, sending, { typing = it }, reporting::type)
            WhoSees(draft.kind == ReportKind.PRIVACY)
        }
        val marked = draft.pin != null
        val picking = draft.picking
        PinButton(marked, picking, sending) {
            // Only the keyboard goes, which would cover the map: whoever has a real one keeps the focus on the button.
            keyboard?.hide()
            if (marked) reporting.unpin() else reporting.pick(!picking)
        }
        Column {
            MotionPane(draft.trouble, Motion.fade(), Motion.fadeAway()) { why ->
                Text(
                    stringResource(wordsOf(why)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(bottom = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("route-report-error"),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MainButton(
                    onClick = {
                        // The field would call the keyboard up again when it may be written in again, over what went wrong.
                        if (typing) focus.clearFocus()
                        reporting.send()
                    },
                    enabled = draft.ready,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("route-report-submit"),
                ) { Text(stringResource(R.string.routes_community_send)) }
                Choice(stringResource(R.string.routes_community_cancel), "route-report-cancel", !sending, reporting::cancel)
            }
        }
    }
}

/** What it is about: one of the kinds. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Kinds(
    chosen: ReportKind,
    sending: Boolean,
    onChoose: (ReportKind) -> Unit,
) {
    val category = stringResource(R.string.routes_community_category)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The group and the button of the day say their label themselves.
        Label(category, Modifier.clearAndSetSemantics {})
        FlowRow(
            Modifier.selectableGroup().semantics { contentDescription = category }.testTag("route-report-category"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReportKind.entries.forEach { kind ->
                FilterChip(
                    selected = chosen == kind,
                    onClick = { onChoose(kind) },
                    enabled = !sending,
                    label = { Text(stringResource(wordsOf(kind))) },
                    modifier = Modifier.semantics { role = Role.RadioButton }.testTag("route-report-category-${kind.code}"),
                )
            }
        }
    }
}

/** Who will read what is written. What stands under it glides, as one of the two is longer. */
@Composable
private fun WhoSees(hidden: Boolean) =
    AnimatedContent(
        hidden,
        transitionSpec = { fadeIn(Motion.small()) togetherWith fadeOut(Motion.small()) using SizeTransform { _, _ -> Motion.small() } },
        label = "who sees it",
    ) { shown ->
        Leaving(shown != hidden) {
            SmallPrint(stringResource(if (shown) R.string.routes_community_private else R.string.routes_community_review))
        }
    }

/**
 * What the walker saw. The field has the words itself, so that none is lost between two frames; the report has them at once too. The label
 * is a part of the field: as its description it would be read in place of what is written.
 */
@Composable
private fun Words(
    written: String,
    sending: Boolean,
    onFocus: (Boolean) -> Unit,
    onType: (String) -> Unit,
) {
    var text by remember { mutableStateOf(written) }
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = text,
        onValueChange = {
            text = RouteReporting.limited(it)
            onType(text)
        },
        readOnly = sending,
        minLines = 3,
        maxLines = 8,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier =
            Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    focused = it.isFocused
                    onFocus(it.isFocused)
                }.testTag("route-report-message"),
        decorationBox = { input ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(stringResource(R.string.routes_community_message))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else LocalLook.current.fieldEdge, ButtonShape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) { input() }
            }
        },
    )
}

/** The day it was seen, and the calendar behind it. */
@Composable
private fun SeenOn(
    seenOn: LocalDate,
    sending: Boolean,
    day: (String) -> String,
    today: () -> LocalDate,
    onDay: (LocalDate) -> Unit,
) {
    val label = stringResource(R.string.routes_community_observed)
    var choosing by rememberSaveable { mutableStateOf(false) }
    val said = day(seenOn.toString())
    val spoken = "$label $said"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(label, Modifier.clearAndSetSemantics {})
        FramedButton(
            onClick = { choosing = true },
            enabled = !sending,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken }.testTag("route-report-observed"),
        ) { Text(said) }
    }
    if (choosing) {
        Calendar(seenOn, today(), label, onDismiss = { choosing = false }) {
            choosing = false
            onDay(it)
        }
    }
}

/** The days up to [today], in Material's own calendar. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun Calendar(
    chosen: LocalDate,
    today: LocalDate,
    title: String,
    onDismiss: () -> Unit,
    onDay: (LocalDate) -> Unit,
) {
    // Left to itself the calendar names the days in the phone's language, also where the app does not speak it and all other words are Bokmål.
    val language = AppLocale.of(LocalConfiguration.current).tag

    fun picker(
        day: Long?,
        month: Long?,
    ) = DatePickerState(
        locale = Locale.forLanguageTag(language),
        initialSelectedDateMillis = day,
        initialDisplayedMonthMillis = month,
        yearRange = RouteReporting.FIRST_DAY.year..today.year,
        selectableDates =
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = !dayOf(utcTimeMillis).isAfter(today)

                override fun isSelectableYear(year: Int) = year <= today.year
            },
    )
    val picker =
        rememberSaveable(
            language,
            today,
            saver = listSaver<DatePickerState, Long?>({ listOf(it.selectedDateMillis, it.displayedMonthMillis) }, { picker(it[0], it[1]) }),
        ) {
            chosen
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
                .let { picker(it, it) }
        }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { picker.selectedDateMillis?.let { onDay(dayOf(it)) } ?: onDismiss() },
                modifier = Modifier.testTag("route-report-observed-ok"),
            ) { Text(stringResource(R.string.map_credits_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.routes_community_cancel)) } },
        shape = AccountShape,
        // A dialog is its own window: the root's test ids do not reach into it.
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("route-report-observed-dialog"),
    ) {
        DatePicker(
            picker,
            // A phone on its side has less height than the month.
            modifier = Modifier.verticalScroll(rememberScrollState()),
            title = { Text(title, Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) },
            showModeToggle = false,
        )
    }
}

/** The calendar counts its days in UTC. */
private fun dayOf(utcMs: Long): LocalDate = Instant.ofEpochMilli(utcMs).atZone(ZoneOffset.UTC).toLocalDate()

/** Asks for a press on the map, tells that it waits for one, and takes the mark away again. */
@Composable
private fun PinButton(
    marked: Boolean,
    picking: Boolean,
    sending: Boolean,
    onPress: () -> Unit,
) {
    val waits = MaterialTheme.colorScheme.secondaryContainer
    val ground by animateColorAsState(
        // Not `Color.Transparent`, which is black: the way from it goes through grey.
        if (picking) waits else waits.copy(alpha = 0f),
        Motion.small(),
        label = "the mark's button",
    )
    FramedButton(
        onClick = onPress,
        enabled = !sending,
        ground = ground,
        modifier = Modifier.heightIn(min = 48.dp).testTag("route-report-pin"),
    ) {
        val words =
            when {
                marked -> R.string.routes_community_unpin
                picking -> R.string.routes_community_pick
                else -> R.string.routes_community_pin
            }
        AnimatedContent(
            words,
            transitionSpec = { fadeIn(Motion.small()) togetherWith fadeOut(Motion.small()) using SizeTransform { _, _ -> Motion.small() } },
            label = "the mark's words",
        ) { shown -> Leaving(shown != words) { Text(stringResource(shown)) } }
    }
}

@Composable
private fun Choice(
    text: String,
    tag: String,
    enabled: Boolean = true,
    onPress: () -> Unit,
) = FramedButton(onPress, Modifier.heightIn(min = 48.dp).testTag(tag), enabled) { Text(text) }

/** What stands over a field. */
@Composable
private fun Label(
    text: String,
    modifier: Modifier = Modifier,
) = Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)

@Composable
private fun SmallPrint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun wordsOf(kind: ReportKind): Int =
    when (kind) {
        ReportKind.INFO -> R.string.routes_community_info
        ReportKind.DANGER -> R.string.routes_community_danger
        ReportKind.OBSTRUCTION -> R.string.routes_community_obstruction
        ReportKind.CORRECTION -> R.string.routes_community_correction
        ReportKind.PRIVACY -> R.string.routes_community_privacy
    }

private fun wordsOf(why: ReportTrouble): Int =
    when (why) {
        ReportTrouble.HIDDEN -> R.string.routes_community_hidden
        ReportTrouble.CHANGED -> R.string.routes_community_changed
        ReportTrouble.FAILED -> R.string.routes_community_failed
    }
