package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.RouteMessage
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.version
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer

/**
 * What walkers have written about the route (`route-messages`), in their own words and apart from the official warnings, and the way to
 * write to them ([RouteReport]). The closed row tells of a hazard before anything newer. Nobody has written is said only of an answer, and
 * a failed one is said too.
 */
@Composable
internal fun RouteMessagesRow(
    open: OpenRoute,
    words: RouteWords,
    day: (String) -> String,
    report: ReportSlot,
) {
    val version = open.preview?.version ?: return
    val state by report.reporting.state.collectAsState()
    val phrase = stringResource(R.string.routes_community_button)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val space = maxWidth / LocalDensity.current.fontScale
        val inline = report.signedIn && state.thanked != version && state.draft?.picking != true && space >= (240 + phrase.length * 9).dp
        val button: @Composable () -> Unit = { RouteReport(version, report) }
        Column {
            Observations(open, words, day, if (inline) button else null)
            if (!inline) button()
        }
    }
}

@Composable
private fun Observations(
    open: OpenRoute,
    words: RouteWords,
    day: (String) -> String,
    action: (@Composable () -> Unit)?,
) {
    val messages = open.messages.orEmpty()
    val told = messages.firstOrNull { it.kind == RouteMessage.Kind.DANGER } ?: messages.firstOrNull()
    val all = stringResource(R.string.routes_community_updates)
    RouteFold(
        icon = if (told?.kind == RouteMessage.Kind.DANGER) R.drawable.ic_web_triangle_alert else R.drawable.ic_web_message_square,
        title =
            when {
                told != null -> "$all (${words.count(messages.size)})"
                open.messages != null -> stringResource(R.string.routes_preview_no_messages)
                else -> all
            },
        line =
            when {
                open.messagesLost -> stringResource(R.string.routes_community_load_error)
                told != null -> "${stringResource(kindOf(told))} · ${day(told.seenOn)}"
                open.messages != null -> stringResource(R.string.routes_preview_ask)
                else -> null
            },
        tag = "route-messages",
        trailing = action,
    ) {
        if (messages.isNotEmpty()) {
            Text(
                stringResource(R.string.routes_community_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        messages.forEachIndexed { index, message -> Message(message, day(message.seenOn), Modifier.testTag("route-message-$index")) }
    }
}

/** One of them: what it is about, the day it was seen, and the walker's words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Message(
    message: RouteMessage,
    day: String,
    modifier: Modifier,
) = Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    val danger = message.kind == RouteMessage.Kind.DANGER
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(kindOf(message)),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(day, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(message.text, style = MaterialTheme.typography.bodyMedium)
    PublishedReportPhotos(message.photoIds)
}

/** Show the same date, words and photographs from the map as from the route panel. */
@Composable
internal fun ReportDetail(
    message: RouteMessage,
    close: () -> Unit,
) {
    AppDialog(
        title = stringResource(kindOf(message)),
        tag = "route-report-detail",
        onDismiss = close,
        answers = { DialogAnswer(stringResource(R.string.nav_close), "route-report-detail-close", close) },
    ) {
        Text(days()(message.seenOn))
        Text(message.text)
        PublishedReportPhotos(message.photoIds)
    }
}

private fun kindOf(message: RouteMessage): Int =
    when (message.kind) {
        RouteMessage.Kind.INFO -> R.string.routes_community_info
        RouteMessage.Kind.DANGER -> R.string.routes_community_danger
        RouteMessage.Kind.OBSTRUCTION -> R.string.routes_community_obstruction
        RouteMessage.Kind.CORRECTION -> R.string.routes_community_correction
    }
