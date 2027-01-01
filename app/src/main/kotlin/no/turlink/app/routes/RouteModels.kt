package no.turlink.app.routes

import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint

/** One of the activities the catalogue is searched by, in the order of the sheet that chooses them. [code] is the server's word. */
enum class RouteActivity(
    val code: String,
) {
    WALKING("walking"),
    SKIING("skiing"),
    CYCLING("cycling"),
    PADDLING("paddling"),
    RIDING("riding"),
    SNOWSHOEING("snowshoeing"),
    CLIMBING("climbing"),
    OTHER("other"),
    ;

    companion object {
        fun of(code: String): RouteActivity? = entries.firstOrNull { it.code == code }
    }
}

/** What a route hangs together as. [SECTIONS] is parts that are not joined. */
enum class RouteShape(
    val code: String,
) {
    LINE("line"),
    LOOP("loop"),
    NETWORK("network"),
    SECTIONS("sections"),
    UNCLEAR("unclear"),
    ;

    /** Whether a length counts all mapped stretches, without describing one way through them. */
    val combined: Boolean get() = this != LINE && this != LOOP
}

/** How a reviewed outing ends. The source says none of a route. */
enum class RouteFinish(
    val code: String,
) {
    LOOP("loop"),
    ONE_WAY("one_way"),
    RETURN_SAME_WAY("return_same_way"),
}

/** What a route is called by. [UNNAMED] is a path on the map that no list holds. */
enum class RouteLabel(
    val code: String,
) {
    NAMED("named"),
    NUMBERED("numbered"),
    UNNAMED("unnamed"),
}

/**
 * What is said of a route or an outing wherever it is shown (`docs/app-api.md`, "The route catalogue"): a row of a search and the head
 * of a preview. Codes the app has no text for are kept as they came and are never shown.
 */
data class RouteSummary(
    val id: String,
    /** A way along a route that a person has reviewed, with a start; else the route as the source marks it. */
    val outing: Boolean,
    /** Of an outing: its route, and whether it is all of it. */
    val routeId: String? = null,
    val coversRoute: Boolean = false,
    val label: RouteLabel,
    val name: String? = null,
    val number: String? = null,
    val activity: RouteActivity,
    val gradeState: String,
    /** `easy`, `medium`, `demanding` or `expert`: the hardest there is. */
    val grade: String? = null,
    /** `unmarked` or `partly`; null where it is marked all the way, and where the source does not say. */
    val marking: String? = null,
    /** `part` (some of it is by boat) or `all` (a boat crossing and no walk), and how many metres are. */
    val crossing: String? = null,
    val crossingM: Double? = null,
    val shape: RouteShape,
    val sections: Int,
    val lengthM: Double? = null,
    val finish: RouteFinish? = null,
    val totalM: Double? = null,
    val bounds: Box,
    val start: LonLatPoint? = null,
    /** Of an outing: where it ends, or turns. */
    val end: LonLatPoint? = null,
    val follow: Boolean,
    /** Why it cannot be followed: `catalogue.follow.{word}`. */
    val followReason: String? = null,
    /** Of a route that a walker has made and published: its own version, in which it is asked for. Null of the catalogue's. */
    val communityRevision: String? = null,
    /** A place near an unnamed path, supplied with the published catalogue. */
    val place: String? = null,
    /** A combined network length already excludes gaps and water crossings. */
    val mappedM: Int? = null,
) {
    val byWalker: Boolean get() = communityRevision != null

    /** Water from end to end: no walk, no length and no grade. */
    val boat: Boolean get() = crossing == "all"
}

/** One row of a search. */
data class RouteRow(
    val summary: RouteSummary,
    val startsInside: Boolean,
    val marker: LonLatPoint,
    /** Which piece of line [marker] is on, within the answer's revision. */
    val part: Int,
    /** A small picture: lines of `x, y` pairs in a square of 240, y downwards. */
    val drawing: List<List<Double>>,
    /** Of one elsewhere than the area asked about: metres from the middle of that area. */
    val awayM: Double? = null,
    /** The line of a walker's route, simplified: the tiles have the catalogue's alone. */
    val walkerPath: List<LonLatPoint> = emptyList(),
    /** A walker's route outside the area. It stands before the catalogue's inside it, so its place in the list does not tell. */
    val walkerElsewhere: Boolean = false,
) {
    val id: String get() = summary.id
}

