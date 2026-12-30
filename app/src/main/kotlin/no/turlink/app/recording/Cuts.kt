package no.turlink.app.recording

import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * How a sent walk was corrected on the website, as an overlay on the originals, which are never changed: the web's `followCorrection`.
 * It holds for one [version] of the trip as it was at [updated], since an undo is a new version too.
 */
data class Correction(
    val version: Long,
    val updated: String,
    /** The originals that are not in the corrected line, as stretches of [Original.n]. */
    val removed: List<SeqRange> = emptyList(),
    /** The originals that no line leads to: a stretch before them was taken out. */
    val gaps: Set<Int> = emptySet(),
    /** Where a point was moved to. */
    val moved: Map<Int, LatLon> = emptyMap(),
) {
    fun keeps(n: Int): Boolean = removed.none { n in it.from..it.to }

    fun toJson(): JSONObject =
        JSONObject()
            .put("version", version)
            .put("updated", updated)
            .put("removed", JSONArray(removed.flatMap { listOf(it.from, it.to) }))
            .put("gaps", JSONArray(gaps))
            .put("moved", JSONArray(moved.flatMap { (n, at) -> listOf(n, at.lat, at.lon) }))

    companion object {
        fun ofJson(json: JSONObject): Correction {
            val removed = json.getJSONArray("removed")
            val gaps = json.getJSONArray("gaps")
            val moved = json.getJSONArray("moved")
            return Correction(
                json.getLong("version"),
                json.getString("updated"),
                (0 until removed.length() step 2).map { SeqRange(removed.getInt(it), removed.getInt(it + 1)) },
                (0 until gaps.length()).map(gaps::getInt).toSet(),
                (0 until moved.length() step 3).associate {
                    moved.getInt(it) to LatLon(moved.getDouble(it + 1), moved.getDouble(it + 2))
                },
            )
        }
    }
}

/**
 * What was cut off a sent walk ("Trim turen", map-screen R44) or corrected in it, here or on another device: the originals outside
 * [fromN] to [toN], and those the [correction] took out, are left out of this device's line and numbers, and stay among the originals.
 * The times and numbers are the server's.
 */
data class Cut(
    /** The first original kept ([Original.n]), and the last; null for an end that is whole. */
    val fromN: Int?,
    val toN: Int?,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val distanceM: Double? = null,
    val ascentM: Double? = null,
    val durationS: Double? = null,
    val correction: Correction? = null,
) {
    fun keeps(n: Int): Boolean = n >= (fromN ?: 0) && n <= (toN ?: Int.MAX_VALUE) && correction?.keeps(n) != false

    /** As it is kept in the walk's row. */
    fun toJson(): String =
        JSONObject()
            .put("from", fromN)
            .put("to", toN)
            .put("started", startedAtMs)
            .put("ended", endedAtMs)
            .put("distance", distanceM)
            .put("ascent", ascentM)
            .put("duration", durationS)
            .put("correction", correction?.toJson())
            .toString()

    companion object {
        /** Null for what cannot be read: the walk is then whole here until the server's list says it again. */
        fun ofJson(text: String): Cut? =
            runCatching {
                val json = JSONObject(text)

                fun number(key: String) = if (json.has(key)) json.getDouble(key) else null
                Cut(
                    number("from")?.toInt(),
                    number("to")?.toInt(),
                    json.getLong("started"),
                    json.getLong("ended"),
                    number("distance"),
                    number("ascent"),
                    number("duration"),
                    json.optJSONObject("correction")?.let(Correction::ofJson),
                )
            }.getOrNull()
    }
}

/**
 * Brings this device's copy of a sent walk in step with the server's summary of it (the web's `followCut` and `followCorrection`): its
 * name, a cut and a correction made anywhere are marked on the walk, and nothing it recorded is changed or deleted. **The one rule
 * that writes a [Cut]**, from the list of trips.
 *
 * It reads the originals, which neither the upload nor the [Library] is given (R19): the library is handed [follow] alone.
 */
