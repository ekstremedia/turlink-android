package no.turlink.app.routes

import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.abs

/**
 * Reads what the route catalogue answers (`docs/app-api.md`, "The route catalogue"). An answer of another shape is null and not used at
 * all: half an answer would be told as a whole one. A key the app does not know is ignored.
 */
object RoutesJson {
    private const val MAX_ROWS = 1000
    private const val MAX_POINTS = 512

    /** A walker's line in a row of a search has at most this many places. */
    private const val PATH_POINTS = 64

    /** What the server promises the line to follow has at most. */
    private const val LINE_POINTS = 20_000
    private const val MAX_PARTS = 50
    private const val MAX_OUTINGS = 8
    private const val MAX_MESSAGES = 50

    fun page(json: JSONObject?): RoutePage? =
        read(json) {
            RoutePage(
                revision = text("revision"),
                rows = array("results").also { need(it.length() <= MAX_ROWS) }.objects { row() },
                total = countOrNull("total"),
                inArea = countOrNull("in_area"),
                cursor = textOrNull("next_cursor"),
                notice = getJSONObject("notice").notice(),
            )
        }

    fun preview(json: JSONObject?): RoutePreview? =
        read(json) {
            val result = getJSONObject("result")
            RoutePreview(
                revision = text("revision"),
                summary = result.summary(),
                startEvidence = result.textOrNull("start_evidence"),
                access = result.textOrNull("access"),
                restrictions = result.optJSONArray("restrictions")?.texts().orEmpty(),
                reviewedOn = result.textOrNull("reviewed_on")?.let(::day),
                addedOn = result.textOrNull("added_on")?.let(::day),
                segmentCount = result.countOrNull("segment_count")?.also { need(it > 0) },
                mappedM = result.countOrNull("mapped_m"),
                roadM = result.countOrNull("road_m"),
                outings =
                    result
                        .optJSONArray("outings")
                        ?.also { need(it.length() <= MAX_OUTINGS) }
                        ?.objects { outing() }
                        .orEmpty(),
                lines = getJSONObject("preview").array("lines").lines(MAX_POINTS),
                parts = optJSONArray("sections")?.also { need(it.length() <= MAX_PARTS) }?.objects { part() }.orEmpty(),
                notice = getJSONObject("notice").notice(),
                notes = optJSONObject("community")?.notes(),
                axis = result.textOrNull("axis")?.takeIf { it == "ns" || it == "we" },
            )
        }

    /** What walkers have written, dangers first and then the newest, as the server orders them. */
    fun messages(json: JSONObject?): List<RouteMessage>? =
        read(json) {
            array("reports").also { need(it.length() <= MAX_MESSAGES) }.objects {
                // A message without a place has both as null.
                val lon = if (isNull("lon")) null else number("lon")
                val lat = if (isNull("lat")) null else number("lat")
                RouteMessage(
                    kind = known(text("category").let { code -> RouteMessage.Kind.entries.firstOrNull { it.code == code } }),
                    text = text("message"),
                    seenOn = known(day(text("observed_on"))),
                    at = if (lon != null && lat != null) LonLatPoint(lon, lat) else null,
                    photoIds =
                        if (has("photo_ids")) {
                            val ids = array("photo_ids")
                            need(ids.length() <= MAX_REPORT_PHOTOS)
                            List(ids.length()) { i -> ids.getString(i).also { need(PHOTO_ID.matches(it)) } }
                                .also { need(it.distinct().size == it.size) }
                        } else {
                            emptyList()
                        },
                )
            }
        }

    /** The whole line of [id] in [revision]: what bounds it is the bytes that are read ([RouteClient]). */
    fun whole(
        json: JSONObject?,
        id: String,
        revision: String,
    ): RouteWhole? =
        read(json) {
            need(text("id") == id && text("revision") == revision)
            val lines = array("lines").lines()
            val counts = optJSONArray("section_lines")?.let { list -> (0 until list.length()).map { list.getInt(it) } }
            need(counts == null || (counts.all { it >= 0 } && counts.sum() <= lines.size))
            RouteWhole(lines, counts)
        }

    /** The line to follow of [id] in [revision], or the lines. Whether they are those its preview tells of is [RouteLines]' to say. */
    fun line(
        json: JSONObject?,
        id: String,
        revision: String,
    ): RouteLine? =
        read(json) {
            need(text("id") == id && text("revision") == revision)
            val branches = has("lines")
            need(branches != has("line"))
            val lines = if (branches) array("lines").lines() else JSONArray().put(array("line")).lines()
            need(lines.isNotEmpty() && lines.all { it.size > 1 } && lines.sumOf { it.size } <= LINE_POINTS)
            RouteLine(
                id = id,
                revision = revision,
                routeId = text("route_id"),
                activity = known(RouteActivity.of(text("activity"))),
                finish = textOrNull("finish")?.let { code -> known(RouteFinish.entries.firstOrNull { it.code == code }) },
                totalM = number("total_m"),
                turnsAt = countOrNull("turns_at"),
                lines = lines,
                branches = branches,
            )
        }

