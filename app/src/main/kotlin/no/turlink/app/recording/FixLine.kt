package no.turlink.app.recording

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Metres above mean sea level for a height above the WGS 84 ellipsoid at a place, worked out on the device; null when it cannot be.
 * May read a file, so it is never called on the main thread.
 */
fun interface SeaLevelHeights {
    fun fromEllipsoid(
        lat: Double,
        lon: Double,
        ellipsoidM: Double,
    ): Double?
}

/**
 * One watch's way from the provider's locations to the recorder's fixes: **one at a time, in the order they came**, off the thread that
 * brought them. It exists for the height: many phones give only a height above the ellipsoid, up to 48 m from the
 * sea in Norway, and turning it into one above the sea reads the library's tables, which must not be done on the main thread.
 *
 * The height never holds up the walk. A conversion that fails, or takes longer than [convertMs], gives a fix without a height; while a
 * slow one is still going no other is started. After [close] nothing more comes out, not even a fix that was on its way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FixLine(
    private val mapper: LocationMapper,
    private val heights: SeaLevelHeights,
    dispatcher: CoroutineDispatcher,
    private val convertMs: Long = CONVERT_MS,
    private val onFix: (Fix) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val queue = Channel<Pair<RawLocation, Double?>>(Channel.UNLIMITED)
    private var converting: Deferred<Double?>? = null

    @Volatile private var closed = false

    init {
        scope.launch {
            for ((raw, pressure) in queue) {
                val fix = mapper.fix(raw.copy(mslAltitudeM = seaLevel(raw)), pressure)
                if (fix != null && !closed) onFix(fix)
            }
        }
    }

    /** Takes a location and the air pressure at that moment. */
    fun offer(
        raw: RawLocation,
        pressureHpa: Double?,
    ) {
        queue.trySend(raw to pressureHpa)
    }

    fun close() {
        closed = true
        queue.close()
        scope.cancel()
    }

    /** The platform's own sea level height when it gave one, else the ellipsoid's converted, else none: never the ellipsoid's as it is. */
    private suspend fun seaLevel(raw: RawLocation): Double? {
        raw.mslAltitudeM?.takeIf { it.isFinite() }?.let { return it }
        val ellipsoid = raw.altitudeEllipsoidM?.takeIf { it.isFinite() } ?: return null
        if (converting?.isActive == true) return null
        // A child of the scope and not of the timeout: a read that hangs cannot be stopped, only left behind.
        val conversion = scope.async { runCatching { heights.fromEllipsoid(raw.lat, raw.lon, ellipsoid) }.getOrNull() }
        converting = conversion
        return withTimeoutOrNull(convertMs) { conversion.await() }?.takeIf { it.isFinite() }
    }

    companion object {
        /** The first conversion opens the tables (some tens of milliseconds); the next ones read a cache. */
        const val CONVERT_MS = 2_000L
    }
}
