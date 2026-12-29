package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.turlink.app.R

/** The web's Yr colours in both themes, with enough contrast for white lettering. */
private val YrInk = Color(0xFF00769E)
private val YrBlue = Color(0xFF00B9F1)

/**
 * The forecast and radar shortcuts (R46, R54). Resolve the destination only on a press so a zone edited since the
 * forecast arrived can still withhold the cell. Only the system's handler opens Yr.
 */
@Composable
internal fun YrButton(
    name: String,
    tag: String,
    address: suspend () -> String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { scope.launch { openAddress(context, address()) } }
            .semantics { contentDescription = name }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(30.dp).background(YrInk, CircleShape).border(2.dp, YrBlue, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // This label is a fixed-size mark. The whole action is named for screen readers above.
            val size = with(LocalDensity.current) { 16.dp.toSp() }
            Text(
                stringResource(R.string.radar_yr_name),
                Modifier.clearAndSetSemantics {},
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold),
            )
        }
    }
}
