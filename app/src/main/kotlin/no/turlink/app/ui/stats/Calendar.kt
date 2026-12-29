package no.turlink.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.stats.Coverage
import no.turlink.app.stats.Overview
import no.turlink.app.stats.Period
import no.turlink.app.stats.Values
import no.turlink.app.stats.adjacent
import no.turlink.app.stats.changePeriod
import no.turlink.app.stats.comparison
import no.turlink.app.stats.habits
import no.turlink.app.stats.lastDate
import no.turlink.app.stats.peaks
import no.turlink.app.stats.period
import no.turlink.app.stats.totals
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular

/** The top value trades places with the pressed metric. Only the ridge reads one peak, the tiles always show totals. */
@Composable
internal fun Calendar(
    overview: Overview,
    selected: String,
    anchor: String,
    now: String,
    words: StatsWords,
    energy: Boolean,
    month: MonthRead,
    onWalk: ((String) -> Unit)?,
    onVisit: (String, String) -> Unit,
) {
    val days = overview.days
    val kind = period(selected)
    val slice = remember(days, selected) { if (kind == Period.ALL) days else days.filter { it.date.startsWith(selected) } }
    val total = remember(slice) { totals(slice) }
    val detail = if (kind == Period.DAY) month.result?.value?.takeIf { selected.startsWith(it.month) } else null
    val graph = remember(selected, slice, detail) { peaks(selected, slice, detail, now) }
    var picked by rememberSaveable(selected) { mutableIntStateOf(-1) }
    val peak = graph.getOrNull(picked)?.takeIf { it.values != null }
    val keep = peak?.target?.takeIf { it.isNotEmpty() } ?: selected.takeIf { kind == Period.DAY } ?: anchor
    var order by rememberSaveable(energy) { mutableStateOf(if (energy) listOf(0, 1, 2, 3, 4) else listOf(0, 1, 2, 3)) }
    val metric = order.first()
    Tabs(kind) { to -> onVisit(changePeriod(to, selected, keep, days), keep) }
    val title =
        if (kind == Period.ALL) {
            words.label(days.first().date) + " – " + words.label(lastDate(days, now))
        } else {
            words.label(selected)
        }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (kind != Period.ALL) Arrow(false, adjacent(selected, -1, days, now), onVisit)
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (kind != Period.ALL) Arrow(true, adjacent(selected, 1, days, now), onVisit)
    }
    if (slice.isEmpty()) {
        Note(stringResource(R.string.stats_empty))
        return
    }
    val coverage = if (kind == Period.DAY) slice.first().coverage else overview.coverage[selected]
    val hint =
        stringResource(
            when (kind) {
                Period.DAY -> R.string.stats_by_hour
                Period.MONTH -> R.string.stats_by_day
                Period.YEAR -> R.string.stats_by_week
                Period.ALL -> R.string.stats_by_month
            },
        )
    val compare = remember(selected, days, metric, now) { comparison(selected, days, metric, now) }
    val target =
        peak?.target?.takeIf(String::isNotEmpty)?.take(
            when (kind) {
                Period.ALL -> 4
                Period.YEAR -> 7
                else -> 10
            },
        )
    val value = (peak?.values ?: total)[metric]
    val label = words.metric(metric)
    val reading = if (peak != null && kind != Period.MONTH) label + " · " + words.peak(kind, peak) else label
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Note(reading)
        Text(
            tabular(words.format(metric, value)),
            modifier = Modifier.testTag("stats-value"),
            style = MaterialTheme.typography.displaySmall.figures(),
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold,
        )
        words.coverage(metric, coverage)?.let {
            // Preserve the height while a finger tracks a peak, where period coverage would be misleading.
            val reserved = if (peak == null) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}
            Box(reserved) { Note(it) }
        }
        Trading(target, kind = { it != null }) { open ->
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                if (open != null) {
                    StatsLink(stringResource(R.string.stats_open, words.label(open)), "stats-peak-open") { onVisit(open, keep) }
                } else {
                    val guide =
                        if (peak != null) {
                            title + " · " + words.format(metric, total[metric])
                        } else {
                            compare?.let { words.compare(metric, it) } ?: hint
                        }
                    Text(
                        guide,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
    if (kind == Period.DAY && detail == null) {
        ReadStatus(month.result, month = true, retry = month.retry)
    } else {
        if (kind == Period.DAY && month.result?.offline == true) ReadStatus(month.result, month = true, retry = month.retry)
        Ridge(graph, selected, metric, words, picked, hint, { picked = it }) { target?.let { onVisit(it, keep) } }
    }
    Metrics(words, order.drop(1), total, coverage, slice.sumOf { it.starts }, slice.count { it.starts > 0 }) { next ->
        order =
            order.map {
                if (it == next) {
                    metric
                } else if (it == metric) {
                    next
                } else {
                    it
                }
            }
        picked = -1
    }
    val habit = remember(selected, slice, detail) { habits(selected, slice, overview.months, detail) }
    if (habit != null) {
        Note(
            stringResource(R.string.stats_when, words.hour(habit.hour), words.hour(habit.hour + 2)) + " " +
                stringResource(R.string.stats_weekday, words.weekday(habit.weekday)),
        )
    }
    detail?.days?.get(selected)?.let { Walks(it.walks, words, title, onWalk) }
    if (kind == Period.ALL) {
        Records(overview.records, total.distance, words, onWalk) { onVisit(it, it) }
    }
}

@Composable
private fun Tabs(
    kind: Period,
    choose: (Period) -> Unit,
) {
    val labels = listOf(R.string.stats_day, R.string.stats_month, R.string.stats_year, R.string.stats_all)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 300.dp * LocalDensity.current.fontScale) 2 else 4
        Column {
            HorizontalDivider()
            Period.entries.chunked(columns).forEach { row ->
                Row {
                    row.forEach { tab ->
                        val on = kind == tab
                        Box(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .background(if (on) LocalLook.current.selected else Color.Transparent)
                                .selectable(on, role = Role.Tab) { choose(tab) }
                                .testTag("stats-" + tab.name.lowercase())
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(labels[tab.ordinal]),
                                color = if (on) colors.secondary else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelLarge,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun Arrow(
    next: Boolean,
    to: String?,
    visit: (String, String) -> Unit,
) {
    val label = stringResource(if (next) R.string.stats_next else R.string.stats_previous)
    Box(
        Modifier
            .size(48.dp)
            .alpha(if (to == null) 0.35f else 1f)
            .clip(ButtonShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, ButtonShape)
            .clickable(enabled = to != null, role = Role.Button) { if (to != null) visit(to, if (to.length == 10) to else "") }
            .testTag(if (next) "stats-next" else "stats-prev")
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        WebIcon(R.drawable.ic_web_chevron_right, Modifier.rotate(if (next) 0f else 180f))
    }
}

@Composable
private fun Metrics(
    words: StatsWords,
    choices: List<Int>,
    total: Values,
    coverage: Coverage?,
    walks: Int,
    days: Int,
    pick: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / (145.dp * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
        Column {
            HorizontalDivider()
            (choices + listOf(5, 6)).chunked(columns).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    line.forEach { m ->
                        val action = if (m < 5) Modifier.clickable(role = Role.Button) { pick(m) }.testTag("stats-metric-$m") else Modifier
                        Column(Modifier.weight(1f).then(action).padding(vertical = 12.dp)) {
                            val label =
                                when (m) {
                                    5 -> stringResource(R.string.stats_walks)
                                    6 -> stringResource(R.string.stats_days)
                                    else -> words.metric(m)
                                }
                            Note(label)
                            val text = if (m < 5) words.format(m, total[m]) else words.count(if (m == 5) walks else days)
                            Text(
                                tabular(text),
                                style = MaterialTheme.typography.titleMedium.figures(),
                                fontWeight = FontWeight.Bold,
                                color = if (m < 5) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onBackground,
                            )
                            words.coverage(m, coverage)?.let { Note(it) }
                        }
                    }
                    repeat(columns - line.size) { Box(Modifier.weight(1f)) }
                }
                HorizontalDivider()
            }
        }
    }
}
