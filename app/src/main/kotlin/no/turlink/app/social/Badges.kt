package no.turlink.app.social

import no.turlink.app.sync.Reply
import org.json.JSONObject

/** The two counts of `GET me` (`docs/app-api.md`, "The user, settings and badges"): requests waiting, and trips shared and not yet seen. */
data class Badges(
    val friendRequests: Int = 0,
    val sharedTrips: Int = 0,
) {
    /** The menu button's badge is the two counts together (decision 7). */
    val total: Int get() = friendRequests + sharedTrips

    companion object {
        /** The badges of an answer of `GET me`, or null when it is not one: the count the screen has stays then. */
        fun of(reply: Reply): Badges? {
            if (reply.status !in 200..299) return null
            val badges = reply.body?.opt("badges") as? JSONObject ?: return null
            return Badges(count(badges, "friend_requests"), count(badges, "shared_trips"))
        }

        /** A count is a whole number of at least zero; anything else counts for nothing. */
        private fun count(
            badges: JSONObject,
            key: String,
        ): Int = ((badges.opt(key) as? Number)?.toInt() ?: 0).coerceAtLeast(0)
    }
}
