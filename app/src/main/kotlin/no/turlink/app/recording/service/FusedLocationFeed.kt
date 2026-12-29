package no.turlink.app.recording.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import no.turlink.app.recording.AltitudeFilter
import no.turlink.app.recording.Fix
import no.turlink.app.recording.FixLine
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.LocationError
import no.turlink.app.recording.LocationFeed
import no.turlink.app.recording.LocationMapper
import no.turlink.app.recording.RawLocation
import no.turlink.app.recording.SeaLevelHeights

/** What the phone's [Location] says, as the plain numbers [LocationMapper] reads. The one place that touches the platform class. */
internal fun Location.toRaw(): RawLocation =
    RawLocation(
        timeMs = time,
        lat = latitude,
        lon = longitude,
        mslAltitudeM = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && hasMslAltitude()) mslAltitudeMeters else null,
        altitudeEllipsoidM = if (hasAltitude()) altitude else null,
        accuracyM = if (hasAccuracy()) accuracy.toDouble() else null,
        verticalAccuracyM = if (hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else null,
        speedMps = if (hasSpeed()) speed.toDouble() else null,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
    )

/**
 * Calls [again], on the main thread, each time the phone's location is turned on, until the returned function is called. Google Play
 * services on Android 16 can accept a request while location is off and never deliver a fix after it comes back on.
 * Reissuing the request is safe even when the original would have resumed automatically.
 */
private fun whenLocationTurnedOn(
    context: Context,
    again: () -> Unit,
): () -> Unit {
    val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                received: Context,
                intent: Intent,
            ) {
                if (context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true) again()
            }
        }
    ContextCompat.registerReceiver(
        context,
        receiver,
        IntentFilter(LocationManager.MODE_CHANGED_ACTION),
        ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    return { context.unregisterReceiver(receiver) }
}

/**
 * The recording's position feed (`LocationFeed` of the recorder, 9a): Google Play services' fused provider at the interval the person
 * chose, with high accuracy. One feed serves one recording: its [LocationMapper] carries the height's anchor from fix to fix, and its
 * [FixLine] turns the locations into fixes in order, off the main thread they arrive on.
 *
 * [pressureHpa] is the barometer's latest reading, for the height only. A refused permission ends the feed with `DENIED`; a provider
 * that says it has no position says `UNAVAILABLE`, which may close again (the recorder tells the two apart, R13).
 */
class FusedLocationFeed(
    context: Context,
    private val intervalSeconds: () -> Int,
    private val pressureHpa: () -> Double?,
    private val heights: SeaLevelHeights = GeoidHeights(context),
    private val client: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context.applicationContext),
) : LocationFeed {
    private val app = context.applicationContext
    private val lock = Any()

    /** What is being watched now, so that [restart] can ask the provider again without losing the height's anchor. */
    private class Subscription(
        val callback: LocationCallback,
        val onError: (LocationError) -> Unit,
    )

    @Volatile private var active: Subscription? = null

    @SuppressLint("MissingPermission")
    override fun watch(
        onFix: (Fix) -> Unit,
        onError: (LocationError) -> Unit,
    ): () -> Unit {
        val line = FixLine(LocationMapper(AltitudeFilter()), heights, Dispatchers.IO, onFix = onFix)
        val callback =
            object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val pressure = runCatching(pressureHpa).getOrNull()
                    result.locations.forEach { location -> line.offer(location.toRaw(), pressure) }
                }

                override fun onLocationAvailability(availability: LocationAvailability) {
                    if (!availability.isLocationAvailable) onError(LocationError.UNAVAILABLE)
                }
            }
        val subscription = Subscription(callback, onError)
        synchronized(lock) {
            active = subscription
            request(subscription)
        }
        val stopListening = whenLocationTurnedOn(app, ::restart)
        return {
            stopListening()
            synchronized(lock) {
                if (active === subscription) active = null
                client.removeLocationUpdates(callback)
            }
            line.close()
        }
    }

    /**
     * The provider is asked again, with the same callback: when the interval is changed in the middle of a walk (R25), and when the
     * phone's location is turned on ([whenLocationTurnedOn]). Under [lock], so that a stop meanwhile cannot leave a request behind.
     */
    fun restart() {
        synchronized(lock) {
            val subscription = active ?: return
            client.removeLocationUpdates(subscription.callback)
            request(subscription)
        }
    }

    @SuppressLint("MissingPermission")
    private fun request(subscription: Subscription) {
        val cadence = LocationCadence.of(intervalSeconds())
        val request =
            LocationRequest
                .Builder(Priority.PRIORITY_HIGH_ACCURACY, cadence.intervalMs)
                .setMinUpdateIntervalMillis(cadence.minIntervalMs)
                .setWaitForAccurateLocation(false)
                .build()
        try {
            client.requestLocationUpdates(request, subscription.callback, Looper.getMainLooper()).addOnFailureListener { error ->
                subscription.onError(if (error is SecurityException) LocationError.DENIED else LocationError.UNAVAILABLE)
            }
        } catch (_: SecurityException) {
            subscription.onError(LocationError.DENIED)
        }
    }
}

/** Where the person is, for the dot and the Locate tool: a place and how far off it may be (metres). Never stored, never sent. */
data class Position(
    val at: LatLon,
    val accuracyM: Double?,
    val bearingDeg: Double?,
)

/**
 * The position while the map is on the screen and no walk is being recorded (the recording's feed gives the dot while one is). A cold
 * flow: collecting starts the provider, and the end of the collector stops it, so that nothing reads the position while the map is
 * not in view.
 */
class PositionSource(
    context: Context,
    private val client: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context.applicationContext),
) {
    private val app = context.applicationContext

    @SuppressLint("MissingPermission")
    fun positions(): Flow<Position> =
        callbackFlow {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, WATCH_MS).setMinUpdateIntervalMillis(WATCH_MS).build()
            val callback =
                object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) {
                        result.lastLocation?.toRaw()?.let { raw ->
                            if (raw.lat.isFinite() && raw.lon.isFinite()) {
                                trySend(Position(LatLon(raw.lat, raw.lon), raw.accuracyM, raw.bearingDeg))
                            }
                        }
                    }
                }

            fun ask() {
                try {
                    client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                } catch (_: SecurityException) {
                    close()
                }
            }
            ask()
            // Following and the map's dot read this flow: both waited for ever when it began with location off.
            val stopListening =
                whenLocationTurnedOn(app) {
                    client.removeLocationUpdates(callback)
                    ask()
                }
            awaitClose {
                stopListening()
                client.removeLocationUpdates(callback)
            }
        }

    private companion object {
        const val WATCH_MS = 2_000L
    }
}
