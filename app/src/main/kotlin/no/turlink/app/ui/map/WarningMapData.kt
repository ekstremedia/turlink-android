package no.turlink.app.ui.map

import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.ui.theme.WarningColors
import no.turlink.app.ui.warnings.Item
import no.turlink.app.warnings.Area
import no.turlink.app.warnings.ShownAreas
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningsSite
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.levelsOn
import no.turlink.app.warnings.tellsNone
import no.turlink.app.warnings.warningsOn
import java.time.LocalDate

/*
 * What the live map has of the danger warnings (map-screen R52), as data: which areas each source draws, the GeoJSON of
 * them, what lies under a press, and what the map has to say of a layer that is on. A port of `resources/js/map/
 * warnings-layer.ts` and `resources/js/components/map/WarningsOnMap.vue`. Nothing here touches the map or the screen.
 */

/** The sources that are drawn, in the order they are put on the map. MET's are said in words and never drawn. */
internal val DRAWN_SOURCES = listOf(Source.AVALANCHE, Source.FLOOD, Source.LANDSLIDE)

/** The level of an area nobody can tell about. */
internal const val UNKNOWN_LEVEL = -1

/** The layers of the warnings that are switched on. */
internal fun warningLayersOn(settings: DeviceSettings): Set<Source> =
    buildSet {
        if (settings.avalanche) add(Source.AVALANCHE)
        if (settings.flood) add(Source.FLOOD)
        if (settings.landslide) add(Source.LANDSLIDE)
    }

/**
 * One area to draw. [level] is [UNKNOWN_LEVEL] where it cannot be told. Two are the same drawing when they have the same
 * [area] itself, not one that looks like it: the shapes of a list are read once and kept, so nothing is compared point by point.
 */
internal data class DrawnArea(
    val id: String,
    val level: Int,
    val area: Area,
)

/** The warnings of [day] (0 is today) that a flood or landslide source has. */
private fun ShownWarnings.ofDay(
    source: Source,
    day: Int,
) = warningsOn(hazard(source).warnings, dayDate(day, at), at)

private fun ShownWarnings.hazard(source: Source): ShownAreas<*> = if (source == Source.FLOOD) flood else landslide

/**
 * What each source that is [on] draws for [day]. A source has no entry while its layer is off, where the site has no
 * warnings and where its shapes are not here. An avalanche region the list says nothing of is drawn as unknown: it is never
 * left out.
 */
internal fun drawnAreas(
    shown: ShownWarnings,
    on: Set<Source>,
    day: Int,
): Map<Source, List<DrawnArea>> {
    if (shown.site == WarningsSite.OFF) return emptyMap()
    return buildMap {
        for (source in DRAWN_SOURCES) {
            if (source !in on) continue
            if (source == Source.AVALANCHE) {
                val regions = shown.avalanche.regions ?: continue
                val levels = levelsOn(shown.avalanche.days, dayDate(day, shown.at), shown.at)
                put(source, regions.map { DrawnArea(it.number.toString(), levels?.get(it.number) ?: UNKNOWN_LEVEL, it.area) })
            } else {
                val outlines = shown.hazard(source).outlines ?: continue
                put(source, shown.ofDay(source, day).mapNotNull { one -> outlines[one.id]?.let { DrawnArea(one.id, one.level, it) } })
            }
        }
    }
}

/**
 * What a sign says: the level of an avalanche region, a dash where it is not assessed and a question mark where it is
 * unknown; for a flood or a landslide the kind's [word] and the level.
 */
internal fun signText(
    source: Source,
    level: Int,
    word: String,
): String =
    when {
        source != Source.AVALANCHE -> "$word $level"
        level > 0 -> level.toString()
        level == 0 -> "–"
        else -> "?"
    }

/** The name of the sign's image for a source and a level. */
internal fun signImage(
    source: Source,
    level: Int,
): String = "tl-warnings-sign-${source.wire}-$level"

private const val RGB = 0xFFFFFF

/** The level's colour as the map's style takes one. Grey for not assessed and unknown. */
internal fun levelColour(level: Int): String =
    "#" +
        (WarningColors.of(level).toArgb() and RGB)
            .toString(radix = 16)
            .padStart(6, '0')

/**
 * The GeoJSON of one source's areas: the level, its colour and the sign of each. The higher level comes last, so that it is
 * drawn over its neighbour's edge and never under it.
 */
