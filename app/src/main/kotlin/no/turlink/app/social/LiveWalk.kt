package no.turlink.app.social

import no.turlink.app.recording.LatLon
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/*
 * A friend's shared walk as the server shows it (`docs/app-api.md`, "Live consent for one walk"; the web's `trips/live-walk.ts`,
 * which this ports). Everything here comes from the server about other people: it is checked and bounded before it is kept, it is
 * held in memory alone, and none of it is written anywhere (D70).
 */

/**
 * Which walk, under which consent. It holds no place and no name, so it is what may be remembered for as long as the process lives
 * (the choice to hide a walk, the one to show it).
 */
data class LiveGrant(
    val uuid: String,
    /** The server's opaque name of this publication of the walk. */
    val source: String,
    val epoch: Long,
    val friendshipId: Long,
) {
    /** Whether both name one walk of one friend: the epoch moves when the friend changes who may see it. */
    fun sameWalk(other: LiveGrant) = uuid == other.uuid && source == other.source && friendshipId == other.friendshipId
}

/** The last position a friend's phone sent: where, and when it was taken (UTC milliseconds). */
data class LivePosition(
    val at: LatLon,
    val takenMs: Long,
) {
    override fun toString() = "LivePosition(redacted)"
}

/** From this age a position is said to be "Last seen". */
const val STALE_AFTER_S = 45L

/** One walk of `GET live`, with when it was asked for by the clock that runs while the phone sleeps. */
data class LiveWalk(
    val grant: LiveGrant,
    /** The friend's name, or their username where they have none; bounded. */
    val name: String,
    val username: String,
    val projectionVersion: Long,
    /** Null while nothing of the walk may be shown: they are inside a hidden zone from the start, or nothing is sent yet. */
    val position: LivePosition?,
    val serverMs: Long,
    val validUntilMs: Long,
    /** The monotonic clock as the request was sent: the lease and the age count from here. */
    val askedMs: Long,
) {
    /** How long this may still be shown: until the lease the server gave runs out, the whole wait for the answer counted. */
    fun remainingMs(now: Long): Long = validUntilMs - serverMs - max(0, now - askedMs)

    /** How many seconds old the position is, or null without one. */
    fun ageS(now: Long): Long? = position?.let { (max(0, serverMs - it.takenMs) + max(0, now - askedMs)) / 1000 }

    fun stale(now: Long): Boolean = (ageS(now) ?: 0) >= STALE_AFTER_S

    override fun toString() = "LiveWalk(redacted)"
}

/** A piece of a trail as the server cut it; kept so that the next answer can replace the last one. */
class LiveChunk(
    /** Whether its first segment goes on from the last segment of the chunk before. */
    val join: Boolean,
    val segments: List<List<LatLon>>,
)

/** The trail of the one walk that is drawn. */
class LiveTrail(
    val walk: LiveWalk,
    val chunks: List<LiveChunk>,
    /** The chunks joined into the lines that are drawn: a gap (a pause, a hidden zone) stays a gap. */
    val lines: List<List<LatLon>>,
    /** [lines] as the map's source takes them. Built with them, off the main thread: a long walk's is a long text. */
    val geoJson: String,
) {
    fun with(walk: LiveWalk) = LiveTrail(walk, chunks, lines, geoJson)

    override fun toString() = "LiveTrail(redacted)"
}

/** Reads the answers of the three live routes. An answer that is not what the contract says is no answer: nothing of it is kept. */
object LiveJson {
    const val MAX_WALKS = 100
    const val MAX_CHUNKS = 4_096
    const val MAX_POINTS = 100_000

    /** The longest a walk may be shown after it was read. */
    private const val MAX_LEASE_MS = 30_000L
    private val ID = Regex("\\A[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\z")

    /** The walks of `GET live`, those whose lease had run out included (a hidden one is still known by it). Null for anything else. */
    fun walks(
        body: JSONObject?,
        askedMs: Long,
    ): List<LiveWalk>? {
        val rows = body?.opt("walks") as? JSONArray ?: return null
        if (rows.length() > MAX_WALKS) return null
        val walks = (0 until rows.length()).map { walk(rows.opt(it), askedMs) ?: return null }
        val oneEach = walks.distinctBy { it.grant.source }.size == walks.size && walks.distinctBy { it.grant.uuid }.size == walks.size
        return walks.takeIf { oneEach }
    }

    /** One walk, or null for a thing that is not one. */
    fun walk(
        raw: Any?,
        askedMs: Long,
    ): LiveWalk? {
        val row = raw as? JSONObject ?: return null
        val grant =
            LiveGrant(
                uuid = (row.opt("uuid") as? String)?.takeIf(ID::matches) ?: return null,
                source = (row.opt("source") as? String)?.takeIf(ID::matches) ?: return null,
                epoch = counter(row.opt("epoch")) ?: return null,
                friendshipId = counter(row.opt("friendship_id")) ?: return null,
            )
        val serverMs = counter(row.opt("server_ms")) ?: return null
        val validUntilMs = counter(row.opt("valid_until_ms")) ?: return null
        if (validUntilMs - serverMs > MAX_LEASE_MS) return null
        val username = shownName(row.opt("username") as? String ?: return null)
        val name = shownName(row.opt("name") as? String ?: return null)
        val position =
            if (row.has("position") && row.isNull("position")) {
                null
            } else {
                position(row.opt("position"), serverMs) ?: return null
            }
        return LiveWalk(
            grant = grant,
            name = name.ifEmpty { username },
            username = username,
            projectionVersion = counter(row.opt("projection_version")) ?: return null,
            position = position,
            serverMs = serverMs,
            validUntilMs = validUntilMs,
            askedMs = askedMs,
        )
    }

