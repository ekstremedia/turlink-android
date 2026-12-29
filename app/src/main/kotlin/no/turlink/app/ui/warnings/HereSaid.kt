package no.turlink.app.ui.warnings

import no.turlink.app.R
import no.turlink.app.warnings.ShownAreas
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.Warned
import no.turlink.app.warnings.WarnedAt
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningPlace
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.counts
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.siteName
import no.turlink.app.warnings.sourcePage
import no.turlink.app.warnings.weatherArea

/*
 * What is warned where the map looks today, in words, for the chip's sign and the forecast panel's rows (map-screen R52, "The
 * sign on the chip", "In the forecast panel"): a port of `here` in the web's `WarningsOnMap.vue`. Plain data, so that "a
 * source that cannot be told is said" is tested on the data and on the screen.
 */

/** The answers on screen and what of them applies at the place looked at. */
data class WarnedHere(
    val shown: ShownWarnings,
    val found: WarnedAt,
)

/** A link to where the warnings are read at their source: what it says, and its address. */
data class SourceLink(
    val name: String,
    val address: String,
)

/** A line over the rows: a source that is being fetched, cannot be had or is old. */
data class NoteSaid(
    val text: String,
    val link: SourceLink? = null,
    /** The warnings it is about ("Snøskred"), for a link that stands apart from its words. */
    val kind: String? = null,
)

/** One warning at the place, as a row of the panel says it. */
data class RowSaid(
    val item: Item,
    /** 0 for a colour of MET's nobody here knows. */
    val level: Int,
    val title: String,
    /** MET's words for where its warning is, in their own language; null for NVE's, whose area is in [place]. */
    val area: WarningPlace?,
    val place: String,
)

/** The sign on the chip. */
data class SignSaid(
    /** The highest level of those that count, which colours it. */
    val level: Int,
    val count: Int,
    /** What a screen reader hears of it: every warning that counts, and from when an old list is. */
    val said: String,
    /** What a press opens when the sign stands alone, the most serious first. */
    val items: List<Item>,
)

/** All that is said of the place. */
data class HereSaid(
    val sign: SignSaid? = null,
    val rows: List<RowSaid> = emptyList(),
    val notes: List<NoteSaid> = emptyList(),
    /**
     * Whose the warnings in the rows are. Not null: the foot says that no warning is not the same as safe. Null where no
     * source can be told, and then nothing is said of safety either.
     */
    val credits: List<SourceLink>? = null,
)

/** The words of what [warned] holds. A source the list does not name (MET's, where the site has it off) is not spoken of. */
fun WarningWords.here(warned: WarnedHere): HereSaid {
    val shown = warned.shown
    val today = dayDate(0, shown.at)
    val present = Source.entries.filter { it != Source.WEATHER || shown.weather != null }
    val rows =
        present
            .flatMap { warned.found[it].orEmpty() }
            .sortedByDescending { it.level }
            .mapNotNull { row(shown, it) }
    val notes = mutableListOf<NoteSaid>()
    if (present.any { shown.pending(it) }) notes += NoteSaid(text(R.string.map_warnings_fetching))
    val olds = mutableListOf<String>()
    for (source in present) {
        val fetched = shown.fetched(source)
        val stale = shown.state(source) == SourceState.OLD
        // An old one that does not say from when it is cannot be leaned on: that is said, whatever it holds.
        if (warned.found[source] == null || (stale && fetched == null)) {
            if (!shown.pending(source)) {
                val link = SourceLink(siteName(source), sourcePage(source, language, today))
                notes += NoteSaid(unavailable(source), link)
            }
        } else if (stale && fetched != null) {
            val since = old(source, times.stamp(fetched))
            notes += NoteSaid(since)
            olds += since
        }
    }
    // The sign speaks of fewer than the rows: only of what counts for one.
    val signed = rows.filter { counts(it.item.source, it.level) }
    val sign =
        signed.takeIf { it.isNotEmpty() }?.let { all ->
            val each = all.map { listOfNotNull(it.title, it.area?.text, it.place).filter(String::isNotEmpty).joinToString(", ") }
            SignSaid(
                level = all.maxOf { it.level },
                count = all.size,
                said = sentences(each + olds),
                items = all.map { it.item },
            )
        }
    val known = present.any { warned.found[it] != null }
    return HereSaid(sign, rows, notes, credits = if (known) credits(rows.map { it.item.source }) else null)
}

