package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.links.openInBrowser
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.LatLon
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart
import no.turlink.app.ui.warnings.Link
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.ui.warnings.WarningSheetState
import no.turlink.app.ui.warnings.largeText
import no.turlink.app.ui.warnings.rememberWarningWords
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.WarningsSite
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.sourcePage
import java.time.LocalDate

/*
 * The warnings on the live map beyond the areas themselves (map-screen R52): what is kept for them while the map is kept, the
 * group in the layers panel, the map's notes about a layer that is on, and the passing message for a day with no warning.
 */

/** What the map screen has of the warnings, as of this composition. */
@Stable
internal class WarnedMap(
    private val hold: MapWarnings,
    /** The dialog's, whose day is the map's too. */
    val sheet: WarningSheetState,
    /** The layers that are switched on. */
    val on: Set<Source>,
    /** What there is to show, or null before it has been looked at. */
    val shown: ShownWarnings?,
    /** [shown] once it has been asked for, for a layer that is on: what the map may speak from. */
    val asked: ShownWarnings?,
    /** What the map draws; null while every switch is off. */
    val picture: WarningPicture?,
) {
    /** Something here needs the warnings ([MapWarnings.need]). */
    fun need() = hold.need()

    /** Whether the site has the warnings off: then nothing of them is offered. */
    val off: Boolean get() = shown?.site == WarningsSite.OFF

    /** The layers that are on, where the site has the warnings: whose credit is owed. */
    val credited: Set<Source> get() = if (off) emptySet() else on

    /**
     * A press at [at] that nothing lying over the areas took. It opens what is warned there. One that [closed] the forecast or the
     * layers panel was that alone, and while a zone is placed or a trip is cut ([busy]) it opens nothing.
     */
    fun press(
        at: LatLon,
        closed: Boolean,
        busy: Boolean,
    ) {
        if (closed || busy) return
        val items = picture?.let { warningsAt(it.areas, at.lon, at.lat) }.orEmpty()
        if (items.isNotEmpty()) sheet.openAt(items)
    }
}

/** The client asks only while the map is in front of the person. Composed before what needs the warnings, so that it is told first. */
@Composable
internal fun WarningsInUse(
    warnings: MapWarnings,
    inFront: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(warnings, lifecycle, inFront) {
        if (!inFront) return@LaunchedEffect
        // Nothing is asked behind another screen, in the background or with the screen off, also while a walk is recorded.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            warnings.use(true)
            try {
                awaitCancellation()
            } finally {
                warnings.use(false)
            }
        }
    }
}

/**
 * Keeps the warnings for the map. They are asked for while a layer is on and the map is in front, and at no other time by
 * this: what the chip's sign asks for is its own.
 */
@Composable
internal fun rememberWarnedMap(
    hold: MapWarnings,
    settings: DeviceSettings,
    inFront: Boolean,
): WarnedMap {
    // Another sheet is another client: the graph was made again.
    val sheet = hold.sheet
    val client = remember(sheet) { hold.client }
    val on = remember(settings.avalanche, settings.flood, settings.landslide) { warningLayersOn(settings) }
    val any = on.isNotEmpty()
    // What was read, and whether it was asked for when it was: what there is before that says nothing of a source.
    var read by remember(client) { mutableStateOf<Pair<Boolean, ShownWarnings>?>(null) }
    LaunchedEffect(client, any, inFront) {
        if (!inFront) return@LaunchedEffect
        if (any) hold.need()
        client.shown.collect { read = any to it }
    }
    var picture by remember(client) { mutableStateOf<WarningPicture?>(null) }
    LaunchedEffect(client, sheet, on) {
        if (on.isEmpty()) {
            picture = null
        } else {
            warningPictures(client.shown, on, snapshotFlow { sheet.day }).collect { picture = it }
        }
    }
    return WarnedMap(hold, sheet, on, read?.second, read?.takeIf { it.first && any }?.second, picture)
}

/**
 * Says, once and in passing, that the chosen day has no flood or landslide warning: an empty map is then an answer and not a
 * fault. [say] puts up the note.
 */