    /** The tiles' address made absolute under [siteRoot]. Only the site's own path is taken: a tile is never asked for elsewhere. */
    fun tiles(
        json: JSONObject?,
        siteRoot: String,
    ): RouteTiles? =
        read(json) {
            val path = text("tiles")
            need(TILES.matches(path))
            val min = getInt("minzoom")
            val max = getInt("maxzoom")
            need(min in 0..max && max <= MAX_ZOOM)
            RouteTiles(siteRoot.trimEnd('/') + path, min, max)
        }

    private const val MAX_ZOOM = 22
    private val TILES = Regex("""/api/routes/map/[0-9a-zA-Z_-]{1,80}/\{z\}/\{x\}/\{y\}""")
    private val REASON = Regex("""catalogue\.follow\.[a-z_]{1,40}""")

    fun isFollowReason(key: String?): Boolean = key != null && REASON.matches(key)

    /** What a favourite's row says: the keys of a search result without what only a search says ("Favourite routes"). */
    fun summaryOf(json: JSONObject?): RouteSummary? = read(json) { summary() }

    /** A row's small picture, empty where there is none; null where it is not lines of numbers. */
    fun drawingOf(json: JSONObject?): List<List<Double>>? = read(json) { drawing() }

    fun noticeOf(json: JSONObject?): RouteNotice? = read(json) { notice() }

    /** [summary] under the server's own keys, so that [summaryOf] reads what a device keeps of it. */
    fun write(summary: RouteSummary): JSONObject =
        JSONObject().apply {
            put("kind", if (summary.outing) "outing" else "route")
            put("id", summary.id)
            putOpt("route_id", summary.routeId)
            put("covers_route", summary.coversRoute)
            put("label", summary.label.code)
            putOpt("name", summary.name)
            putOpt("number", summary.number)
            put("activity", summary.activity.code)
            put("grade_state", summary.gradeState)
            putOpt("grade", summary.grade)
            putOpt("marking", summary.marking)
            putOpt("crossing", summary.crossing)
            putOpt("crossing_m", summary.crossingM)
            put("shape", summary.shape.code)
            put("sections", summary.sections)
            putOpt("length_m", summary.lengthM)
            putOpt("mapped_m", summary.mappedM)
            putOpt("finish", summary.finish?.code)
            putOpt("total_m", summary.totalM)
            put("bounds", summary.bounds.let { JSONArray(listOf(it.west, it.south, it.east, it.north)) })
            putOpt("start", summary.start?.let { JSONArray(listOf(it.lon, it.lat)) })
            putOpt("end", summary.end?.let { JSONArray(listOf(it.lon, it.lat)) })
            put("follow", summary.follow)
            putOpt("follow_reason", summary.followReason)
            putOpt("community_revision", summary.communityRevision)
            putOpt("place", summary.place)
        }

    /** Keep only the public notes and figures for offline guidance. Their optional presence never affects the saved line. */
    internal fun write(story: RouteStory): JSONObject =
        JSONObject()
            .put("result", write(story.summary))
            .put("revision", story.revision)
            .putOpt(
                "community",
                story.notes?.let { notes ->
                    JSONObject()
                        .putOpt("description", notes.description)
                        .putOpt("access", notes.access)
                        .putOpt("changes", notes.changes)
                        .putOpt(
                            "credit",
                            notes.original?.let {
                                JSONObject().put("title", it.title).putOpt("author", it.author).put("licence", it.licence)
                            },
                        ).putOpt("ascent_m", notes.ascentM)
                        .putOpt("duration_s", notes.durationS)
                        .putOpt("month", notes.month)
                        .putOpt("walked_on", notes.walkedOn)
                        .put("months", JSONArray(notes.months))
                        .put("suitable", JSONArray(notes.suitable))
                        .put(
                            "places",
                            JSONArray(
                                notes.places.map {
                                    JSONObject()
                                        .put("kind", it.kind)
                                        .putOpt("name", it.name)
                                        .putOpt("note", it.note)
                                        .put("lat", it.at.lat)
                                        .put("lon", it.at.lon)
                                },
                            ),
                        ).apply {
                            if (notes.profile.isNotEmpty()) {
                                put(
                                    "profile",
                                    JSONArray(notes.profile.map { JSONArray(listOf(it.distance, it.height)) }),
                                )
                            }
                        }
                },
            )

    internal fun storyOf(json: JSONObject?): RouteStory? =
        read(json) { RouteStory(getJSONObject("result").summary(), text("revision"), optJSONObject("community")?.notes()) }

