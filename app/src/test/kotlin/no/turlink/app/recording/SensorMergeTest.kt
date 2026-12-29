package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Decision 12 / R12: which readings are merged onto a fix, and which are left out. */
class SensorMergeTest {
    private val fix = Fix(t = 100_000, lat = 60.0, lon = 10.0)
    private val all = SensorKey.entries.toSet()

    private fun merged(
        sensors: FakeSensors,
        enabled: Set<SensorKey> = all,
        interval: Int = 5,
    ) = SensorMerge.merge(fix, sensors, enabled, interval)

    @Test
    fun `a continuous reading within twice the interval of the fix is merged, a reading just past it is not`() {
        val sensors = FakeSensors()
        // The interval is 5 s: 10 s either side is the edge.
        sensors.pressure = Timed(1_013.2, fix.t - 10_000)
        sensors.compass = Timed(90.0, fix.t + 10_000)
        sensors.satellitesReading = Timed(9, fix.t - 10_001)
        val out = merged(sensors)
        assertEquals(1_013.2, out.pressure!!, 1e-9)
        assertEquals(90.0, out.compass!!, 1e-9)
        assertNull(out.satellites)
    }

    @Test
    fun `the window follows the interval`() {
        val sensors = FakeSensors()
        sensors.pressure = Timed(1_000.0, fix.t - 19_000)
        assertNull(merged(sensors, interval = 5).pressure)
        assertEquals(1_000.0, merged(sensors, interval = 10).pressure!!, 1e-9)
    }

    @Test
    fun `a sensor that reports only on change gives its latest value however long ago it changed`() {
        val sensors = FakeSensors()
        sensors.battery = 64
        sensors.chargingNow = true
        sensors.batteryTemp = 31.5
        sensors.activity = "walking"
        sensors.networkReading = NetworkReading("cellular", metered = true, roaming = false, validated = true, type = "4g", signalDbm = -85)
        val out = merged(sensors)
        assertEquals(64, out.battery)
        assertEquals(true, out.charging)
        assertEquals(31.5, out.batteryTemp!!, 1e-9)
        assertEquals("walking", out.detectedActivity)
        assertEquals("cellular", out.netTransport)
        assertEquals(true, out.netMetered)
        assertEquals(false, out.netRoaming)
        assertEquals(true, out.netValidated)
        assertEquals("4g", out.netType)
        assertEquals(-85, out.netSignalDbm)
    }

    @Test
    fun `a sensor with nothing to say is left out`() {
        val out = merged(FakeSensors())
        assertEquals(fix, out)
    }

    @Test
    fun `a switched-off sensor is left out and the others are not`() {
        val sensors = FakeSensors()
        sensors.battery = 50
        sensors.chargingNow = false
        sensors.activity = "still"
        sensors.pressure = Timed(1_000.0, fix.t)
        val out = merged(sensors, enabled = all - SensorKey.BATTERY - SensorKey.PRESSURE)
        assertNull(out.battery)
        assertNull(out.charging)
        assertNull(out.pressure)
        assertEquals("still", out.detectedActivity)
    }

    @Test
    fun `a reading that throws is left out and the others are kept`() {
        val sensors = FakeSensors()
        sensors.throwing = true
        assertEquals(fix, merged(sensors))
    }

    @Test
    fun `a value the contract does not take is left out and never clamped`() {
        val sensors = FakeSensors()
        sensors.pressure = Timed(5_000.0, fix.t)
        sensors.compass = Timed(360.0, fix.t)
        sensors.satellitesReading = Timed(101, fix.t)
        sensors.battery = 101
        sensors.batteryTemp = 500.0
        sensors.activity = "flying"
        sensors.networkReading = NetworkReading("carrier pigeon", signalDbm = 5)
        val out = merged(sensors)
        assertEquals(fix, out)
    }

    @Test
    fun `the cellular type is only for the cellular transport`() {
        val sensors = FakeSensors()
        sensors.networkReading = NetworkReading("wifi", type = "4g", signalDbm = -50)
        val out = merged(sensors)
        assertNull(out.netType)
        assertEquals(-50, out.netSignalDbm)
    }

    @Test
    fun `steps are counted since the recording began and the first reading is the baseline`() {
        val walk = Walk(uuid = "w", owner = Owners.GUEST, startedAtMs = 0)
        val first = SensorMerge.countSteps(walk, 1_000, hiddenNow = false, hiddenBefore = false)
        assertEquals(0, first.stepsTotal)
        assertEquals(1_000L, first.lastStepCounter)
        val second = SensorMerge.countSteps(first, 1_040, hiddenNow = false, hiddenBefore = false)
        assertEquals(40, second.stepsTotal)
        assertEquals(40, second.stepsOutside)
    }

    @Test
    fun `steps in a zone and across its edge are not outside, and with no counter nothing changes`() {
        val walk = Walk(uuid = "w", owner = Owners.GUEST, startedAtMs = 0, lastStepCounter = 100)
        val inZone = SensorMerge.countSteps(walk, 160, hiddenNow = true, hiddenBefore = false)
        assertEquals(60, inZone.stepsTotal)
        assertEquals(0, inZone.stepsOutside)
        val edge = SensorMerge.countSteps(inZone, 170, hiddenNow = false, hiddenBefore = true)
        assertEquals(70, edge.stepsTotal)
        assertEquals(0, edge.stepsOutside)
        val out = SensorMerge.countSteps(edge, 175, hiddenNow = false, hiddenBefore = false)
        assertEquals(5, out.stepsOutside)
        assertEquals(out, SensorMerge.countSteps(out, null, hiddenNow = false, hiddenBefore = false))
    }

    @Test
    fun `a counter that went down counts from zero`() {
        val walk = Walk(uuid = "w", owner = Owners.GUEST, startedAtMs = 0, lastStepCounter = 9_000, stepsTotal = 10, stepsOutside = 10)
        val after = SensorMerge.countSteps(walk, 25, hiddenNow = false, hiddenBefore = false)
        assertEquals(35, after.stepsTotal)
        assertEquals(25L, after.lastStepCounter)
    }
}