/** The licences a route is given under, each with the only address of it that is opened. */
enum class RouteLicence(
    val label: String,
    val url: String,
) {
    BY("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
    ZERO("CC0", "https://creativecommons.org/publicdomain/zero/1.0/"),
}

/** Whose data it is, told once for a whole answer. */
data class RouteNotice(
    val attribution: String,
    val licenceUrl: String,
    val sourceUrl: String,
    /** The day of the source's publication, `YYYY-MM-DD`, when it said one. */
    val sourceDay: String?,
) {
    /** A walker has made it, or nothing is credited at all: the catalogue always has the address of its source. */
    val byWalker: Boolean get() = sourceUrl.isEmpty()

    /** The walker, by the name they publish under; null for one who has chosen not to be named. */
    val author: String? get() = attribution.takeIf { byWalker && it != UNNAMED }

    val licence: RouteLicence? get() = RouteLicence.entries.firstOrNull { it.url == licenceUrl }

    companion object {
        /** What the server says in the place of a name. */
        private const val UNNAMED = "TurLink"

        /** Some walker's, where neither who nor under which licence is known. */
        val WALKERS = RouteNotice(UNNAMED, "", "", null)
    }
}

/** One answer to a search. */
data class RoutePage(
    val revision: String,
    val rows: List<RouteRow>,
    val total: Int?,
    /** Of a name looked for in the whole catalogue: how many of [total] are in the area. They come first. */
    val inArea: Int?,
    val cursor: String?,
    val notice: RouteNotice,
)

/** A reviewed outing of a route, as its preview tells it. */
data class RouteOuting(
    val id: String,
    val coversRoute: Boolean,
    val finish: RouteFinish,
    val totalM: Double,
    val crossingM: Double?,
)

/** One part of a route that is in loose parts. */
data class RoutePart(
    val section: Int,
    val shape: RouteShape,
    val lengthM: Double,
    val crossing: String?,
    val crossingM: Double?,
    val follow: Boolean,
    val followReason: String?,
    val lines: List<List<LonLatPoint>>,
    /** One-based display number along the trail, independent of [section]. */
    val position: Int? = null,
)

/** What a walker tells of the route they have made, each null where they have not. */
data class WalkerNotes(
    val description: String?,
    /** How to get to the start. */
    val access: String?,
    /** What they have changed of [original]. */
    val changes: String?,
    val original: Original?,
    val places: List<WalkerPlace> = emptyList(),
    val months: List<Int> = emptyList(),
    val suitable: List<String> = emptyList(),
    val ascentM: Double? = null,
    val durationS: Double? = null,
    val walkedOn: String? = null,
    val month: String? = null,
    val profile: List<HeightSample> = emptyList(),
) {
    /** The walker's route that this one was made from, whose licence asks for a credit of its own. */
    data class Original(
        val title: String,
        val author: String?,
        val licence: String,
    )
}

/** One route or outing, to look at. [lines] is a simplified picture and is never navigated by. */
data class RoutePreview(
    val revision: String,
    val summary: RouteSummary,
    val startEvidence: String?,
    val access: String?,
    val restrictions: List<String>,
    /** The day an outing was reviewed, `YYYY-MM-DD`. */
    val reviewedOn: String?,
    val outings: List<RouteOuting>,
    val lines: List<List<LonLatPoint>>,
    val parts: List<RoutePart>,
    val notice: RouteNotice,
    /** First registered in TurLink, independent of the publication date of the source. */
    val addedOn: String? = null,
    /** The number of source segments and the metres on car roads where the source says so. */
    val segmentCount: Int? = null,
    val roadM: Int? = null,
    /** A combined length for networks and disconnected or unclear routes. Boat crossings are already left out. */
    val mappedM: Int? = null,
    /** Of a walker's route. */
    val notes: WalkerNotes? = null,
    /** Direction of the trail's display order, south to north (ns) or west to east (we). */
    val axis: String? = null,
)

/** What a walker has written about a route, once it has been looked over: their own words, and no official warning. */
data class RouteMessage(
    val kind: Kind,
    val text: String,
    /** The day it was seen, `YYYY-MM-DD`. */
    val seenOn: String,
    /** Where, if the walker marked a place. */
    val at: LonLatPoint?,
    /** Ordered public attachments, available only while the report is published. */
    val photoIds: List<String> = emptyList(),
) {
    enum class Kind(
        val code: String,
    ) {
        INFO("info"),
        DANGER("danger"),
        OBSTRUCTION("obstruction"),
        CORRECTION("correction"),
    }
}

/** A route's line at full detail, to draw. It says nothing of how the way is gone. */
data class RouteWhole(
    val lines: List<List<LonLatPoint>>,
    /** Of a route in parts: how many of [lines] each of the preview's parts has, in their order. */
    val partLines: List<Int>?,
)

/** Where the tiles of every route's path are. */
data class RouteTiles(
    val url: String,
    val minZoom: Int,
    val maxZoom: Int,
)