    /** [notice] as [noticeOf] reads it. */
    fun write(notice: RouteNotice): JSONObject =
        JSONObject()
            .put("attribution", notice.attribution)
            .put("licence_url", notice.licenceUrl)
            .put("source_url", notice.sourceUrl)
            .putOpt("source_updated", notice.sourceDay)

    private fun JSONObject.row() =
        RouteRow(
            summary = summary(),
            startsInside = getBoolean("starts_inside"),
            marker = array("marker").point(),
            part = count("part"),
            drawing = drawing(),
            walkerPath = optJSONArray("walker_path")?.line(PATH_POINTS).orEmpty(),
            walkerElsewhere = optBoolean("walker_elsewhere", false),
        )

    private fun JSONObject.drawing(): List<List<Double>> =
        optJSONArray("drawing")?.let { lines -> (0 until lines.length()).map { lines.getJSONArray(it).numbers() } }.orEmpty()

    private fun JSONObject.summary(): RouteSummary {
        val kind = text("kind")
        need(kind == "route" || kind == "outing")
        val reason = textOrNull("follow_reason")
        need(reason == null || isFollowReason(reason))
        val branches = kind == "route" && followsAsLines()
        return RouteSummary(
            id = text("id"),
            outing = kind == "outing",
            routeId = textOrNull("route_id"),
            coversRoute = optBoolean("covers_route", false),
            label = known(RouteLabel.entries.firstOrNull { it.code == text("label") }),
            name = textOrNull("name"),
            number = textOrNull("number"),
            activity = known(RouteActivity.of(text("activity"))),
            gradeState = text("grade_state"),
            grade = textOrNull("grade"),
            marking = textOrNull("marking"),
            crossing = textOrNull("crossing"),
            crossingM = numberOrNull("crossing_m"),
            shape = shape(),
            sections = count("sections"),
            lengthM = numberOrNull("length_m"),
            mappedM = countOrNull("mapped_m"),
            finish = textOrNull("finish")?.let { code -> known(RouteFinish.entries.firstOrNull { it.code == code }) },
            totalM = numberOrNull("total_m"),
            bounds = array("bounds").box(),
            start = optJSONArray("start")?.point(),
            end = optJSONArray("end")?.point(),
            follow = getBoolean("follow") || branches,
            followReason = reason.takeUnless { branches },
            communityRevision = textOrNull("community_revision"),
            place = textOrNull("place"),
        )
    }

    private fun JSONObject.outing() =
        RouteOuting(
            id = text("id"),
            coversRoute = getBoolean("covers_route"),
            finish = known(RouteFinish.entries.firstOrNull { it.code == text("finish") }),
            totalM = number("total_m"),
            crossingM = numberOrNull("crossing_m"),
        )

    private fun JSONObject.notes() =
        WalkerNotes(
            description = told("description"),
            access = told("access"),
            changes = told("changes"),
            ascentM = if (isNull("ascent_m")) null else number("ascent_m").also { need(it >= 0) },
            durationS = if (isNull("duration_s")) null else number("duration_s").also { need(it >= 0) },
            walkedOn = told("walked_on")?.let(::day),
            month = told("month")?.takeIf { day("$it-01") != null },
            months =
                optJSONArray("months")?.also { need(it.length() <= 12) }?.numbers().orEmpty().map {
                    need(it.toInt() in 1..12 && it == it.toInt().toDouble())
                    it.toInt()
                },
            suitable = optJSONArray("suitable")?.texts().orEmpty(),
            places =
                optJSONArray("places")
                    ?.also { need(it.length() <= 50) }
                    ?.objects {
                        WalkerPlace(text("kind"), location(), told("name"), told("note"))
                    }.orEmpty(),
            profile =
                optJSONArray("profile")
                    ?.let { samples ->
                        need(samples.length() in 2..192)
                        List(samples.length()) { i ->
                            val pair = samples.getJSONArray(i).numbers()
                            need(pair.size == 2 && pair.first() >= 0)
                            HeightSample(pair.first(), pair.last())
                        }.also { heights -> need(heights.zipWithNext().all { (a, b) -> b.distance > a.distance }) }
                    }.orEmpty(),
            original = optJSONObject("credit")?.run { WalkerNotes.Original(text("title"), told("author"), text("licence")) },
        )

    private fun JSONObject.location(): LonLatPoint {
        val lon = number("lon")
        val lat = number("lat")
        need(abs(lon) <= 180 && abs(lat) <= 90)
        return LonLatPoint(lon, lat)
    }

