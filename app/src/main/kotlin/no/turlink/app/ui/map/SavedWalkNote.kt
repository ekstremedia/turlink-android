package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owner
import no.turlink.app.stats.Values
import no.turlink.app.sync.SyncEvent
import no.turlink.app.trips.TrimReason
import no.turlink.app.trips.WalkStats
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.wordsAtStart

/** R45. The finish reply lives only in the map model and only for the recording the person just saved. */
data class SavedWalk(
    val uuid: String,
    val owner: Owner,
    val stats: WalkStats? = null,
) {
    /** Background sync can finish earlier walks before this one. */
    fun finished(event: SyncEvent.Finished): SavedWalk = if (event.owner == owner && event.uuid == uuid) copy(stats = event.stats) else this
}

/** Only one set of numbers belongs on screen, even during the transition from a local save to an uploaded one. */
internal data class SavedNote(
    val uuid: String,
    val offer: TrimOffer?,
    val synced: Boolean,
    val totals: Values?,
    val local: LocalRecording?,
)

/** The two measurements made on this device. They can include stretches that never left the phone. */
internal data class LocalRecording(
    val distanceM: Double,
    val runMs: Long,
)

/** A cut or removal invalidates the finish reply. A trim suggestion takes the place of the link to the review. */
internal fun savedNote(
    ui: MapUi,
    held: List<TripRow>,
): SavedNote? {
    val uuid = ui.savedWalk?.uuid ?: ui.trimOffer?.uuid ?: return null
    val walk = held.firstOrNull { it.walk.uuid == uuid }?.walk ?: return null
    if (walk.running || walk.failed != null || walk.cut != null) return null
    val saved = ui.savedWalk
    if (saved != null && saved.owner != walk.owner) return null
    val offer = ui.trimOffer?.takeIf { it.uuid == uuid }
    val synced = walk.created && walk.endSent
    if (synced && saved?.stats == null && offer == null) return null
    return SavedNote(
        uuid,
        offer,
        synced,
        if (synced) saved?.stats?.totals else null,
        if (synced) null else LocalRecording(walk.distanceM, walk.runMs),
    )
}

/** The post-save card. The map can be very short in landscape, so the card has the same scroll limit as the review. */
@Composable
internal fun SavedWalkNote(
    note: SavedNote,
    language: String,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onContribution: ((Boolean) -> Unit)? = null,
) {
    SecureWindow()
    val tag = if (note.offer != null) Modifier.testTag("map-note-trim") else Modifier
    Pane(modifier = modifier.widthIn(max = 420.dp).fillMaxWidth().then(tag)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Trading(note, kind = { it.synced }) { shown ->
                shown.totals?.let { WalkSummary(it, "map-saved-summary") }
                shown.local?.let {
                    val distance = NumbersFormat.distanceKm(it.distanceM, NumbersFormat.style(language))
                    Text(
                        stringResource(R.string.map_saved_local, distance, NumbersFormat.runningTime(it.runMs)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("map-saved-local"),
                    )
                }
            }
            note.offer?.let { offer ->
                Text(
                    stringResource(
                        if (offer.reason == TrimReason.DRIVE) R.string.map_note_ends_in_drive else R.string.map_note_ends_in_standstill,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            FlowRow(Modifier.wordsAtStart(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (note.offer != null) {
                    TextButton(
                        onClick = onOpen,
                        enabled = note.synced,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("map-note-trim-open"),
                    ) { Text(stringResource(if (note.synced) R.string.map_trips_trim else R.string.map_trips_trim_waiting)) }
                } else if (note.synced) {
                    TextButton(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp).testTag("map-saved-stats")) {
                        Text(stringResource(R.string.nav_stats))
                    }
                }
                if (onContribution != null) {
                    TextButton(onClick = { onContribution(true) }, modifier = Modifier.testTag("walk-edit")) {
                        Text(stringResource(R.string.contribute_edit))
                    }
                    TextButton(onClick = { onContribution(false) }, modifier = Modifier.testTag("walk-suggest")) {
                        Text(stringResource(R.string.contribute_suggest))
                    }
                }
                val close = if (note.offer == null) "map-saved-close" else "map-note-trim-close"
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag(close)) {
                    Text(stringResource(R.string.nav_close))
                }
            }
        }
    }
}
