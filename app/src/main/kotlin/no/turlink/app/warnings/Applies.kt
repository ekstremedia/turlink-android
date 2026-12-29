package no.turlink.app.warnings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.LocalDate

/*
 * What applies where (map-screen R52): the warnings at a place today, and those a route's line runs into on the three days the
 * warnings are for. A port of `resources/js/warnings/applies.ts`. Worked out on the phone, so that the server is never told a
 * place or a route. Too much is safer than too little: a warning with no area counts everywhere.
 */

/** The region `[lon, lat]` lies in, or null for none. */
fun regionAt(
    regions: List<Region>,
    lon: Double,
    lat: Double,
): Region? = regions.firstOrNull { it.area.contains(lon, lat) }

/**
 * Whether a warning is one to put a sign up for: avalanche from level 3, for levels 1 and 2 are most of the winter and the
 * sign would always be on; every other kind from its first level, and a weather warning of a colour nobody here knows too.
 * This is the sign's rule alone: the panel lists every warning at the place.
 */
fun counts(
    kind: Source,
    level: Int,
): Boolean =
    when (kind) {
        Source.AVALANCHE -> level >= 3
        Source.WEATHER -> true
        Source.FLOOD, Source.LANDSLIDE -> level >= 1
    }

/** One warning that holds at a place today. */
data class Warned(
    val kind: Source,
    val level: Int,
    /** The region's number for avalanche, else the warning's id. */
    val id: String,
    /** The region's name, or the warning's area in the source's Norwegian words. */
    val name: String,
    /** It has no area on the map, so it is told wherever one looks. */
    val everywhere: Boolean,
)

/**
 * What is warned at a place today, source by source. An empty list is that nothing is warned there. **Null is that it cannot
 * be told**, which is never the same. [weather] is empty where MET's warnings are not part of the site.
 */
data class WarnedAt(
    val avalanche: List<Warned>?,
    val flood: List<Warned>?,
    val landslide: List<Warned>?,
    val weather: List<Warned>?,
) {
    operator fun get(source: Source): List<Warned>? =
        when (source) {
            Source.AVALANCHE -> avalanche
            Source.FLOOD -> flood
            Source.LANDSLIDE -> landslide
            Source.WEATHER -> weather
        }
}

/**
 * The warnings at `[lon, lat]` on the day Norway has at [now]. Quick enough for the main thread.
 *
 * A source's null is "cannot be told". A flood, landslide or MET source gives it where nothing is found and it does not say
 * when it was read, or is current and still cannot tell of today ([tellsNone]). **An old source can find nothing**, and gives
 * an empty list: it is then said from when it is. So the source's `state` must be read before "none" is said of an empty list,
 * and no list of an old source says it.
 */
fun warnedAt(
    shown: ShownWarnings,
    lon: Double,
    lat: Double,
    now: Long = shown.at,
): WarnedAt {
    val met = shown.weather
    return WarnedAt(
        avalanche = avalancheAt(shown.avalanche, lon, lat, now),
        flood = areasAt(Source.FLOOD, shown.flood, lon, lat, now),
        landslide = areasAt(Source.LANDSLIDE, shown.landslide, lon, lat, now),
        // Not `?:` on the answer: a null of it is "cannot be told", not "no part of the site".
        weather = if (met == null) emptyList() else areasAt(Source.WEATHER, met, lon, lat, now),
    )
}

/**
 * The avalanche warning at a place, from level 1. Empty is that nothing is warned there: no region, or level 0 (not assessed,
 * as every region is all summer). Null is no list, no areas, no forecast for today, or none for the region.
 */
private fun avalancheAt(
    shown: ShownAvalanche,
    lon: Double,
    lat: Double,
    now: Long,
): List<Warned>? {
    if (shown.state == SourceState.UNAVAILABLE) return null
    val regions = shown.regions ?: return null
    val levels = levelsOn(shown.days, dayDate(0, now), now) ?: return null
    val region = regionAt(regions, lon, lat) ?: return emptyList()
    val level = levels[region.number] ?: return null
    if (level < 1) return emptyList()
    return listOf(Warned(Source.AVALANCHE, level, region.number.toString(), region.name, everywhere = false))
}

/**
 * The flood, landslide or weather warnings at a place. While areas are on their way, a warning with none yet, or whose held
 * one does not reach the place, is left out, and where no other is there it cannot be told either. Nor can it where nothing
 * is found and the source does not tell of today: one that does not say when it was read never does, an old one says its age.
 */
private fun <W : BriefWarning> areasAt(
    kind: Source,
    shown: ShownAreas<W>,
    lon: Double,
    lat: Double,
    now: Long,
): List<Warned>? {
    if (shown.state == SourceState.UNAVAILABLE) return null
    val today = dayDate(0, now)
    val here =
        warningsOn(shown.warnings, today, now).mapNotNull { warning ->
            val area = shown.outlines?.get(warning.id)
            val elsewhere = if (area != null) !area.contains(lon, lat) else shown.pending
            if (elsewhere) null else Warned(kind, warning.level, warning.id, warning.area, everywhere = area == null)
        }
    val tells = if (shown.state == SourceState.OLD) shown.fetched != null else tellsNone(shown.state, shown.fetched, today)
    return here.takeUnless { it.isEmpty() && (shown.pending || !tells) }
}