class CutFollower(
    private val walks: WalkStore,
    private val originals: OriginalsStore,
    private val metres: Metres = Geodesy,
) {
    /**
     * Whether anything was marked. [read] asks the server for the walk's corrected line, or with `true` for the one before the
     * corrections. Throws when the zones, the originals or a line cannot be read: nothing is marked then, and it is asked again.
     *
     * The server's name wins, for the walk is sent: a name given here has reached the server before it is written down. [walk] is
     * the copy from before the server was asked for the [summary]. One that was named here since is newer than the answer and keeps
     * its name, and the next list settles it.
     */
    suspend fun follow(
        walk: Walk,
        summary: JSONObject?,
        read: suspend (original: Boolean) -> Reply?,
    ): Boolean {
        if (summary == null) return false
        // A cut is judged by the mark that stands now: the answers have an order of their own.
        val now = walks.walk(walk.uuid) ?: return false
        if (now.running || !now.endSent) return false
        val held = now.cut?.correction
        val version = summary.whole("edit_version") ?: 0
        // A correction is never taken away, only made anew: an answer with an older one, or none, says nothing new.
        if (held != null && version < held.version) return false
        val corrected = version > 0 && (version != held?.version || summary.text("updated_at") != held.updated)
        val (cut, name) =
            if (corrected) {
                corrected(now, read)
            } else {
                (if (version > 0) now.cut else ends(now, summary)) to summary.text("name")
            }

        fun renamed(one: Walk) =
            name != null && name != (one.typedName ?: one.name) && one.name == walk.name && one.typedName == walk.typedName
        if (cut == now.cut && !renamed(now)) return false
        return walks.updateWalk(walk.uuid) {
            // Asked again, for reading the line takes its time.
            if (renamed(it)) it.copy(cut = cut, name = name, typedName = null) else it.copy(cut = cut)
        } != null
    }

    /** The ends as the server has them, for a walk that was not corrected; the mark there was where it says nothing new. */
    private suspend fun ends(
        walk: Walk,
        summary: JSONObject,
    ): Cut? {
        val before = walk.cut
        val from = summary.whole("started_at_ms") ?: return before
        val to = summary.whole("ended_at_ms") ?: return before
        // An answer older than the mark already made says nothing new.
        if (before != null && (from < before.startedAtMs || to > before.endedAtMs)) return before
        val all = originals.originals(walk.owner, walk.uuid)
        // What the server was given: the fixes that were not hidden. Its first and last times are this copy's two ends.
        val sent = all.filter { !it.hidden }
        if (sent.isEmpty()) return before
        var startMoved = from > sent.first().fix.t
        var endMoved = to < sent.last().fix.t
        if (!startMoved && !endMoved) return before
        // A zone made before the walk was sent took its points out of the queue and left the originals. It explains a moved end only
        // where the server's time is that of the first (last) fix outside the zones: a time inside one, the server held.
        val zones = walks.zones()
        if (zones.isNotEmpty()) {
            val outside = sent.filter { !Zones.insideAny(zones, it.fix.place, metres) }
            startMoved = startMoved && from != outside.firstOrNull()?.fix?.t
            endMoved = endMoved && to != outside.lastOrNull()?.fix?.t
        }
        // A zone added since a mark may explain the same time: the mark stays.
        val fromN = if (startMoved) all.firstOrNull { it.fix.t >= from }?.n else before?.fromN
        val toN = if (endMoved) all.lastOrNull { it.fix.t <= to }?.n else before?.toN
        if (fromN == null && toN == null) return before
        return summary.cut(fromN, toN)
    }

    /** The corrected line as the server has it now, marked on the originals, and the name it has there. */
    private suspend fun corrected(
        walk: Walk,
        read: suspend (original: Boolean) -> Reply?,
    ): Pair<Cut, String?> {
        val (trip, line) = lineOf(walk, read(false))
        val version = trip.whole("edit_version") ?: error("the walk is not corrected")
        val updated = trip.text("updated_at") ?: error("the answer names no time")
        val sent = originals.originals(walk.owner, walk.uuid).filter { !it.hidden }
        // A cut or a stretch taken out needs only this one read. A moved point is found by where it was before.
        val overlay =
            match(sent, line) ?: run {
                val (then, before) = lineOf(walk, read(true))
                check(then.whole("edit_version") == version && then.text("updated_at") == updated) { "the walk changed meanwhile" }
                match(sent, line, before)
            }
        val cut =
            if (overlay != null) {
                trip.cut(null, null).copy(correction = overlay(version, updated))
            } else {
                // Not the line of this recording: another device wrote to the walk. The ends and the numbers can still be followed, and
                // the two lines, which are long, are not read again before they change.
                (ends(walk.copy(cut = null), trip) ?: trip.cut(null, null)).copy(correction = Correction(version, updated))
            }
        return cut to trip.text("name")
    }

    /** A line of the server's: equal lists, and the positions in them where a segment starts. */
    private class Line(
        val seq: List<Long>,
        val t: List<Long>,
        val lat: List<Double>,
        val lon: List<Double>,
        val starts: Set<Int>,
    ) {
        fun near(
            at: Int,
            fix: Fix,
            tolerance: Double,
        ) = t.getOrNull(at) == fix.t && abs(lat[at] - fix.lat) <= tolerance && abs(lon[at] - fix.lon) <= tolerance
    }

    private fun lineOf(
        walk: Walk,
        reply: Reply?,
    ): Pair<JSONObject, Line> {
        val body = reply?.takeIf { it.status == 200 }?.body
        val trip = body?.optJSONObject("trip")?.takeIf { it.text("uuid") == walk.uuid }
        val track = body?.optJSONObject("track")

        fun numbers(key: String) = track?.optJSONArray(key)?.let { list -> (0 until list.length()).map { list.opt(it) as Number } }
        val seq = numbers("seq")?.map { it.toLong() }
        val t = numbers("t")?.map { it.toLong() }
        val lat = numbers("lat")?.map { it.toDouble() }
        val lon = numbers("lon")?.map { it.toDouble() }
        check(trip != null && seq != null && t != null && lat != null && lon != null) { "the walk's line cannot be read" }
        check(setOf(seq.size, t.size, lat.size, lon.size).size == 1) { "the walk's line is not whole" }
        return trip to Line(seq, t, lat, lon, numbers("starts").orEmpty().map { it.toInt() }.toSet())
    }

    /**
     * Finds the originals of [line], in order and by their measured time and place, for the numbers of the upload are gone from the device
     * when it is sent. With [original], the line before the corrections, a point is found where it was and may have been moved
     * since. Null when the two are not the same recording.
     */
    private fun match(
        sent: List<Original>,
        line: Line,
        original: Line? = null,
    ): ((version: Long, updated: String) -> Correction)? {
        val measured = original ?: line
        // Only what older uploads rounded. Without the original line any difference may be a move.
        val tolerance = if (original == null) 0.0 else ROUNDED
        val removed = mutableListOf<SeqRange>()
        val gaps = mutableSetOf<Int>()
        val moved = mutableMapOf<Int, LatLon>()
        var index = 0
        var source = 0
        for (one in sent) {
            if (original != null && index < line.t.size) {
                // A cut or a stretch deleted for privacy leaves holes in either line's numbers.
                while (source < original.seq.size && original.seq[source] < line.seq[index]) source++
                if (original.seq.getOrNull(source) != line.seq[index] || original.t[source] != line.t[index]) return null
            }
            if (index == line.t.size || !measured.near(source, one.fix, tolerance)) {
                val last = removed.lastOrNull()
                if (last?.to == one.n - 1) removed[removed.lastIndex] = last.copy(to = one.n) else removed += SeqRange(one.n, one.n)
                continue
            }
            if (index in line.starts) gaps += one.n
            if (original != null && (line.lat[index] != original.lat[source] || line.lon[index] != original.lon[source])) {
                moved[one.n] = LatLon(line.lat[index], line.lon[index])
            }
            index++
            source++
        }
        if (index != line.t.size) return null
        return { version, updated -> Correction(version, updated, removed, gaps, moved) }
    }

    private fun JSONObject.cut(
        fromN: Int?,
        toN: Int?,
    ): Cut {
        val totals = optJSONObject("totals")

        fun number(key: String) = (totals?.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val from = whole("started_at_ms") ?: error("the walk has no start")
        val to = whole("ended_at_ms") ?: error("the walk has no end")
        return Cut(fromN, toN, from, to, number("distance_m"), number("ascent_m"), number("duration_s"))
    }

    private fun JSONObject.whole(key: String): Long? = (opt(key) as? Number)?.toLong()

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

    private companion object {
        /** About a centimetre, in degrees. */
        const val ROUNDED = 1e-7
    }
}
