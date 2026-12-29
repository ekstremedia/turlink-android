package no.turlink.app.ui.warnings

import no.turlink.app.R
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.warnings.Crossing
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarnedAlong
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.counts
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.siteName
import no.turlink.app.warnings.sourcePage
import no.turlink.app.warnings.weatherArea
import java.time.LocalDate

/*
 * What the previewed route runs into, in words (map-screen R52, "Along a route"): a port of `along` and `crossingRow` in the
 * web's `WarningsOnMap.vue`. Plain data, so that "there is no warning is said only of the whole line, with every source
 * current" is tested on the data and on the screen.
 */

/** What was worked out along one line: whose line it was, and from which answers. */
data class AlongRoute(
    val of: PreviewedLine.Of,
    val shown: ShownWarnings,
    val told: WarnedAlong,
    /** The moment the words are read by, ms since the epoch. */
    val now: Long,
)

/** One warning the route runs into, as a row of the preview says it. */
data class AlongRow(
    val item: Item,
    /** The highest level of its days; 0 for a colour of MET's nobody here knows. */
    val level: Int,
    val title: String,
    /** The region or area, in [language] where it is the source's own words. */
    val place: String,
    val language: WarningLanguage?,
    /** The days it holds on. */
    val days: String,
    /** The day the sheet is opened on: today (0), tomorrow or the day after. */
    val day: Int,
    /** It is one that puts a sign up on the map ([counts]): the strip over "Follow" is of those first, and in the warnings' orange. */
    val loud: Boolean,
)

/** All that is said along the route. That there is none is never said without that it is not the same as safe. */
data class AlongSaid(
    /** Whose line this is said of: it is shown in that preview and no other. */
    val of: PreviewedLine.Of,
    val rows: List<AlongRow>,
    /** What is on its way, cannot be told or is old. */
    val notes: List<NoteSaid>,
    /** Whose the warnings in the rows are. */
    val credits: List<SourceLink>,
    /** That there is no warning, in full. Only of the whole line, with every source current and telling of all three days: never beside a row or a note. */
    val none: String? = null,
    /** The notes say only that something is on its way: there is nothing more to read yet. */
    val coming: Boolean = false,
) {
    /** What the strip over "Follow" is of: the highest that puts a sign up on the map, else the highest there is. */
    val first: AlongRow? get() = rows.firstOrNull { it.loud } ?: rows.firstOrNull()

    /** Where one can look instead: each address once, named by what it is for, since the notes' words stand elsewhere. */
    val sites: List<SourceLink>
        get() =
            notes.filter { it.link != null }.groupBy { it.link!!.address }.map { (address, of) ->
                val kinds = of.mapNotNull { it.kind }.distinct().joinToString(", ")
                SourceLink(listOf(kinds, of.first().link!!.name).filter(String::isNotEmpty).joinToString(": "), address)
            }
}

/** The words of [route]. A source the list does not name (MET's, where the site has it off) is not spoken of. */
fun WarningWords.along(route: AlongRoute): AlongSaid {
    val shown = route.shown
    val dates = List(3) { dayDate(it, shown.at) }
    val names = listOf(text(R.string.map_warnings_today), text(R.string.map_warnings_tomorrow), times.thirdDay(dates[2]))
    val present = Source.entries.filter { it != Source.WEATHER || shown.weather != null }
    val rows =
        present
            .flatMap { route.told[it].found }
            .sortedByDescending { it.level }
            .mapNotNull { row(it, shown, dates, names, route.now) }
    val notes = mutableListOf<NoteSaid>()
    val of = route.of
    if (of.lost) {
        notes += NoteSaid(text(R.string.warnings_route_line_lost), SourceLink(siteName(Source.AVALANCHE), varsomHome))
    } else if (!of.whole) {
        notes += NoteSaid(text(R.string.warnings_route_line))
    }
    if (present.any { shown.pending(it) }) notes += NoteSaid(text(R.string.map_warnings_fetching))
    val coming = notes.isNotEmpty() && !of.lost
    val onTheWay = notes.size
    for (source in present) {
        val link = SourceLink(siteName(source), sourcePage(source, language, dates[0]))
        val fetched = shown.fetched(source)
        val stale = shown.state(source) == SourceState.OLD
        // An old list that does not say from when it is tells nothing of any day, and must not end in "no warnings".
        val untold = if (stale && fetched == null) dates else route.told[source].untold
        // While it is fetched, the note above speaks for what is missing; what is shown and old is still said to be.
        if (!shown.pending(source)) {
            if (shown.state(source) == SourceState.UNAVAILABLE) {
                notes += NoteSaid(unavailable(source), link, kindName(source))
            } else if (untold.isNotEmpty()) {
                val days = untold.mapNotNull { names.getOrNull(dates.indexOf(it)) }.joinToString(", ")
                notes += NoteSaid(text(R.string.warnings_route_untold, kindName(source), days), link, kindName(source))
            }
        }
        if (stale && fetched != null) notes += NoteSaid(old(source, times.stamp(fetched)))
    }
    // "No warnings" names what was looked at: weather warnings only where the site has them.
    val none = if (shown.weather != null) R.string.warnings_route_none_weather else R.string.warnings_route_none
    return AlongSaid(
        of,
        rows,
        notes,
        credits(rows.map { it.item.source }),
        none = text(none).takeIf { rows.isEmpty() && notes.isEmpty() },
        coming = coming && notes.size == onTheWay,
    )
}

