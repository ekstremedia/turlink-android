package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R

/** The colours in Layers change at exactly the same counts as the lines on the map (R30). */
private val scale =
    Brush.horizontalGradient(
        colorStops = HEAT_STOPS.map { (it.visits - 1f) / (HEAT_STOPS.last().visits - 1) to Color(it.colour) }.toTypedArray(),
    )

/** The switch and legend stay together in the scrolling menu. The labels can wrap independently. */
@Composable
internal fun HeatScale() {
    Column(Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp).semantics(mergeDescendants = true) {}) {
        Spacer(Modifier.fillMaxWidth().height(8.dp).background(scale, RoundedCornerShape(4.dp)))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.map_layers_heat_one),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(R.string.map_layers_heat_many),
                Modifier.weight(2f),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.End,
            )
        }
    }
}
