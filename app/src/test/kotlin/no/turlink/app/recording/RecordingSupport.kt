package no.turlink.app.recording

/** A clock a test moves by hand. */
class TestClock(
    var ms: Long = START,
) : Clock {
    override fun now() = ms

    fun advance(ms: Long) {
        this.ms += ms
    }

    companion object {
        /** An arbitrary Tuesday morning, UTC. */
        const val START = 1_700_000_000_000L
    }
}

/** The position feed of a test: what the service would give, handed over by hand. */
class FakeFeed : LocationFeed {
    private var onFix: ((Fix) -> Unit)? = null
    private var onError: ((LocationError) -> Unit)? = null

    /** How many times the feed was started and stopped. */
    var starts = 0
    var stops = 0
    val running get() = starts > stops

    override fun watch(
        onFix: (Fix) -> Unit,
        onError: (LocationError) -> Unit,
    ): () -> Unit {
        starts++
        this.onFix = onFix
        this.onError = onError
        return {
            stops++
        }
    }

    /** The feed delivers a fix, also after it was stopped (a callback in flight). */
    fun deliver(fix: Fix) = onFix?.invoke(fix)

    fun fail(error: LocationError) = onError?.invoke(error)
}

/** Sensors a test sets by hand. */
class FakeSensors : SensorSample {
    var pressure: Timed<Double>? = null
    var compass: Timed<Double>? = null
    var satellitesReading: Timed<Int>? = null
    var battery: Int? = null
    var chargingNow: Boolean? = null
    var batteryTemp: Double? = null
    var networkReading: NetworkReading? = null
    var activity: String? = null
    var steps: Long? = null
    var throwing = false

    private fun <T> read(value: T): T {
        if (throwing) error("sensor service died")
        return value
    }

    override fun pressureHpa() = read(pressure)

    override fun compassDegrees() = read(compass)

    override fun satellites() = read(satellitesReading)

    override fun batteryPercent() = read(battery)

    override fun charging() = read(chargingNow)

    override fun batteryTempC() = read(batteryTemp)

    override fun network() = read(networkReading)

    override fun detectedActivity() = read(activity)

    override fun stepCounter() = read(steps)
}

/** A recorder over [stores] for the tests that are not about the recorder's rules: the settings are the defaults, the owner is `a1`. */
fun testRecorder(
    stores: MemoryStores,
    scope: kotlinx.coroutines.CoroutineScope,
    clock: TestClock = TestClock(),
    feed: FakeFeed = FakeFeed(),
    owner: suspend () -> Owner = { "a1" },
    zones: suspend () -> List<Zone> = { emptyList() },
): Recorder {
    var uuids = 0
    return Recorder(
        RecorderDeps(
            walks = stores.walks,
            originals = stores.originals,
            queue = stores.queue,
            feed = feed,
            clock = clock,
            uuid = { "walk-${++uuids}" },
            settings = { DeviceSettings() },
            zones = zones,
            owner = owner,
            utcOffsetS = { 0 },
            lang = { "nb" },
        ),
        scope,
    )
}

/** A fix of the tests: [t] seconds after the clock's start, [metres] north of 60 N 10 E. */
fun fixAt(
    seconds: Long,
    metresNorth: Double = 0.0,
    metresEast: Double = 0.0,
    hAcc: Double? = null,
    ele: Double? = null,
): Fix =
    Fix(
        t = TestClock.START + seconds * 1000,
        lat = 60.0 + metresNorth / Geodesy.METRES_PER_DEGREE,
        lon = 10.0 + metresEast / (Geodesy.METRES_PER_DEGREE * Math.cos(Math.toRadians(60.0))),
        hAcc = hAcc,
        ele = ele,
    )

/** A zone of [radius] metres at [metresNorth] of 60 N 10 E, with the smallest shift towards north, so a test can reason about it. */
fun zoneAt(
    metresNorth: Double,
    radius: Double = 200.0,
    id: Long = 1,
): Zone = Zone(id, 60.0 + metresNorth / Geodesy.METRES_PER_DEGREE, 10.0, radius, null, 0.0, 0.3)
