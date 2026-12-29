package no.turlink.app.ui.social

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.social.ActivityItem
import no.turlink.app.social.ActivityKind
import no.turlink.app.social.ActivityState
import no.turlink.app.social.Announced
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane

/** A press whose button may be taken away, and what was listed then: the next change of the list is the press's answer. */
private data class Press(
    /** The entry marked, or null for "Show older activity". */
    val id: Long?,
    val listed: ActivityState,
)

/** What of the section the focus can be moved to. */
private class Targets {
    val title = FocusRequester()
    val failure = FocusRequester()
    val retry = FocusRequester()
}

/**
 * "Recent activity", the friends screen's last section (`friends-activity`, `docs/map-screen.md`, "As built on Android (recent
 * activity)"): the web's list, one sentence an entry, with "Mark as read" on an unread one. An entry opens nothing. With nothing to
 * list, nothing older to offer and nothing that failed, there is no section.
 *
 * A pressed button that its own answer takes away passes the focus on, as the web does: to "Refresh list" after a failure, else to
 * the section's heading, and by [onEmptyFocus] out of a section that is gone.
 */
@Composable
internal fun ActivitySection(
    state: ActivityState,
    onMark: (Long) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
    onEmptyFocus: () -> Unit,
) {
    var press by remember { mutableStateOf<Press?>(null) }
    val targets = remember { Targets() }
    val shown = state.takeIf { it.items.isNotEmpty() || it.older != null || it.failed }

    LaunchedEffect(state.items, state.older, state.failed, state.cuts) {
        val made = press ?: return@LaunchedEffect
        val then = made.listed
        val same = then.items == state.items && then.older == state.older && then.failed == state.failed && then.cuts == state.cuts
        if (same) return@LaunchedEffect
        press = null
        // What had to go at once takes the focus nowhere: the screen is being left or emptied.
        if (then.cuts != state.cuts) return@LaunchedEffect
        val gone = state.failed || if (made.id == null) state.older == null else state.items.none { it.id == made.id }
        when {
            !gone -> Unit
            shown == null -> onEmptyFocus()
            state.failed -> {
                // Under a finger a button takes no focus, so what says why has it then.
                targets.failure.requestFocusIfAttached()
                targets.retry.requestFocusIfAttached()
            }
            else -> targets.title.requestFocusIfAttached()
        }
    }

    // What had to go at once is not faded out: the pane is made anew.
    key(state.cuts) {
        MotionPane(
            shown = shown,
            enter = Motion.fade() + expandVertically(Motion.pane()),
            exit = Motion.fadeAway() + shrinkVertically(Motion.pane()),
        ) { listed ->
            Entries(
                state = listed,
                targets = targets,
                onMark = { id ->
                    press = Press(id, state)
                    onMark(id)
                },
                onMore = {
                    press = Press(null, state)
                    onMore()
                },
                onRetry = onRetry,
            )
        }
    }
}

/**
 * The line a screen reader is told of new entries by (`activity-announcement`). It has to be there, empty, before its words come,
 * so that their coming is heard; it takes no room to speak of.
 */
@Composable
internal fun ActivityAnnouncement(announced: Announced?) {
    val words =
        announced?.let {
            val latest = message(it.item)
            if (it.count > 1) stringResource(R.string.friends_activity_new, it.count, latest) else latest
        }
    Box(
        Modifier
            .size(1.dp)
            .testTag("activity-announcement")
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (words != null) contentDescription = words
            },
    )
}

@Composable
private fun Entries(
    state: ActivityState,
    targets: Targets,
    onMark: (Long) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("friends-activity").animateContentSize(Motion.pane()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.friends_activity),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.focusRequester(targets.title).focusable().semantics { heading() },
        )
        if (state.failed) {
            Text(
                stringResource(R.string.friends_activity_failed),
                modifier = Modifier.focusRequester(targets.failure).focusable().semantics { liveRegion = LiveRegionMode.Polite },
            )
            FramedButton(
                onClick = onRetry,
                modifier = Modifier.accountButton().focusRequester(targets.retry).testTag("friends-activity-retry"),
            ) { Text(stringResource(R.string.friends_retry)) }
        }
        state.items.forEach { item ->
            key(item.id) {
                Entry(item) { onMark(item.id) }
                HorizontalDivider()
            }
        }
        if (state.older != null) {
            // Never disabled while a request is out (a disabled button drops the focus): the model ignores a second press.
            FramedButton(
                onClick = onMore,
                modifier = Modifier.accountButton().testTag("friends-activity-more"),
            ) { Text(stringResource(R.string.friends_activity_more)) }
        }
    }
}

/** The narrowest the sentence gets: with less room beside it, the button goes under it, as it does on the web on a phone. */
private val SENTENCE_MIN = 200.dp

/** One entry: the sentence, and beside it (under it where there is no room) "Mark as read", or "Read". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Entry(
    item: ActivityItem,
    onMark: () -> Unit,
) {
    val words = message(item)
    val label = remember { FocusRequester() }
    var pressed by remember { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(words, modifier = Modifier.weight(1f).widthIn(min = SENTENCE_MIN).align(Alignment.CenterVertically))
        AnimatedContent(
            targetState = item.read,
            transitionSpec = { Motion.fade() togetherWith Motion.fadeAway() },
            modifier = Modifier.align(Alignment.CenterVertically),
            label = "activity-read",
        ) { read ->
            Leaving(read != item.read) {
                if (read) {
                    // The button that had the focus is gone: the focus moves to what took its place, never to nothing.
                    LaunchedEffect(Unit) { if (pressed) label.requestFocusIfAttached() }
                    Text(
                        stringResource(R.string.friends_activity_read),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.focusRequester(label).focusable(),
                    )
                } else {
                    val verb = stringResource(R.string.friends_activity_mark)
                    val spoken = stringResource(R.string.friends_action_for, verb, words)
                    FramedButton(
                        onClick = {
                            pressed = true
                            onMark()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = spoken }
                                .testTag("activity-read-${item.id}"),
                    ) { Text(verb) }
                }
            }
        }
    }
}

/** What an entry says, with the name and the username, so that two people of one name are told apart. */
@Composable
private fun message(item: ActivityItem): String =
    stringResource(
        when (item.kind) {
            ActivityKind.REQUEST -> R.string.friends_activity_request
            ActivityKind.ACCEPTED -> R.string.friends_activity_accepted
            ActivityKind.SHARE -> R.string.friends_activity_share
        },
        "${item.name} (@${item.username})",
    )
