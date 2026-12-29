package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.stats.Values
import no.turlink.app.trips.WalkStatsPanel
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.settings.SwitchRow
import no.turlink.app.ui.stats.StatsWords
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular
import no.turlink.app.ui.theme.wordsAtStart

/** The same readings in the save note, the owner's review and the private part of the sharing screen. */
@Composable
internal fun WalkSummary(
    values: Values,
    tag: String,
) {
    val context = LocalContext.current
    val words = remember(context, LocalConfiguration.current) { StatsWords(context) }
    val labels = listOf(R.string.stats_walked, R.string.stats_time, R.string.stats_steps, R.string.stats_climb, R.string.stats_calories)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag)) {
        val gap = 12.dp
        val columns = ((maxWidth + gap) / (104.dp * LocalDensity.current.fontScale + gap)).toInt().coerceIn(1, 3)
        val width = (maxWidth - gap * (columns - 1)) / columns
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            labels.forEachIndexed { index, label ->
                // Steps are always explicit, even when the counter was not available.
                val value = values[index]
                if (index <= 2 || value != null) {
                    Column(Modifier.width(width).semantics(mergeDescendants = true) {}) {
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            tabular(words.format(index, value)),
                            style = MaterialTheme.typography.bodyLarge.figures(),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

/** The owner can see these on the sharing screen. The link, clipboard and recipient see none of them. */
@Composable
internal fun OwnerSummary(
    values: Values,
    tag: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.trip_page_private_stats), style = MaterialTheme.typography.titleSmall)
        WalkSummary(values, tag)
        if (values.calories == null) Text(stringResource(R.string.stats_add_weight), style = MaterialTheme.typography.bodySmall)
    }
}

/** R41. On a short screen the readings scroll above Close. The switch waits for the owner's answer. */
@Composable
internal fun WalkStatsDialog(
    panel: WalkStatsPanel,
    onRetry: () -> Unit,
    onChange: (Boolean) -> Unit,
    onProfile: () -> Unit,
    onClose: () -> Unit,
) {
    SecureWindow()
    AppDialog(
        title = stringResource(R.string.nav_stats),
        onDismiss = onClose,
        answers = {
            if (panel.failed && panel.stats == null) {
                DialogAnswer(stringResource(R.string.account_retry), "trip-stats-retry", onRetry, main = true)
            }
            DialogAnswer(stringResource(R.string.nav_close), "trip-stats-close", onClose)
        },
    ) {
        Trading(panel, kind = {
            if (it.stats != null) {
                "ready"
            } else if (it.busy) {
                "loading"
            } else {
                "failed"
            }
        }) { shown ->
            val stats = shown.stats
            if (stats == null) {
                Text(stringResource(if (shown.busy) R.string.map_review_loading else R.string.trip_page_stats_unavailable))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    stats.totals?.let { values ->
                        WalkSummary(values, "trip-walk-summary")
                        if (values.calories == null) {
                            TextButton(
                                onClick = onProfile,
                                modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("trip-stats-weight"),
                            ) {
                                Text(stringResource(R.string.stats_add_weight))
                            }
                        } else {
                            Text(stringResource(R.string.stats_estimate), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    SwitchRow(stringResource(R.string.trip_page_count_stats), stats.included, !shown.busy, "trip-stats", onChange)
                    Unfolding(shown.failed) {
                        Text(
                            stringResource(R.string.trip_page_stats_failed),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }
}
