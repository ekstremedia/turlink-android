package no.turlink.app.recording

/** A reading of a continuous sensor and when it was taken (UTC milliseconds). */
data class Timed<T>(
    val value: T,
    val atMs: Long,
)

/** What the phone knows of its network, from `NetworkCapabilities` and the telephony callbacks. Each is null when unknown. */
data class NetworkReading(
    /** `wifi`, `cellular`, `ethernet`, `other` or `none`. */
    val transport: String? = null,
    val metered: Boolean? = null,
    val roaming: Boolean? = null,
    val validated: Boolean? = null,
    /** `2g`, `3g`, `4g` or `5g`; only with the `cellular` transport. */
    val type: String? = null,
    /** Cellular signal strength, or the Wi-Fi's RSSI when the transport is `wifi`. */
    val signalDbm: Int? = null,
)

/**
 * What the phone's sensors said last, fed by the collectors of the recording service (9b) and read by the recorder at each fix.
 * Every function answers null when the phone has no such sensor, the person has not given the permission, or the sensor has not
 * reported yet. **A function may throw** (a sensor service that dies): [SensorMerge] leaves that reading out, because a recording
 * never fails for a sensor (R12).
 *
 * The two kinds of sensor of R12 are two kinds of function: a **continuous** one carries the time it was taken (it is merged
 * only if that is recent), one that **reports only on change** answers the latest value since the recording began, however long
 * ago it changed.
 */
interface SensorSample {
    // Continuous:
    fun pressureHpa(): Timed<Double>?

    fun compassDegrees(): Timed<Double>?

    fun satellites(): Timed<Int>?

    // Only on change:
    fun batteryPercent(): Int?

    fun charging(): Boolean?

    fun batteryTempC(): Double?

    fun network(): NetworkReading?

    /** `still`, `walking`, `running`, `cycling`, `vehicle` or `unknown`. */
    fun detectedActivity(): String?

    /** The step counter: steps since the phone started (Android's `TYPE_STEP_COUNTER`). The recorder takes differences. */
    fun stepCounter(): Long?

    /** No sensor at all: the browser's case, and a phone that has none of them. */
    object None : SensorSample {
        override fun pressureHpa(): Timed<Double>? = null

        override fun compassDegrees(): Timed<Double>? = null

        override fun satellites(): Timed<Int>? = null

        override fun batteryPercent(): Int? = null

        override fun charging(): Boolean? = null

        override fun batteryTempC(): Double? = null

        override fun network(): NetworkReading? = null

        override fun detectedActivity(): String? = null

        override fun stepCounter(): Long? = null
    }
}

/**
 * Puts the sensors onto a fix (decision 12, map-screen R12):
 *
 *  - a **continuous** sensor (pressure, compass, satellites) is merged if its latest reading was taken **within twice the GPS
 *    interval** of the fix, and left out otherwise;
 *  - a sensor that **reports only on change** (battery level, charging, battery temperature, the network's readings, detected
 *    activity) has the latest value on every fix, however long ago it changed; one that has not reported is left out;
 *  - a sensor the person switched off ([enabled]) is left out;
 *  - **a reading that throws is left out**.
 *
 * Steps are not merged here: they need the walk's counting (they exclude the steps inside a hidden zone), which is the recorder's.
 */
object SensorMerge {
    /** A continuous reading counts when it is at most this many intervals from the fix's time (R12: twice the GPS interval). */
    const val INTERVALS = 2

    /** Whether the contract's ranges (`docs/app-api.md`, "One point") accept a reading. Out-of-range values are left out, never clamped. */
    private fun ok(
        value: Double,
        range: ClosedFloatingPointRange<Double>,
    ) = value.isFinite() && value in range

    /** [fix] with the sensors in [enabled] merged on, as [sample] says now. */
    fun merge(
        fix: Fix,
        sample: SensorSample,
        enabled: Set<SensorKey>,
        intervalSeconds: Int,
    ): Fix {
        val within = intervalSeconds * 1000L * INTERVALS

        fun <T> continuous(
            key: SensorKey,
            read: () -> Timed<T>?,
        ): T? {
            if (key !in enabled) return null
            val reading = runCatching(read).getOrNull() ?: return null
            return reading.value.takeIf { kotlin.math.abs(fix.t - reading.atMs) <= within }
        }

        fun <T> onChange(
            key: SensorKey,
            read: () -> T?,
        ): T? = if (key in enabled) runCatching(read).getOrNull() else null

        val network = onChange(SensorKey.NET, sample::network)
        val cellular = network?.transport == "cellular"
        return fix.copy(
            pressure = continuous(SensorKey.PRESSURE, sample::pressureHpa)?.takeIf { ok(it, 300.0..1100.0) },
            compass = continuous(SensorKey.COMPASS, sample::compassDegrees)?.takeIf { ok(it, 0.0..359.999999) },
            satellites = continuous(SensorKey.SATELLITES, sample::satellites)?.takeIf { it in 0..100 },
            battery = onChange(SensorKey.BATTERY, sample::batteryPercent)?.takeIf { it in 0..100 },
            charging = onChange(SensorKey.BATTERY, sample::charging),
            batteryTemp = onChange(SensorKey.BATTERY, sample::batteryTempC)?.takeIf { ok(it, -50.0..100.0) },
            netTransport = network?.transport?.takeIf { it in TRANSPORTS },
            netMetered = network?.metered,
            netRoaming = network?.roaming,
            netValidated = network?.validated,
            // The type is only for the cellular transport (the contract's table).
            netType = network?.type?.takeIf { cellular && it in TYPES },
            netSignalDbm = network?.signalDbm?.takeIf { it in -150..0 },
            detectedActivity = onChange(SensorKey.ACTIVITY, sample::detectedActivity)?.takeIf { it in ACTIVITIES },
        )
    }

    private val TRANSPORTS = setOf("wifi", "cellular", "ethernet", "other", "none")
    private val TYPES = setOf("2g", "3g", "4g", "5g")
    private val ACTIVITIES = setOf("still", "walking", "running", "cycling", "vehicle", "unknown")

    /**
     * The step counter's reading onto the walk's counts at a kept fix. Steps are counted **since the recording began** (the first
     * reading is the baseline, so it adds nothing), a counter that went down (the phone restarted) counts from zero, and the steps
     * taken while the walk was in or just came from a hidden zone are not in [Walk.stepsOutside]: the count a point carries must not
     * reveal how long the person stayed (`docs/app-api.md`, "One point"). The step between a hidden fix and the next outside one is
     * left out too: it is the one that spans the zone's edge, and the cost is a few steps, never a leak.
     */
    fun countSteps(
        walk: Walk,
        counter: Long?,
        hiddenNow: Boolean,
        hiddenBefore: Boolean,
    ): Walk {
        if (counter == null) return walk
        val before = walk.lastStepCounter
        val delta =
            if (before == null) {
                0
            } else if (counter >= before) {
                counter - before
            } else {
                counter
            }
        val whole = (delta).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val inZone = hiddenNow || hiddenBefore
        return walk.copy(
            lastStepCounter = counter,
            stepsTotal = walk.stepsTotal + whole,
            stepsOutside = walk.stepsOutside + if (inZone) 0 else whole,
        )
    }
}