@Composable
internal fun SayQuietDay(
    warnings: WarnedMap,
    inFront: Boolean,
    say: (words: Int, tag: String) -> Unit,
) {
    val told = rememberSaveable { ArrayList<String>() }
    val quiet =
        remember(warnings.asked, warnings.on, warnings.sheet.day) {
            warnings.asked?.let { quietDay(it, warnings.on, warnings.sheet.day) }
        }
    LaunchedEffect(quiet, inFront) {
        if (quiet == null || !inFront) return@LaunchedEffect
        val key = "${quiet.date} ${quiet.sources.joinToString(" ") { it.wire }}"
        if (key in told) return@LaunchedEffect
        told.add(key)
        val words =
            when {
                quiet.sources.size > 1 -> R.string.warnings_none_both
                quiet.sources.first() == Source.FLOOD -> R.string.warnings_flood_none
                else -> R.string.warnings_landslide_none
            }
        say(words, "map-warnings-none")
    }
}

/**
 * Whether it is to be said that the warnings are being fetched: a layer is on and what it draws from has been on its way for
 * longer than a fetch usually takes.
 */
@Composable
internal fun fetchingLate(warnings: WarnedMap): Boolean {
    val of = warnings.asked
    val waiting =
        warnings.on.isNotEmpty() &&
            !warnings.off &&
            (of == null || of.avalanche.pending || of.flood.pending || of.landslide.pending)
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(waiting) {
        late = false
        if (waiting) {
            delay(2L * Motion.SCREEN_MS)
            late = true
        }
    }
    return late && waiting
}

// ----------------------------------------------------------------------------------------------------------------------
// The map's notes

/** The words of one line of the map's note. */
private fun WarningWords.line(note: WarningNote): String =
    when (note.kind) {
        NoteKind.OLD -> old(note.source, times.stamp(note.fetched ?: 0))
        NoteKind.UNAVAILABLE -> unavailable(note.source)
        NoteKind.NO_AREAS -> text(R.string.warnings_note_areas)
        NoteKind.NO_DAY -> text(R.string.warnings_note_no_day)
        NoteKind.NOT_ON_MAP ->
            text(if (note.source == Source.FLOOD) R.string.warnings_flood_no_area else R.string.warnings_landslide_no_area)
        NoteKind.UNTOLD ->
            text(if (note.source == Source.FLOOD) R.string.warnings_flood_untold else R.string.warnings_landslide_untold)
    }

/**
 * What the map has to say of the layers that are on, a line for each thing: [date] is the chosen day, which a link to Varsom
 * opens on. Only the first line that the warnings themselves answer offers the list ([onRead]).
 */
