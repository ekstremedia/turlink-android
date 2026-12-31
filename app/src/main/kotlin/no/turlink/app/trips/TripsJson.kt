package no.turlink.app.trips

import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** A finished trip's line on the map, from `GET trips/lines` (`docs/app-api.md`, "Ghost lines"). */
data class Ghost(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val distanceM: Double?,
    val lines: List<List<LonLatPoint>>,
)

/** A trip of the account's list, as the finder shows it. */
data class ListedTrip(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val utcOffsetS: Int,
    /** No `ended_at_ms`: it is not finished, on another device. */
    val running: Boolean,
    val distanceM: Double?,
    /**
     * When the server last heard of a trip that is not ended, once that is [TripsJson.QUIET_MS] ago; null for one with news of late, an
     * ended one, and one whose answer does not say.
     */
    val quietSinceMs: Long? = null,
)

/** A trip's track as `GET trips/{uuid}` has it: one entry for each point, and the indices where a new segment starts. */
data class ServerTrack(
    val lon: List<Double>,
    val lat: List<Double>,
    val ele: List<Double?>,
    val starts: List<Int>,
    /** When each point was recorded (ms since 1970), null for a drawn one; empty for a copy kept before the times were. */
    val t: List<Long?> = emptyList(),
)

/** One trip: its numbers and its track. */
data class ServerTrip(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val distanceM: Double?,
    val ascentM: Double?,
    val durationS: Double?,
    /** `owner`, `friend` or `link`; null when the answer does not say. */
    val access: String?,
    val track: ServerTrack,
    /** The trip's own offset from UTC when it began (`utc_offset_s`). */
    val utcOffsetS: Int = 0,
    /** The sharer's name, in what a friend or a code reads (`owner.name`); null for the owner's own read. */
    val ownerName: String? = null,
    /** Whether the share allows the GPX download (`gpx`); false where the answer does not say. */
    val gpx: Boolean = false,
    /** How much of each end the share hides, in metres (`cut`), and whether nothing is left after it. */
    val cutStartM: Int = 0,
    val cutEndM: Int = 0,
    val cutEmpty: Boolean = false,
    /** How many points the trip has (`totals.point_count`, of the cut where a share reads it); null where the answer does not say. */
    val pointCount: Int? = null,
)

/** A trip a friend shared, as `GET trips/shared` lists it (`owner` is the sharer's name; [isNew] is shared after the last "seen"). */
data class SharedListed(
    val uuid: String,
    val name: String?,
    /** Null for a trip that has nothing left between its hidden ends: there is nothing of it to show or open. */
    val startedAtMs: Long?,
    val utcOffsetS: Int,
    val distanceM: Double?,
    val owner: String,
    val isNew: Boolean,
)

/**
 * What the app asks of the server about trips it did not record on this device, and how it reads the answers (`docs/app-api.md`,
 * "Old trips on the map", "One trip and its track", "My trips"). Each reader takes what a refusing or older server might send and
 * answers only what it is sure of, so a strange body is "nothing" and never a throw in the middle of a redraw. Android's `org.json`
 * turns a JSON `null` into an object and a number into a `Number` of any width, so every value is checked by its type.
 */
object TripsJson {
    private fun JSONObject.number(key: String): Double? = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun JSONObject.text(key: String): String? = opt(key) as? String

    private fun JSONObject.objectAt(key: String): JSONObject? = opt(key) as? JSONObject

    private fun JSONArray.numbers(): List<Double>? =
        (0 until length()).map { (opt(it) as? Number)?.toDouble()?.takeIf { value -> value.isFinite() } ?: return null }

