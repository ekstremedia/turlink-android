package no.turlink.app.ui.map

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.links.openIfAvailable
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Manrope
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.warnings.HereSaid
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.SourceLink
import no.turlink.app.weather.MET_ADDRESS
import no.turlink.app.weather.Shown

/** A screen this high or lower shows the days without their symbols, which the chosen day still has (R46). */
private const val LOW_PANEL_DP = 640

/** A panel this wide on a screen at most [MIN_HEIGHT_DP] high has now and the days to the left of the chosen day. */
private val SideBySideFrom = 560.dp

/** How wide the chosen day's column is beside one of now and the days. */
private const val DAY_SHARE = 1.15f

/** How often the open panel reads the clock again, for the hour and the day that pass. */
private const val TICK_MS = 60_000L

/** The sun over its horizon, and the arrows for rising and setting. */
private const val HORIZON = "M2.5 19.5h19M6.5 19.5a5.5 5.5 0 0 1 11 0"
private const val SUN_UP = "M12 10V3m-3 3 3-3 3 3"
private const val SUN_DOWN = "M12 3v7m3-3-3 3-3-3"

/**
 * The forecast panel (`map-weather-box`, R46): the weather now, a tab for each of seven days with today's open, and the chosen
 * day drawn ([WeatherDayView]). No dialog: the map beside it stays in use. It asks nothing: [shown] is the chip's answer, and a
 * newer one replaces it while the panel is open.
 *
 * [yrAddress] checks whether Yr may receive a cell when pressed. Otherwise it opens without coordinates.
 *
 * It starts with the danger warnings at the place looked at, when [warnings] has something to say (R52); a press on one is
 * [onWarning]'s.
 *
 * With [grow] it is the weather chip grown (R43): [arrival] says how far it is on its way out of the chip or back into it, and
 * it draws itself accordingly, without being composed or measured anew on the way.
 */
@Composable
internal fun WeatherPanel(
    shown: Shown,
    words: WeatherWords,
    yrAddress: suspend () -> String,
    screenHeightDp: Int,
    onClose: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
    warnings: HereSaid? = null,
    onWarning: (Item) -> Unit = {},
    grow: WeatherGrow? = null,
    arrival: Arrival = Arrival.Still,
    /** For what can be pressed of the panel, and not for the place it has left on its way out. */
    touch: Modifier = Modifier,
    /** The switch for the radar on the map (R54); null where the site has no radar. */
    radar: RadarSwitch? = null,
    /** What its ground has round it as a phone's sheet ([toTheEdges]). */
    around: PaddingValues = NothingAround,
) {
    var time by remember { mutableLongStateOf(clock()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(shown, lifecycle) {
        // Not while the map is behind another screen or the phone is away.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                time = clock()
                delay(TICK_MS)
            }
        }
    }
    val title = stringResource(R.string.weather_box_title)
    // Every opening starts on today's summary, also one that turns round a panel on its way out: no day or hour is kept.
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val way = remember { Way() }
    if (way.leaving && !arrival.leaving) {
        chosen = null
        way.openings++
    }
    way.leaving = arrival.leaving
    val opening = way.openings
    // The day of a panel that was open already stands; every other day is drawn as it comes.
    val standing = remember { Way(arrival.restored) }
    val tabs = words.tabs(shown, time)
    val openAt = tabs.indexOfFirst { it.day.date == chosen }.coerceAtLeast(0)
    val selected = tabs.getOrNull(openAt)

    val moving = grow != null && arrival.moving
    val colours = MaterialTheme.colorScheme
    val ground =
        if (grow != null && arrival.moving) {
            Modifier.grownGround(grow, arrival, shape, colours.surface, colours.outlineVariant)
        } else {
            Modifier
        }
    // What stops the fingers on the way out is inside what moves, and is cut with it (R43).
    Leaving(arrival.leaving, modifier.then(ground)) {
        Pane(
            touch.testTag("map-weather-box").semantics { paneTitle = title },
            shape = shape,
            ground = !moving,
            around = around,
        ) {
            Box(Modifier.onPlaced { grow?.inside = it }, propagateMinConstraints = true) {
                BoxWithConstraints {
                    val beside = screenHeightDp <= MIN_HEIGHT_DP && maxWidth >= SideBySideFrom && selected != null
                    val symbols = beside || screenHeightDp > LOW_PANEL_DP
                    val context = LocalContext.current
                    val link = { address: String -> openAddress(context, address) }
                    val head: @Composable () -> Unit = {
                        Head(
                            words.now(shown, time),
                            low = screenHeightDp <= LOW_PANEL_DP,
                            onClose,
                            yrAddress,
                            over = { WarningRows(warnings, onWarning, link) },
                            grow = grow,
                            arrival = arrival,
                        ) {
                            WeatherRain(shown.heard, words, time, stands = arrival.restored, radar = radar)
                        }
                    }
                    val days: @Composable () -> Unit = {
                        if (selected != null) Days(tabs, openAt, symbols, Modifier.wave(arrival, 2)) { chosen = it }
                    }
                    val day: @Composable () -> Unit = {
                        if (selected != null) {
                            // A day is drawn from the start: nothing of the one before it stays, not its symbols either.
                            key(selected.day.date) {
                                val stands = remember { standing.leaving.also { standing.leaving = false } }
                                WeatherDayView(
                                    shown.forecast,
                                    selected,
                                    words,
                                    time,
                                    Modifier.wave(arrival, 3),
                                    stands = stands,
                                    opening = opening,
                                    // The first day waits for the panel to open; another one is drawn at once.
                                    waits = chosen == null,
                                )
                            }
                        }
                    }
                    val foot: @Composable () -> Unit = {
                        Box(Modifier.wave(arrival, 3)) { Foot(shown, words, time, warnings?.credits) }
                    }
                    val scroll = rememberScrollState()
                    if (beside) {
                        val line = MaterialTheme.colorScheme.outlineVariant
                        // The line between the two is drawn over the row, as high as the higher of them: a row asked for its columns'
                        // least height, to hold a divider, would squeeze the foot's flowing line.
                        Row(
                            Modifier.verticalScroll(scroll).drawWithContent {
                                drawContent()
                                val at = size.width / (1 + DAY_SHARE)
                                drawLine(line, Offset(at, 0f), Offset(at, size.height), 1.dp.toPx(), alpha = arrival.waves[3].value)
                            },
                        ) {
                            Column(Modifier.weight(1f)) {
                                head()
                                days()
                                foot()
                            }
                            Column(Modifier.weight(DAY_SHARE)) { day() }
                        }
                    } else {
                        Column(Modifier.verticalScroll(scroll)) {
                            head()
                            days()
                            day()
                            Box(Modifier.padding(top = 2.dp)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.wave(arrival, 3))
                                foot()
                            }
                        }
                    }
                }
                if (grow != null && arrival.moving) ChipWords(grow, arrival, Modifier.matchParentSize())
            }
        }
    }
}