@Composable
internal fun WarningNotesPane(
    notes: List<WarningNote>,
    date: LocalDate,
    onRead: () -> Unit,
    modifier: Modifier = Modifier,
    /** As high as it may be; what is more is scrolled. */
    most: Dp = Dp.Unspecified,
) {
    val words = rememberWarningWords()
    val context = LocalContext.current
    val first = notes.indexOfFirst { it.asksToRead }
    // As wide as every other note at the foot, so that its edges are theirs.
    Pane(
        modifier =
            modifier.widthIn(max = NoteWidest).fillMaxWidth().testTag("map-warnings-note").semantics {
                liveRegion =
                    LiveRegionMode.Polite
            },
    ) {
        Column(
            Modifier.heightIn(max = most).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            notes.forEachIndexed { at, note ->
                val read = at == first
                val actions: @Composable () -> Unit = {
                    if (read) {
                        // Under the words it starts their line; beside them it ends it.
                        val edge = if (largeText() || note.link) Modifier.wordsAtStart() else Modifier.wordsAtEnd()
                        TextButton(onClick = onRead, modifier = edge.heightIn(min = 48.dp).testTag("map-warnings-read")) {
                            Text(words.text(R.string.warnings_note_read))
                        }
                    }
                    if (note.link) {
                        Link("Varsom.no", onClick = { openInBrowser(context, sourcePage(note.source, words.language, date)) })
                    }
                }
                val text: @Composable (Modifier) -> Unit = {
                    Text(words.line(note), it.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
                }
                // Two ways on, or large text: they stand under the words, which would else have no room. With large text one
                // stands under the other, so that neither is broken.
                if (largeText()) {
                    Column {
                        text(Modifier)
                        actions()
                    }
                } else if (read && note.link) {
                    Column {
                        text(Modifier)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            actions()
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        text(Modifier.weight(1f))
                        actions()
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------------------------------------------------------
// The layers panel

/** The switches, in their order, with the web's icons and words. */
private val SWITCHES =
    listOf(
        Triple(Source.AVALANCHE, R.string.map_warnings_avalanche, R.drawable.ic_web_triangle_alert),
        Triple(Source.FLOOD, R.string.map_warnings_flood, R.drawable.ic_web_waves),
        Triple(Source.LANDSLIDE, R.string.map_warnings_landslide, R.drawable.ic_web_rockslide),
    )

/**
 * The layers panel's group "Warnings": a switch for each kind that is drawn and, under them, the day the map draws and the
 * way to every warning as a list. The two are there, and shut, while every switch is off.
 */
@Composable
internal fun WarningsGroup(
    warnings: WarnedMap,
    onSwitch: (Source) -> Unit,
    onList: () -> Unit,
) {
    val any = warnings.on.isNotEmpty()
    // The row has been put up: which day it is is looked at again.
    LaunchedEffect(warnings.sheet, any) { if (any) warnings.need() }
    Heading(R.string.map_warnings_group)
    SWITCHES.forEach { (source, words, icon) ->
        SwitchRow(stringResource(words), source in warnings.on, "map-layer-${source.wire}", { onSwitch(source) }, icon)
    }
    // With nothing asked for, the list's clock is from whenever it was made.
    val now = warnings.asked?.at ?: System.currentTimeMillis()
    DaysAndList(
        day = warnings.sheet.day,
        now = now,
        enabled = any,
        onDay = {
            warnings.need()
            warnings.sheet.day = it
        },
        onList = onList,
    )
}

/** The web's `.map-warning-row`: today, tomorrow and the day after, and the button for the list. */
@Composable
private fun DaysAndList(
    day: Int,
    now: Long,
    enabled: Boolean,
    onDay: (Int) -> Unit,
    onList: () -> Unit,
) {
    val words = rememberWarningWords()
    val names =
        listOf(
            words.text(R.string.map_warnings_today),
            words.text(R.string.map_warnings_tomorrow),
            words.times.thirdDay(dayDate(2, now)),
        )
    val named = words.text(R.string.map_warnings_days)
    val list = words.text(R.string.map_warnings_regions)
    // With large text three abreast break inside their names: then they stand one over the other, and the button under.
    val stacked = largeText()
    val shape = RoundedCornerShape(8.dp)
    val edge = MaterialTheme.colorScheme.outline
    val chosen = LocalLook.current.selected

    val one: @Composable (Int, Modifier) -> Unit = { at, modifier ->
        Box(
            modifier
                .background(if (day == at) chosen else Color.Transparent)
                .selectable(selected = day == at, enabled = enabled, role = Role.RadioButton) { onDay(at) }
                .heightIn(min = 48.dp)
                .testTag("map-warning-day-$at")
                .padding(horizontal = if (stacked) 12.dp else 2.dp, vertical = 4.dp),
            contentAlignment = if (stacked) Alignment.CenterStart else Alignment.Center,
        ) {
            WordsText(
                names[at],
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (day == at) FontWeight.Bold else FontWeight.Normal,
                        textAlign = if (stacked) TextAlign.Start else TextAlign.Center,
                    ),
            )
        }
    }
    val group =
        Modifier
            .semantics { contentDescription = named }
            .selectableGroup()
            .border(1.dp, edge, shape)
            .clip(shape)
    val button: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            modifier
                .border(1.dp, edge, shape)
                .clip(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onList)
                .heightIn(min = 48.dp)
                .testTag("map-warning-list")
                .semantics(mergeDescendants = true) { contentDescription = list }
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WebIcon(R.drawable.ic_web_list)
            if (stacked) Text(list, Modifier.weight(1f).clearAndSetSemantics {})
        }
    }
    val faded = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).alpha(if (enabled) 1f else DISABLED)
    if (stacked) {
        Column(faded, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(group.fillMaxWidth()) { names.indices.forEach { one(it, Modifier.fillMaxWidth()) } }
            button(Modifier.fillMaxWidth())
        }
    } else {
        Row(faded, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            // Each is as wide as its own name in bold asks for, with the same room round it, so that nothing moves when another is chosen.
            val measurer = rememberTextMeasurer()
            val bold = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
            val room = with(LocalDensity.current) { 16.dp.toPx() }
            val wide = remember(names, bold, room) { names.map { measurer.measure(it, bold, maxLines = 1).size.width + room } }
            Row(group.weight(1f)) { names.indices.forEach { one(it, Modifier.weight(wide[it])) } }
            button(Modifier.size(48.dp))
        }
    }
}

private const val DISABLED = 0.38f

/** The list's button, from the layers panel: the panel shuts, as on the web, and the dialog opens on every warning. */
internal fun openWarningList(
    warnings: WarnedMap,
    closeLayers: () -> Unit,
) {
    closeLayers()
    warnings.sheet.open(SheetView.All)
}
