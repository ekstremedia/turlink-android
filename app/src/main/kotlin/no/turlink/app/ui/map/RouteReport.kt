package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

/** Keep the action visible even when the list of existing observations is closed. */
@Composable
internal fun RouteReport(
    of: RouteVersion,
    slot: ReportSlot,
) {
    val reporting = slot.reporting
    val state by reporting.state.collectAsState()
    val draft = state.draft?.takeIf { it.of == of && slot.signedIn }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            !slot.signedIn -> Choice(stringResource(R.string.routes_community_signin), "route-report-signin", onPress = slot.onSignIn)
            draft?.picking == true -> PinButton(false, true, false) { reporting.stopPicking() }
            draft?.open != true -> {
                if (state.thanked == of) {
                    Text(
                        stringResource(R.string.routes_community_sent),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("route-report-sent"),
                    )
                }
                TextButton(
                    onClick = { reporting.write(of) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("route-report-open"),
                ) { Text(stringResource(R.string.routes_community_button)) }
            }
        }
    }
}

/** The draft belongs to the preview, independently of which rows of the list are in view. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ReportDialog(
    of: RouteVersion,
    slot: ReportSlot,
    day: (String) -> String,
) {
    val reporting = slot.reporting
    val state by reporting.state.collectAsState()
    val draft = state.draft?.takeIf { it.of == of && it.open && !it.picking && slot.signedIn } ?: return
    Dialog(onDismissRequest = reporting::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                .testTag("route-report-dialog"),
        ) {
            ReportForm(draft, reporting, day)
        }
    }
}

/** Scroll the fields independently so the two actions stay within reach. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportForm(
    draft: ReportDraft,
    reporting: RouteReporting,
    day: (String) -> String,
) {
    val focus = LocalFocusManager.current
    val busy = draft.busy
    Column(Modifier.imePadding().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.routes_community_report), style = MaterialTheme.typography.titleLarge)
            Kinds(draft.kind, busy, reporting::choose)
            SeenOn(draft.seenOn, busy, day, reporting::today, reporting::seen)
            Words(draft.text, busy, reporting::type)
            Audience(draft, reporting)
            PinButton(draft.pin != null, false, busy) {
                focus.clearFocus()
                if (draft.pin != null) reporting.unpin() else reporting.pick(true)
            }
            ReportPictures(draft, reporting)
            SmallPrint(stringResource(R.string.routes_community_emergency))
        }
        MotionPane(draft.trouble, Motion.fade(), Motion.fadeAway()) { why ->
            Text(
                stringResource(wordsOf(why)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("route-report-error"),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MainButton(
                onClick = {
                    focus.clearFocus()
                    reporting.send()
                },
                enabled = draft.ready,
                modifier = Modifier.heightIn(min = 48.dp).testTag("route-report-submit"),
            ) { Text(stringResource(R.string.routes_community_send)) }
            Choice(stringResource(R.string.routes_community_cancel), "route-report-cancel", !busy, reporting::close)
        }
    }
}

/** The privacy category has only one possible audience. */
@Composable
private fun Audience(
    draft: ReportDraft,
    reporting: RouteReporting,
) {
    val locked = draft.kind == ReportKind.PRIVACY
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(stringResource(R.string.routes_community_audience))
        if (!locked) {
            AudienceChoice(false, !draft.forTeam, !draft.busy) { reporting.privateOnly(false) }
        }
        AudienceChoice(true, draft.forTeam, !locked && !draft.busy) { reporting.privateOnly(true) }
        SmallPrint(stringResource(if (draft.forTeam) R.string.routes_community_private else R.string.routes_community_review))
    }
}

@Composable
private fun AudienceChoice(
    team: Boolean,
    chosen: Boolean,
    enabled: Boolean,
    select: () -> Unit,
) {
    val id = if (team) "turlink" else "walkers"
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("route-report-audience-$id")
            .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = select),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = chosen, onClick = null, enabled = enabled)
        Text(stringResource(if (team) R.string.routes_community_turlink else R.string.routes_community_show_walkers))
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

/**
 * What the walker saw. The field has the words itself, so that none is lost between two frames; the report has them at once too. The label
 * is a part of the field: as its description it would be read in place of what is written.
 */
@Composable
private fun Words(
    written: String,
    sending: Boolean,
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
        ReportTrouble.PHOTO -> R.string.walk_editor_invalid
        ReportTrouble.LIMIT -> R.string.routes_community_photo_limit
        ReportTrouble.HIDDEN -> R.string.routes_community_hidden
        ReportTrouble.CHANGED -> R.string.routes_community_changed
        ReportTrouble.FAILED -> R.string.routes_community_failed
    }
