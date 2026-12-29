package no.turlink.app.ui.warnings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.warnings.HazardSaid
import no.turlink.app.warnings.MetSaid
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningPlace
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.hazard
import no.turlink.app.warnings.met
import no.turlink.app.warnings.metTimes
import no.turlink.app.warnings.moment
import no.turlink.app.warnings.osloDate
import no.turlink.app.warnings.said
import no.turlink.app.warnings.sourcePage
import no.turlink.app.warnings.weatherArea

/*
 * The warnings that have areas of their own, whole: NVE's flood and landslide warnings and MET's weather warnings.
 */

/** The page on Varsom of a flood or landslide warning's own day, not of the one chosen in the list. */
internal fun SheetContent.hazardPage(
    words: WarningWords,
    source: Source,
    id: String,
): String {
    val from = hazard(source).warnings.firstOrNull { it.id == id }?.from ?: hazardText(id)?.validFrom
    return sourcePage(source, words.language, from?.let(::osloDate) ?: onDay)
}

/** One flood or landslide warning, whole (map-screen R52). */
@Composable
internal fun AreaDanger(
    content: SheetContent,
    source: Source,
    id: String,
    words: WarningWords,
    onLink: (String) -> Unit,
) {
    val part = content.hazard(source)
    if (part.state == SourceState.UNAVAILABLE) {
        Unavailable(content, words, source)
        return
    }
    val texts = content.texts
    val listed = content.listedArea(source, id)
    val warning = content.hazardText(id)
    val own = warning?.level
    val fetched = texts?.fetched
    val older = fetched != null && part.fetched != null && fetched < part.fetched
    // The warning's own level, else the list's; an older text than the list gives way to it.
    val level = if (own != null && !(older && listed != null)) own else listed?.level
    val area = listed?.area?.ifEmpty { null } ?: warning?.let { said(it.fields.opt("Area")) }
    // A current list without it says it is gone. One that is not current says so only beside texts that were had.
    val gone = listed == null && (part.state == SourceState.OK || (texts != null && texts.state != SourceState.UNAVAILABLE))
    // Nothing is left to head one that is gone and has no text: no level of it is unknown.
    if (listed != null || warning != null) {
        val title = level?.let { words.hazardTitle(source, it) } ?: words.text(R.string.warnings_unknown)
        Head(level, level?.toString() ?: "?", title) {
            area?.let { Theirs(it, WarningLanguage.NB, style = quietStyle) }
            // With no text there are no times below, and one that ends in the morning would read as the whole day.
            if (warning == null && listed != null) {
                Quiet(words.text(R.string.warnings_valid, words.times.stamp(listed.from), words.times.stamp(listed.to)))
            }
        }
    }
    if (fetched != null && own != null && level != own) {
        LevelChanged(words, fetched) { onLink(content.hazardPage(words, source, id)) }
    }
    if (listed != null && !part.pending && part.outlines?.containsKey(id) != true) {
        // The counties and municipalities are pointed to only where they are listed further down.
        val placed =
            warning != null &&
                (said(warning.fields.opt("CountyList")) != null || said(warning.fields.opt("MunicipalityList")) != null)
        val text = if (placed) R.string.warnings_check_area else R.string.warnings_area_not_shown
        Body(words.text(text), Modifier.testTag("map-warning-mapless"), weight = FontWeight.Bold)
    }
    when {
        gone -> {
            Body(words.text(R.string.warnings_gone), Modifier.testTag("map-warning-gone"), weight = FontWeight.Bold)
        }

        texts == null -> {
            Quiet(words.text(R.string.warnings_loading))
        }

        // A warning with no text is one that could not be had, never no warning.
        texts.state == SourceState.UNAVAILABLE || warning == null -> {
            Body(words.text(R.string.warnings_no_text), Modifier.testTag("map-warning-no-text"))
        }
    }
    if (warning != null) {
        val said = remember(warning, words, area) { words.hazard(warning, area) }
        Whole(said, words)
    }
}