    /**
     * The trail of `GET live/{uuid}` or `…/changes`: the whole of it on `reset`, else the chunks of [prior] with the last one
     * replaced and the new ones after it. Null for an answer of another walk or consent than [listed], for a version that does not
     * follow [prior]'s, for a lease that has run out ([now]), and for a trail beyond the bounds.
     */
    fun trail(
        body: JSONObject?,
        askedMs: Long,
        now: Long,
        listed: LiveWalk,
        prior: LiveTrail?,
    ): LiveTrail? {
        val walk = walk(body, askedMs)?.takeIf { it.remainingMs(now) > 0 } ?: return null
        if (walk.grant != listed.grant || walk.projectionVersion < listed.projectionVersion) return null
        val reset = body?.opt("reset") as? Boolean ?: return null
        val replaceLast = body.opt("replace_last") as? Boolean ?: return null
        val news = body.opt("chunks") as? JSONArray ?: return null
        val parts = ArrayList<LiveChunk>()
        if (reset) {
            if (replaceLast) return null
        } else {
            if (prior == null || prior.walk.grant != walk.grant) return null
            val step = walk.projectionVersion - prior.walk.projectionVersion
            if (step == 0L && news.length() == 0 && !replaceLast) return prior.with(walk)
            if (step != 1L || (replaceLast && prior.chunks.isEmpty())) return null
            parts.addAll(if (replaceLast) prior.chunks.dropLast(1) else prior.chunks)
        }
        if (parts.size + news.length() > MAX_CHUNKS) return null
        var room = MAX_POINTS - parts.sumOf { chunk -> chunk.segments.sumOf { it.size } }
        for (i in 0 until news.length()) {
            val chunk = chunk(news.opt(i), room) ?: return null
            room -= chunk.segments.sumOf { it.size }
            parts.add(chunk)
        }
        val lines = lines(parts, walk.position?.at?.lon) ?: return null
        return LiveTrail(walk, parts, lines, geoJson(lines))
    }

    private fun chunk(
        raw: Any?,
        room: Int,
    ): LiveChunk? {
        val item = raw as? JSONObject ?: return null
        val join = item.opt("join") as? Boolean ?: return null
        val segments = item.opt("segments") as? JSONArray ?: return null
        if (segments.length() == 0) return null
        var left = room
        val read =
            (0 until segments.length()).map { i ->
                val segment = segments.opt(i) as? JSONArray ?: return null
                if (segment.length() == 0 || segment.length() > left) return null
                left -= segment.length()
                (0 until segment.length()).map { point(segment.opt(it)) ?: return null }
            }
        return LiveChunk(join, read)
    }

    private fun point(raw: Any?): LatLon? {
        val pair = raw as? JSONArray ?: return null
        if (pair.length() != 2) return null
        return place(pair.opt(0), pair.opt(1))
    }

    /** The chunks as lines, each longitude in the same copy of the world as the position, so that nothing is drawn around it. */
    private fun lines(
        chunks: List<LiveChunk>,
        toward: Double?,
    ): List<List<LatLon>>? {
        val lines = ArrayList<MutableList<LatLon>>()
        chunks.forEach { chunk ->
            chunk.segments.forEachIndexed { i, segment ->
                if (i == 0 && chunk.join) {
                    (lines.lastOrNull() ?: return null).addAll(segment)
                } else {
                    lines.add(segment.toMutableList())
                }
            }
        }
        var anchor = toward
        for (line in lines.asReversed()) {
            for (i in line.indices.reversed()) {
                val at = line[i]
                val lon = anchor?.let { at.lon + 360 * Math.round((it - at.lon) / 360.0) } ?: at.lon
                if (lon != at.lon) line[i] = LatLon(at.lat, lon)
                anchor = lon
            }
        }
        return lines
    }

    /** Each line a feature of its own, so that the map's fading starts over at a gap; a single point is no line. */
    private fun geoJson(lines: List<List<LatLon>>): String {
        val features = JSONArray()
        lines.filter { it.size > 1 }.forEach { line ->
            val places = JSONArray()
            line.forEach { places.put(JSONArray().put(it.lon).put(it.lat)) }
            features.put(
                JSONObject()
                    .put("type", "Feature")
                    .put("properties", JSONObject())
                    .put("geometry", JSONObject().put("type", "LineString").put("coordinates", places)),
            )
        }
        return JSONObject().put("type", "FeatureCollection").put("features", features).toString()
    }

    private fun position(
        raw: Any?,
        serverMs: Long,
    ): LivePosition? {
        val item = raw as? JSONObject ?: return null
        val at = place(item.opt("lon"), item.opt("lat")) ?: return null
        val taken = whole(item.opt("t"))?.takeIf { it <= serverMs } ?: return null
        return LivePosition(at, taken)
    }

    private fun place(
        lon: Any?,
        lat: Any?,
    ): LatLon? {
        val x = (lon as? Number)?.toDouble() ?: return null
        val y = (lat as? Number)?.toDouble() ?: return null
        return LatLon(y, x).takeIf { x.isFinite() && y.isFinite() && abs(x) <= 180 && abs(y) <= 90 }
    }

    private fun whole(raw: Any?): Long? = (raw as? Number)?.takeIf { it.toDouble() % 1.0 == 0.0 }?.toLong()

    private fun counter(raw: Any?): Long? = whole(raw)?.takeIf { it > 0 }
}
