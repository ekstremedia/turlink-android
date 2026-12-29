package no.turlink.app.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.stats.Records
import no.turlink.app.stats.Walk
import no.turlink.app.stats.norway
import no.turlink.app.ui.theme.tabular

/** One row per contributing walk, including a continuation from the day before. */
@Composable
internal fun Walks(
    walks: List<Walk>,
    words: StatsWords,
    date: String,
    open: ((String) -> Unit)?,
) {
    Column {
        walks.forEach { walk ->
            val part = words.format(0, walk.distanceM)
            val crossesMidnight = walk.distanceM != walk.wholeM
            val whole =
                if (crossesMidnight) {
                    " · " + stringResource(R.string.stats_whole, words.format(0, walk.wholeM))
                } else {
                    ""
                }
            val earlier = if (walk.beganEarlier) stringResource(R.string.stats_earlier) else null
            DetailRow(
                "stats-walk-${walk.uuid}",
                walk.name?.takeIf { it.isNotBlank() } ?: date,
                part + whole,
                earlier,
                open?.let { { it(walk.uuid) } },
            )
        }
    }
}

/** Trip records open their private summary. Daily records jump back into the calendar. */
@Composable
internal fun Records(
    records: Records,
    distance: Long,
    words: StatsWords,
    open: ((String) -> Unit)?,
    day: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag("stats-records")) {
        Text(stringResource(R.string.stats_records), style = MaterialTheme.typography.titleLarge)
        records.distance?.let { best ->
            DetailRow(
                "stats-record-distance",
                stringResource(R.string.stats_longest),
                words.format(0, best.value),
                null,
                open?.let {
                    { it(best.target) }
                },
            )
        }
        records.height?.let { best ->
            DetailRow(
                "stats-record-height",
                stringResource(R.string.stats_highest),
                words.format(3, best.value),
                null,
                open?.let {
                    { it(best.target) }
                },
            )
        }
        records.climb?.let { best ->
            DetailRow(
                "stats-record-climb",
                stringResource(R.string.stats_most_climb),
                words.format(3, best.value),
                words.label(best.target),
            ) {
                day(best.target)
            }
        }
        records.steps?.let { best ->
            DetailRow(
                "stats-record-steps",
                stringResource(R.string.stats_most_steps),
                words.format(2, best.value),
                words.label(best.target),
            ) {
                day(best.target)
            }
        }
        records.streak?.let {
            DetailRow(
                null,
                stringResource(R.string.stats_streak),
                words.count(it.weeks),
                words.label(it.start) + " – " + words.label(it.end),
                null,
            )
        }
    }
    val journey = norway(distance)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.stats_norway), style = MaterialTheme.typography.titleLarge)
        Note(stringResource(R.string.stats_progress, words.format(0, journey.distance), words.format(0, journey.length)))
        val colors = MaterialTheme.colorScheme
        Canvas(Modifier.fillMaxWidth().height(16.dp)) {
            val radius = 5.dp.toPx()
            val start = Offset(radius, center.y)
            val end = Offset(size.width - radius, center.y)
            val mark = Offset(radius + (end.x - radius) * journey.distance / journey.length, center.y)
            drawLine(colors.outline, start, end, 2.dp.toPx())
            drawLine(colors.secondary, start, mark, 2.dp.toPx())
            drawCircle(colors.secondary, radius, mark)
        }
        if (journey.count > 0) Note(stringResource(R.string.stats_crossings, words.count(journey.count)))
    }
}

@Composable
private fun DetailRow(
    tag: String?,
    label: String,
    value: String,
    detail: String?,
    action: (() -> Unit)?,
) {
    val click = if (action != null && tag != null) Modifier.testTag(tag).clickable(role = Role.Button, onClick = action) else Modifier
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(click)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label)
        if (detail != null) Note(detail)
        val color = if (action == null) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.secondary
        Text(tabular(value), fontWeight = FontWeight.Bold, color = color)
    }
    HorizontalDivider()
}
