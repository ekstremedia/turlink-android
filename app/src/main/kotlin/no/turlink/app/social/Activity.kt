package no.turlink.app.social

import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject

/*
 * One page of `GET activity` (`docs/app-api.md`, "Activity"). Everything in it is about other people: it is checked and bounded
 * before it is kept, held in memory alone, and none of it is written anywhere (D73).
 */

/** What another person did: asked to be a friend, accepted the request, or shared a finished trip. */
enum class ActivityKind { REQUEST, ACCEPTED, SHARE }

/** One entry. It names no trip and no friendship, so there is nothing for a press on it to open. */
data class ActivityItem(
    val id: Long,
    val kind: ActivityKind,
    /** The person's name, or their username where they have none; bounded. */
    val name: String,
    val username: String,
    val read: Boolean,
) {
    override fun toString() = "ActivityItem(redacted)"
}

/** Up to twenty entries, newest first, and the cursor of the older ones (`?before=`), or null at the end. */
data class ActivityPage(
    val items: List<ActivityItem>,
    val next: Long?,
)

object ActivityJson {
    /** The most entries one answer has. */
    const val PAGE = 20

    /**
     * The page of an answer, or null when it is not one: then nothing of it is kept. A kind this app does not know is skipped, as
     * the contract says, and so is an entry that cannot be read.
     */
    fun page(reply: Reply): ActivityPage? {
        if (reply.status != 200) return null
        val body = reply.body ?: return null
        val rows = body.opt("items") as? JSONArray ?: return null
        if (rows.length() > PAGE) return null
        val next = if (body.isNull("next")) null else counter(body.opt("next")) ?: return null
        return ActivityPage((0 until rows.length()).mapNotNull { item(rows.opt(it)) }, next)
    }

    private fun item(raw: Any?): ActivityItem? {
        val row = raw as? JSONObject ?: return null
        val kind =
            when (row.opt("kind")) {
                "request" -> ActivityKind.REQUEST
                "accepted" -> ActivityKind.ACCEPTED
                "share" -> ActivityKind.SHARE
                else -> return null
            }
        val id = counter(row.opt("id")) ?: return null
        val username = shownName(row.opt("username") as? String ?: return null).ifEmpty { return null }
        val name = shownName(row.opt("name") as? String ?: return null)
        val read = row.opt("read") as? Boolean ?: return null
        return ActivityItem(id, kind, name.ifEmpty { username }, username, read)
    }

    /** A whole number above zero, else null. */
    private fun counter(raw: Any?): Long? = (raw as? Number)?.takeIf { it.toDouble() % 1.0 == 0.0 && it.toLong() > 0 }?.toLong()
}