/** What the panel keeps between compositions, without being composed again when it changes. */
private class Way(
    var leaving: Boolean = false,
) {
    /** How many times a panel on its way out has been opened again. */
    var openings = 0
}

/** The weather now, where it is for, today's sun, under them [next], over them all [over], and the close button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Head(
    now: NowSaid,
    low: Boolean,
    onClose: () -> Unit,
    yrAddress: suspend () -> String,
    over: @Composable () -> Unit,
    grow: WeatherGrow?,
    arrival: Arrival,
    next: @Composable () -> Unit,
) {
    fun travels(part: Travels) = if (grow != null && arrival.moving) Modifier.fromChip(grow, arrival, part) else Modifier
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val body = MaterialTheme.typography.bodyMedium.figures()
    val unknown = stringResource(R.string.weather_box_unknown)
    Box(Modifier.fillMaxWidth()) {
        Column {
            // The warnings only fade, as on the web.
            Box(if (arrival.moving) Modifier.graphicsLayer { alpha = arrival.warned.value } else Modifier) { over() }
            Column(Modifier.padding(horizontal = 16.dp, vertical = if (low) 5.dp else 9.dp)) {
                FlowRow(
                    // Leave room for both Yr and Close, even before the first warning arrives.
                    Modifier.padding(end = 88.dp).heightIn(min = if (low) 46.dp else 58.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    WeatherSymbol(now.sym, if (low) 46.dp else 60.dp, travels(Travels.SYMBOL))
                    Text(
                        now.degrees ?: "–",
                        style = body.copy(fontFamily = Manrope, fontWeight = FontWeight.Bold, fontSize = 46.sp, lineHeight = 52.sp),
                        letterSpacing = (-0.045).em,
                        modifier =
                            travels(Travels.DEGREES)
                                .then(if (now.degrees == null) Modifier.semantics { contentDescription = unknown } else Modifier),
                    )
                    Column(Modifier.wave(arrival, 0).padding(start = 4.dp)) {
                        now.words?.let {
                            Text(it, style = body.copy(fontWeight = FontWeight.Bold, fontSize = 16.5.sp, lineHeight = 21.sp))
                        }
                        now.feels?.let { Text(it, style = body.copy(fontSize = 14.sp, lineHeight = 20.sp), color = muted) }
                    }
                }
                val small = body.copy(fontSize = 13.sp, lineHeight = 18.sp)
                FlowRow(
                    Modifier.wave(arrival, 1).fillMaxWidth().padding(top = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Its room at the end is what keeps a long place off the sunrise.
                    Text(now.place, style = small, color = muted, modifier = Modifier.padding(end = 14.dp).testTag("map-weather-place"))
                    if (now.sunLine != null || now.sunTimes.isNotEmpty()) {
                        FlowRow(Modifier.testTag("map-weather-sun"), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            now.sunLine?.let { Text(it, style = small, color = muted) }
                            now.sunTimes.forEach { sun ->
                                Row(
                                    Modifier.semantics(mergeDescendants = true) { contentDescription = sun.said },
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SunIcon(sun.up)
                                    Text(sun.at, style = small, color = muted, modifier = Modifier.clearAndSetSemantics {})
                                }
                            }
                        }
                    }
                }
                Box(Modifier.wave(arrival, 1)) { next() }
            }
        }
        Row(Modifier.align(Alignment.TopEnd).wave(arrival, 0).padding(top = 3.dp)) {
            YrButton(stringResource(R.string.weather_box_yr), "map-weather-yr", yrAddress)
            CloseCross(stringResource(R.string.nav_close), "map-weather-close", onClose)
        }
    }
}

@Composable
private fun SunIcon(up: Boolean) {
    val sun = WeatherColours.now.sun
    Canvas(Modifier.size(18.dp)) {
        val unit = size.width / 24f
        val line = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        withTransform({ scale(unit, unit, pivot = Offset.Zero) }) {
            drawPath(pathOf(HORIZON), sun, style = line)
            drawPath(pathOf(if (up) SUN_UP else SUN_DOWN), sun, style = line)
        }
    }
}

/** A tab for each day, columns of one width from edge to edge, the chosen one marked at its foot. */
@Composable
private fun Days(
    tabs: List<DayTab>,
    openAt: Int,
    symbols: Boolean,
    modifier: Modifier,
    onChoose: (String) -> Unit,
) {
    val colours = MaterialTheme.colorScheme
    val chosenGround = LocalLook.current.selected
    val choose = stringResource(R.string.weather_box_choose)
    val style =
        MaterialTheme.typography.bodySmall
            .figures()
            .copy(fontSize = 13.sp, lineHeight = 16.sp)
    Column(modifier) {
        HorizontalDivider(color = colours.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .selectableGroup()
                .testTag("map-weather-days")
                .semantics { contentDescription = choose },
        ) {
            tabs.forEachIndexed { i, tab ->
                key(tab.day.date) {
                    val chosen = i == openAt
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (chosen) chosenGround else Color.Transparent)
                            .drawBehind {
                                if (chosen) {
                                    val high = 3.dp.toPx()
                                    drawRect(colours.secondary, Offset(0f, size.height - high), Size(size.width, high))
                                }
                            }.selectable(selected = chosen, role = Role.Tab) { onChoose(tab.day.date) }
                            .semantics { contentDescription = tab.said }
                            .heightIn(min = 48.dp)
                            .padding(top = 7.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                            val ink = if (chosen) colours.onSurface else colours.onSurfaceVariant
                            val weight = if (chosen) FontWeight.Bold else FontWeight.Normal
                            WordsText(tab.short, style.copy(fontWeight = weight), color = ink)
                            if (symbols) WeatherSymbol(tab.day.sym, 30.dp, Modifier.padding(top = 1.dp, bottom = 2.dp))
                            WordsText(
                                tab.high ?: "–",
                                style.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 18.sp),
                                color = colours.onSurface,
                            )
                            WordsText(tab.low ?: "–", style, color = colours.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colours.outlineVariant)
    }
}

/**
 * The credit and when MET made the forecast, or when an old one was fetched. Over them, where the warnings
 * can be told ([warned], R52): that no warning does not mean it is safe, and whose the warnings in the rows are.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Foot(
    shown: Shown,
    words: WeatherWords,
    time: Long,
    warned: List<SourceLink>?,
) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style =
        MaterialTheme.typography.bodySmall
            .figures()
            .copy(fontSize = 12.5.sp, lineHeight = 18.sp)
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (warned != null) {
            Column(Modifier.fillMaxWidth().padding(top = if (warned.isEmpty()) 0.dp else 8.dp).testTag("map-weather-warning-foot")) {
                Box(Modifier.heightIn(min = 32.dp), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(R.string.warnings_safe), style = style, color = muted)
                }
                warned.forEach { credit -> Link(credit.name) { openAddress(context, credit.address) } }
            }
        }
        Link(stringResource(R.string.weather_box_credit)) { openAddress(context, MET_ADDRESS) }
        val forecast = shown.forecast
        val end = Modifier.weight(1f)
        if (shown.old) {
            Text(
                stringResource(R.string.weather_box_old, words.format.stamp(forecast.fetched, time)),
                style = style.copy(fontWeight = FontWeight.Bold),
                textAlign = TextAlign.End,
                modifier = end.testTag("map-weather-old"),
            )
        } else {
            Text(
                stringResource(R.string.weather_box_updated, words.format.stamp(forecast.updated, time)),
                style = style,
                color = muted,
                textAlign = TextAlign.End,
                modifier = end.testTag("map-weather-updated"),
            )
        }
    }
}

/** A link of the panel's foot, which the system opens in the browser. */
@Composable
private fun Link(
    text: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textDecoration = TextDecoration.Underline,
        )
    }
}

/** Hands an address to the system. Nothing is fetched by the app: the browser opens it, and only on a press. */
internal fun openAddress(
    context: Context,
    address: String,
) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
    context.openIfAvailable(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
