package no.turlink.app.ui.warnings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.theme.ForestCornerRadius
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.segmentColors
import no.turlink.app.warnings.AreaWarning
import no.turlink.app.warnings.MET_WARNINGS
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningPlace
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.WeatherWarning
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.laterWarnings
import no.turlink.app.warnings.siteName
import no.turlink.app.warnings.sourcePage
import no.turlink.app.warnings.tellsNone
import no.turlink.app.warnings.warningsOn
import no.turlink.app.warnings.weatherArea
import java.text.Collator
import java.util.Locale

/*
 * The list of every warning, source by source, and the list of those at one place (map-screen R52).
 */

/** Today, tomorrow and the day after: the day whose warnings are listed, and whose avalanche warning is read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayRow(
    day: Int,
    now: Long,
    words: WarningWords,
    onDay: (Int) -> Unit,
) {
    val named = words.text(R.string.map_warnings_days)
    val days =
        listOf(
            words.text(R.string.map_warnings_today),
            words.text(R.string.map_warnings_tomorrow),
            words.times.thirdDay(dayDate(2, now)),
        )
    val group = Modifier.fillMaxWidth().semantics { contentDescription = named }
    // The chosen day's own ground: the theme's for a chosen segment is the card's, on which it cannot be seen.
    val ground = LocalLook.current.selected
    // Three abreast break inside their names once the text is large: then they stand one over the other.
    if (largeText()) {
        val shape = RoundedCornerShape(ForestCornerRadius)
        Column(group.selectableGroup().border(1.dp, MaterialTheme.colorScheme.outline, shape).clip(shape)) {
            days.forEachIndexed { at, name ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(if (day == at) ground else Color.Transparent)
                        .selectable(selected = day == at, role = Role.RadioButton) { onDay(at) }
                        .heightIn(min = 48.dp)
                        .testTag("map-warning-sheet-day-$at")
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Body(name, weight = if (day == at) FontWeight.Bold else null)
                }
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(group) {
        days.forEachIndexed { at, name ->
            SegmentedButton(
                selected = day == at,
                onClick = { onDay(at) },
                shape = SegmentedButtonDefaults.itemShape(at, days.size),
                modifier = Modifier.heightIn(min = 48.dp).testTag("map-warning-sheet-day-$at"),
                // The chosen day is told by its ground; a tick would push a long name onto two lines.
                icon = {},
                colors = segmentColors(),
                label = {
                    val weight = if (day == at) FontWeight.Bold else FontWeight.Normal
                    Text(name, fontWeight = weight, textAlign = TextAlign.Center)
                },
            )
        }
    }
}

/** A day's sources in turn: MET's first, then the flood and landslide warnings, then every avalanche region. */
@Composable
internal fun AllWarnings(
    content: SheetContent,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
    onLink: (String) -> Unit,
) {
    Quiet(words.times.longDay(content.onDay))
    if (content.shown.weather != null) WeatherList(content, words, onShow, onLink)
    HazardList(content, Source.FLOOD, words, onShow, onLink)
    HazardList(content, Source.LANDSLIDE, words, onShow, onLink)
    AvalancheList(content, words, onShow)
}

@Composable
private fun Section(
    tag: String,
    heading: String,
    content: @Composable () -> Unit,
) {
    Part(Modifier.testTag(tag), heading) { content() }
}

/** That a day has no warning of a source, which is said only of a current list; else that it cannot be told. */
@Composable
private fun NoneToday(
    untold: Boolean,
    none: String,
    cannot: String,
    source: Source,
    page: String,
    onLink: (String) -> Unit,
) {
    Column {
        Body(if (untold) cannot else none)
        if (untold) Link(siteName(source), { onLink(page) })
    }
}

