package no.turlink.app.recording.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import no.turlink.app.recording.Clock
import no.turlink.app.recording.NetworkReading
import no.turlink.app.recording.PressureGate
import no.turlink.app.recording.SensorKey
import no.turlink.app.recording.SensorSample
import no.turlink.app.recording.Timed

/**
 * What the phone's sensors say, kept for the recorder to read at each fix (decision 12, R12). **Registered only while a walk is being
 * recorded and not paused**, and only the sensors the person has left on (decision 25): a switched-off sensor is never even
 * registered, which is what saves the battery and what the person was promised. Every registration is guarded: a phone without a sensor, a
 * permission that was refused (steps, satellites) or a service that dies leaves that reading empty and never stops a recording.
 *
 * The barometer is the one exception to "off means unregistered": the height of a point is smoothed by it ([no.turlink.app.recording.AltitudeFilter]),
 * so it is read while recording whatever the person chose for the **pressure kept in the point**. The reading is then used for the
 * height only, and [pressureHpa] says null when pressure is switched off.
 *
 * The two readings are not the same one: the height's ([barometerHpa]) has single bad samples taken out ([PressureGate], R44), the
 * point's ([pressureHpa]) is the sensor's sample as it came, since what is recorded is not changed.
 *
 * "Detected activity" is not collected: Android's Activity Recognition needs Play Services' recognition API and its own permission
 * for little in return, so the switch is not offered (decision D25 in `docs/decisions.md`).
 */
class SensorCollector(
    context: Context,
    private val clock: Clock,
) : SensorSample {
    private val app = context.applicationContext
    private val sensors = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var pressure: Timed<Double>? = null

    @Volatile private var heightPressure: Double? = null

    @Volatile private var compass: Timed<Double>? = null

    @Volatile private var satelliteCount: Timed<Int>? = null

    @Volatile private var battery: Int? = null

    @Volatile private var chargingNow: Boolean? = null

    @Volatile private var batteryTemp: Double? = null

    @Volatile private var network: NetworkReading? = null

    @Volatile private var steps: Long? = null

    @Volatile private var keepPressure = false

    private var running = false
    private var enabled: Set<SensorKey> = emptySet()
    private val undo = mutableListOf<() -> Unit>()

    override fun pressureHpa(): Timed<Double>? = if (keepPressure) pressure else null

    /** The barometer's reading for the height ([PressureGate]), whether or not pressure is kept in the point. */
    fun barometerHpa(): Double? = heightPressure

    override fun compassDegrees(): Timed<Double>? = compass

    override fun satellites(): Timed<Int>? = satelliteCount

    override fun batteryPercent(): Int? = battery

    override fun charging(): Boolean? = chargingNow

    override fun batteryTempC(): Double? = batteryTemp

    override fun network(): NetworkReading? = network

    override fun detectedActivity(): String? = null

    override fun stepCounter(): Long? = steps

    /** Registers the sensors in [enabled]. Idempotent: a second call with the same set changes nothing. */
    fun start(enabled: Set<SensorKey>) {
        if (running && enabled == this.enabled) return
        stop()
        running = true
        this.enabled = enabled
        keepPressure = SensorKey.PRESSURE in enabled
        guarded { listenPressure() }
        if (SensorKey.COMPASS in enabled) guarded { listenCompass() }
        if (SensorKey.STEPS in enabled) {
            guarded { listen(Sensor.TYPE_STEP_COUNTER) { event -> steps = event.values[0].toLong() } }
        }
        if (SensorKey.BATTERY in enabled) guarded { listenBattery() }
        if (SensorKey.NET in enabled) guarded { listenNetwork() }
        if (SensorKey.SATELLITES in enabled) guarded { listenSatellites() }
    }

    /** Unregisters everything and forgets the readings (a pause is no recording: nothing may be read stale after it). */
    fun stop() {
        running = false
        undo.toList().forEach { guarded(it) }
        undo.clear()
        pressure = null
        heightPressure = null
        compass = null
        satelliteCount = null
        steps = null
        network = null
        battery = null
        chargingNow = null
        batteryTemp = null
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // One unavailable sensor or revoked permission must not prevent the others from starting or stopping.
        }
    }

    private fun listen(
        type: Int,
        onEvent: (SensorEvent) -> Unit,
    ) {
        val manager = sensors ?: return
        val sensor = manager.getDefaultSensor(type) ?: return
        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) = onEvent(event)

                override fun onAccuracyChanged(
                    sensor: Sensor,
                    accuracy: Int,
                ) = Unit
            }
        if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
            undo += { manager.unregisterListener(listener) }
        }
    }

    /** The barometer: each registration has its own gate, so nothing read before a pause holds what is read after it. */
    private fun listenPressure() {
        val gate = PressureGate()
        listen(Sensor.TYPE_PRESSURE) { event ->
            val hpa = event.values[0].toDouble()
            pressure = Timed(hpa, clock.now())
            heightPressure = gate.take(hpa, event.timestamp)
        }
    }

    /** The compass: the rotation vector's azimuth, from the phone's own north (the rotation vector's is magnetic and corrected by the platform). */
    private fun listenCompass() {
        val rotation = FloatArray(ROTATION_SIZE)
        val orientation = FloatArray(ORIENTATION_SIZE)
        listen(Sensor.TYPE_ROTATION_VECTOR) { event ->
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            SensorManager.getOrientation(rotation, orientation)
            val degrees = Math.toDegrees(orientation[0].toDouble())
            compass = Timed(((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN, clock.now())
        }
    }

    private fun listenBattery() {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = read(intent)
            }
        // A sticky broadcast: the current state arrives with the registration.
        app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::read)
        undo += { app.unregisterReceiver(receiver) }
    }

    private fun read(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) battery = level * PERCENT / scale
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (status != -1) chargingNow = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tenths != Int.MIN_VALUE) batteryTemp = tenths / TENTHS
    }

    private fun listenNetwork() {
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    this@SensorCollector.network = reading(capabilities)
                }

                override fun onLost(network: Network) {
                    this@SensorCollector.network = NetworkReading(transport = "none")
                }
            }
        manager.registerDefaultNetworkCallback(callback, handler)
        undo += { manager.unregisterNetworkCallback(callback) }
    }

    /**
     * The network as the contract names it. The cellular generation (`type`) is left out: reading it needs the phone-state permission,
     * which a trip recorder has no business asking for; the signal strength is the Wi-Fi's, where Android gives it freely.
     */
    private fun reading(capabilities: NetworkCapabilities): NetworkReading {
        val transport =
            when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
        // The signal strength of a link is a 29+ reading; below that the point simply has none.
        val signal =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && transport == "wifi") {
                capabilities.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }
            } else {
                null
            }
        return NetworkReading(
            transport = transport,
            metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            roaming = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
            validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            signalDbm = signal,
        )
    }

    @SuppressLint("MissingPermission")
    private fun listenSatellites() {
        val manager = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val callback =
            object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    var used = 0
                    for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
                    satelliteCount = Timed(used, clock.now())
                }
            }
        // Needs the location permission the recording has; a refusal throws and the reading stays empty.
        manager.registerGnssStatusCallback(callback, handler)
        undo += { manager.unregisterGnssStatusCallback(callback) }
    }

    private companion object {
        const val ROTATION_SIZE = 9
        const val ORIENTATION_SIZE = 3
        const val FULL_TURN = 360.0
        const val PERCENT = 100
        const val TENTHS = 10.0
    }
}
