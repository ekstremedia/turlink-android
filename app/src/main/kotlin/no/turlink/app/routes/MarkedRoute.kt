package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.json.JSONObject

/** Facts from the exact version being followed. The line lives in the route cache and no image is persisted. */
data class RouteStory(
    val summary: RouteSummary,
    val revision: String,
    val notes: WalkerNotes?,
) {
    constructor(preview: RoutePreview) : this(preview.summary, preview.revision, preview.notes)
}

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
    /** Whose it is where a walker has made it, for the credit. Null of the catalogue's. */
    val walker: RouteNotice? = null,
    /** Absent in older saved copies. */
    val story: RouteStory? = null,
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
            .put(WALKER, walker?.let(RoutesJson::write) ?: JSONObject.NULL)
            .putOpt("story", story?.let(RoutesJson::write))
            .toString()

    companion object {
        /** Always written, so that a text without it is known to be of a build that did not keep whose a route is. */
        private const val WALKER = "walker"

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
            val finish = if (json.has("finish")) RouteFinish.entries.first { it.code == json.getString("finish") } else null
            val day = if (json.has("day")) json.getString("day") else null
            // The catalogue's outings have the day of its data. One without it, kept before whose it is was, can only be a walker's.
            val untold = !json.has(WALKER) && finish != null && day == null
            return MarkedRoute(
                id = json.getString("id"),
                part = number("part"),
                finish = finish,
                turnsAt = number("turns_at"),
                closed = json.getBoolean("closed"),
                sourceDay = day,
                // Not in what a build before D94 wrote, which followed no such route.
                ways = json.optBoolean("ways", false),
                walker = if (untold) RouteNotice.WALKERS else RoutesJson.noticeOf(json.optJSONObject(WALKER)),
                story = RoutesJson.storyOf(json.optJSONObject("story"))?.takeIf { it.summary.id == json.getString("id") },
            )
        }
    }
}