@Composable
private fun WeatherList(
    content: SheetContent,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
    onLink: (String) -> Unit,
) {
    val part = content.shown.weather ?: return
    Section("map-warning-weather", words.text(R.string.warnings_weather_title)) {
        if (part.state == SourceState.UNAVAILABLE) {
            Unavailable(content, words, Source.WEATHER)
            return@Section
        }
        val today = warningsOn(part.warnings, content.onDay, content.now)
        val later = laterWarnings(part.warnings, content.now)
        if (today.isEmpty()) {
            NoneToday(
                untold = !tellsNone(part.state, part.fetched, content.onDay),
                none = words.text(R.string.warnings_weather_none),
                cannot = words.text(R.string.warnings_weather_untold),
                source = Source.WEATHER,
                page = MET_WARNINGS,
                onLink = onLink,
            )
        }
        WeatherRows(content, today, words, onShow)
        if (later.isNotEmpty()) {
            Heading(words.text(R.string.warnings_weather_later))
            WeatherRows(content, later, words, onShow)
        }
    }
}

@Composable
private fun WeatherRows(
    content: SheetContent,
    warnings: List<WeatherWarning>,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
) {
    Column {
        warnings.forEachIndexed { at, one ->
            val level = one.level.takeIf { it != 0 }
            WarningRow(level, level?.toString() ?: "?", "map-warning-weather-${one.id}", at == 0, {
                onShow(SheetView.One(Item(Source.WEATHER, one.id)))
            }) {
                RowWords(
                    title = words.weatherTitle(one.event, one.level),
                    area = weatherArea(one.area, one.areaEn, words.language),
                    under = words.weatherPeriod(one.from, one.to, content.now),
                )
            }
        }
    }
}

/** A row's words: what it is, where in the source's words, and until when. */
@Composable
private fun RowWords(
    title: String,
    area: WarningPlace?,
    under: String?,
) {
    Body(title)
    area?.let { Theirs(it.text, it.language, style = quietStyle) }
    if (!under.isNullOrEmpty()) Quiet(under)
}

@Composable
private fun HazardList(
    content: SheetContent,
    source: Source,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
    onLink: (String) -> Unit,
) {
    val flood = source == Source.FLOOD
    val tag = if (flood) "map-warning-flood" else "map-warning-landslide"
    val heading = if (flood) R.string.map_warnings_flood else R.string.map_warnings_landslide
    Section(tag, words.text(heading)) {
        val part = content.hazard(source)
        if (part.state == SourceState.UNAVAILABLE) {
            Unavailable(content, words, source)
            return@Section
        }
        val warnings: List<AreaWarning> = warningsOn(part.warnings, content.onDay, content.now)
        if (warnings.isEmpty()) {
            NoneToday(
                untold = !tellsNone(part.state, part.fetched, content.onDay),
                none = words.text(if (flood) R.string.warnings_flood_none else R.string.warnings_landslide_none),
                cannot = words.text(if (flood) R.string.warnings_flood_untold else R.string.warnings_landslide_untold),
                source = source,
                page = sourcePage(source, words.language, content.onDay),
                onLink = onLink,
            )
            return@Section
        }
        Column {
            warnings.forEachIndexed { at, one ->
                WarningRow(one.level, "${one.level}", "map-warning-area-${one.id}", at == 0, {
                    onShow(SheetView.One(Item(source, one.id)))
                }) {
                    RowWords(
                        title = words.hazardLevel(one.level),
                        area = WarningPlace(one.area, WarningLanguage.NB),
                        under = words.untilText(one, content.onDay),
                    )
                }
            }
        }
    }
}

/** A region's name, or its number where neither the shapes nor its texts are here. */
private fun SheetContent.nameOf(
    words: WarningWords,
    region: Int,
): String = regionName(region) ?: words.text(R.string.warnings_region, "$region")

