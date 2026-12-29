package no.turlink.app.trips

import no.turlink.app.stats.Values
import no.turlink.app.sync.Reply
import org.json.JSONObject

/** Only a finished owner's recording can be counted. It can still have no walking legs. */
data class WalkStats(
    val included: Boolean,
    val totals: Values?,
)

/** One request in the review. Identity keeps a late answer out of a reopened dialog for the same recording. */
class WalkStatsPanel(
    val stats: WalkStats? = null,
    val busy: Boolean = false,
    val failed: Boolean = false,
)

/** GET and PATCH trips/{uuid}. A shared, preview, running or older reply never grants an owner control. */
fun Reply.ownerStats(uuid: String): WalkStats? {
    if (status != 200) return null
    val trip = body?.optJSONObject("trip") ?: return null
    if (trip.opt("uuid") != uuid || trip.opt("access") != "owner" || trip.opt("ended_at_ms") !is Number) return null
    val included = trip.opt("in_stats") as? Boolean ?: return null
    return WalkStats(included, body.optJSONObject("walk")?.walkTotals())
}

private fun JSONObject.walkTotals(): Values? {
    fun whole(key: String): Long? {
        val number = (opt(key) as? Number)?.toDouble() ?: return null
        return number.toLong().takeIf { it >= 0 && it.toDouble() == number }
    }

    return Values(
        distance = whole("distance_m") ?: return null,
        time = whole("moving_s") ?: return null,
        steps = whole("steps"),
        climb = whole("ascent_m"),
        calories = whole("active_kcal"),
    )
}