internal fun areaGeoJson(
    source: Source,
    areas: List<DrawnArea>,
): String {
    val out = StringBuilder("""{"type":"FeatureCollection","features":[""")
    areas.sortedBy { it.level }.forEachIndexed { at, one ->
        if (at > 0) out.append(',')
        out
            .append("""{"type":"Feature","properties":{"level":""")
            .append(one.level)
            .append(""","colour":"""")
            .append(levelColour(one.level))
            .append("""","sign":"""")
            .append(signImage(source, one.level))
            .append(""""},"geometry":""")
        one.area.writeGeometry(out)
        out.append('}')
    }
    return out.append("]}").toString()
}

/** What the map is to draw: the areas of each source, and the GeoJSON made of them. */
internal class WarningPicture(
    val areas: Map<Source, List<DrawnArea>>,
    val data: Map<Source, String>,
)

/**
 * The map's picture of the warnings, made again only when the list, the shapes, the chosen day or the switches give other
 * areas than before: not for a tick of the clock, and nothing of it for a move of the camera, which this is not told of.
 * Both the areas and their GeoJSON are worked out on [on], and a source whose areas are as they were keeps its GeoJSON.
 * The switches are given by whoever collects: another set of them is another flow.
 */
internal fun warningPictures(
    shown: Flow<ShownWarnings>,
    switches: Set<Source>,
    days: Flow<Int>,
    on: CoroutineDispatcher = Dispatchers.Default,
    convert: (Source, List<DrawnArea>) -> String = ::areaGeoJson,
): Flow<WarningPicture> {
    val areas = combine(shown, days) { now, day -> drawnAreas(now, switches, day) }.distinctUntilChanged()
    return flow {
        var last: WarningPicture? = null
        areas.collect { next ->
            val data =
                next.mapValues { (source, of) ->
                    last?.data?.get(source)?.takeIf { last?.areas?.get(source) == of } ?: convert(source, of)
                }
            val picture = WarningPicture(next, data)
            last = picture
            emit(picture)
        }
    }.flowOn(on)
}

/**
 * What a press at a place answers with, from what is drawn: every warning there, the most serious first. An avalanche
 * region with no level is no warning, and is answered only where there is nothing else.
 */
internal fun warningsAt(
    drawn: Map<Source, List<DrawnArea>>,
    lon: Double,
    lat: Double,
): List<Item> {
    val found =
        DRAWN_SOURCES.flatMap { source ->
            drawn[source]
                .orEmpty()
                .filter { it.area.contains(lon, lat) }
                .map { Item(source, it.id) to it.level }
        }
    val warned = found.filter { (_, level) -> level > 0 }
    return warned.ifEmpty { found }.sortedByDescending { (_, level) -> level }.map { (item, _) -> item }
}

/** What is wrong with a layer that is on. */
internal enum class NoteKind {
    /** What is drawn is from before. */
    OLD,

    /** Nothing to draw from. */
    UNAVAILABLE,

    /** The avalanche regions' shapes are not here. */
    NO_AREAS,

    /** No forecast for the chosen day: every region is unknown. */
    NO_DAY,

    /** A flood or landslide warning of the day has no area to draw. */
    NOT_ON_MAP,

    /** Whether there is a warning for the chosen day cannot be told. */
    UNTOLD,
}

/** One line of the map's note. An empty map must never read as nothing warned. */
internal data class WarningNote(
    val source: Source,
    val kind: NoteKind,
    /** From when what is drawn is, for [NoteKind.OLD]. */
    val fetched: Long? = null,
) {
    /** Whether the line leads to Varsom. */
    val link: Boolean get() = kind != NoteKind.OLD

    /** Whether the warnings themselves say what the map cannot, so that the line offers the list. */
    val asksToRead: Boolean get() = kind == NoteKind.NO_AREAS || kind == NoteKind.NOT_ON_MAP
}

/**
 * What the map has to say of each layer that is [on], for [day]. While something is fetched nothing is said to be missing;
 * what is drawn and old is still said to be.
 */
internal fun warningNotes(
    shown: ShownWarnings,
    on: Set<Source>,
    day: Int,
): List<WarningNote> {
    if (shown.site == WarningsSite.OFF) return emptyList()
    val date = dayDate(day, shown.at)
    return buildList {
        for (source in DRAWN_SOURCES.filter { it in on }) {
            if (source == Source.AVALANCHE) {
                val of = shown.avalanche
                val old = old(source, of.state, of.fetched)
                if (of.pending) {
                    addAll(old)
                } else if (of.state == SourceState.UNAVAILABLE) {
                    add(WarningNote(source, NoteKind.UNAVAILABLE))
                } else {
                    if (!of.areas) {
                        add(WarningNote(source, NoteKind.NO_AREAS))
                    } else if (levelsOn(of.days, date, shown.at) == null) {
                        add(WarningNote(source, NoteKind.NO_DAY))
                    }
                    addAll(old)
                }
            } else {
                val of = shown.hazard(source)
                val old = old(source, of.state, of.fetched)
                if (of.pending) {
                    addAll(old)
                } else if (of.state == SourceState.UNAVAILABLE) {
                    add(WarningNote(source, NoteKind.UNAVAILABLE))
                } else {
                    val warnings = shown.ofDay(source, day)
                    if (warnings.any { of.outlines?.containsKey(it.id) != true }) add(WarningNote(source, NoteKind.NOT_ON_MAP))
                    addAll(old)
                    if (warnings.isEmpty() && !tellsNone(of.state, of.fetched, date)) add(WarningNote(source, NoteKind.UNTOLD))
                }
            }
        }
    }
}

private fun old(
    source: Source,
    state: SourceState,
    fetched: Long?,
): List<WarningNote> =
    when {
        state != SourceState.OLD -> emptyList()
        // One that does not say from when it is cannot be leaned on.
        fetched == null -> listOf(WarningNote(source, NoteKind.UNAVAILABLE))
        else -> listOf(WarningNote(source, NoteKind.OLD, fetched))
    }

/** A day that has no flood or landslide warning, of the sources that are on: an answer, said once in passing. */
internal data class QuietDay(
    val date: LocalDate,
    val sources: List<Source>,
)

/** The [QuietDay] of the chosen [day], or null where nothing may be said: only a current list says that nothing is warned. */
internal fun quietDay(
    shown: ShownWarnings,
    on: Set<Source>,
    day: Int,
): QuietDay? {
    if (shown.site == WarningsSite.OFF) return null
    val date = dayDate(day, shown.at)
    val none =
        DRAWN_SOURCES.filter { source ->
            if (source == Source.AVALANCHE || source !in on) return@filter false
            val of = shown.hazard(source)
            !of.pending && shown.ofDay(source, day).isEmpty() && tellsNone(of.state, of.fetched, date)
        }
    return if (none.isEmpty()) null else QuietDay(date, none)
}