@Composable
private fun Whole(
    said: HazardSaid,
    words: WarningWords,
) {
    val language = words.language
    Column(Modifier.testTag("map-warning-text"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Main(said.main, language)
        Changes(said.changes)
        Times(said.times)
        for (passage in said.passages) {
            Part(heading = words.text(passage.heading)) { Theirs(passage.text, language) }
        }
        if (said.updates.isNotEmpty()) {
            Part(heading = words.text(R.string.warnings_area_updates)) {
                for (update in said.updates) {
                    Column {
                        update.time?.let { Quiet(it) }
                        update.text?.let { Theirs(it, language) }
                    }
                }
            }
        }
        if (said.facts.isNotEmpty()) Part { Facts(said.facts, values = language) }
        More(said.more, words)
    }
}

/**
 * One of MET's weather warnings, whole (map-screen R52): where and when, what is expected, what to do and what may happen.
 * Our words are the headings and the event's and level's names; MET's are as MET wrote them.
 */
@Composable
internal fun WeatherDanger(
    content: SheetContent,
    id: String,
    words: WarningWords,
) {
    val part = content.shown.weather
    if (part == null || part.state == SourceState.UNAVAILABLE) {
        Unavailable(content, words, Source.WEATHER)
        return
    }
    val texts = content.texts
    val listed = content.listedWeather(id)
    val warning = content.metText(id)
    val fetched = texts?.fetched
    val older = fetched != null && part.fetched != null && fetched < part.fetched
    val own = warning?.level?.takeIf { it != 0 }
    val inList = listed?.level?.takeIf { it != 0 }
    // An older text than the list gives way to it, as NVE's does.
    val level = if (older && inList != null) inList else own ?: inList
    val event = warning?.let { said(it.fields.opt("event")) } ?: listed?.event
    val area: WarningPlace? =
        warning?.let { said(it.fields.opt("area")) }?.let { WarningPlace(it, words.language) }
            ?: listed?.let { weatherArea(it.area, it.areaEn, words.language) }
    val lapsed = id in part.lapsed
    val gone =
        listed == null && !lapsed && (part.state == SourceState.OK || (texts != null && texts.state != SourceState.UNAVAILABLE))
    if (listed != null || warning != null) {
        Head(level, level?.toString() ?: "?", words.weatherTitle(event, level ?: 0)) {
            area?.let { Theirs(it.text, it.language, style = quietStyle) }
        }
    }
    if (older && own != null && level != own) LevelChanged(words, fetched, link = null)
    if (listed != null && !part.pending && part.outlines?.containsKey(id) != true) {
        val text = if (area != null) R.string.warnings_weather_unknown_where else R.string.warnings_weather_no_place
        Body(words.text(text), Modifier.testTag("map-warning-mapless"), weight = FontWeight.Bold)
    }
    // As far as MET says them, from the text where it is here.
    if (warning != null) {
        Times(words.metTimes(warning.from, warning.to, moment(warning.fields.opt("ending"))))
    } else if (listed != null) {
        Times(words.metTimes(listed.from, listed.to, null))
    }
    if (lapsed) {
        Body(words.text(R.string.warnings_weather_lapsed), Modifier.testTag("map-warning-lapsed"), weight = FontWeight.Bold)
    }
    when {
        gone -> {
            Body(words.text(R.string.warnings_gone), Modifier.testTag("map-warning-gone"), weight = FontWeight.Bold)
        }

        texts == null -> {
            Quiet(words.text(R.string.warnings_loading))
        }

        texts.state == SourceState.UNAVAILABLE || warning == null -> {
            Body(words.text(R.string.warnings_weather_no_text), Modifier.testTag("map-warning-no-text"))
        }
    }
    if (warning != null) {
        val said = remember(warning, words) { words.met(warning) }
        Whole(said, words)
    }
}

@Composable
private fun Whole(
    said: MetSaid,
    words: WarningWords,
) {
    val language = words.language
    Column(Modifier.testTag("map-warning-text"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Main(said.name, language)
        said.response?.let { Theirs(it, language, weight = FontWeight.Bold) }
        for (passage in said.passages) {
            Part(heading = words.text(passage.heading)) { Theirs(passage.text, language) }
        }
        if (said.facts.isNotEmpty()) Part { Facts(said.facts, values = language) }
        More(said.more, words)
    }
}
