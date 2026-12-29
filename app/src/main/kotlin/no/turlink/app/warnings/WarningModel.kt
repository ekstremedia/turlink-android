package no.turlink.app.warnings

import java.time.LocalDate

/*
 * The danger warnings as the server answers them (`docs/app-api.md`, "Warnings") and as the screens read them (map-screen R52):
 * a port of the types of `resources/js/warnings/model.ts` and `client.ts`.
 *
 * What is never read as "nothing is warned": a source that is UNAVAILABLE, an avalanche day or region that is missing, areas
 * that are not here, and an answer that is not the shape of the contract. Each is its own answer.
 */

/** A source of warnings, in the order they are listed. MET's [WEATHER] warnings are said in words and never drawn. */
enum class Source(
    /** Its name in the server's answers and addresses. */
    val wire: String,
) {
    AVALANCHE("avalanche"),
    FLOOD("flood"),
    LANDSLIDE("landslide"),
    WEATHER("weather"),
}

/** What a source says of itself. PENDING is not one of them: see `pending` of [ShownAvalanche] and [ShownAreas]. */
enum class SourceState {
    /** What the source says now. */
    OK,

    /** An older copy with something that still holds: say when it is from. */
    OLD,

    /** Nothing to answer with: say that the warnings are not available, never that there are none. */
    UNAVAILABLE,
}

/** NVE's and MET's own two languages. */
enum class WarningLanguage(
    val wire: String,
) {
    NB("nb"),
    EN("en"),
    ;

    companion object {
        /** Norwegian for Bokmål and Nynorsk, English for English and Spanish. */
        fun of(language: String): WarningLanguage = if (language == "nb" || language == "nn") NB else EN
    }
}

/** One day's avalanche levels by region number: 1 to 5, or 0 for not assessed. A region that is not there is unknown. */
data class ForecastDay(
    /** The day in Norway. */
    val date: LocalDate,
    /** When the levels stop holding, ms since the epoch. */
    val to: Long,
    val levels: Map<Int, Int>,
    /** When they begin to hold, where the answer says. */
    val from: Long? = null,
)

/** A warning in brief that has an area of its own, or none: flood, landslide or weather. */
sealed interface BriefWarning {
    /** NVE's number or MET's text, as a string: what its outline and its text go by. */
    val id: String

    /** 2 yellow, 3 orange, 4 red; 0 for a colour of MET's nobody here knows. */
    val level: Int

    /** When it begins, ms since the epoch; null when the source does not say. */
    val from: Long?

    /** Until when it holds; null when MET does not say, and then it holds. */
    val to: Long?

    /** Where, in the source's Norwegian words; may be empty. */
    val area: String

    /** Set on the phone, never answered: the last date one with no [to] counts, in a list that is not current. */
    val lapses: LocalDate? get() = null
}

/** One flood or landslide warning in brief: it always says when it begins and ends. */
data class AreaWarning(
    override val id: String,
    override val level: Int,
    override val from: Long,
    override val to: Long,
    override val area: String,
) : BriefWarning

/** One of MET's warnings in brief. */
data class WeatherWarning(
    override val id: String,
    /** MET's code, such as `forestFire`, or one nobody here knows; may be empty. */
    val event: String,
    override val level: Int,
    override val from: Long? = null,
    override val to: Long? = null,
    override val area: String = "",
    /** [area] in MET's English words, where it has them. */
    val areaEn: String? = null,
    override val lapses: LocalDate? = null,
) : BriefWarning

/** What every source of the list says of itself. */
sealed interface ListedSource {
    val state: SourceState
    val fetched: Long?

    /** The hash in the address of the source's shapes; null when there are none to be had. */
    val shapes: String?
}

/** The avalanche part of `GET warnings`. */
data class AvalancheList(
    override val state: SourceState,
    override val fetched: Long? = null,
    override val shapes: String? = null,
    val days: List<ForecastDay> = emptyList(),
) : ListedSource

/** The flood, landslide or weather part of `GET warnings`. */
data class AreaList<W : BriefWarning>(
    override val state: SourceState,
    override val fetched: Long? = null,
    override val shapes: String? = null,
    val warnings: List<W> = emptyList(),
) : ListedSource

/** `GET warnings`, read. */
data class WarningList(
    val avalanche: AvalancheList,
    val flood: AreaList<AreaWarning>,
    val landslide: AreaList<AreaWarning>,
    /** Null where the answer does not name it: MET's warnings are not part of the site. */
    val weather: AreaList<WeatherWarning>?,
) {
    operator fun get(source: Source): ListedSource? =
        when (source) {
            Source.AVALANCHE -> avalanche
            Source.FLOOD -> flood
            Source.LANDSLIDE -> landslide
            Source.WEATHER -> weather
        }
}

/** One of NVE's avalanche regions with its shape. */
class Region(
    val number: Int,
    val name: String,
    /** NVE's `A` is forecast all winter, `B` normally not assessed. */
    val type: String,
    val area: Area,
)

/** What there is to show of the avalanche warnings. */
data class ShownAvalanche(
    val state: SourceState,
    val fetched: Long? = null,
    /** The days that have not run out. */
    val days: List<ForecastDay> = emptyList(),
    /** The 46 regions, or null when they are not here: then nothing can be said of a place. */
    val regions: List<Region>? = null,
    /** False where there is something to draw and its shapes are not here. */
    val areas: Boolean = false,
    /** The answer, or the shapes of its list, are on their way. */
    val pending: Boolean = false,
)

/** What there is to show of a source whose warnings have areas of their own. */
data class ShownAreas<W : BriefWarning>(
    val state: SourceState,
    val fetched: Long? = null,
    /** The warnings that have not run out. One with no outline counts everywhere. */
    val warnings: List<W> = emptyList(),
    /** The ids of those with no end that no longer count in a list that is not current: nothing says they ended. */
    val lapsed: Set<String> = emptySet(),
    /** The areas by warning id, or null when there are none here. While [pending] they may be of an earlier set. */
    val outlines: Map<String, Area>? = null,
    val areas: Boolean = false,
    /** The answer, or the outlines of its list, are on their way. */
    val pending: Boolean = false,
)

/** Whether the site has the warnings on. */
enum class WarningsSite {
    /** Nothing has answered yet. */
    UNKNOWN,
    ON,

    /** `GET warnings` answered 404: nothing of the warnings is offered. */
    OFF,
}

/**
 * What the screens read. Not a data class on purpose: every showing is a new one, so that whoever draws it reads the day and
 * what has run out anew with it.
 */
class ShownWarnings(
    val site: WarningsSite,
    val avalanche: ShownAvalanche,
    val flood: ShownAreas<AreaWarning>,
    val landslide: ShownAreas<AreaWarning>,
    /** Null where no list has named MET's warnings: nothing may then say that weather warnings were looked at. */
    val weather: ShownAreas<WeatherWarning>?,
    /** The moment this is read by, ms since the epoch: which day "today" is, and what has run out. */
    val at: Long,
)
