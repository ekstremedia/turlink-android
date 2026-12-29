package no.turlink.app.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * When a piece of the map that failed is asked for again: at once when the network is back or the map comes in front, and else after 5,
 * 15, 45 and then every 60 seconds, since a phone in poor signal often counts as connected all the time. Only while the map is in front.
 */
class MapRetry {
    private data class Now(
        val seen: Boolean = false,
        /** How often there was a reason to try at once. */
        val reasons: Int = 0,
    )

    private val now = MutableStateFlow(Now())

    /** Whether the map is what is in front of the person, and the app too. */
    fun seen(seen: Boolean) = now.update { if (seen == it.seen) it else Now(seen, it.reasons + if (seen) 1 else 0) }

    /** The phone has a network that works, after it had none. */
    fun networkBack() = now.update { it.copy(reasons = it.reasons + 1) }

    /** Read before a request and handed to [pause] if it fails, so that a network that came back in the middle of it is not missed. */
    fun mark(): Int = now.value.reasons

    /** Waits until what failed for the [tries]th time (from 0), asked for at [since], is to be asked for again. */
    suspend fun pause(
        tries: Int,
        since: Int,
    ) {
        withTimeoutOrNull(WAITS_S[minOf(tries, WAITS_S.lastIndex)].seconds) { now.first { it.seen && it.reasons != since } }
        front()
    }

    /** Waits until the map is in front, if it is not. */
    suspend fun front() {
        now.first { it.seen }
    }

    companion object {
        /** The one of the app: its map, its style and its contours. */
        val shared = MapRetry()
        private val WAITS_S = listOf(5, 15, 45, 60)
    }
}
