package no.turlink.app.trips

import org.json.JSONObject

/**
 * What a person has asked of the route they follow (R27): a goal, and whether to be told when they leave it. Nothing to begin with. It is
 * kept on the device beside the route, so that a service that was killed goes on with it.
 */
data class FollowAim(
    val goal: Guide.Goal? = null,
    val tell: Boolean = false,
) {
    /** Null where nothing is asked: there is then nothing to keep. */
    fun toJson(): String? {
        if (this == NONE) return null
        val at =
            when (goal) {
                null -> null
                Guide.Goal.Start -> START
                Guide.Goal.End -> END
                is Guide.Goal.At -> goal.alongM
            }
        return JSONObject().putOpt("goal", at).put("tell", tell).toString()
    }

    companion object {
        val NONE = FollowAim()
        private const val START = "start"
        private const val END = "end"

        /** What was kept; nothing asked where that cannot be read, as the route itself is still there to follow. */
        fun ofJson(text: String?): FollowAim {
            if (text == null) return NONE
            return runCatching {
                val json = JSONObject(text)
                val goal =
                    when (val kept = json.opt("goal")) {
                        null -> null
                        START -> Guide.Goal.Start
                        END -> Guide.Goal.End
                        else -> Guide.Goal.At((kept as Number).toDouble())
                    }
                FollowAim(goal, json.getBoolean("tell"))
            }.getOrDefault(NONE)
        }
    }
}
