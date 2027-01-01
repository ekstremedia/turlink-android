package no.turlink.app.routes

import androidx.annotation.StringRes
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.DrawnRoute
import no.turlink.app.trips.LonLatPoint
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One part of the line under a route's name. [grade] also gives it its colour: `easy`, `medium`, `demanding` or `expert`. */
data class RouteFact(
    val text: String,
    val grade: String? = null,
)

/**
 * What the finder says of a route, in the app's language: its name, its facts and what one must know of it. A port of
 * `resources/js/routes/describe.ts`. A code of the server's with no text here is left out, so no code reaches the screen.
 *
 * [text] gives a string resource with its values put in.
 */
class RouteWords(
    private val style: NumbersFormat.Style,
    private val text: (id: Int, args: Array<out Any>) -> String,
) {
    private fun t(
        @StringRes id: Int,
        vararg args: Any,
    ): String = text(id, args)

    fun count(value: Int): String = NumbersFormat.whole(value, style)

    // ---- What a route is called

    /**
     * The name, or the number of a route that has none, or for a path with neither what kind of path it is: one that is water from end to
     * end is a boat crossing, whoever's walk the source says it is.
     */
    fun title(route: RouteSummary): String {
        val name = route.name?.let(::shownName).orEmpty()
        return when {
            route.label == RouteLabel.NAMED && name.isNotEmpty() -> name
            route.label == RouteLabel.NUMBERED && !route.number.isNullOrEmpty() -> numbered(route.number)
            route.boat -> t(R.string.routes_path_boat)
            else -> path(route.activity, route.place)
        }
    }

    fun title(pick: RoutePick): String =
        when (pick) {
            is RoutePick.Listed -> title(pick.row.summary)
            is RoutePick.Unlisted -> pick.title ?: path(RouteActivity.OTHER)
        }

    /** What a favourite that the catalogue shows nothing of is called: the name or the number it had when it was saved (R51). */
    fun gone(
        name: String?,
        number: String?,
    ): String =
        name?.let(::shownName)?.takeIf { it.isNotEmpty() }
            ?: number?.takeIf { it.isNotEmpty() }?.let(::numbered)
            ?: path(RouteActivity.OTHER)

    /** What the map calls a path that was pressed, from its tile's own properties. */
    fun titleOnMap(
        name: String?,
        number: String?,
        activity: String?,
        boat: Boolean,
        place: String? = null,
    ): String {
        val own = name?.let(::shownName).orEmpty()
        return when {
            own.isNotEmpty() -> own
            !number.isNullOrEmpty() -> numbered(number)
            boat -> t(R.string.routes_path_boat)
            else -> path(activity?.let(RouteActivity::of) ?: RouteActivity.OTHER, place)
        }
    }

    private fun numbered(number: String) = t(R.string.routes_name_numbered, number)

    private fun path(
        activity: RouteActivity,
        place: String? = null,
    ): String {
        if (!place.isNullOrBlank()) {
            val near =
                when (activity) {
                    RouteActivity.WALKING -> R.string.routes_path_near_walking
                    RouteActivity.SKIING -> R.string.routes_path_near_skiing
                    RouteActivity.CYCLING -> R.string.routes_path_near_cycling
                    RouteActivity.PADDLING -> R.string.routes_path_near_paddling
                    RouteActivity.RIDING -> R.string.routes_path_near_riding
                    RouteActivity.SNOWSHOEING -> R.string.routes_path_near_snowshoeing
                    RouteActivity.CLIMBING -> R.string.routes_path_near_climbing
                    RouteActivity.OTHER -> R.string.routes_path_near_other
                }
            return t(near, place)
        }
        return t(
            when (activity) {
                RouteActivity.WALKING -> R.string.routes_path_walking
                RouteActivity.SKIING -> R.string.routes_path_skiing
                RouteActivity.CYCLING -> R.string.routes_path_cycling
                RouteActivity.PADDLING -> R.string.routes_path_paddling
                RouteActivity.RIDING -> R.string.routes_path_riding
                RouteActivity.SNOWSHOEING -> R.string.routes_path_snowshoeing
                RouteActivity.CLIMBING -> R.string.routes_path_climbing
                RouteActivity.OTHER -> R.string.routes_path_other
            },
        )
    }

    fun activity(activity: RouteActivity): String =
        t(
            when (activity) {
                RouteActivity.WALKING -> R.string.routes_activity_walking
                RouteActivity.SKIING -> R.string.routes_activity_skiing
                RouteActivity.CYCLING -> R.string.routes_activity_cycling
                RouteActivity.PADDLING -> R.string.routes_activity_paddling
                RouteActivity.RIDING -> R.string.routes_activity_riding
                RouteActivity.SNOWSHOEING -> R.string.routes_activity_snowshoeing
                RouteActivity.CLIMBING -> R.string.routes_activity_climbing
                RouteActivity.OTHER -> R.string.routes_activity_other
            },
        )

    /** What the button of the activities says is chosen. */
    fun chosen(activities: List<RouteActivity>): String =
        when (activities.size) {
            RouteActivity.entries.size -> t(R.string.routes_activities_all)
            1 -> activity(activities.single())
            else -> t(R.string.routes_activities_short, count(activities.size))
        }

    /**
     * What is typed, as the server is asked it: it knows a numbered route by the Norwegian word alone, so where the text begins with the
     * app's own word for one and a number follows ("Route 12a"), the server's word takes its place. The field keeps what was typed.
     */
    fun askedText(typed: String): String {
        val word = numbered("").trim().lowercase(Locale.ROOT)
        val first = FIRST_WORD.find(typed)?.value ?: return typed
        return if (first.lowercase(Locale.ROOT) == word) SERVERS_NUMBERED + typed.substring(first.length) else typed
    }

    // ---- The facts

    /** A distance on the ground: whole tens of metres under a kilometre, else kilometres. */
    fun distance(metres: Double): String =
        if (metres < UNDER_A_KM) "${(metres / 10).roundToInt() * 10}\u00a0m" else NumbersFormat.listDistance(metres, style)

    /** A walk's length as it is told: what is by boat is not part of it, and it says so. */
    private fun length(
        metres: Double,
        byBoat: Double?,
    ): String =
        if (byBoat == null ||
            byBoat <= 0
        ) {
            distance(metres)
        } else {
            t(R.string.routes_boat_without, distance((metres - byBoat).coerceAtLeast(0.0)))
        }

    private fun shape(shape: RouteShape): String? =
        when (shape) {
            RouteShape.LINE -> null
            RouteShape.LOOP -> t(R.string.routes_shape_loop)
            RouteShape.NETWORK -> t(R.string.routes_shape_network)
            RouteShape.SECTIONS -> t(R.string.routes_shape_sections)
            RouteShape.UNCLEAR -> t(R.string.routes_shape_unclear)
        }

    private fun finish(finish: RouteFinish): String =
        t(
            when (finish) {
                RouteFinish.LOOP -> R.string.routes_shape_loop
                RouteFinish.ONE_WAY -> R.string.routes_finish_one_way
                RouteFinish.RETURN_SAME_WAY -> R.string.routes_finish_return_same_way
            },
        )

    /** The grade, by its hardest part where the parts differ, and saying so where some have none. */
    private fun grade(route: RouteSummary): RouteFact? {
        val name =
            t(
                when (route.grade) {
                    "easy" -> R.string.routes_grade_easy
                    "medium" -> R.string.routes_grade_medium
                    "demanding" -> R.string.routes_grade_demanding
                    "expert" -> R.string.routes_grade_expert
                    else -> return null
                },
            )
        return when (route.gradeState) {
            "graded" -> RouteFact(name, route.grade)
            "mixed" -> RouteFact(t(R.string.routes_grade_hardest, name), route.grade)
            "partial" -> RouteFact(t(R.string.routes_grade_partial, name), route.grade)
            else -> null
        }
    }

    /** The compact list repeats the activity only in a mixed result. */
    fun listFacts(
        route: RouteSummary,
        mixed: Boolean,
    ): List<RouteFact> =
        buildList {
            if (route.boat) {
                add(RouteFact(t(R.string.routes_path_boat)))
                return@buildList
            }
            val metres = route.totalM ?: route.lengthM
            if (metres != null) {
                add(RouteFact(length(metres, route.crossingM)))
            } else if (route.mappedM != null) {
                add(RouteFact(distance(route.mappedM.toDouble())))
            }
            if (route.sections > 1) add(RouteFact(t(R.string.finder_routes_parts_count, count(route.sections))))
            grade(route)?.let(::add)
            if (mixed) add(RouteFact(activity(route.activity)))
        }

    /** What is true of the route wherever it stands: activity, grade, and the length or what it is instead. */
    private fun ground(
        route: RouteSummary,
        withLength: Boolean = true,
    ): List<RouteFact> {
        // Nothing of a boat crossing is walked: no grade and no length.
        if (route.boat) return listOf(RouteFact(t(R.string.routes_path_boat)))
        val facts = mutableListOf(RouteFact(activity(route.activity)))
        grade(route)?.let { facts += it }
        when (route.shape) {
            RouteShape.NETWORK, RouteShape.SECTIONS, RouteShape.UNCLEAR -> {
                // A path without a name or a number is only what hangs together: it is never told as a route in parts.
                val unsaid = route.shape == RouteShape.SECTIONS && route.label == RouteLabel.UNNAMED
                if (!unsaid) shape(route.shape)?.let { facts += RouteFact(it) }
            }
            RouteShape.LINE, RouteShape.LOOP -> {
                if (withLength) (route.totalM ?: route.lengthM)?.let { facts += RouteFact(length(it, route.crossingM)) }
                // The length is all of it as it is gone, so what comes back the same way has to say so.
                val way = route.finish?.takeIf { it != RouteFinish.LOOP && route.shape != RouteShape.LOOP }
                if (way != null) facts += RouteFact(finish(way))
                if (route.finish == RouteFinish.LOOP || route.shape == RouteShape.LOOP) facts += RouteFact(t(R.string.routes_shape_loop))
            }
        }
        return facts
    }

    /**
     * The line under a row's name: what is true of the ground, and one distance. A row elsewhere than the area says how far from its
     * middle it is; else how far a verified start is from [position], in a straight line, or that the route only passes through.
     */
    fun facts(
        row: RouteRow,
        position: LonLatPoint?,
    ): List<RouteFact> {
        val route = row.summary
        val away = row.awayM
        val last =
            when {
                // From 10 km in whole kilometres, as a tenth of one says nothing that far off.
                away != null -> {
                    val metres = if (away < TENTHS_TO_M) away else (away / 1000).roundToLong() * 1000.0
                    t(R.string.routes_away, distance(metres))
                }
                route.start != null && position != null -> startAway(route.start, position)
                route.start != null && !row.startsInside -> t(R.string.routes_passes)
                else -> null
            }
        return ground(route) + listOfNotNull(last?.let { RouteFact(it) })
    }

    /** The line under a favourite's name (R51): what is true of the ground, and how far its start is from [position]. */
    fun favourite(
        route: RouteSummary,
        position: LonLatPoint?,
    ): List<RouteFact> {
        val start = route.start?.takeIf { position != null }?.let { startAway(it, position!!) }
        return ground(route) + listOfNotNull(start?.let { RouteFact(it) })
    }

    /**
     * The quiet line under a preview's name, which also says that the route is not marked, or not all of it. The length and how far away the
     * start is are in it only until the preview is answered: then the one is among the figures, and the other is said under Follow or under
     * why there is none ([going]).
     */
    fun facts(
        route: RouteSummary,
        position: LonLatPoint?,
        withLength: Boolean,
    ): List<RouteFact> {
        val start = route.start?.takeIf { position != null }?.let { startAway(it, position!!) }
        return ground(route, withLength) + listOfNotNull(start?.let { RouteFact(it) }, marking(route))
    }

    private fun startAway(
        start: LonLatPoint,
        position: LonLatPoint,
    ) = t(R.string.routes_start_away, distance(RouteAreas.metresBetween(position, start)))

    private fun marking(route: RouteSummary): RouteFact? =
        when (route.marking) {
            "unmarked" -> RouteFact(t(R.string.routes_marking_unmarked))
            "partly" -> RouteFact(t(R.string.routes_marking_partly))
            else -> null
        }

    /** What tells one part of a route from another: how long it is, or that it is a boat crossing, and its shape where it is not one line. */
    fun facts(part: RoutePart): List<RouteFact> {
        val length = if (part.crossing == "all") t(R.string.routes_path_boat) else length(part.lengthM, part.crossingM)
        return listOfNotNull(RouteFact(length), shape(part.shape)?.let { RouteFact(it) })
    }

    /** A preview has a labelled length of its own. A part only says which it is, its shape and the marking here. */
    fun facts(
        part: RoutePart,
        of: RouteSummary,
    ): List<RouteFact> {
        val kind = if (part.crossing == "all") t(R.string.routes_path_boat) else shape(part.shape)
        return listOfNotNull(RouteFact(partOf(part, of)), kind?.let { RouteFact(it) }, marking(of))
    }

    /** A part has its own line. A whole network's combined length arrives with any boat distance already subtracted. */
    fun previewLength(
        preview: RoutePreview,
        part: RoutePart?,
    ): String? {
        if (part != null) return if (part.crossing == "all") null else length(part.lengthM, part.crossingM)
        val route = preview.summary
        if (route.boat) return null
        if (!route.shape.combined) return (route.totalM ?: route.lengthM)?.let { length(it, route.crossingM) }
        val total = preview.mappedM?.let { distance(it.toDouble()) } ?: return null
        return if (route.crossing == "part") t(R.string.routes_boat_without, total) else total
    }

    /** How far an outing is and how it ends: all that is known of one that is in no list. */
    fun facts(outing: RouteOuting): List<RouteFact> =
        listOf(RouteFact(length(outing.totalM, outing.crossingM)), RouteFact(finish(outing.finish)))

    fun part(part: RoutePart): String = t(R.string.routes_parts_one, count(part.displayNumber))

    private fun partOf(
        part: RoutePart,
        of: RouteSummary,
    ): String = t(R.string.routes_parts_of, count(part.displayNumber), count(of.sections))

    // ---- What one must know

    /** What the shape means where one length cannot say it, and not where the reason it cannot be followed says the same. */
    fun about(preview: RoutePreview): String? {
        val route = preview.summary
        return when {
            route.followReason == "catalogue.follow.network" || route.followReason == "catalogue.follow.sections" -> null
            route.shape == RouteShape.NETWORK -> t(R.string.routes_preview_network)
            route.shape == RouteShape.SECTIONS && route.sections > 1 && route.label != RouteLabel.UNNAMED ->
                t(R.string.routes_preview_sections, count(route.sections))
            else -> null
        }
    }

    fun restrictions(preview: RoutePreview): List<String> =
        listOfNotNull(R.string.routes_boat_part.takeIf { preview.summary.crossing == "part" }).map { t(it) } +
            preview.restrictions.mapNotNull { code -> RESTRICTIONS[code]?.let { t(it) } }

    /** How one gets to an outing's start and what that rests on, where the catalogue knows either. */
    fun start(preview: RoutePreview): String? {
        val evidence = EVIDENCE[preview.startEvidence]
        if (preview.summary.start == null || (preview.access == null && evidence == null)) return null
        return listOfNotNull(
            t(ACCESS[preview.access] ?: R.string.routes_start_place),
            evidence?.let { t(it) },
        ).joinToString(", ", postfix = ".")
    }

    /**
     * The quiet line under "Follow", of what is [looked] at: how far it is to an outing's start, or to a marked route, which one joins
     * anywhere, at its place nearest the person; that an outing one may follow ends elsewhere; and, for one who is not there, that the
     * distance is in a straight line.
     */
    fun going(
        looked: RoutePreview,
        position: LonLatPoint?,
    ): String? {
        val route = looked.summary
        val to = if (route.outing) route.start else position?.let { DrawnRoute.nearestOf(looked.lines, it) }
        val metres = if (to == null || position == null) null else RouteAreas.metresBetween(position, to)
        val away = metres?.let { t(if (route.outing) R.string.routes_start_away else R.string.map_follow_to_route, distance(it)) }
        return listOfNotNull(
            away?.let { "${it.replaceFirstChar(Char::titlecase)}." },
            t(R.string.routes_follow_elsewhere).takeIf { route.follow && route.finish == RouteFinish.ONE_WAY },
            t(R.string.routes_follow_far).takeIf { metres != null && metres > FAR_M },
        ).joinToString(" ").ifEmpty { null }
    }

    /**
     * Why the route, or with [part] that part of it, cannot be followed; null where it can. Where a listed part can be followed, that
     * the whole cannot needs no sentence. A reason the app has no words for says only that it cannot be now.
     */
    fun whyNot(
        preview: RoutePreview,
        part: RoutePart? = null,
    ): String? {
        val follows = part?.follow ?: preview.summary.follow
        val reason = if (part != null) part.followReason else preview.summary.followReason
        val saidByParts =
            part == null &&
                reason == "catalogue.follow.sections" &&
                preview.summary.label != RouteLabel.UNNAMED &&
                preview.parts.any { it.follow }
        if (follows || reason == null || saidByParts) return null
        return why(reason)
    }

    fun why(reason: String?): String = t(REASONS[reason] ?: R.string.routes_state_unavailable)

    /** How the press on Follow goes. [still] is the name of what is followed from before, which goes on. */
    fun press(
        press: RoutePress,
        outing: Boolean,
        waitS: Long?,
        still: String?,
    ): String =
        when (press) {
            RoutePress.Loading -> t(if (outing) R.string.routes_follow_loading else R.string.routes_follow_loading_route)
            RoutePress.Updated -> t(if (outing) R.string.routes_follow_updated else R.string.routes_follow_updated_route)
            is RoutePress.Failed -> {
                val why = if (press.why == RouteProblem.NOT_FOLLOWABLE) why(press.reason) else problem(press.why, waitS)
                listOfNotNull(why, still?.let { t(R.string.routes_follow_still, it) }).joinToString(" ")
            }
        }

    // ---- How a search or a fetch goes

    /** The count over the list, or null where there is none to say. */
    fun heading(state: RouteFinderState): String? {
        val rows = state.rows?.takeIf { it.isNotEmpty() } ?: return null
        val here = state.inArea ?: state.total ?: rows.size
        // None in the area but some elsewhere: that heading alone says it.
        if (here == 0) {
            val elsewhere = (state.total ?: rows.size)
            return if (elsewhere == 1) t(R.string.routes_elsewhere_one) else t(R.string.routes_elsewhere_count, count(elsewhere))
        }
        return when {
            state.middle && here == 1 -> t(R.string.routes_area_middle_one)
            state.middle -> t(R.string.routes_area_middle_count, count(here))
            here == 1 -> t(R.string.routes_area_view_one)
            else -> t(R.string.routes_area_view_count, count(here))
        }
    }

    /** What the line under the field says when it has no count to say. */
    fun nothing(state: RouteFinderState): String =
        when (state.status) {
            RouteFinderState.Status.WAITING_FOR_MAP -> t(R.string.routes_state_waiting)
            RouteFinderState.Status.IDLE, RouteFinderState.Status.SEARCHING -> t(R.string.routes_state_searching)
            RouteFinderState.Status.FAILED -> problem(state.problem ?: RouteProblem.UNAVAILABLE, state.waitS, state.text.isNotBlank())
            RouteFinderState.Status.ANSWERED ->
                when {
                    !state.named -> t(R.string.routes_state_empty)
                    state.inArea != null -> t(R.string.routes_state_empty_name_anywhere)
                    else -> t(R.string.routes_state_empty_name)
                }
        }

    fun problem(
        why: RouteProblem,
        waitS: Long? = null,
        named: Boolean = false,
    ): String =
        when (why) {
            RouteProblem.RECORDING, RouteProblem.UNREAD -> t(R.string.routes_state_recording)
            RouteProblem.INVALID, RouteProblem.TOO_WIDE -> t(R.string.routes_state_too_wide)
            RouteProblem.STALE -> t(R.string.routes_state_stale)
            RouteProblem.TOO_BROAD -> t(if (named) R.string.routes_state_too_broad_name else R.string.routes_state_too_broad)
            RouteProblem.NOT_FOUND -> t(R.string.routes_state_not_found)
            RouteProblem.NOT_FOLLOWABLE -> t(R.string.catalogue_follow_off)
            RouteProblem.UNAVAILABLE -> t(R.string.routes_state_unavailable)
            RouteProblem.NO_NETWORK -> t(R.string.routes_state_offline)
            RouteProblem.REJECTED, RouteProblem.BAD_ANSWER -> t(R.string.routes_state_broken)
            RouteProblem.THROTTLED -> t(R.string.routes_state_throttled, (waitS ?: 0L).toString())
        }

    /** What stopped the rest of a list. */
    fun stopped(state: RouteFinderState): String =
        when {
            state.restProblem == RouteProblem.STALE -> t(R.string.routes_state_stale)
            state.waitS != null -> t(R.string.routes_state_partial_wait, state.waitS.toString())
            else -> t(R.string.routes_state_partial)
        }

    companion object {
        /** A source name as it is shown: some have an underscore where a space belongs. Only the showing changes. */
        fun shownName(name: String): String = name.replace(Regex("_+"), " ").trim()

        /** The word the server finds a numbered route by, whatever the app's language. */
        private const val SERVERS_NUMBERED = "Rute"
        private val FIRST_WORD = Regex("""^\S+(?=\s+\S*\d)""")

        private const val UNDER_A_KM = 995.0
        private const val TENTHS_TO_M = 10_000.0

        /** Over this far from a start, what the distance is and is not is said too. */
        private const val FAR_M = 500.0

        private val RESTRICTIONS =
            mapOf(
                "summer_only" to R.string.routes_restriction_summer_only,
                "winter_only" to R.string.routes_restriction_winter_only,
                "closed_in_periods" to R.string.routes_restriction_closed_in_periods,
                "one_way" to R.string.routes_restriction_one_way,
                "dogs_on_leash" to R.string.routes_restriction_dogs_on_leash,
                "no_dogs" to R.string.routes_restriction_no_dogs,
                "fee" to R.string.routes_restriction_fee,
                "over_water" to R.string.routes_restriction_over_water,
            )
        private val ACCESS =
            mapOf(
                "public_road" to R.string.routes_start_public_road,
                "parking" to R.string.routes_start_parking,
                "public_transport" to R.string.routes_start_public_transport,
                "boat" to R.string.routes_start_boat,
                "another_trail" to R.string.routes_start_another_trail,
            )
        private val EVIDENCE =
            mapOf(
                "visited" to R.string.routes_start_visited,
                "maintainer" to R.string.routes_start_maintainer,
                "authority" to R.string.routes_start_authority,
            )
        private val REASONS =
            mapOf(
                "catalogue.follow.network" to R.string.catalogue_follow_network,
                "catalogue.follow.sections" to R.string.catalogue_follow_sections,
                "catalogue.follow.unclear" to R.string.catalogue_follow_unclear,
                "catalogue.follow.too_long" to R.string.catalogue_follow_too_long,
                "catalogue.follow.part_closed" to R.string.catalogue_follow_part_closed,
                "catalogue.follow.too_short" to R.string.catalogue_follow_too_short,
                "catalogue.follow.boat" to R.string.catalogue_follow_boat,
                "catalogue.follow.expired" to R.string.catalogue_follow_expired,
                "catalogue.follow.suspended" to R.string.catalogue_follow_suspended,
                "catalogue.follow.off" to R.string.catalogue_follow_off,
            )
    }
}