    /** Only the public gallery, with no account data. Never use a returned URL or a path as an image identifier. */
    internal fun photos(json: JSONObject?): List<RoutePhoto>? =
        read(json) {
            array("photos")
                .also { need(it.length() <= 100) }
                .objects {
                    val id = text("id")
                    need(PHOTO_ID.matches(id))
                    RoutePhoto(
                        id = id,
                        at = if (isNull("lon") && isNull("lat")) null else location(),
                        kind = told("place_kind"),
                        photographer = told("photographer"),
                        takenAtMs = if (isNull("taken_at_ms")) null else number("taken_at_ms").toLong(),
                    )
                }.also { photos -> need(photos.distinctBy { it.id }.size == photos.size) }
        }

    internal val PHOTO_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

    /** What a walker has written under [key]. Not written is `null` there, unlike elsewhere, where the key is missing. */
    private fun JSONObject.told(key: String): String? = if (isNull(key)) null else text(key).trim().ifEmpty { null }

    /**
     * A route or a part with no one way through it, which can be followed as the lines it is made of. `follow` is then false and has a reason, for a
     * client that does not know this key: here it is followed as any other, and its shape says how.
     */
    private fun JSONObject.followsAsLines() = optBoolean("follow_lines", false) && shape().combined

    private fun JSONObject.part() =
        RoutePart(
            section = count("section"),
            position = if (isNull("position")) null else count("position").takeIf { it in 1..MAX_PARTS },
            shape = shape(),
            lengthM = number("length_m"),
            crossing = textOrNull("crossing"),
            crossingM = numberOrNull("crossing_m"),
            follow = getBoolean("follow") || followsAsLines(),
            followReason = textOrNull("follow_reason").takeUnless { followsAsLines() },
            lines = array("lines").lines(MAX_POINTS),
        )

    private fun JSONObject.shape(): RouteShape = known(RouteShape.entries.firstOrNull { it.code == text("shape") })

    private fun JSONObject.notice(): RouteNotice {
        val attribution = text("attribution")
        need(attribution.isNotEmpty() && attribution.length <= MAX_ATTRIBUTION)
        return RouteNotice(attribution, text("licence_url"), text("source_url"), textOrNull("source_updated")?.take(DAY_LENGTH)?.let(::day))
    }

    private const val MAX_ATTRIBUTION = 200
    private const val DAY_LENGTH = 10

    /** [text] if it is a day of the calendar, `YYYY-MM-DD`. */
    private fun day(text: String): String? =
        try {
            LocalDate.parse(text).toString()
        } catch (_: DateTimeParseException) {
            null
        }

    // ---- The reading itself. A value of the wrong kind throws, and the whole answer is then null

    private class NotTheContract : RuntimeException()

    private fun need(holds: Boolean) {
        if (!holds) throw NotTheContract()
    }

    private fun <T : Any> known(value: T?): T = value ?: throw NotTheContract()

    private fun <T> read(
        json: JSONObject?,
        block: JSONObject.() -> T,
    ): T? =
        try {
            json?.block()
        } catch (_: NotTheContract) {
            null
        } catch (_: org.json.JSONException) {
            null
        }

    // `getString` would make text of a number.
    private fun JSONObject.text(key: String): String = known(opt(key) as? String)

    private fun JSONObject.textOrNull(key: String): String? = if (has(key)) text(key) else null

    private fun JSONObject.number(key: String): Double = known((opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() })

    private fun JSONObject.numberOrNull(key: String): Double? = if (has(key)) number(key) else null

    private fun JSONObject.count(key: String): Int =
        number(key).let { value -> value.toInt().also { need(it >= 0 && it.toDouble() == value) } }

    private fun JSONObject.countOrNull(key: String): Int? = if (has(key)) count(key) else null

    private fun JSONObject.array(key: String): JSONArray = getJSONArray(key)

    private fun <T> JSONArray.objects(each: JSONObject.() -> T): List<T> = (0 until length()).map { getJSONObject(it).each() }

    private fun JSONArray.texts(): List<String> = (0 until length()).map { known(opt(it) as? String) }

    private fun JSONArray.numbers(): List<Double> =
        (0 until length()).map { known((opt(it) as? Number)?.toDouble()?.takeIf(Double::isFinite)) }

    /** `[longitude, latitude]` on the globe. */
    private fun JSONArray.point(): LonLatPoint {
        need(length() == 2)
        val (lon, lat) = numbers()
        need(abs(lon) <= 180 && abs(lat) <= 90)
        return LonLatPoint(lon, lat)
    }

    private fun JSONArray.box(): Box {
        need(length() == 4)
        val (west, south, east, north) = numbers()
        need(west >= -180 && east <= 180 && south >= -90 && north <= 90 && west <= east && south <= north)
        return Box(west, south, east, north)
    }

    private fun JSONArray.lines(most: Int = Int.MAX_VALUE): List<List<LonLatPoint>> {
        need(length() <= most)
        return (0 until length()).map { getJSONArray(it).line(most) }
    }

    private fun JSONArray.line(most: Int): List<LonLatPoint> {
        need(length() <= most)
        return (0 until length()).map { getJSONArray(it).point() }
    }
}
