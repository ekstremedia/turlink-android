package no.turlink.app.contributions.editor

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.contributions.SavedWalk
import no.turlink.app.contributions.WalkMap
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.ForestCornerRadius
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.fieldColors
import kotlin.math.roundToInt

/** Give drags to the map or the fields independently. Only the fields scroll, even above the keyboard. */
@Composable
internal fun PlaceForm(
    walk: SavedWalk,
    page: Page.Place,
    hideEndsM: Int,
    busy: Boolean,
    remove: () -> Unit,
    save: (WalkPlace) -> Unit,
) {
    val draft by page.draft
    val placed by page.placed
    var pending by remember { mutableStateOf(false) }
    val canSave = placed && !busy && !pending
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A short landscape window leaves more room for both panes side by side.
        val side = maxWidth >= 500.dp && maxHeight < 440.dp
        val short = WindowInsets.isImeVisible && maxHeight < 340.dp
        // The landscape keyboard can leave just one line of text above it.
        val inlineSave = side && short && maxHeight < 168.dp
        val mapWidth =
            when {
                inlineSave -> maxWidth * 0.37f
                side -> maxWidth * 0.46f
                else -> 0.dp
            }
        val mapHeight =
            when {
                side -> 0.dp
                short -> 92.dp
                else -> (maxHeight * 0.43f).coerceAtMost(420.dp)
            }
        val mapSize = if (side) Modifier.width(mapWidth).fillMaxHeight() else Modifier.fillMaxWidth().height(mapHeight + ForestCornerRadius)
        WalkMap(
            walk.points,
            if (placed) listOf(draft.at) else emptyList(),
            mapSize.testTag("walk-place-map"),
            pinKind = draft.kind,
            onGesturePending = { pending = it },
        ) { at ->
            if (!busy) page.move(at, walk.points)
        }
        Surface(
            modifier = Modifier.padding(start = mapWidth, top = mapHeight).fillMaxSize(),
            shape = if (side) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = ForestCornerRadius, topEnd = ForestCornerRadius),
        ) {
            Column {
                val scroll = rememberScrollState()
                val compact = short && (!side || inlineSave)
                Row(Modifier.weight(1f)) {
                    Column(
                        Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (short && !placed) PlacementHint()
                        PlaceFields(page, hideEndsM, busy, compact, scroll)
                        if (page.place != null) {
                            FramedButton(remove, Modifier.fillMaxWidth().testTag("walk-place-delete"), enabled = !busy, danger = true) {
                                Text(stringResource(R.string.walk_editor_remove_place))
                            }
                        }
                    }
                    if (inlineSave) {
                        SavePlace(canSave, true, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp)) { save(draft) }
                    }
                }
                if (!inlineSave) {
                    HorizontalDivider()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = if (short) 2.dp else 8.dp)) {
                        Unfolding(!short && !placed) { PlacementHint() }
                        SavePlace(canSave, short, Modifier.fillMaxWidth()) { save(draft) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavePlace(
    enabled: Boolean,
    compact: Boolean,
    modifier: Modifier,
    save: () -> Unit,
) {
    MainButton(
        save,
        modifier.heightIn(min = 48.dp).testTag("walk-place-save"),
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = if (compact) 4.dp else 10.dp),
    ) {
        Text(stringResource(R.string.account_save))
    }
}

@Composable
private fun PlacementHint() {
    Text(stringResource(R.string.walk_editor_pick), Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium)
}

/** The cursor alone can be visible with the floating label just behind the map on a short phone. */
@Composable
private fun Modifier.placeField(
    tag: String,
    compact: Boolean,
    scroll: ScrollState,
): Modifier {
    var top by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, compact) {
        if (focused && compact) {
            withFrameNanos { }
            scroll.scrollTo(top)
        }
    }
    return fillMaxWidth()
        .then(if (compact) Modifier.heightIn(max = 80.dp) else Modifier)
        .testTag(tag)
        .onGloballyPositioned { top = it.positionInParent().y.roundToInt() }
        .onFocusChanged { focused = it.isFocused }
}

@Composable
private fun PlaceFields(
    page: Page.Place,
    hideEndsM: Int,
    busy: Boolean,
    compact: Boolean,
    scroll: ScrollState,
) {
    var draft by page.draft
    val fieldStyle = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    PlaceKindRow(draft.kind, !busy) { draft = draft.copy(kind = it) }
    OutlinedTextField(
        value = draft.name,
        onValueChange = { if (it.codePointCount(0, it.length) <= 120 && it.none(Char::isISOControl)) draft = draft.copy(name = it) },
        label = { Text(stringResource(R.string.walk_editor_name)) },
        singleLine = true,
        shape = ButtonShape,
        colors = fieldColors(),
        textStyle = fieldStyle,
        enabled = !busy,
        modifier = Modifier.placeField("walk-place-name", compact, scroll),
    )
    OutlinedTextField(
        value = draft.note,
        onValueChange = { if (it.codePointCount(0, it.length) <= 500 && '\u0000' !in it) draft = draft.copy(note = it) },
        label = { Text(stringResource(R.string.walk_editor_note)) },
        minLines = if (compact) 1 else 2,
        maxLines = if (compact) 1 else Int.MAX_VALUE,
        shape = ButtonShape,
        colors = fieldColors(),
        textStyle = fieldStyle,
        enabled = !busy,
        modifier = Modifier.placeField("walk-place-note", compact, scroll),
    )
    Column {
        Choice("walk-place-private", R.string.walk_editor_private, draft.onlyForMe, busy, page::setPrivate)
        Unfolding(!draft.onlyForMe) {
            val explanation =
                if (page.canShowNearEnds(hideEndsM) &&
                    !draft.showNearEnds
                ) {
                    R.string.walk_editor_near
                } else {
                    R.string.walk_editor_shared
                }
            Text(
                stringResource(explanation),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Unfolding(page.canShowNearEnds(hideEndsM)) {
            Choice("walk-place-ends", R.string.walk_editor_ends, draft.showNearEnds, busy) {
                draft = draft.copy(showNearEnds = it)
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
            .heightIn(min = 48.dp)
            .testTag(tag)
            .toggleable(value = chosen, enabled = !busy, role = Role.Switch, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        TurLinkSwitch(chosen, enabled = !busy)
    }
}