private fun WarningWords.kindName(source: Source): String =
    text(
        when (source) {
            Source.AVALANCHE -> R.string.map_warnings_avalanche
            Source.FLOOD -> R.string.map_warnings_flood
            Source.LANDSLIDE -> R.string.map_warnings_landslide
            Source.WEATHER -> R.string.warnings_weather_title
        },
    )

private fun WarningWords.row(
    crossing: Crossing,
    shown: ShownWarnings,
    dates: List<LocalDate>,
    names: List<String>,
    now: Long,
): AlongRow? {
    val kind = crossing.kind
    val level = crossing.level
    val item = Item(kind, crossing.id)
    // The sheet and the map are opened on the first day that has the level the row's sign shows.
    val day = dates.indexOf(crossing.days.firstOrNull { it.level == level }?.date).coerceAtLeast(0)

    fun name(date: LocalDate) = names.getOrElse(dates.indexOf(date)) { "" }

    fun joined(parts: List<String?>) = parts.filterNotNull().filter(String::isNotEmpty).joinToString(" · ")

    if (kind == Source.WEATHER) {
        val warning = shown.weather?.warnings?.firstOrNull { it.id == crossing.id } ?: return null
        val area = weatherArea(warning.area, warning.areaEn, language)
        val days =
            joined(
                crossing.days.map { name(it.date) } +
                    weatherPeriod(warning.from, warning.to, now) +
                    text(R.string.warnings_weather_no_area).takeIf { crossing.everywhere },
            )
        val title = weatherTitle(warning.event, warning.level)
        return AlongRow(item, level, title, area?.text.orEmpty(), area?.language, days, day, counts(kind, level))
    }
    val hazard =
        when (kind) {
            Source.FLOOD -> shown.flood.warnings
            Source.LANDSLIDE -> shown.landslide.warnings
            else -> emptyList()
        }.firstOrNull { it.id == crossing.id }
    // An avalanche region has a level for each day; a flood or landslide warning has one, and may end in a morning.
    val days =
        crossing.days.map { one ->
            if (kind == Source.AVALANCHE) {
                val value = one.level?.takeIf { it > 0 }?.toString() ?: levelName(one.level)
                "${name(one.date)}: $value"
            } else {
                listOfNotNull(name(one.date), hazard?.let { untilText(it, one.date) }).joinToString(" ")
            }
        }
    val title =
        if (kind == Source.AVALANCHE) {
            text(R.string.warnings_here_avalanche, "$level", levelName(level))
        } else {
            hazardTitle(kind, level)
        }
    return AlongRow(
        item,
        level,
        title,
        crossing.name,
        // A region's name is a place name, read as the screen's own words; an area's words are NVE's Norwegian.
        WarningLanguage.NB.takeIf { kind != Source.AVALANCHE },
        joined(days + text(R.string.warnings_no_map_area).takeIf { crossing.everywhere }),
        day,
        counts(kind, level),
    )
}