@Composable
private fun AvalancheList(
    content: SheetContent,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
) {
    Section("map-warning-avalanche", words.text(R.string.map_warnings_avalanche)) {
        if (content.shown.avalanche.state == SourceState.UNAVAILABLE) {
            Unavailable(content, words, Source.AVALANCHE)
            return@Section
        }
        val levels = content.levels
        Quiet(words.text(R.string.warnings_pick))
        if (levels == null) {
            Body(words.text(R.string.warnings_note_no_day), Modifier.testTag("map-warning-unknown"))
        }
        val names = Collator.getInstance(Locale.forLanguageTag("nb"))
        val regions =
            content
                .regions()
                .map { Triple(it, levels?.get(it), content.nameOf(words, it)) }
                .sortedWith { a, b ->
                    // The highest level of the day first, and unknown after not assessed.
                    val byLevel = (b.second ?: -1).compareTo(a.second ?: -1)
                    if (byLevel != 0) byLevel else names.compare(a.third, b.third)
                }
        Column {
            regions.forEachIndexed { at, (region, level, name) ->
                WarningRow(level, signOf(level), "map-warning-region-$region", at == 0, {
                    onShow(SheetView.One(Item(Source.AVALANCHE, "$region")))
                }) {
                    Body(name)
                    Quiet(words.levelName(level))
                }
            }
        }
    }
}

/** One warning at the pressed place, in words. */
private class Told(
    val level: Int?,
    val sign: String,
    val title: String,
    val area: WarningPlace?,
    val under: String?,
)

private fun SheetContent.told(
    words: WarningWords,
    item: Item,
): Told {
    val (source, id) = item
    return when (source) {
        Source.AVALANCHE -> {
            val region = id.toIntOrNull()
            val level = region?.let { levels?.get(it) }
            val name = region?.let { nameOf(words, it) }
            val title =
                if (shown.avalanche.state == SourceState.UNAVAILABLE) words.unavailable(source) else words.levelName(level)
            Told(level, signOf(level), title, null, name)
        }

        Source.WEATHER -> {
            val part = shown.weather
            val found = listedWeather(id)
            if (found == null) {
                // A source that is not available has none to find: that says nothing of whether the warning still holds.
                val missing =
                    when {
                        part == null || part.state == SourceState.UNAVAILABLE -> words.unavailable(source)
                        id in part.lapsed -> words.text(R.string.warnings_weather_lapsed)
                        else -> words.text(R.string.warnings_gone)
                    }
                Told(null, "?", missing, null, null)
            } else {
                val level = found.level.takeIf { it != 0 }
                Told(
                    level = level,
                    sign = level?.toString() ?: "?",
                    title = words.weatherTitle(found.event, found.level),
                    area = weatherArea(found.area, found.areaEn, words.language),
                    under = words.weatherPeriod(found.from, found.to, now),
                )
            }
        }

        Source.FLOOD, Source.LANDSLIDE -> {
            val found = listedArea(source, id)
            if (found == null) {
                val gone = hazard(source).state != SourceState.UNAVAILABLE
                val missing = if (gone) words.text(R.string.warnings_gone) else words.unavailable(source)
                Told(null, "?", missing, null, null)
            } else {
                Told(
                    level = found.level,
                    sign = "${found.level}",
                    title = words.hazardTitle(source, found.level),
                    area = WarningPlace(found.area, WarningLanguage.NB),
                    under = words.untilText(found, onDay),
                )
            }
        }
    }
}

/** The warnings that lie over one another where the map was pressed, in the order the state was opened with. */
@Composable
internal fun WarningsHere(
    content: SheetContent,
    items: List<Item>,
    words: WarningWords,
    onShow: (SheetView) -> Unit,
) {
    Column(verticalArrangement = Arrangement.Top) {
        items.forEachIndexed { at, item ->
            val told = content.told(words, item)
            val tag = "map-warning-here-${item.source.wire}-${item.id}"
            WarningRow(told.level, told.sign, tag, at == 0, { onShow(SheetView.One(item)) }) {
                RowWords(told.title, told.area, told.under)
            }
        }
    }
}
