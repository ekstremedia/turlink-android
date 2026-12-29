package no.turlink.app.recording.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.recording.Clock
import no.turlink.app.recording.SensorKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

/** The barometer as the collector hands it on: gated for the height (R44), as it came for the pressure kept in the point. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SensorCollectorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val barometer = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE).also { shadowOf(manager).addSensor(it) }
    private val collector = SensorCollector(context, Clock { 1_000 })
    private var atNs = 0L

    private fun sample(hpa: Float) {
        atNs += 200_000_000
        val event =
            SensorEventBuilder
                .newBuilder()
                .setSensor(barometer)
                .setValues(floatArrayOf(hpa))
                .setTimestamp(atNs)
                .build()
        shadowOf(manager).sendSensorEventToListeners(event)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `a single bad sample does not reach the height, and the point keeps it as it came`() {
        collector.start(setOf(SensorKey.PRESSURE))
        sample(955f)
        sample(955f)
        sample(952f)

        assertEquals(955.0, collector.barometerHpa()!!, 0.0)
        assertEquals(952.0, collector.pressureHpa()!!.value, 0.0)
    }

    @Test
    fun `a sensor started again has no reading from before`() {
        collector.start(setOf(SensorKey.PRESSURE))
        sample(955f)
        sample(955f)
        collector.stop()
        assertNull(collector.barometerHpa())

        collector.start(setOf(SensorKey.PRESSURE))
        sample(900f)
        sample(900f)
        assertEquals(900.0, collector.barometerHpa()!!, 0.0)
    }
}