    private fun place(value: Any?): LonLatPoint? {
        val pair = value as? JSONArray ?: return null
        val lon = (pair.opt(0) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        val lat = (pair.opt(1) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        return LonLatPoint(lon, lat)
    }

    /** The ghosts of a `lines` answer: a `FeatureCollection` of `MultiLineString`s. A feature that is not one is left out. */
    fun ghosts(body: JSONObject?): List<Ghost> {
        val features = body?.opt("features") as? JSONArray ?: return emptyList()
        return (0 until features.length()).mapNotNull { i ->
            val feature = features.opt(i) as? JSONObject ?: return@mapNotNull null
            val properties = feature.objectAt("properties") ?: return@mapNotNull null
            val geometry = feature.objectAt("geometry") ?: return@mapNotNull null
            val uuid = properties.text("uuid") ?: return@mapNotNull null
            if (geometry.text("type") != "MultiLineString") return@mapNotNull null
            val coordinates = geometry.opt("coordinates") as? JSONArray ?: JSONArray()
            val lines =
                (0 until coordinates.length())
                    .map { l ->
                        val line = coordinates.opt(l) as? JSONArray
                        if (line == null) emptyList() else (0 until line.length()).mapNotNull { place(line.opt(it)) }
                    }.filter { it.size > 1 }
            if (lines.isEmpty()) return@mapNotNull null
            Ghost(uuid, properties.text("name"), properties.number("started_at_ms")?.toLong() ?: 0L, properties.number("distance_m"), lines)
        }
    }

    /** The grouped paths from trips/heat?lines=1. A broken sample must never become a bridge across a gap. */
    fun heat(body: JSONObject?): List<HeatTrail>? {
        val trails = body?.optJSONArray("trails") ?: return null
        return List(trails.length()) { i ->
            val trail = trails.optJSONObject(i) ?: return null
            val pieces = trail.optJSONArray("parts")?.takeIf { it.length() > 0 } ?: return null
            val parts =
                List(pieces.length()) { j ->
                    val part = pieces.optJSONObject(j) ?: return null
                    val count = part.number("n")?.takeIf { it in 1.0..12.0 && it % 1.0 == 0.0 } ?: return null
                    val line = part.optJSONArray("line")?.takeIf { it.length() > 0 } ?: return null
                    HeatPart(
                        count.toInt(),
                        List(line.length()) { k ->
                            val point = place(line.opt(k)) ?: return null
                            if (point.lon !in -180.0..180.0 || point.lat !in -90.0..90.0) return null
                            point
                        },
                    )
                }
            val rows = trail.optJSONArray("walks")?.takeIf { it.length() > 0 } ?: return null
            val lines = parts.map { it.line }
            val walks =
                List(rows.length()) { j ->
                    val row = rows.optJSONObject(j) ?: return null
                    FinderRow(
                        uuid = row.text("uuid")?.takeIf { it.isNotBlank() } ?: return null,
                        name = row.text("name"),
                        startedAtMs = row.number("started_at_ms")?.toLong() ?: return null,
                        utcOffsetS = 0,
                        distanceM = row.number("distance_m")?.takeIf { it >= 0 } ?: return null,
                        lines = lines,
                        recording = false,
                        openable = true,
                        awayM = null,
                        owner = row.text("owner_name") ?: row.text("owner_username"),
                    )
                }
            HeatTrail(walks, parts)
        }
    }

    /** Whether a `422` of the heat says the box was too wide (`api.error.out_of_range` on `bbox`). */
    fun isTooWide(reply: Reply): Boolean {
        if (reply.status != 422) return false
        val bbox = (reply.body?.objectAt("errors")?.opt("bbox") as? JSONArray) ?: return false
        return (0 until bbox.length()).any { bbox.opt(it) == "api.error.out_of_range" }
    }

    /** The trip and track of a `trip` answer, or null when it is not one. */
    fun trip(body: JSONObject?): ServerTrip? {
        val trip = body?.objectAt("trip") ?: return null
        val track = body.objectAt("track") ?: return null
        val uuid = trip.text("uuid") ?: return null
        val lon = (track.opt("lon") as? JSONArray)?.numbers() ?: return null
        val lat = (track.opt("lat") as? JSONArray)?.numbers() ?: return null
        if (lon.size != lat.size) return null
        val ele = track.opt("ele") as? JSONArray
        val starts = track.opt("starts") as? JSONArray
        val times = track.opt("t") as? JSONArray
        val totals = trip.objectAt("totals")
        val cut = trip.objectAt("cut")
        return ServerTrip(
            uuid = uuid,
            name = trip.text("name"),
            startedAtMs = trip.number("started_at_ms")?.toLong() ?: 0L,
            endedAtMs = trip.number("ended_at_ms")?.toLong(),
            distanceM = totals?.number("distance_m"),
            ascentM = totals?.number("ascent_m"),
            durationS = totals?.number("duration_s"),
            access = trip.text("access"),
            utcOffsetS = trip.number("utc_offset_s")?.toInt() ?: 0,
            ownerName = trip.objectAt("owner")?.text("name"),
            // Only a real `true` allows the file: anything else the server sent is no.
            gpx = trip.opt("gpx") == true,
            cutStartM = cut?.number("start_m")?.toInt() ?: 0,
            cutEndM = cut?.number("end_m")?.toInt() ?: 0,
            cutEmpty = cut?.opt("empty") == true,
            pointCount = totals?.number("point_count")?.toInt(),
            track =
                ServerTrack(
                    lon,
                    lat,
                    lon.indices.map { (ele?.opt(it) as? Number)?.toDouble()?.takeIf { value -> value.isFinite() } },
                    starts?.let { s -> (0 until s.length()).mapNotNull { (s.opt(it) as? Number)?.toInt() } } ?: emptyList(),
                    lon.indices.map { (times?.opt(it) as? Number)?.toLong() },
                ),
        )
    }

    /**
     * The trips of a `GET trips/shared` answer: one with no uuid, no sharer's name, or no start though its cut left something, is left
     * out.
     */
    fun sharedListed(body: JSONObject?): List<SharedListed> {
        val trips = body?.opt("trips") as? JSONArray ?: return emptyList()
        return (0 until trips.length()).mapNotNull { i ->
            val trip = trips.opt(i) as? JSONObject ?: return@mapNotNull null
            val uuid = trip.text("uuid") ?: return@mapNotNull null
            val empty = trip.objectAt("cut")?.opt("empty") == true
            val started = if (empty) null else trip.number("started_at_ms") ?: return@mapNotNull null
            val owner = trip.objectAt("owner")?.text("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SharedListed(
                uuid = uuid,
                name = trip.text("name"),
                startedAtMs = started?.toLong(),
                utcOffsetS = trip.number("utc_offset_s")?.toInt() ?: 0,
                distanceM = if (empty) null else trip.objectAt("totals")?.number("distance_m"),
                owner = owner,
                isNew = trip.opt("new") == true,
            )
        }
    }

    /**
     * Whether a `GET trips/shared` answer has a trip that is new to the account. Asked of the answer and not of [sharedListed]: the
     * server counts a trip that no row can be made of too, and its badge would never go.
     */
    fun anyNew(body: JSONObject?): Boolean {
        val trips = body?.opt("trips") as? JSONArray ?: return false
        return (0 until trips.length()).any { (trips.opt(it) as? JSONObject)?.opt("new") == true }
    }

    /** Where the next page of a `GET trips` answer begins, or null on the last page. */
    fun nextCursor(body: JSONObject?): String? = body?.text("next_cursor")

    /** The trips of one page of `GET trips`: one that cannot be used is left out. */
    fun listed(body: JSONObject?): List<ListedTrip> {
        val trips = body?.opt("trips") as? JSONArray ?: return emptyList()
        // Both times are the server's, so the phone's own clock has no say.
        val now = body.stamp("server_time")
        return (0 until trips.length()).mapNotNull { i ->
            val trip = trips.opt(i) as? JSONObject ?: return@mapNotNull null
            val uuid = trip.text("uuid") ?: return@mapNotNull null
            val started = trip.number("started_at_ms") ?: return@mapNotNull null
            val running = trip.number("ended_at_ms") == null
            val heard = trip.stamp("updated_at")
            ListedTrip(
                uuid = uuid,
                name = trip.text("name"),
                startedAtMs = started.toLong(),
                utcOffsetS = trip.number("utc_offset_s")?.toInt() ?: 0,
                running = running,
                distanceM = trip.objectAt("totals")?.number("distance_m"),
                quietSinceMs = heard?.takeIf { running && now != null && now - it >= QUIET_MS },
            )
        }
    }

    /** A time the server stamped (ISO 8601) as ms since 1970, or null when it is not there or is no time. */
    private fun JSONObject.stamp(key: String): Long? =
        text(key)?.let { written ->
            try {
                // OffsetDateTime reads both "…Z" and "…+00:00"; Instant.parse on Android 9 reads only "Z".
                OffsetDateTime.parse(written).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }
        }

    /**
     * A trip with no news for this long is no longer said to be recorded: a pause, a dead phone and a walk nobody
     * ended all look like this from here.
     */
    const val QUIET_MS = 10 * 60_000L
}

/** Walks with the same visible path share one set of parts, even when thousands retrace it. */
data class HeatTrail(
    val walks: List<FinderRow>,
    val parts: List<HeatPart>,
)

/** One independent line or dot, coloured by how many distinct walks used the stretch. */
data class HeatPart(
    val n: Int,
    val line: List<LonLatPoint>,
)
