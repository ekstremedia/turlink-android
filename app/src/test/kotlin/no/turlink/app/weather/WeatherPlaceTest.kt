package no.turlink.app.weather

import no.turlink.app.recording.LatLon
import no.turlink.app.trips.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which place may be told (R46), which one is looked at, and what the phone keeps of it. */
class WeatherPlaceTest {
    @Test
    fun `R46 the cell is rounded to two decimals as the web rounds it`() {
        assertEquals(WeatherCell("61.50", "8.73"), mapWeatherCell(Looked(61.50423, 8.73161, 12.0), emptyList()))
        // West of Greenwich the half goes up, not away from zero.
        assertEquals(WeatherCell("70.98", "-8.50"), mapWeatherCell(Looked(70.98, -8.4951, 12.0), emptyList()))
    }

    @Test
    fun `R46 there is no here under zoom 8, outside Norway, or without the zones`() {
        assertNotNull(mapWeatherCell(SPOT.copy(zoom = 8.0), emptyList()))
        assertNull(mapWeatherCell(SPOT.copy(zoom = 7.99), emptyList()))
        assertNull(mapWeatherCell(SPOT.copy(zoom = Double.NaN), emptyList()))
        assertNull(mapWeatherCell(Looked(59.33, 18.07, 12.0), emptyList()))
        assertNull(mapWeatherCell(SPOT, null))
    }

    @Test
    fun `R46 the map keeps its cell while Yr and a route start check even its edges`() {
        val edge = listOf(zone(lat = 61.6260, radius = 300.0))
        assertEquals(CELL, mapWeatherCell(SPOT, edge))
        assertEquals(false, CELL.clearOf(edge))
        assertEquals(false, CELL.clearOf(null))
        assertEquals(false, CELL.clearOf(listOf(zone(lat = 61.70, radius = Double.NaN))))
        assertEquals(true, CELL.clearOf(listOf(zone(lat = 61.70))))
    }

    private fun rest(
        lat: Double,
        zoom: Double = 12.0,
        seen: Seen? = null,
    ) = Rest(LatLon(lat, 8.28), zoom, Box(8.2, lat - 0.05, 8.36, lat + 0.05), seen)

    @Test
    fun `the place is the middle of the map, and of what is left to be seen when a pane covers its foot`() {
        val looked = LookedAt()
        looked.rest(rest(61.62), following = false)
        assertEquals(Looked(61.62, 8.28, 12.0, camera = "6162,828"), looked.place)

        looked.rest(rest(61.70, seen = Seen(LatLon(61.72, 8.28), Box(8.2, 61.70, 8.36, 61.75))), following = false)
        assertEquals(61.72, looked.place!!.lat, 1e-9)
    }

    @Test
    fun `following the person, the place is where they are`() {
        val looked = LookedAt()
        looked.rest(rest(61.62, seen = Seen(LatLon(61.64, 8.28), Box(8.2, 61.62, 8.36, 61.67))), following = true)
        assertEquals(61.62, looked.place!!.lat, 1e-9)
    }

    @Test
    fun `R46 a camera that has not moved keeps the place, and a zoom about the middle keeps it while it is in view`() {
        val looked = LookedAt()
        looked.rest(rest(61.62), following = false)
        // A pane over it, also one that covers the place itself: nothing moved.
        looked.rest(rest(61.62, seen = Seen(LatLon(61.66, 8.28), Box(8.2, 61.65, 8.36, 61.67))), following = false)
        assertEquals(61.62, looked.place!!.lat, 1e-9)

        // A zoom about the middle, the place still seen.
        looked.rest(rest(61.62, zoom = 13.0, seen = Seen(LatLon(61.64, 8.28), Box(8.2, 61.61, 8.36, 61.67))), following = false)
        assertEquals(61.62, looked.place!!.lat, 1e-9)

        // And one after which it is covered: the place is that of what is seen.
        looked.rest(rest(61.62, zoom = 14.0, seen = Seen(LatLon(61.66, 8.28), Box(8.2, 61.65, 8.36, 61.67))), following = false)
        assertEquals(61.66, looked.place!!.lat, 1e-9)

        looked.clear()
        assertNull(looked.place)
    }

    @Test
    fun `R46 a rest is the person's only where they took the map and the camera changed`() {
        val looked = LookedAt()
        val theirs = rest(61.62).copy(byPerson = true)
        assertEquals(true, looked.rest(theirs, following = false))
        // Nothing of the camera is different: nobody moved it, whatever was said.
        assertEquals(false, looked.rest(theirs.copy(bearing = 360.0, zoom = 12.0 + 1e-9), following = false))
        assertEquals(true, looked.rest(theirs.copy(bearing = 90.0), following = false))
        assertEquals(true, looked.rest(theirs.copy(bearing = 90.0, tilt = 30.0), following = false))
        assertEquals(false, looked.rest(theirs.copy(target = LatLon(61.70, 8.28), byPerson = false), following = false))

        // The place is forgotten with everything else, and the camera is still known.
        looked.forgetPlace()
        assertNull(looked.place)
        assertEquals(false, looked.rest(theirs.copy(target = LatLon(61.70, 8.28)), following = false))
        assertNotNull(looked.place)
    }

