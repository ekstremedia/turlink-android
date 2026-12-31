package no.turlink.app.contributions.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.contributions.SavedWalk
import no.turlink.app.contributions.WalkMap
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.fieldColors

private val placeKinds =
    mapOf(
        "parking" to R.string.walk_editor_kind_parking,
        "bus" to R.string.walk_editor_kind_bus,
        "toilet" to R.string.walk_editor_kind_toilet,
        "water" to R.string.walk_editor_kind_water,
        "shop" to R.string.walk_editor_kind_shop,
        "hut" to R.string.walk_editor_kind_hut,
        "shelter" to R.string.walk_editor_kind_shelter,
        "campfire" to R.string.walk_editor_kind_campfire,
        "bench" to R.string.walk_editor_kind_bench,
        "fishing" to R.string.walk_editor_kind_fishing,
        "swimming" to R.string.walk_editor_kind_swimming,
        "view" to R.string.walk_editor_kind_view,
        "caution" to R.string.walk_editor_kind_caution,
        "danger" to R.string.walk_editor_kind_danger,
        "other" to R.string.walk_editor_kind_other,
    )

/** Keep the same place names on a saved walk and a published route. */
@StringRes
internal fun placeLabel(kind: String): Int = placeKinds[kind] ?: R.string.walk_editor_kind_other

/** A place with no name is still identifiable by its type. */
@Composable
internal fun WalkPlace.title(): String {
    val type = stringResource(placeLabel(kind))
    return if (name.isBlank()) type else "$type · $name"
}

/** The pin is independent of the recorded line. A move clears the exception for hidden ends. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaceForm(
    walk: SavedWalk,
    page: Page.Place,
    busy: Boolean,
    remove: () -> Unit,
    save: (WalkPlace) -> Unit,
) {
    val initial = page.place
    var draft by page.draft
    var placed by page.placed
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(if (initial == null) R.string.walk_editor_add_place else R.string.walk_editor_edit_place),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(stringResource(R.string.walk_editor_pick))
        WalkMap(
            walk.points,
            if (placed) listOf(draft.at) else emptyList(),
            Modifier.fillMaxWidth().height(252.dp).testTag("walk-place-map"),
        ) { at ->
            if (!busy) {
                draft = draft.copy(at = at, showNearEnds = false)
                placed = true
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            placeKinds.forEach { (kind, label) ->
                FilterChip(
                    selected = kind == draft.kind,
                    onClick = { draft = draft.copy(kind = kind) },
                    label = { Text(stringResource(label)) },
                    enabled = !busy,
                    modifier = Modifier.testTag("walk-place-kind-$kind"),
                )
            }
        }
        OutlinedTextField(
            value = draft.name,
            onValueChange = { if (it.codePointCount(0, it.length) <= 120 && it.none(Char::isISOControl)) draft = draft.copy(name = it) },
            label = { Text(stringResource(R.string.walk_editor_name)) },
            singleLine = true,
            shape = ButtonShape,
            colors = fieldColors(),
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("walk-place-name"),
        )
        OutlinedTextField(
            value = draft.note,
            onValueChange = { if (it.codePointCount(0, it.length) <= 500 && '\u0000' !in it) draft = draft.copy(note = it) },
            label = { Text(stringResource(R.string.walk_editor_note)) },
            minLines = 2,
            shape = ButtonShape,
            colors = fieldColors(),
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("walk-place-note"),
        )
        Choice("walk-place-private", R.string.walk_editor_private, draft.onlyForMe, busy) {
            draft = draft.copy(onlyForMe = it, showNearEnds = false)
        }
        if (!draft.onlyForMe) {
            Text(stringResource(R.string.walk_editor_shared), style = MaterialTheme.typography.bodyMedium)
            Choice("walk-place-ends", R.string.walk_editor_ends, draft.showNearEnds, busy) {
                draft = draft.copy(showNearEnds = it)
            }
        }
        MainButton({ save(draft) }, Modifier.fillMaxWidth().testTag("walk-place-save"), placed && !busy) {
            Text(stringResource(R.string.account_save))
        }
        if (initial != null) {
            FramedButton(remove, Modifier.fillMaxWidth().testTag("walk-place-delete"), enabled = !busy, danger = true) {
                Text(stringResource(R.string.walk_editor_remove_place))
            }
        }
    }
}

@Composable
private fun Choice(
    tag: String,
    label: Int,
    chosen: Boolean,
    busy: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(
                min = 48.dp,
            ).testTag(tag)
            .toggleable(value = chosen, enabled = !busy, role = Role.Checkbox, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(chosen, null, enabled = !busy)
        Text(stringResource(label))
    }
}
