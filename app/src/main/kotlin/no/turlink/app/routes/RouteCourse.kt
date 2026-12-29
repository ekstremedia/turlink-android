package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint

/** A named place on a line. */
data class CourseMark(
    val at: LonLatPoint,
    val kind: Kind,
) {
    enum class Kind { START, END, TURN, START_END }
}

/** What the map says of a route that may be followed: its picture, and the names of its ends. */
data class RouteCourse(
    val way: List<LonLatPoint>,
    val marks: List<CourseMark>,
    /** It is gone the way it is drawn, as a reviewed outing is: arrows say which. A marked route can be walked either way. */
    val directed: Boolean,
) {
    companion object {
        /** The course of what is looked at ([RouteLines.lookedAt]); null for what is not to be followed, or has no one way through it. */
        fun of(looked: RoutePreview): RouteCourse? {
            val summary = looked.summary
            if (summary.shape.combined && !summary.outing) return null
            val line = looked.lines.singleOrNull()?.takeIf { summary.follow && it.size > 1 } ?: return null
            if (summary.outing) return RouteCourse(line, ofOuting(summary, line), directed = true)
            return RouteCourse(line, MarkedRoute(summary.id, closed = summary.shape == RouteShape.LOOP).marks(line), directed = false)
        }

        private fun ofOuting(
            summary: RouteSummary,
            line: List<LonLatPoint>,
        ): List<CourseMark> {
            val start = summary.start ?: line.first()
            val end = summary.end ?: line.last()
            return when (summary.finish) {
                RouteFinish.LOOP -> listOf(CourseMark(start, CourseMark.Kind.START_END))
                RouteFinish.ONE_WAY -> listOf(CourseMark(start, CourseMark.Kind.START), CourseMark(end, CourseMark.Kind.END))
                else -> listOf(CourseMark(start, CourseMark.Kind.START), CourseMark(end, CourseMark.Kind.TURN))
            }
        }
    }
}

/** How the press on "Follow the route" goes, or why it did not go through. */
sealed interface RoutePress {
    /** The line is on its way. */
    data object Loading : RoutePress

    /** What was looked at was another publication's: the new one is on show, and is to be pressed on. */
    data object Updated : RoutePress

    data class Failed(
        val why: RouteProblem,
        /** With [RouteProblem.NOT_FOLLOWABLE]. */
        val reason: String? = null,
    ) : RoutePress
}

/** What was pressed, with its line: all that following it needs. */
data class RouteStart(
    val marked: MarkedRoute,
    val summary: RouteSummary,
    val line: RouteLine,
)
