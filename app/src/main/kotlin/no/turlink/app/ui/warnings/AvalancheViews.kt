package no.turlink.app.ui.warnings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.warnings.AvalancheSaid
import no.turlink.app.warnings.AvalancheText
import no.turlink.app.warnings.Problem
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.Texts
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.avalanche
import no.turlink.app.warnings.varsomRegion
import no.turlink.app.warnings.warningOn

/** The sign of a level: `?` for unknown, `–` for not assessed. */
internal fun signOf(level: Int?): String =
    when (level) {
        null -> "?"
        0 -> "–"
        else -> "$level"
    }

/** The warning of one region for the chosen day, among the texts that are here. */
private fun SheetContent.warningOf(region: Int): AvalancheText? {
    val read = texts ?: return null
    return warningOn(Texts(read.state, read.fetched, avalancheTexts), region, onDay, now)
}

/** The page on Varsom of a region on the chosen day. */
internal fun SheetContent.regionPage(
    words: WarningWords,
    region: Int,
): String =
    varsomRegion(
        words.language,
        warningOf(region)?.regionName?.ifEmpty { null } ?: regionName(region) ?: "",
        onDay,
    )

/**
 * The avalanche warning of one region and day, whole (map-screen R52). The level is the text's own, else the list's; a text
 * from an older copy than the list's (NVE's English is a copy of its own) gives way to the list, so that the sheet never says
 * less than the map.
 */
@Composable
internal fun RegionWarning(
    content: SheetContent,
    region: Int,
    words: WarningWords,
    onLink: (String) -> Unit,
) {
    val source = content.shown.avalanche
    if (source.state == SourceState.UNAVAILABLE) {
        Unavailable(content, words, Source.AVALANCHE)
        return
    }
    val texts = content.texts
    val warning = content.warningOf(region)
    val listed = content.levels?.get(region)
    val own = warning?.dangerLevel
    val older = texts?.fetched.let { fetched -> fetched != null && source.fetched != null && fetched < source.fetched }
    val level = if (own != null && !(older && listed != null)) own.takeIf { it in 0..5 } else listed
    val named = words.levelName(level)
    val title = if (level != null && level > 0) "${words.text(R.string.warnings_danger, "$level")}: $named" else named
    Head(level, signOf(level), title) { Quiet(words.times.longDay(content.onDay)) }
    // It is never contradicted in silence: from when the text is, where the level above it is not its own.
    val changed = texts?.fetched?.takeIf { own != null && own in 0..5 && level != own }
    if (changed != null) LevelChanged(words, changed) { onLink(content.regionPage(words, region)) }
    when {
        texts == null -> {
            Quiet(words.text(R.string.warnings_loading))
        }

        // A level with no text is a warning that could not be had, never no warning.
        texts.state == SourceState.UNAVAILABLE || (warning == null && level != null) -> {
            Body(words.text(R.string.warnings_no_text), Modifier.testTag("map-warning-no-text"))
        }

        warning == null -> {
            Body(words.text(R.string.warnings_unknown_region), Modifier.testTag("map-warning-unknown"))
        }

        else -> {
            val said = remember(warning, words) { words.avalanche(warning) }
            Whole(said, words)
        }
    }
    if (warning != null) English(words)
}

@Composable
private fun Whole(
    said: AvalancheSaid,
    words: WarningWords,
) {
    val language = words.language
    Column(Modifier.testTag("map-warning-text"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Main(said.main, language)
        Changes(said.changes)
        Times(said.times)
        said.emergency?.let {
            Part(Modifier.testTag("map-warning-emergency"), words.text(R.string.warnings_emergency)) {
                Theirs(it, language, weight = FontWeight.Bold)
            }
        }
        if (said.advice.isNotEmpty()) {
            Part(heading = words.text(R.string.warnings_advice)) {
                for (advice in said.advice) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", Modifier.clearAndSetSemantics {}, style = bodyStyle)
                        Theirs(advice, language, Modifier.weight(1f))
                    }
                }
            }
        }
        if (said.problems.isNotEmpty()) {
            Part(heading = words.text(R.string.warnings_problems)) {
                said.problems.forEachIndexed { at, problem -> OneProblem(problem, words, first = at == 0) }
            }
        }
        for (passage in said.passages) {
            Part(heading = words.text(passage.heading)) { Theirs(passage.text, language) }
        }
        said.mountain?.let { mountain ->
            Part(heading = words.text(R.string.warnings_mountain)) {
                for (line in mountain.lines) Theirs(line, language)
                Facts(mountain.rows, values = language, labels = language)
                mountain.saved?.let { Quiet(words.text(R.string.warnings_saved, it)) }
            }
        }
        Who(said, words)
        More(said.more, words)
    }
}

/** Municipalities, counties and the forecaster. */
@Composable
private fun Who(
    said: AvalancheSaid,
    words: WarningWords,
) {
    val facts =
        listOfNotNull(
            said.municipalities?.let { fact("MunicipalityList", words.text(R.string.warnings_municipalities), it) },
            said.counties?.let { fact("CountyList", words.text(R.string.warnings_counties), it) },
            said.forecaster?.let { fact("Author", words.text(R.string.warnings_author), it) },
        )
    if (facts.isNotEmpty()) Part { Facts(facts, values = words.language) }
}

@Composable
private fun OneProblem(
    problem: Problem,
    words: WarningWords,
    first: Boolean,
) {
    val language = words.language
    Column(Modifier.padding(top = if (first) 0.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        problem.name?.let { Heading(it, language) }
        problem.level?.let { Theirs(it, language, style = quietStyle, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        problem.summary?.let { Theirs(it, language) }
        problem.aspects?.let { exposed ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Compass(exposed)
                Column(Modifier.weight(1f)) {
                    Quiet(words.text(R.string.warnings_problem_aspects))
                    Body(problem.aspectNames.ifEmpty { "–" })
                }
            }
        }
        Facts(problem.facts, values = language)
    }
}

/**
 * The eight directions from north, clockwise, those exposed filled. North is up, and its letter stands over the circle. The
 * words beside it name the same, so it is not read.
 */
@Composable
private fun Compass(exposed: List<Boolean>) {
    val on = MaterialTheme.colorScheme.secondary
    val off = MaterialTheme.colorScheme.outlineVariant
    // The card's own ground, so that the sectors are apart.
    val line = MaterialTheme.colorScheme.surfaceContainerHighest
    val measurer = rememberTextMeasurer()
    val letter = bodyStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Canvas(Modifier.size(width = 72.dp, height = 88.dp)) {
        val north = measurer.measure("N", letter)
        val across = size.width
        val top = size.height - across
        val inset = 1.dp.toPx()
        val circle = Size(across - 2 * inset, across - 2 * inset)
        val corner = Offset(inset, top + inset)
        val apart = Stroke(1.5.dp.toPx())
        exposed.forEachIndexed { at, open ->
            // Canvas counts from east: north is a quarter back.
            val start = at * SECTOR - QUARTER - SECTOR / 2
            drawArc(if (open) on else off, start, SECTOR, useCenter = true, topLeft = corner, size = circle)
            drawArc(line, start, SECTOR, useCenter = true, topLeft = corner, size = circle, style = apart)
        }
        drawText(north, topLeft = Offset((across - north.size.width) / 2, top - north.size.height))
    }
}

private const val SECTOR = 45f
private const val QUARTER = 90f
