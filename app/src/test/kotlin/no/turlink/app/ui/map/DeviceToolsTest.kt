package no.turlink.app.ui.map

import no.turlink.app.recording.Cut
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Walk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A walk as the trips model sees it: the name the person typed wins, and the server may hold it once a `PUT` was sent. */
class DeviceToolsTest {
    private val walk = Walk(uuid = "u1", owner = Owners.account(7), startedAtMs = 1_000L, running = false, distanceM = 2_500.0)

    @Test
    fun `a typed name wins over the server's, and a blank one is no name`() {
        assertEquals("Min tur", DeviceTools.trip(walk.copy(typedName = "Min tur", name = "Fra serveren")).name)
        assertEquals("Fra serveren", DeviceTools.trip(walk.copy(typedName = " ", name = "Fra serveren")).name)
        assertNull(DeviceTools.trip(walk.copy(typedName = null, name = " ")).name)
    }

    @Test
    fun `the server may hold the trip once the put was sent or answered`() {
        assertFalse(DeviceTools.trip(walk).onServer)
        assertTrue(DeviceTools.trip(walk.copy(putSent = true)).onServer)
        assertTrue(DeviceTools.trip(walk.copy(created = true)).onServer)
    }

    @Test
    fun `the numbers and the running state come through`() {
        val trip = DeviceTools.trip(walk.copy(running = true, utcOffsetS = 3_600))
        assertEquals(2_500.0, trip.distanceM, 0.0)
        assertEquals(3_600, trip.utcOffsetS)
        assertTrue(trip.running)
    }

    @Test
    fun `a trip whose ends were cut has the server's times and numbers`() {
        val trip = DeviceTools.trip(walk.copy(cut = Cut(3, null, 9_000L, 20_000L, 1_200.0, 40.0, 600.0)))
        assertEquals(9_000L, trip.startedAtMs)
        assertEquals(1_200.0, trip.distanceM, 0.0)
        assertEquals(600_000L, trip.runMs)
        assertEquals(40.0, trip.ascentM!!, 0.0)
    }
}
