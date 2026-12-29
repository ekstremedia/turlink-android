package no.turlink.app.recording

import org.json.JSONObject

/**
 * What was cut off a sent walk ("Trim turen", map-screen R44), here or on another device: the originals outside [fromN] to [toN] are left
 * out of this device's line and numbers, and stay among the originals. The times and numbers are the server's.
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
) {
    fun keeps(n: Int): Boolean = n >= (fromN ?: 0) && n <= (toN ?: Int.MAX_VALUE)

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
                )
            }.getOrNull()
    }
}

/**
 * Brings this device's copy of a walk in step with the server's summary of it (the web's `followCut`): a cut made anywhere is marked on
 * the walk, and nothing it recorded is deleted. **The one rule that writes a [Cut]**, from the list of trips, the answer to the cut, or
 * the track read.
 *
 * It reads the originals, which neither the upload nor the [Library] is given (R19): the library is handed [follow] alone.
 */
class CutFollower(
    private val walks: WalkStore,
    private val originals: OriginalsStore,
    private val metres: Metres = Geodesy,
) {
    /** Whether anything was marked. Throws when the zones or the originals cannot be read: nothing is marked then, and it is asked again. */
    suspend fun follow(
        walk: Walk,
        summary: JSONObject?,
    ): Boolean {
        val from = summary?.whole("started_at_ms")
        val to = summary?.whole("ended_at_ms")
        if (walk.running || !walk.endSent || from == null || to == null) return false
        val before = walk.cut
        // An answer older than the mark already made says nothing new.
        if (before != null && (from < before.startedAtMs || to > before.endedAtMs)) return false
        val all = originals.originals(walk.owner, walk.uuid)
        // What the server was given: the fixes that were not hidden. Its first and last times are this copy's two ends.
        val sent = all.filter { !it.hidden }
        if (sent.isEmpty()) return false
        var startMoved = from > sent.first().fix.t
        var endMoved = to < sent.last().fix.t
        if (!startMoved && !endMoved) return false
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
        if (fromN == null && toN == null) return false
        val totals = summary.optJSONObject("totals")
        val cut = Cut(fromN, toN, from, to, totals?.number("distance_m"), totals?.number("ascent_m"), totals?.number("duration_s"))
        // Every list names a cut walk again: nothing is written, or read again, while it says the same.
        if (cut == before) return false
        val name = (summary.opt("name") as? String)?.takeIf { it.isNotEmpty() }
        return walks.updateWalk(walk.uuid) { it.copy(cut = cut, name = name ?: it.name) } != null
    }

    private fun JSONObject.number(key: String): Double? = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun JSONObject.whole(key: String): Long? = (opt(key) as? Number)?.toLong()
}
