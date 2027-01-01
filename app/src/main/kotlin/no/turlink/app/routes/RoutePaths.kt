package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import kotlin.math.hypot

/** A dot on the map for a route that no path shows. */
data class RouteDot(
    val id: String,
    val at: LonLatPoint,
)

/** A walker's route in the list, as a simplified line: it is in no tile. */
data class WalkerPath(
    val id: String,
    val name: String?,
    val activity: RouteActivity,
    val line: List<LonLatPoint>,
)

/** A place that a walker has written of, on the map. */
data class RoutePin(
    val at: LonLatPoint,
    val kind: Kind,
    /** The key of a place or a photo in the current route, never an account identifier. */
    val key: String? = null,
) {
    enum class Kind {
        DANGER,
        CAUTION,

        /** Marked for the report that is being written. */
        OWN,
        PROFILE,
        PHOTO,
        PARKING,
        VIEW,
        WATER,
        CAMPFIRE,
        SWIMMING,
        BUS,
        BENCH,
        HUT,
        SHELTER,
        SHOP,
        FISHING,
        TOILET,
        OTHER,
        ;

        companion object {
            fun ofPlace(code: String): Kind =
                entries.firstOrNull { it != PROFILE && it != PHOTO && it != OWN && it.name.lowercase() == code } ?: OTHER
        }
    }
}

/** R39. The vector tiles are independent of the public list and remain tappable behind a selection. */
data class RoutePaths(
    val tiles: RouteTiles?,
    val activities: List<RouteActivity>,
    /** The map is near enough for the paths to be read ([RouteAreas.farZoom]). */
    val near: Boolean,
    /** The routes a name search found: they stand in front of the others. */
    val front: Set<String> = emptySet(),
    val dots: List<RouteDot> = emptyList(),
    /** Walkers' routes in the list, but not the one that is looked at once its own line is there. */
    val walkers: List<WalkerPath> = emptyList(),
    /** The route that is looked at: its lines, each with its part. Empty while none is, or before its line has come. */
    val chosen: List<Pair<Int?, List<LonLatPoint>>> = emptyList(),
    /** The part of it that is looked at. */
    val part: Int? = null,
    /** A route is looked at, also before its line has come: the others step back. */
    val open: Boolean = false,
    /** How what is looked at would be gone; null where it cannot be followed. */
    val course: RouteCourse? = null,
    /** The places that walkers have written of, while the route's panel is open. */
    val pins: List<RoutePin> = emptyList(),
    /** Name search: show only [front], including an empty result. */
    val filtering: Boolean = false,
    /** The Mine tab or a selected walk also softens public routes. */
    val dimmed: Boolean = false,
    /** Lift this tile feature immediately, while its own line is on the way. */
    val selectedId: String? = null,
    /** The two ends of a pressed line. Loops and branching lines have none. */
    val ends: List<LonLatPoint> = emptyList(),
) {
    companion object {
        private fun pinsOf(
            open: OpenRoute?,
            own: ReportPin?,
        ): List<RoutePin> {
            val told =
                open?.messages.orEmpty().mapIndexedNotNull { index, message ->
                    val kind = if (message.kind == RouteMessage.Kind.DANGER) RoutePin.Kind.DANGER else RoutePin.Kind.CAUTION
                    message.at?.let { RoutePin(it, kind, "report-$index") }
                }
            val mine = own?.takeIf { it.of == open?.preview?.version } ?: return told
            return told + RoutePin(mine.at, RoutePin.Kind.OWN)
        }

        /**
         * What is drawn for [state] at a map that is [near] enough or not and shows [metresPerDp]. A route has a dot where no path shows it:
         * found by name while the map is too far out for paths, too small to be seen as a line, or an outing along a part of its route
         * (outings are not in the tiles). A walker's route has its line in its row. [own] is the place marked for a report that is being
         * written.
         */
        fun of(
            state: RouteFinderState,
            near: Boolean,
            metresPerDp: Double,
            selectedOnly: Boolean = false,
            own: ReportPin? = null,
            listed: Boolean = !selectedOnly && state.open?.favourite != true,
        ): RoutePaths {
            val kept = state.open
            val chosen = kept?.lines.orEmpty()
            val summary = kept?.looked?.summary
            val line = chosen.singleOrNull { it.first == kept?.part }?.second.orEmpty()
            val ends =
                if (summary?.shape == RouteShape.LOOP || summary?.finish == RouteFinish.LOOP || line.firstOrNull() == line.lastOrNull()) {
                    emptyList()
                } else {
                    listOf(line.first(), line.last())
                }
            val rows = if (listed) state.rows.orEmpty() else emptyList()
            val filtering = listed && state.named
            val dotted =
                rows.filter { row ->
                    val route = row.summary
                    val pathless = route.outing && !route.coversRoute && row.walkerPath.isEmpty()
                    if (near) RouteAreas.tiny(route.bounds, metresPerDp) || pathless else state.named
                }
            val walkers = rows.filter { it.walkerPath.isNotEmpty() && it.summary.activity in state.activities }
            return RoutePaths(
                tiles = state.tiles,
                activities = state.activities,
                near = near,
                chosen = chosen,
                ends = ends,
                part = kept?.part,
                open = kept != null,
                selectedId = (kept?.pick as? RoutePick.Listed)?.row?.summary?.routeId ?: kept?.pick?.id,
                course = kept?.course,
                pins = if (selectedOnly) emptyList() else pinsOf(kept, own),
                filtering = filtering,
                front = if (filtering) rows.mapTo(HashSet()) { it.summary.routeId ?: it.id } else emptySet(),
                dots = dotted.map { RouteDot(it.id, it.marker) },
                walkers = walkers.map { WalkerPath(it.id, it.summary.name, it.summary.activity, it.walkerPath) },
            )
        }
    }
}

