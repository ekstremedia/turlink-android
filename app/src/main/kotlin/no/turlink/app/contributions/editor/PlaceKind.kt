package no.turlink.app.contributions.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.routes.RoutePin
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.map.WordsText
import no.turlink.app.ui.map.pinBitmap
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.WebIcon

// The web picker puts the most frequently used stops first.
private val placeKinds =
    mapOf(
        "parking" to R.string.walk_editor_kind_parking,
        "toilet" to R.string.walk_editor_kind_toilet,
        "view" to R.string.walk_editor_kind_view,
        "water" to R.string.walk_editor_kind_water,
        "campfire" to R.string.walk_editor_kind_campfire,
        "swimming" to R.string.walk_editor_kind_swimming,
        "caution" to R.string.walk_editor_kind_caution,
        "bus" to R.string.walk_editor_kind_bus,
        "shop" to R.string.walk_editor_kind_shop,
        "hut" to R.string.walk_editor_kind_hut,
        "shelter" to R.string.walk_editor_kind_shelter,
        "bench" to R.string.walk_editor_kind_bench,
        "fishing" to R.string.walk_editor_kind_fishing,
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

/** Use the map's own drawing in the selector and in the list of saved places. */
@Composable
internal fun PlaceIcon(kind: String) {
    val density = LocalDensity.current.density
    val badge = remember(kind, density) { pinBitmap(RoutePin.Kind.ofPlace(kind), density).asImageBitmap() }
    Image(badge, contentDescription = null, modifier = Modifier.size(32.dp))
}

/** Keep the choice in one row. Only the open sheet needs to draw all fifteen icons. */
@Composable
internal fun PlaceKindRow(
    kind: String,
    enabled: Boolean,
    choose: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ButtonShape)
            .border(1.dp, LocalLook.current.fieldEdge, ButtonShape)
            .testTag("walk-place-kind")
            .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlaceIcon(kind)
        Text(stringResource(placeLabel(kind)), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        WebIcon(R.drawable.ic_web_chevron_down)
    }
    if (open && LocalInFront.current) {
        PlaceKindSheet(kind, { open = false }, choose)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun PlaceKindSheet(
    current: String,
    close: () -> Unit,
    choose: (String) -> Unit,
) {
    val state =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        Text(
            stringResource(R.string.walk_editor_kind),
            Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        val columns = if (LocalDensity.current.fontScale > 1.3f) 2 else 3
        LazyVerticalGrid(
            GridCells.Fixed(columns),
            Modifier.selectableGroup(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(placeKinds.keys.toList(), key = { it }) { kind ->
                val selected = kind == current
                Surface(
                    modifier =
                        Modifier
                            .clip(ButtonShape)
                            .testTag("walk-place-kind-$kind")
                            .selectable(selected, role = Role.RadioButton) {
                                choose(kind)
                                scope.launch {
                                    state.hide()
                                    close()
                                }
                            },
                    shape = ButtonShape,
                    color = if (selected) LocalLook.current.selected else Color.Transparent,
                    border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Column(
                        Modifier.heightIn(min = 76.dp).padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    ) {
                        PlaceIcon(kind)
                        WordsText(stringResource(placeLabel(kind)), MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