private fun WarningWords.row(
    shown: ShownWarnings,
    warned: Warned,
): RowSaid? {
    val kind = warned.kind
    val item = Item(kind, warned.id)
    val everywhere = warned.everywhere
    val today = dayDate(0, shown.at)

    fun joined(vararg parts: String?) = parts.filterNotNull().filter(String::isNotEmpty).joinToString(" · ")

    return when (kind) {
        Source.AVALANCHE -> {
            val title = text(R.string.warnings_here_avalanche, "${warned.level}", levelName(warned.level))
            val place = joined(warned.name, text(R.string.warnings_no_map_area).takeIf { everywhere })
            RowSaid(item, warned.level, title, area = null, place = place)
        }

        Source.FLOOD, Source.LANDSLIDE -> {
            val warnings = if (kind == Source.FLOOD) shown.flood.warnings else shown.landslide.warnings
            val until = warnings.firstOrNull { it.id == warned.id }?.let { untilText(it, today) }
            val place = joined(until, text(R.string.warnings_no_map_area).takeIf { everywhere })
            // NVE's Norwegian, in every language of the app's.
            val area = WarningPlace(warned.name, WarningLanguage.NB).takeIf { it.text.isNotEmpty() }
            RowSaid(item, warned.level, hazardTitle(kind, warned.level), area, place)
        }

        Source.WEATHER -> {
            val warning = shown.weather?.warnings?.firstOrNull { it.id == warned.id } ?: return null
            val place =
                joined(
                    weatherPeriod(warning.from, warning.to, shown.at),
                    text(R.string.warnings_weather_no_area).takeIf { everywhere },
                )
            val area = weatherArea(warning.area, warning.areaEn, language)
            RowSaid(item, warned.level, weatherTitle(warning.event, warned.level), area, place)
        }
    }
}

/** Varsom's front page, in Norwegian or English. */
internal val WarningWords.varsomHome: String
    get() = "https://www.varsom.no/" + if (language == WarningLanguage.NB) "" else "en/"

/** Each source's own credit, for the rows that have its words: [of] are the rows' sources. */
internal fun WarningWords.credits(of: List<Source>): List<SourceLink> {
    val norwegian = language == WarningLanguage.NB
    val nve = SourceLink(text(R.string.map_warnings_credit_short), varsomHome)
    val met = SourceLink(text(R.string.warnings_weather_credit_short), "https://www.met.no/" + if (norwegian) "" else "en")
    return listOfNotNull(
        nve.takeIf { of.any { it != Source.WEATHER } },
        met.takeIf { of.any { it == Source.WEATHER } },
    )
}

private fun ShownWarnings.areas(source: Source): ShownAreas<*>? =
    when (source) {
        Source.AVALANCHE -> null
        Source.FLOOD -> flood
        Source.LANDSLIDE -> landslide
        Source.WEATHER -> weather
    }

internal fun ShownWarnings.pending(source: Source): Boolean =
    if (source == Source.AVALANCHE) avalanche.pending else areas(source)?.pending == true

internal fun ShownWarnings.state(source: Source): SourceState? = if (source == Source.AVALANCHE) avalanche.state else areas(source)?.state

/** [parts] after one another, for a screen reader: a stop between two, and no second one after a part that ends with its own. */
internal fun sentences(parts: List<String>): String =
    parts.withIndex().joinToString(" ") { (at, part) -> if (at == parts.lastIndex || part.endsWith('.')) part else "$part." }