/** A path or a dot under a finger, with what its tile says of it. A dot has only its [id]. */
data class PathHit(
    val id: String,
    /** How far from the finger it is, in dp. */
    val dp: Double,
    val name: String? = null,
    val number: String? = null,
    val activity: String? = null,
    val boat: Boolean = false,
    val dot: Boolean = false,
    /** Zero-based geometry section, distinct from both the search marker and the number shown. */
    val part: Int? = null,
    val parts: Int? = null,
    val position: Int? = null,
    val lengthM: Double? = null,
    val grade: String? = null,
    val place: String? = null,
)

/** Optional tile properties arrived after the original catalogue. Numbers can be decoded as doubles. */
internal fun tileHit(
    id: String,
    dp: Double,
    text: (String) -> String?,
): PathHit {
    fun count(key: String) = text(key)?.toDoubleOrNull()?.takeIf { it >= 0 && it.toInt().toDouble() == it }?.toInt()
    return PathHit(
        id,
        dp,
        text("name"),
        text("number"),
        text("activity"),
        boat = text("boat") == "true",
        part = count("part"),
        parts = count("parts"),
        position = count("position")?.takeIf { it > 0 },
        lengthM = text("length_m")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
        grade = text("grade"),
        place = text("place"),
    )
}

/** Which routes a press on the map means. The numbers are the web's (`route-paths.ts`). */
object PathHits {
    /** How near a finger a path must be, and a dot, which is small. */
    const val REACH_DP = 18.0
    const val DOT_REACH_DP = 20.0

    /** What is this near the nearest one is not clearly farther: both are meant. */
    private const val SHARE_DP = 3.0

    /** A path with neither name nor number is ranked this much farther off, so that a route on the same ground goes first. */
    private const val YIELD_DP = 0.5

    /** The nearest of [found] and those that share its trail there, each once, the nearest first. */
    fun meant(found: List<PathHit>): List<PathHit> {
        val each =
            found
                .filter { it.dp <= if (it.dot) DOT_REACH_DP else REACH_DP }
                .groupBy { it.id to it.part }
                .values
                .map { same -> same.minBy { it.dp } }
                .sortedBy { it.dp + if (!it.dot && it.name.isNullOrBlank() && it.number.isNullOrBlank()) YIELD_DP else 0.0 }
        val best = each.minOfOrNull { it.dp } ?: return emptyList()
        return each.filter { it.dp <= best + SHARE_DP }
    }

    /** How far the point ([x], [y]) is from the line through [line]'s places, all on the screen. */
    fun distance(
        x: Double,
        y: Double,
        line: List<Pair<Double, Double>>,
    ): Double =
        when (line.size) {
            0 -> Double.POSITIVE_INFINITY
            1 -> hypot(line[0].first - x, line[0].second - y)
            else -> line.zipWithNext { a, b -> off(x, y, a, b) }.min()
        }

    private fun off(
        x: Double,
        y: Double,
        a: Pair<Double, Double>,
        b: Pair<Double, Double>,
    ): Double {
        val dx = b.first - a.first
        val dy = b.second - a.second
        val length = dx * dx + dy * dy
        val along = if (length > 0) (((x - a.first) * dx + (y - a.second) * dy) / length).coerceIn(0.0, 1.0) else 0.0
        return hypot(a.first + along * dx - x, a.second + along * dy - y)
    }
}
