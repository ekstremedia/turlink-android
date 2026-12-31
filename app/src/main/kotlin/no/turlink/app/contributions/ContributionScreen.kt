package no.turlink.app.contributions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.contributions.editor.WalkEditor
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.TurLinkForestTheme

/** Shared entry from the save note, a trip review and the account menu. */
@Composable
internal fun ContributionScreen(
    visit: ContributionSession,
    language: String,
    leave: () -> Unit,
) {
    TurLinkForestTheme {
        ContributionContent(visit, language, leave)
    }
}

@Composable
private fun ContributionContent(
    visit: ContributionSession,
    language: String,
    leave: () -> Unit,
) {
    SecureWindow()
    var discard by remember { mutableStateOf(false) }

    fun back() {
        when {
            visit.busy -> return
            visit.page > 0 -> {
                visit.page--
                visit.error = null
                visit.draft = visit.draft?.copy(walked = false, accepted = false)
            }
            visit.draft != null && visit.draft != visit.source?.initial() -> discard = true
            else -> leave()
        }
    }
    BackHandler { back() }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val walk = visit.walk
            val source = visit.source
            val draft = visit.draft
            val rows = visit.listings
            Column(Modifier.widthIn(max = 660.dp).fillMaxSize()) {
                if (visit.edit && walk != null) {
                    WalkEditor(walk, visit.hideEndsM, visit.api, { visit.load() }, leave, visit.editor)
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(::back, enabled = !visit.busy) { Text(stringResource(R.string.account_back)) }
                        val title =
                            when {
                                visit.id == null || visit.sent -> R.string.contribute_submissions
                                visit.edit -> R.string.contribute_edit
                                else -> R.string.contribute_suggest
                            }
                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    }
                    HorizontalDivider()
                    when {
                        rows != null -> Submissions(rows, visit)
                        draft != null && source != null -> PublicationSteps(visit, source, draft, language)
                        else ->
                            Column(
                                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (visit.waiting) {
                                    Text(stringResource(R.string.contribute_upload_note))
                                    MainButton(
                                        { visit.load(true) },
                                        enabled = !visit.busy,
                                    ) { Text(stringResource(R.string.contribute_upload)) }
                                } else if (visit.sent) {
                                    Text(
                                        stringResource(R.string.contribute_sent),
                                        Modifier.testTag("walk-submitted"),
                                        style = MaterialTheme.typography.headlineSmall,
                                    )
                                    Text(stringResource(R.string.contribute_sent_note))
                                    MainButton(
                                        { visit.load() },
                                        enabled = !visit.busy,
                                    ) { Text(stringResource(R.string.contribute_submissions)) }
                                    FramedButton(leave) { Text(stringResource(R.string.contribute_done)) }
                                }
                            }
                    }
                }
            }
            if (visit.busy) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.68f)) {
                    Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                BackHandler { }
            }
        }
    }
    if (discard) Confirm(R.string.contribute_discard, R.string.contribute_discard_yes, { discard = false }, leave)
    if (visit.crossing) {
        Confirm(R.string.contribute_cross, R.string.contribute_cross_yes, {
            visit.crossing = false
        }) { visit.submit(language, true) }
    }
    visit.error?.let { failure ->
        val unavailable = failure == R.string.map_error_trip_gone || failure == R.string.map_error_upload_failed
        val reload = !unavailable && (visit.draft == null || failure == R.string.contribute_conflict)
        val dismiss = {
            visit.error = null
            if (unavailable || (reload && visit.listings == null && !visit.waiting && !visit.sent)) leave()
        }
        AlertDialog(onDismissRequest = dismiss, text = { Text(stringResource(failure)) }, confirmButton = {
            TextButton(onClick = { if (reload) visit.load() else dismiss() }) {
                Text(stringResource(if (reload) R.string.contribute_reload else R.string.nav_close))
            }
        }, dismissButton = { if (reload) TextButton(onClick = dismiss) { Text(stringResource(R.string.account_cancel)) } })
    }
}

@Composable
private fun Confirm(
    text: Int,
    yes: Int,
    cancel: () -> Unit,
    accept: () -> Unit,
) {
    AlertDialog(onDismissRequest = cancel, text = { Text(stringResource(text)) }, confirmButton = {
        TextButton(accept) { Text(stringResource(yes)) }
    }, dismissButton = { TextButton(cancel) { Text(stringResource(R.string.account_cancel)) } })
}

@Composable
private fun Submissions(
    rows: List<Suggestion>,
    visit: ContributionSession,
) {
    var asked by remember { mutableStateOf<Suggestion?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton({ visit.load() }, enabled = !visit.busy) { Text(stringResource(R.string.friends_retry)) }
            if (rows.isEmpty()) Text(stringResource(R.string.contribute_no_submissions))
        }
        items(rows, key = { it.id }) { item ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium)
                val status =
                    when (item.status) {
                        "accepted" -> R.string.contribute_status_accepted
                        "rejected" -> R.string.contribute_status_rejected
                        "withdrawn" -> R.string.contribute_status_withdrawn
                        "removed" -> R.string.contribute_status_removed
                        "pending" -> R.string.contribute_status_pending
                        else -> R.string.error_generic
                    }
                Text(stringResource(status), color = MaterialTheme.colorScheme.primary)
                if (item.published && item.status != "accepted") Text(stringResource(R.string.contribute_live))
                item.reason?.takeIf { it.isNotBlank() }?.let { Text(it) }
                if (item.published || item.status == "pending") {
                    FramedButton({ asked = item }, Modifier.testTag("walk-withdraw-${item.id}"), danger = true) {
                        Text(stringResource(R.string.contribute_withdraw))
                    }
                }
                HorizontalDivider()
            }
        }
    }
    asked?.let { row ->
        Confirm(R.string.contribute_withdraw_note, R.string.contribute_withdraw, { asked = null }) {
            asked = null
            visit.withdraw(row)
        }
    }
}
