package no.turlink.app.ui.map

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import no.turlink.app.map.Heading
import no.turlink.app.map.HeadingSmoother

/**
 * The compass for the map that turns with the person (D49). It has nothing to do with the recorder's compass reading and its switch: it is
 * listened to only while the flow is collected, which is while that mode is on and the map is in front, and nothing is kept.
 */
object HeadingFeed {
    private fun sensors(context: Context) = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    /** Whether this phone can say which way it faces. */
    fun available(context: Context): Boolean = sensors(context)?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null

    /** Degrees from magnetic north, smoothed. [screenRotation] is asked at each reading: a phone turned over keeps its configuration. */
    fun headings(
        context: Context,
        screenRotation: () -> Int,
    ): Flow<Double> =
        callbackFlow {
            val manager = sensors(context)
            val sensor = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            val smoother = HeadingSmoother()
            val matrix = FloatArray(MATRIX)
            val listener =
                object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        SensorManager.getRotationMatrixFromVector(matrix, event.values)
                        Heading.of(matrix, screenRotation())?.let(smoother::next)?.let(::trySend)
                    }

                    override fun onAccuracyChanged(
                        sensor: Sensor,
                        accuracy: Int,
                    ) = Unit
                }
            if (sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            awaitClose { manager?.unregisterListener(listener) }
        }.conflate()

    private const val MATRIX = 9
}
