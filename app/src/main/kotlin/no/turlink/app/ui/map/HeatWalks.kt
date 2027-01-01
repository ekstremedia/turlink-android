package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.HeatTrail
import java.util.concurrent.atomic.AtomicInteger

/** One answer owns its local hit indices. Old tiles cannot open a walk from another answer. */
internal class HeatWalks(
    val trails: List<HeatTrail>,
) {
    val generation = next.incrementAndGet()
    var pointed by mutableStateOf<Trail?>(null)

    private companion object {
        val next = AtomicInteger()
    }
}

/** Pointer feedback only. A touch or click uses the same card as every other line. */
@Composable
internal fun HeatPoint(heat: HeatWalks) {
    val pointed = heat.pointed ?: return
    val language = AppLocale.of(LocalConfiguration.current).tag
    val texts = tripTexts(language)
    val resources = LocalResources.current
    val words = RouteWords(NumbersFormat.style(language)) { id, args -> resources.getString(id, *args) }
    Popup(alignment = Alignment.TopCenter) {
        Pane(Modifier.padding(top = 88.dp).widthIn(max = 360.dp)) {
            Column(Modifier.padding(horizontal = SheetInset, vertical = 8.dp)) {
                val name =
                    when (pointed) {
                        is Trail.Public -> with(pointed.hit) { words.titleOnMap(name, number, activity, boat, place) }
                        is Trail.Walk -> texts.title(pointed.row)
                    }
                val length =
                    when (pointed) {
                        is Trail.Public -> pointed.hit.lengthM?.let(words::distance)
                        is Trail.Walk -> pointed.row.distanceM?.let(texts::distance)
                    }
                Text(name, style = MaterialTheme.typography.titleSmall)
                if (length != null) Text(length, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
