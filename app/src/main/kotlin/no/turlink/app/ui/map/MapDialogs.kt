package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.RecorderState
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.DialogAnswers
import no.turlink.app.ui.theme.DialogFrame
import no.turlink.app.ui.theme.DialogWords
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.fieldColors
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart
import no.turlink.app.ui.warnings.largeText

/** A dialog's way back or on, in words alone at its foot. */
@Composable
private fun QuietAnswer(
    label: Int,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
) = TextButton(
    onClick = onClick,
    colors =
        ButtonDefaults.textButtonColors(
            contentColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        ),
    modifier = modifier.heightIn(min = 48.dp).testTag(tag),
) { Text(stringResource(label)) }

/** The four numbers of the finish dialog (`map-finish-time` and the rest): the card's, live while the walk records behind it. */
@Composable
internal fun FinishNumbers(text: NumbersFormat.Text) {
    // As on the card. Where the four do not fit on one line (large text) they are two and two, under each other.
    val pairs = largeText()
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        maxItemsInEachRow = if (pairs) 2 else 4,
    ) {
        val apart = Modifier.padding(end = 8.dp).then(if (pairs) Modifier.weight(1f) else Modifier)
        Figure(stringResource(R.string.map_numbers_time), text.time, "map-finish-time", apart)
        Figure(stringResource(R.string.map_numbers_distance), text.distance, "map-finish-distance", apart)
        Figure(stringResource(R.string.map_numbers_ascent), text.ascent, "map-finish-ascent", apart)
        Figure(stringResource(R.string.map_numbers_height), text.height, "map-finish-height", apart)
    }
}

/**
 * Finish (R37): the numbers, a name (empty means the trip is named after the place and the day), Save and Download GPX, and at the foot
 * Discard and Back. With fewer than two fixes only the last two are offered, and the note says why.
 *
 * While [discarding] is given the same dialog asks whether to: what goes depends on whether the server may hold the trip. One question at
 * a time, and none over another.
 */
@Composable
internal fun FinishDialog(
    numbers: NumbersFormat.Text,
    placeholder: String,
    fixes: Int,
    storageError: Boolean,
    onSave: (String) -> Unit,
    onGpx: () -> Unit,
    onDiscard: () -> Unit,
    onBack: () -> Unit,
    /** The height of the walk so far (R36); the walk's bar has no room for it. */
    profile: Numbers.Profile = Numbers.Profile.Waiting,
    discarding: Discarding? = null,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val enough = fixes >= 2
    // A low screen has no room to spare for the graph, as on the web.
    val tall = LocalConfiguration.current.screenHeightDp >= MIN_HEIGHT_DP
    // There the words scroll, and the answer nearly everybody is after would lie under their edge: it stands with the two that do not.
    val saveBeside = enough && !tall
    val save: @Composable (Modifier) -> Unit = {
        MainButton({ onSave(name) }, it.heightIn(min = 48.dp).testTag("map-finish-save")) { Text(stringResource(R.string.map_finish_save)) }
    }
    DialogFrame(
        tag = if (discarding == null) "map-finish-dialog" else "map-discard-dialog",
        onDismiss = discarding?.onBack ?: onBack,
        title = {
            Step(discarding) { ask ->
                if (ask == null) {
                    Text(stringResource(R.string.map_finish_title), Modifier.testTag("map-finish-dialog-title"))
                } else {
                    Text(stringResource(R.string.map_finish_discard_title), Modifier.testTag("map-discard-dialog-title"))
                }
            }
        },
        answers = {
            Step(discarding) { ask ->
                if (ask == null) {
                    // The words stand on the dialog's two edges, and their room for a finger goes past them.
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        QuietAnswer(R.string.map_finish_discard, "map-finish-discard", onDiscard, Modifier.wordsAtStart(), danger = true)
                        QuietAnswer(
                            R.string.map_finish_back,
                            "map-finish-back",
                            onBack,
                            if (saveBeside) Modifier else Modifier.wordsAtEnd(),
                        )
                        // It takes the rest of the line, or a line of its own where its words need one.
                        if (saveBeside) save(Modifier.padding(start = 8.dp).weight(1f).width(IntrinsicSize.Max))
                    }
                } else {
                    DialogAnswers {
                        val discard = stringResource(R.string.map_finish_discard)
                        DialogAnswer(discard, "map-discard-confirm", ask.onConfirm, main = true, danger = true)
                        DialogAnswer(stringResource(R.string.map_finish_back), "map-discard-back", ask.onBack)
                    }
                }
            }
        },
    ) {
        Step(discarding) { ask ->
            DialogWords {
                if (ask != null) {
                    val account = R.string.map_finish_discard_body_account
                    Text(stringResource(if (ask.serverHolds) account else R.string.map_finish_discard_body_device))
                    return@DialogWords
                }
                if (tall) Profile(profile, line = walkInk(), filled = true)
                FinishNumbers(numbers)
                if (enough) {
                    TripNameField(name, placeholder) { name = it }
                } else {
                    Text(stringResource(R.string.map_finish_too_short), modifier = Modifier.testTag("map-finish-note"))
                }
                if (storageError) {
                    Text(
                        stringResource(R.string.map_error_storage),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("map-finish-error"),
                    )
                }
                if (enough && !saveBeside) save(Modifier.fillMaxWidth())
                if (enough || storageError) DialogAnswer(stringResource(R.string.map_finish_gpx), "map-finish-gpx", onGpx)
            }
        }
    }
}

