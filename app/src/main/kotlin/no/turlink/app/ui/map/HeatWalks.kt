package no.turlink.app.ui.map

import android.graphics.RectF
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.HeatTrail
import org.maplibre.android.maps.MapLibreMap
import java.util.concurrent.atomic.AtomicInteger

/** One answer owns its local hit indices and its chooser. Old tiles cannot open a walk from another answer. */
internal class HeatWalks(
    val trails: List<HeatTrail>,
) {
    val generation = next.incrementAndGet()
    var choices by mutableStateOf(emptyList<FinderRow>())
        private set
    var pointed by mutableStateOf<FinderRow?>(null)
    var focused by mutableStateOf<FinderRow?>(null)

    val highlighted get() = focused ?: pointed

    /** Only rendered parts under the pointer matter. Tile boundaries and bends can return the same trail several times. */
    fun hits(
        map: MapLibreMap,
        rect: RectF,
    ): Sequence<HeatTrail> {
        if (trails.isEmpty()) return emptySequence()
        return map
            .queryRenderedFeatures(rect, HEAT_LINE, HEAT_DOT)
            .asSequence()
            .filter { it.getNumberProperty("generation")?.toInt() == generation }
            .map { it.getNumberProperty("trail").toInt() }
            .distinct()
            .mapNotNull(trails::getOrNull)
    }

    fun pick(
        hits: Sequence<HeatTrail>,
        open: (String) -> Unit,
    ): Boolean {
        dismiss()
        val rows =
            hits
                .flatMap { it.walks }
                .distinctBy { it.uuid }
                .sortedByDescending { it.startedAtMs }
                .toList()
        if (rows.isEmpty()) return false
        if (rows.size == 1) open(rows.single().uuid) else choices = rows
        return true
    }

    fun dismiss() {
        choices = emptyList()
        pointed = null
        focused = null
    }

    private companion object {
        val next = AtomicInteger()
    }
}

/** Keep enough of the map uncovered to see the path when moving through the list. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HeatChooser(
    heat: HeatWalks,
    open: (String) -> Unit,
) {
    val pointed = heat.pointed
    if (heat.choices.isEmpty() && pointed == null) return
    val configuration = LocalConfiguration.current
    val texts = tripTexts(AppLocale.of(configuration).tag)
    if (heat.choices.isEmpty()) {
        if (pointed != null) {
            Popup(alignment = Alignment.TopCenter) {
                Pane(Modifier.padding(top = 88.dp).widthIn(max = 360.dp)) {
                    Column(Modifier.padding(horizontal = SheetInset, vertical = 8.dp)) {
                        Text(texts.title(pointed), style = MaterialTheme.typography.titleSmall)
                        Text(texts.detail(pointed, texts.day(pointed)), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        return
    }
    Popup(
        alignment = Alignment.BottomCenter,
        onDismissRequest = heat::dismiss,
        properties = PopupProperties(focusable = true),
    ) {
        HeatList(heat, open)
    }
}

/** Keep the keyboard focus and pointer highlight with the rows in this window. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HeatList(
    heat: HeatWalks,
    open: (String) -> Unit,
) {
    if (heat.choices.isEmpty()) return
    val configuration = LocalConfiguration.current
    val texts = tripTexts(AppLocale.of(configuration).tag)
    Pane(
        modifier =
            Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .heightIn(max = (configuration.screenHeightDp * 0.46f).dp)
                .semantics { testTagsAsResourceId = true }
                .testTag("map-heat-walks"),
        shape = SheetShape,
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = SheetInset)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.map_layers_heat_walks), style = MaterialTheme.typography.titleMedium)
                CloseCross(stringResource(R.string.nav_close), "map-heat-walks-close", heat::dismiss, CrossAtEdge)
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(heat.choices, key = { it.uuid }) { row ->
                    val pointer = remember { MutableInteractionSource() }
                    val hovered by pointer.collectIsHoveredAsState()
                    var focused by remember { mutableStateOf(false) }
                    DisposableEffect(hovered, focused, row) {
                        if (hovered || focused) heat.focused = row
                        onDispose { if (heat.focused == row) heat.focused = null }
                    }
                    TripRowView(
                        row,
                        texts.title(row),
                        texts.detail(row, listOfNotNull(row.owner, texts.day(row)).joinToString(" · ")),
                        onOpen = {
                            heat.dismiss()
                            open(it.uuid)
                        },
                        modifier = Modifier.hoverable(pointer).onFocusChanged { focused = it.isFocused },
                        tag = "map-heat-walk-${row.uuid}",
                    )
                }
            }
        }
    }
}