    @Test
    fun `R46 a fresh launch can ask for map weather but a start is still held`() {
        val store = MemoryWeatherStore()
        val first = WeatherMemory(store)
        val zones = listOf(zone(lat = 61.7))
        assertEquals(false, first.holds(zones, "6162,828"))
        first.told("6162,828")
        assertEquals(true, first.holds(emptyList(), "6164,828"))

        first.newLoad()
        assertEquals(true, first.holds(emptyList(), "6162,828"))

        val restarted = WeatherMemory(store)
        assertEquals(false, restarted.holds(emptyList(), "6162,828"))
        assertEquals(true, restarted.holdsStart(emptyList(), "6162,828"))
        assertEquals(false, restarted.holds(emptyList(), "6170,828"))
        assertEquals(false, restarted.holdsStart(emptyList(), "6162,828"))
    }

    @Test
    fun `R46 a zone saved just before a restart keeps a pending start held but permits the opening forecast`() {
        val store = MemoryWeatherStore()
        val first = WeatherMemory(store)
        first.holds(emptyList(), "6162,828")
        val zones = listOf(zone())
        assertEquals(true, first.holdsStart(zones, "6180,828"))

        val restarted = WeatherMemory(store)
        restarted.appWent(setOf("6162,828"), emptySet())
        assertEquals(false, restarted.holds(zones, "6162,828"))
        assertEquals(true, restarted.holdsStart(zones, "6180,828"))
    }

    @Test
    fun `R46 a preview's start is no look, and a change of the zones holds it over a restart too`() {
        val store = MemoryWeatherStore()
        val memory = WeatherMemory(store)
        val zones = listOf(zone(lat = 61.7))
        assertEquals(false, memory.holds(zones, "6162,828"))
        assertEquals(false, memory.holdsStart(zones, "6180,828"))
        // Nothing is said of the map by it.
        assertEquals(null, store.read().told)
        assertEquals(false, memory.hasMoved)

        // The zones change: a start seen before the map has looked under them is held, and the map still finds the change.
        assertEquals(true, memory.holdsStart(emptyList(), "6200,828"))
        assertEquals(true, memory.holds(emptyList(), "6162,828"))
        // The one on show when the change came is held too; one opened after the map's look is not.
        val restarted = WeatherMemory(store)
        assertEquals(true, restarted.holdsStart(emptyList(), "6180,828"))
        assertEquals(true, restarted.holdsStart(emptyList(), "6200,828"))
        assertEquals(false, restarted.holdsStart(emptyList(), "6210,828"))
    }

    @Test
    fun `R46 a start that was asked about is enough for removing everything to leave its record`() {
        val store = MemoryWeatherStore()
        val memory = WeatherMemory(store)
        memory.holdsStart(emptyList(), "6180,828")
        assertEquals(true, memory.toldStart("6180,828"))
        memory.erasing()
        assertEquals(false, memory.toldStart("6180,828"))
        assertEquals(true, memory.holdsStart(emptyList(), "6180,828"))
        memory.erased(swept = true)

        assertEquals(Remembered(wiped = true), store.read())
        assertEquals(true, memory.holdsStart(emptyList(), "6180,828"))
    }

    @Test
    fun `R46 removing everything leaves a bare record where something was asked, and nothing otherwise`() {
        val untouched = MemoryWeatherStore()
        WeatherMemory(untouched).apply {
            holds(listOf(zone(lat = 61.7)), "6162,828")
            erasing()
            erased(swept = true)
        }
        assertEquals(Remembered(zones = untouched.read().zones), untouched.read())

        val store = MemoryWeatherStore()
        val memory = WeatherMemory(store)
        memory.holds(listOf(zone(lat = 61.7)), "6162,828")
        memory.told("6162,828")
        memory.erasing()
        assertEquals(false, memory.told("6164,828"))
        memory.erased(swept = true)

        assertEquals(Remembered(wiped = true), store.read())
        // Nothing is asked for the cell on screen until the map has moved. It had not yet been seen to move in this run, so the
        // next cell may still be the jump from the map's first view to where the person is.
        assertEquals(true, memory.holds(emptyList(), "6162,828"))
        assertEquals(true, memory.holds(emptyList(), "6180,828"))
        assertEquals(false, memory.holds(emptyList(), "6190,828"))
    }

    @Test
    fun `an erase that did not finish leaves what was kept`() {
        val store = MemoryWeatherStore()
        val memory = WeatherMemory(store)
        memory.holds(emptyList(), "6162,828")
        memory.told("6162,828")
        val before = store.read()
        memory.erasing()
        memory.erased(swept = false)

        assertEquals(before, store.read())
        assertEquals(true, memory.told("6162,828"))
    }
}