/** The finish dialog's second step: whether the server may hold the trip, and the two answers. */
internal class Discarding(
    val serverHolds: Boolean,
    val onConfirm: () -> Unit,
    val onBack: () -> Unit,
)

/** A part of the finish dialog in one of its two steps: the words trade places while the dialog takes the other's height. */
@Composable
private fun Step(
    discarding: Discarding?,
    content: @Composable (Discarding?) -> Unit,
) = Trading(discarding, kind = { it != null }, content = content)

/** The name of the trip to be saved, and under it what an empty one becomes. */
@Composable
private fun TripNameField(
    name: String,
    placeholder: String,
    onName: (String) -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    OutlinedTextField(
        value = name,
        // The server refuses a name above 120 characters: the field stops there.
        onValueChange = { onName(NumbersFormat.limitName(it)) },
        label = { Text(stringResource(R.string.map_finish_name)) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        shape = ButtonShape,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth().testTag("map-finish-name").fieldAutofill(),
    )
    Text(
        stringResource(R.string.map_finish_name_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The guest's fourth trip: the oldest goes (R10a). */
@Composable
internal fun GuestLimitDialog(
    oldestName: String,
    onExport: () -> Unit,
    onSignIn: () -> Unit,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        tag = "map-guest-limit",
        title = stringResource(R.string.map_guest_limit_title),
        onDismiss = onDismiss,
        answers = {
            DialogAnswer(stringResource(R.string.map_guest_export), "map-guest-limit-export", onExport)
            DialogAnswer(stringResource(R.string.map_guest_signin), "map-guest-limit-signin", onSignIn)
            DialogAnswer(stringResource(R.string.map_guest_continue), "map-guest-limit-continue", onContinue, main = true)
        },
    ) {
        Text(stringResource(R.string.map_guest_limit_body, oldestName))
    }
}

/**
 * The sign-in's one question (R10a): move what is on the device into the account? It asks about the guest's finished [trips], about
 * the [favourites] saved since the account was last asked, or about both in one.
 */
@Composable
internal fun AdoptDialog(
    trips: Int,
    favourites: Int,
    onAnswer: (Boolean) -> Unit,
) {
    val title =
        when {
            favourites == 0 -> R.string.map_adopt_title
            trips == 0 -> R.string.map_adopt_title_favourites
            else -> R.string.map_adopt_title_both
        }
    AppDialog(
        tag = "map-adopt",
        title = stringResource(title),
        onDismiss = { onAnswer(false) },
        answers = {
            DialogAnswer(stringResource(R.string.map_adopt_yes), "map-adopt-yes", { onAnswer(true) }, main = true)
            DialogAnswer(stringResource(R.string.map_adopt_no), "map-adopt-no", { onAnswer(false) })
        },
    ) {
        if (trips > 0) {
            Text(pluralStringResource(R.plurals.map_adopt_body, trips, trips))
            if (favourites > 0) Text(stringResource(R.string.map_adopt_also, favourites))
        } else {
            Text(pluralStringResource(R.plurals.map_adopt_favourites, favourites, favourites))
        }
    }
}

/** The first Record's offer of a hidden zone (R20). */
@Composable
internal fun ZoneOfferDialog(
    onAdd: () -> Unit,
    onSkip: () -> Unit,
) {
    AppDialog(
        tag = "map-zone-offer",
        title = stringResource(R.string.map_zone_offer_title),
        onDismiss = onSkip,
        answers = {
            DialogAnswer(stringResource(R.string.map_zone_offer_add), "map-zone-offer-add", onAdd, main = true)
            DialogAnswer(stringResource(R.string.map_zone_offer_skip), "map-zone-offer-skip", onSkip)
        },
    ) {
        Text(stringResource(R.string.map_zone_offer_body))
    }
}

/** "Still recording?" (R14), shown while the map is in front; away from it the same question is a notification. */
@Composable
internal fun StillDialog(
    onStop: () -> Unit,
    onContinue: () -> Unit,
) {
    AppDialog(
        tag = "map-still",
        title = stringResource(R.string.map_still_title),
        onDismiss = onContinue,
        answers = {
            DialogAnswer(stringResource(R.string.map_still_continue), "map-still-continue", onContinue, main = true)
            DialogAnswer(stringResource(R.string.map_still_stop), "map-still-stop", onStop)
        },
    ) {
        Text(stringResource(R.string.map_still_body))
    }
}

/** The question after a long gap (R15): continue the recording, or stop and save where it was cut. */
@Composable
internal fun ResumeDialog(
    minutes: Int,
    onContinue: () -> Unit,
    onStop: () -> Unit,
) {
    AppDialog(
        tag = "map-resume",
        title = stringResource(R.string.map_resume_title),
        onDismiss = {},
        answers = {
            DialogAnswer(stringResource(R.string.map_resume_continue), "map-resume-continue", onContinue, main = true)
            DialogAnswer(stringResource(R.string.map_resume_stop), "map-resume-stop", onStop)
        },
    ) {
        Text(pluralStringResource(R.plurals.map_resume_body, minutes, minutes))
    }
}

/** The one reminder after 30 minutes of pause (R13), while the map is in front. */
@Composable
internal fun PausedReminderDialog(
    onContinue: () -> Unit,
    onFinish: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        tag = "map-paused-reminder",
        title = stringResource(R.string.map_paused_title),
        // Back or a tap outside only closes the question: recording again is what the Continue button says, never what a dismissal does.
        onDismiss = onDismiss,
        answers = {
            DialogAnswer(stringResource(R.string.map_paused_continue), "map-paused-continue", onContinue, main = true)
            DialogAnswer(stringResource(R.string.map_paused_finish), "map-paused-finish", onFinish)
        },
    ) {
        Text(stringResource(R.string.map_paused_body))
    }
}

/**
 * A view link asks to follow a shared trip (`map-link-walk`): the walk is named by its own share, and nothing is followed, nor the
 * location asked for, without "Follow". Back and a press beside the box are "Not now". [replaces]: a route is followed already, and
 * [located]: the location is allowed, or the box says that following uses it.
 */
@Composable
internal fun LinkWalkDialog(
    ask: LinkWalkAsk,
    replaces: Boolean,
    located: Boolean,
    onFollow: () -> Unit,
    onNotNow: () -> Unit,
) {
    AppDialog(
        tag = "map-link-walk",
        title = stringResource(R.string.map_link_walk_title),
        onDismiss = onNotNow,
        answers = {
            DialogAnswer(stringResource(R.string.map_link_walk_follow), "map-link-walk-follow", onFollow, main = true)
            DialogAnswer(stringResource(R.string.map_link_walk_not_now), "map-link-walk-not-now", onNotNow)
        },
    ) {
        Text(
            ask.name ?: stringResource(R.string.map_link_walk_unnamed),
            modifier = Modifier.testTag("map-link-walk-name"),
            fontWeight = FontWeight.Bold,
        )
        ask.sharedBy?.let { Text(stringResource(R.string.map_review_shared_by, it)) }
        Text(stringResource(R.string.map_link_walk_body))
        if (replaces) Text(stringResource(R.string.map_link_walk_replaces))
        if (!located) Text(stringResource(R.string.map_link_walk_location))
    }
}

/** Log out while a walk exists (`map-leave`, R34): the walk is kept whatever is answered; Stay closes the question. */
@Composable
internal fun LeaveDialog(
    /** A live link stands that outlives a lost connection: without a network its Stop goes nowhere, and nobody is left to send it. */
    linkWaits: Boolean,
    onStay: () -> Unit,
    onGo: () -> Unit,
) {
    AppDialog(
        tag = "map-leave",
        title = stringResource(R.string.map_leave_title),
        onDismiss = onStay,
        answers = {
            DialogAnswer(stringResource(R.string.map_leave_stay), "map-leave-stay", onStay, main = true)
            DialogAnswer(stringResource(R.string.map_leave_logout_go), "map-leave-go", onGo)
        },
    ) {
        Text(stringResource(R.string.map_leave_logout_body))
        if (linkWaits) Text(stringResource(R.string.map_leave_logout_link))
    }
}

/** Deleting a trip from the list: gone everywhere (R9). */
@Composable
internal fun DeleteTripDialog(
    title: String,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    AppDialog(
        tag = "map-trip-delete-confirm",
        title = stringResource(R.string.map_trips_delete_confirm_title),
        onDismiss = onBack,
        answers = {
            DialogAnswer(stringResource(R.string.map_trips_delete), "map-trip-delete-yes", onConfirm, main = true, danger = true)
            DialogAnswer(stringResource(R.string.account_cancel), "map-trip-delete-cancel", onBack)
        },
    ) {
        Text(title, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.map_trips_delete_confirm))
    }
}

/** The numbers of the walk being recorded, as the recorder holds them at [now] (the card's and the finish dialog's). */
internal fun liveNumbers(
    state: RecorderState,
    now: Long,
): Numbers.Live? = state.walk?.let { Numbers.live(it, state.heights, now) }
