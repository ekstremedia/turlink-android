package no.turlink.app.ui.map

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import no.turlink.app.social.LiveState
import no.turlink.app.ui.theme.Motion
import kotlin.math.min
import kotlin.math.roundToLong

/** A dot as it is drawn: [level] of the way there (1 is all of it); [leaving] on its way out, and no longer to be pressed. */
data class FadedDot(
    val dot: FriendDot,
    val level: Float,
    val leaving: Boolean,
) {
    override fun toString() = "FadedDot(redacted)"
}

/** The trail as it is drawn: [level] of the way there, and [strength] of the way from the preview's look to the open card's. */
data class FadedTrail(
    val geoJson: String,
    val level: Float,
    val strength: Float,
) {
    override fun toString() = "FadedTrail(redacted)"
}

/** One picture of friends on the map, as far as their movements have come. */
data class FriendFrame(
    val dots: List<FadedDot> = emptyList(),
    val trail: FadedTrail? = null,
) {
    override fun toString() = "FriendFrame(redacted)"
}

/** How long a movement takes on the map's own layers, and between two of its pictures. */
private const val FRAME_MS = 16L

/**
 * The length of a friend's fade with the phone's animator [scale]: none with "Remove animations". Never longer than R43's small
 * length, also where the phone slows animations down, so that what is withdrawn is not kept on the map for longer than promised.
 */
internal fun friendFadeMs(scale: Float?): Long = (Motion.SMALL_MS * min(1f, maxOf(0f, scale ?: 1f))).roundToLong()

/** One value on its way [from] one level [to] another, begun at [since]. */
private data class Ramp(
    val from: Float,
    val to: Float,
    val since: Long,
) {
    fun done(
        now: Long,
        lengthMs: Long,
    ) = from == to || now - since >= lengthMs

    fun at(
        now: Long,
        lengthMs: Long,
    ): Float {
        if (done(now, lengthMs)) return to
        return from + (to - from) * Motion.Ease.transform((now - since).toFloat() / lengthMs)
    }

    /**
     * Towards [goal] from where it is now. One that is on its way there keeps its clock: what is withdrawn is gone a fade's length
     * after it was withdrawn, whatever else changes meanwhile.
     */
    fun towards(
        goal: Float,
        now: Long,
        lengthMs: Long,
    ) = if (goal == to) this else Ramp(at(now, lengthMs), goal, now)
}

/**
 * Friends' dots and the one trail easing in and out (R43, D70): what is to be shown goes in by [aim], and [frame] says how it is
 * drawn at a time. What leaves is held only until it has faded, and not at all when everything has to go at once
 * ([LiveState.cuts]). Held in memory alone, like what it is made of.
 */
class FriendFade {
    private class Dot(
        var dot: FriendDot,
        var ramp: Ramp,
    )

    private class Trail(
        val of: String,
        var geoJson: String,
        var there: Ramp,
        var strength: Ramp,
    )

    private val dots = LinkedHashMap<String, Dot>()
    private var trail: Trail? = null
    private var cuts: Int? = null
    private var lengthMs = 0L

    /** What is to be shown from [now]; [cut] is [LiveState.cuts], and [fadeMs] how long a movement takes. */
    fun aim(
        next: FriendsShown,
        cut: Int,
        now: Long,
        fadeMs: Long,
    ) {
        lengthMs = fadeMs
        if (cuts != null && cuts != cut) {
            dots.clear()
            trail = null
        }
        cuts = cut
        val wanted = next.dots.mapTo(HashSet()) { it.source }
        for ((source, held) in dots) {
            if (source !in wanted) held.ramp = held.ramp.towards(0f, now, lengthMs)
        }
        for (dot in next.dots) {
            val ramp = (dots[dot.source]?.ramp ?: Ramp(0f, 0f, now)).towards(1f, now, lengthMs)
            dots[dot.source] = Dot(dot, ramp)
        }
        aimTrail(next, now)
    }

    private fun aimTrail(
        next: FriendsShown,
        now: Long,
    ) {
        val of = next.trailOf
        if (of == null || next.trail.isEmpty()) {
            trail?.let { it.there = it.there.towards(0f, now, lengthMs) }
            return
        }
        val strength = if (next.strong) 1f else 0f
        // Another walk's trail grows in by itself; the same walk's is drawn anew at once, so that a cut end is not kept.
        val held = trail?.takeIf { it.of == of }
        trail =
            Trail(
                of = of,
                geoJson = next.trail,
                there = (held?.there ?: Ramp(0f, 0f, now)).towards(1f, now, lengthMs),
                strength = held?.strength?.towards(strength, now, lengthMs) ?: Ramp(strength, strength, now),
            )
    }

    /** The picture at [now]. What has faded out is let go of. */
    fun frame(now: Long): FriendFrame {
        dots.values.removeAll { it.ramp.to == 0f && it.ramp.done(now, lengthMs) }
        if (trail?.there?.let { it.to == 0f && it.done(now, lengthMs) } == true) trail = null
        return FriendFrame(
            dots = dots.values.map { FadedDot(it.dot, it.ramp.at(now, lengthMs), leaving = it.ramp.to == 0f) },
            trail = trail?.let { FadedTrail(it.geoJson, it.there.at(now, lengthMs), it.strength.at(now, lengthMs)) },
        )
    }

    /** Whether something is still on its way at [now]. */
    fun moving(now: Long): Boolean =
        dots.values.any { !it.ramp.done(now, lengthMs) } ||
            trail?.let { !it.there.done(now, lengthMs) || !it.strength.done(now, lengthMs) } == true

    /** Every movement is over: what was on its way out is gone, and the rest is all there. For a style that is made anew. */
    fun settle() {
        dots.values.removeAll { it.ramp.to == 0f }
        dots.values.forEach { it.ramp = it.ramp.copy(from = it.ramp.to) }
        trail = trail?.takeIf { it.there.to == 1f }
        trail?.let {
            it.there = it.there.copy(from = it.there.to)
            it.strength = it.strength.copy(from = it.strength.to)
        }
    }

    /**
     * Draws [states] as they come and go, until cancelled. It runs on a plain delay and not on the screen's frames, so that what
     * fades out is gone on time also where nothing is drawn.
     */
    suspend fun drive(
        states: Flow<LiveState>,
        fadeMs: () -> Long,
        clock: () -> Long,
        draw: (FriendFrame) -> Unit,
    ) {
        states.collectLatest { state ->
            aim(FriendsShown.of(state), state.cuts, clock(), fadeMs())
            while (true) {
                val now = clock()
                draw(frame(now))
                if (!moving(now)) break
                delay(FRAME_MS)
            }
        }
    }
}
