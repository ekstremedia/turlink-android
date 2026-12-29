package no.turlink.app.recording

/**
 * "Still recording?" (decision 14, R14): a recording left running while the person has stopped moving gets **one** question
 * after 30 minutes within 50 m, and never stops by itself. This is the rule alone, a pure step over fixes; the recorder asks it at
 * each fix, and 9b's notification shows the question.
 *
 * The anchor is the last fix of the movement: each fix farther than 50 m from it becomes the anchor, and the fixes that then stay
 * within 50 m are the stretch. If the person says stop, the trip ends at the anchor's time and the stretch's fixes go (R14); if
 * they say continue, the stretch is not asked about again, and a new question waits for them to move on and stand still again.
 */
object Still {
    /** Standing still this long is the question (decision 14). */
    const val AFTER_MS = 30 * 60_000L

    /** Within this many metres of the anchor is standing still. */
    const val RADIUS_M = 50.0

    /** The anchor and whether its stretch has been asked about. */
    data class State(
        val anchorN: Int,
        val anchorT: Long,
        val anchor: LatLon,
        val prompted: Boolean,
    )

    /** What one more fix does to the rule: the new state, and whether to ask now. */
    data class Step(
        val state: State,
        val prompt: Boolean,
    )

    /** Folds one fix ([n] is its number in the walk) into the rule. [state] is null before the first fix. */
    fun step(
        state: State?,
        n: Int,
        fix: Fix,
        metres: Metres,
    ): Step {
        if (state == null || metres.between(state.anchor, fix.place) > RADIUS_M) {
            return Step(State(n, fix.t, fix.place, prompted = false), prompt = false)
        }
        val prompt = !state.prompted && fix.t - state.anchorT >= AFTER_MS
        return Step(state.copy(prompted = state.prompted || prompt), prompt)
    }
}
