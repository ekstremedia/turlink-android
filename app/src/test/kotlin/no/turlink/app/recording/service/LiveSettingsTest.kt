package no.turlink.app.recording.service

import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.FixInterval
import no.turlink.app.recording.Phase
import no.turlink.app.recording.SensorKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A setting changed in the middle of a walk is used at once (R25). */
class LiveSettingsTest {
    private val base = DeviceSettings()

    @Test
    fun `a new interval while recording restarts the feed`() {
        val change = LiveSettings.react(base, base.copy(interval = FixInterval.TWO), Phase.RECORDING)
        assertTrue(change.restartFeed)
        assertNull(change.sensors)
    }

    @Test
    fun `a new set of sensors while recording registers that set`() {
        val fewer = base.sensors - SensorKey.COMPASS
        val change = LiveSettings.react(base, base.copy(sensors = fewer), Phase.RECORDING)
        assertFalse(change.restartFeed)
        assertEquals(fewer, change.sensors)
    }

    @Test
    fun `nothing else that changes touches a running feed`() {
        val change = LiveSettings.react(base, base.copy(screenOn = false, tracks = false), Phase.RECORDING)
        assertEquals(LiveChange(), change)
    }

    @Test
    fun `paused and idle walks ask for nothing now, the next start reads the settings`() {
        val changed = base.copy(interval = FixInterval.TWO, sensors = emptySet())
        assertEquals(LiveChange(), LiveSettings.react(base, changed, Phase.PAUSED))
        assertEquals(LiveChange(), LiveSettings.react(base, changed, Phase.IDLE))
    }

    @Test
    fun `the provider is asked for half of the interval as its fastest rate`() {
        assertEquals(LocationCadence(2_000, 1_000), LocationCadence.of(2))
        assertEquals(LocationCadence(10_000, 5_000), LocationCadence.of(10))
    }
}
