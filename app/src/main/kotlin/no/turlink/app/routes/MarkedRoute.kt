package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.json.JSONObject

/**
 * A route of the catalogue as it is followed: what [no.turlink.app.trips.CachedRoute] keeps of one beside its line, so that the service can
 * take it up again after it was killed, and with no network. The line that is kept is the source's own. It is nobody's trip.
 */
data class MarkedRoute(
    val id: String,
    /** The part of a route in parts that is followed: its place in the preview. */
    val part: Int? = null,
    /** How a reviewed outing ends. Null for a marked route, which has no direction. */
    val finish: RouteFinish? = null,
    /** Where an outing that goes back the same way turns: a place in the line. */
    val turnsAt: Int? = null,
    /** A marked route that comes back to where it began. */
    val closed: Boolean = false,
    /** The day of the catalogue's data, for the credit. */
    val sourceDay: String? = null,
    /** It branches or lies in loose parts, and is followed as the lines it is made of: it has no ends and no way through it. */
    val ways: Boolean = false,
) {
    /** What following it is told apart by. Never the uuid of a trip. */
    val key: String get() = keyOf(id, part)

    /** The named ends on [line], which is the source's: one name where the route comes back to where it began, and none of its [ways]. */
    fun marks(line: List<LonLatPoint>): List<CourseMark> {
        if (ways) return emptyList()
        val start = line.first()
        return when {
            closed || finish == RouteFinish.LOOP -> listOf(CourseMark(start, CourseMark.Kind.START_END))
            finish == RouteFinish.RETURN_SAME_WAY ->
                listOf(CourseMark(start, CourseMark.Kind.START), CourseMark(line[turnsAt ?: line.lastIndex], CourseMark.Kind.TURN))
            else -> listOf(CourseMark(start, CourseMark.Kind.START), CourseMark(line.last(), CourseMark.Kind.END))
        }
    }

    fun toJson(): String =
        JSONObject()
            .put("id", id)
            .putOpt("part", part)
            .putOpt("finish", finish?.code)
            .putOpt("turns_at", turnsAt)
            .put("closed", closed)
            .putOpt("day", sourceDay)
            .put("ways", ways)
            .toString()

    companion object {
        fun keyOf(
            id: String,
            part: Int?,
        ): String = "route-$id" + part?.let { "#$it" }.orEmpty()

        /**
         * Throws on a text that is not one of [toJson]'s: the row is then no route to follow. A build before D89 also wrote which way the
         * route was gone, which says nothing any more.
         */
        fun ofJson(text: String): MarkedRoute {
            val json = JSONObject(text)

            fun number(key: String) = if (json.has(key)) json.getInt(key) else null
            return MarkedRoute(
                id = json.getString("id"),
                part = number("part"),
                finish = if (json.has("finish")) RouteFinish.entries.first { it.code == json.getString("finish") } else null,
                turnsAt = number("turns_at"),
                closed = json.getBoolean("closed"),
                sourceDay = if (json.has("day")) json.getString("day") else null,
                // Not in what a build before D94 wrote, which followed no such route.
                ways = json.optBoolean("ways", false),
            )
        }
    }
}
