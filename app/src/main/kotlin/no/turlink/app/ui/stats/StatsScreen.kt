package no.turlink.app.ui.stats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.recording.Owner
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.stats.Detail
import no.turlink.app.stats.Overview
import no.turlink.app.stats.Period
import no.turlink.app.stats.StatsReader
import no.turlink.app.stats.initial
import no.turlink.app.stats.period
import no.turlink.app.stats.today
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.BackArrow
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.TurLinkForestTheme

/** A visit belongs to one owner, including the navigation history and unfinished requests. */
@Composable
internal fun StatsScreen(
    owner: Owner,
    canReview: Boolean,
    onBack: () -> Unit,
    onMap: () -> Unit,
    onMeasurements: () -> Unit,
    onWalk: (String, Boolean) -> Unit,
) = key(owner) {
    SecureWindow()
    val context = LocalContext.current
    val words = remember(context, LocalConfiguration.current) { StatsWords(context) }
    val reader = remember { RecordingGraph.get(context.applicationContext).statistics }
    var attempt by remember { mutableIntStateOf(0) }
    var response by remember(attempt) { mutableStateOf<StatsReader.Read<Overview>?>(null) }
    val front = LocalInFront.current
    LaunchedEffect(front, attempt) {
        if (front) response = reader.overview(owner)
    }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var history by rememberSaveable { mutableStateOf(arrayListOf<String>()) }

    fun back() {
        if (history.isEmpty()) onBack() else history = ArrayList(history.dropLast(1))
    }
    BackHandler(enabled = front, onBack = ::back)
    TurLinkForestTheme {
        Surface(Modifier.fillMaxSize().testTag("stats-page"), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BackArrow("stats-back", ::back)
                        Text(stringResource(R.string.nav_stats), style = MaterialTheme.typography.headlineMedium)
                    }
                    Trading(response, kind = { it?.value != null }) { result ->
                        val overview = result?.value
                        if (overview == null) {
                            ReadStatus(result) { attempt++ }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (result.offline) ReadStatus(result) { attempt++ }
                                overview.unfinished?.let { walk ->
                                    val summary =
                                        stringResource(
                                            R.string.stats_live,
                                            words.count(walk.count),
                                            words.lastFix(walk.lastFixMs),
                                            words.format(0, walk.distanceM),
                                        )
                                    StatsLink(summary, "stats-unfinished", enabled = canReview) { onWalk(walk.uuid, false) }
                                }
                                if (overview.days.isEmpty()) {
                                    Text(stringResource(R.string.stats_none))
                                    MainButton(onMap, Modifier.testTag("stats-map")) { Text(stringResource(R.string.nav_to_map)) }
                                } else {
                                    val now = remember { today() }
                                    val selected = initial(history.lastOrNull().orEmpty(), overview.days, now)
                                    val month =
                                        if (period(selected) == Period.DAY) {
                                            selected.take(7)
                                        } else {
                                            overview.days
                                                .last()
                                                .date
                                                .take(7)
                                        }
                                    val detail = key(overview) { rememberMonth(reader, owner, month, front) }
                                    var anchor by rememberSaveable { mutableStateOf("") }
                                    val energy = remember(overview) { overview.days.any { it.values.calories != null } }
                                    val openWalk: ((String) -> Unit)? = if (canReview) { uuid -> onWalk(uuid, true) } else null
                                    Calendar(
                                        overview,
                                        selected,
                                        anchor,
                                        now,
                                        words,
                                        energy,
                                        detail,
                                        openWalk,
                                        onVisit = { target, keep ->
                                            if (target != selected) {
                                                anchor = keep
                                                history = ArrayList(history.takeLast(99) + target)
                                                scope.launch { scroll.scrollTo(0) }
                                            }
                                        },
                                    )
                                    if (energy) {
                                        Note(stringResource(R.string.stats_estimate))
                                    } else {
                                        StatsLink(stringResource(R.string.stats_add_weight), "stats-add-weight", onClick = onMeasurements)
                                    }
                                }
                                Note(stringResource(R.string.stats_rules))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The initial active month accompanies the overview, as on the site. Other months load only on drilling into a day. */
internal class MonthRead(
    val result: StatsReader.Read<Detail>?,
    val retry: () -> Unit,
)

@Composable
private fun rememberMonth(
    reader: StatsReader,
    owner: Owner,
    month: String,
    front: Boolean,
): MonthRead {
    val opened = remember { mutableMapOf<String, StatsReader.Read<Detail>>() }
    var attempt by remember { mutableIntStateOf(0) }
    var read by remember(month, attempt) { mutableStateOf(opened[month]) }
    LaunchedEffect(month, attempt, front) {
        if (front && read == null) {
            val result = reader.month(owner, month)
            if (result.value != null && !result.offline) opened[month] = result
            read = result
        }
    }
    return MonthRead(read) { attempt++ }
}

@Composable
internal fun ReadStatus(
    read: StatsReader.Read<*>?,
    month: Boolean = false,
    retry: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Note(
            stringResource(
                when {
                    read == null -> R.string.stats_loading
                    read.unavailable -> R.string.stats_unavailable
                    read.offline -> R.string.stats_offline
                    else -> R.string.stats_failed
                },
            ),
        )
        if (read != null) {
            FramedButton(retry, Modifier.testTag(if (month) "stats-month-retry" else "stats-retry")) {
                Text(stringResource(R.string.stats_retry))
            }
        }
    }
}

@Composable
internal fun StatsLink(
    text: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .heightIn(
                min = 48.dp,
            ).testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            color = if (enabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