/** One of the three days of a [Crossing]. */
data class CrossingDay(
    val date: LocalDate,
    /** 0 for not assessed, null for unknown. */
    val level: Int?,
)

/** One warning that a route's line runs into. */
data class Crossing(
    val kind: Source,
    /** The region's number for avalanche, else the warning's id. */
    val id: String,
    /** The highest level of the days it is told for. */
    val level: Int,
    /** The region's name, or the warning's area in the source's Norwegian words. */
    val name: String,
    /** It has no area on the map, so it is told of every route. */
    val everywhere: Boolean,
    /** The days the warnings are for, on which it holds. An avalanche region has all three, each with its own level. */
    val days: List<CrossingDay>,
)

/** What one source says of a route: what it runs into, and the days it cannot be told of whether there is more. */
data class SourceAlong(
    val found: List<Crossing> = emptyList(),
    val untold: List<LocalDate> = emptyList(),
)

/** What the sources say of a route. MET's has neither where it is not part of the site. */
data class WarnedAlong(
    val avalanche: SourceAlong,
    val flood: SourceAlong,
    val landslide: SourceAlong,
    val weather: SourceAlong,
) {
    operator fun get(source: Source): SourceAlong =
        when (source) {
            Source.AVALANCHE -> avalanche
            Source.FLOOD -> flood
            Source.LANDSLIDE -> landslide
            Source.WEATHER -> weather
        }
}

/**
 * Every warning, of every kind and level, that [lines] run into today, tomorrow or the day after, source by source. A source
 * that cannot be told has nothing found and every day untold, never nothing warned. Worked out off the main thread ([on]).
 *
 * **An old source can also find nothing**: a flood, landslide or MET one then has every day untold, but an avalanche forecast
 * that could not be had again may have nothing found and nothing untold. So the source's `state` must be read before "none"
 * is said, and no old source says it.
 *
 * [lines] must be the route's **whole** line before anyone says "no warning" of it: a coarse one can give rows, no more.
 */
suspend fun warnedAlong(
    shown: ShownWarnings,
    lines: List<WarnedLine>,
    now: Long = shown.at,
    on: CoroutineDispatcher = Dispatchers.Default,
): WarnedAlong =
    withContext(on) {
        val dates = List(3) { dayDate(it, now) }
        val avalanche = avalancheAlong(shown.avalanche, lines, dates, now)
        ensureActive()
        val flood = areasAlong(Source.FLOOD, shown.flood, lines, dates, now)
        ensureActive()
        val landslide = areasAlong(Source.LANDSLIDE, shown.landslide, lines, dates, now)
        ensureActive()
        val weather = shown.weather?.let { areasAlong(Source.WEATHER, it, lines, dates, now) } ?: SourceAlong()
        WarnedAlong(avalanche, flood, landslide, weather)
    }

private fun crosses(
    area: Area,
    lines: List<WarnedLine>,
) = lines.any(area::crossedBy)

private fun avalancheAlong(
    shown: ShownAvalanche,
    lines: List<WarnedLine>,
    dates: List<LocalDate>,
    now: Long,
): SourceAlong {
    val regions = shown.regions
    if (shown.state == SourceState.UNAVAILABLE || regions == null) return SourceAlong(untold = dates)
    val levels = dates.map { levelsOn(shown.days, it, now) }
    val crossed = regions.filter { crosses(it.area, lines) }
    val found =
        crossed.mapNotNull { region ->
            val days = dates.mapIndexed { at, date -> CrossingDay(date, levels[at]?.get(region.number)) }
            val level = days.maxOf { it.level ?: 0 }
            if (level == 0) {
                null
            } else {
                Crossing(Source.AVALANCHE, region.number.toString(), level, region.name, everywhere = false, days = days)
            }
        }
    val untold = dates.filterIndexed { at, _ -> levels[at].let { day -> day == null || crossed.any { it.number !in day } } }
    return SourceAlong(found, untold)
}

private fun <W : BriefWarning> areasAlong(
    kind: Source,
    shown: ShownAreas<W>,
    lines: List<WarnedLine>,
    dates: List<LocalDate>,
    now: Long,
): SourceAlong {
    if (shown.state == SourceState.UNAVAILABLE) return SourceAlong(untold = dates)
    // Warnings not found crossed while areas are on their way: whether the line runs into one cannot be told yet.
    val waiting = mutableListOf<W>()
    val found =
        shown.warnings.mapNotNull { warning ->
            val days = dates.filter { coversDay(warning, it, now) }.map { CrossingDay(it, warning.level) }
            if (days.isEmpty()) return@mapNotNull null
            val area = shown.outlines?.get(warning.id)
            val crossed = if (area != null) crosses(area, lines) else !shown.pending
            if (!crossed) {
                // An area on its way, or one that may have grown since the outline held, can still be run into.
                if (shown.pending) waiting += warning
                null
            } else {
                Crossing(kind, warning.id, warning.level, warning.area, everywhere = area == null, days = days)
            }
        }
    val untold =
        dates.filter { date ->
            waiting.any { coversDay(it, date, now) } ||
                (!tellsNone(shown.state, shown.fetched, date) && found.none { one -> one.days.any { it.date == date } })
        }
    return SourceAlong(found, untold)
}
