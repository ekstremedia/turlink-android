package no.turlink.app.ui.map

import no.turlink.app.map.FitTarget
import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose move a rest of the camera is (R46), decided by what was noted when the move started. */
class CameraCauseTest {
    private val brokenOff = mutableListOf<LatLon>()
    private val cause = CameraCause { brokenOff += it }

    private val start = LatLon(64.5, 12.0)
    private val home = LatLon(61.62, 8.28)

    /** In the same cell as [home]. */
    private val byHome = LatLon(61.621, 8.281)
    private val part = LatLon(62.9, 10.1)
    private val east = LatLon(61.70, 8.50)
    private val north = LatLon(61.80, 8.70)

    @Test
    fun `R46 a new map is the app's, also where a zoom starts it`() {
        assertFalse(cause.isPersons(start))

        cause.begin(MoveBy.INHERIT, null, start)

        assertFalse(cause.isPersons(start))
    }

    @Test
    fun `R46 after a gesture an app's jump that rests part-way is not the person's`() {
        cause.fingers(start)
        cause.begin(MoveBy.APP, home, east)

        assertFalse(cause.isPersons(part))
        assertFalse("nor where it arrives", cause.isPersons(home))
    }

    @Test
    fun `R46 a zoom, a zoom to and a compass button keep an app's jump the app's`() {
        cause.begin(MoveBy.APP, home, start)

        // ZoomIn and ZoomOut, ZoomTo, north up and straightening all start this way.
        cause.begin(MoveBy.INHERIT, null, part)
        cause.begin(MoveBy.INHERIT, home, part)

        assertFalse(cause.isPersons(part))
        assertFalse(cause.isPersons(home))
    }

    @Test
    fun `R46 a zoom button during the person's move leaves it theirs, where it was headed`() {
        cause.begin(MoveBy.PERSON, home, start)

        cause.begin(MoveBy.INHERIT, null, part)

        assertFalse(cause.isPersons(part))
        assertTrue(cause.isPersons(home))
        assertEquals("nothing was broken off", emptyList<LatLon>(), brokenOff)

        // With nowhere to arrive there is nothing chosen.
        cause.begin(MoveBy.PERSON, null, home)
        assertFalse(cause.isPersons(home))
    }

    @Test
    fun `R46 an app's jump then a followed fix is the person's only where it arrives in the new cell`() {
        cause.begin(MoveBy.APP, home, start)

        cause.begin(MoveBy.PERSON, east, part)

        assertFalse("part-way", cause.isPersons(part))
        assertFalse("where the app was headed", cause.isPersons(home))
        assertTrue(cause.isPersons(east))
    }

    @Test
    fun `R46 the person's command has arrived anywhere in the cell it was headed for`() {
        cause.begin(MoveBy.PERSON, home, start)

        assertTrue(cause.isPersons(byHome))
        assertFalse(cause.isPersons(east))
    }

    @Test
    fun `R46 an app's jump caught by a drag with no rest between says where it was broken off`() {
        cause.begin(MoveBy.APP, home, start)

        cause.fingers(part)
        // A turn says so at every step of it.
        cause.fingers(north)

        assertEquals(listOf(part), brokenOff)
        assertTrue(cause.isPersons(north))
    }

    @Test
    fun `R46 a move that had arrived, and the fingers' own, were broken off nowhere`() {
        cause.begin(MoveBy.APP, home, start)
        cause.fingers(byHome)
        cause.begin(MoveBy.APP, east, part)

        assertEquals(emptyList<LatLon>(), brokenOff)

        // One of the person's commands broken off by the app's next is told of too.
        cause.begin(MoveBy.PERSON, home, east)
        cause.begin(MoveBy.APP, north, part)
        assertEquals(listOf(part), brokenOff)
    }

    @Test
    fun `R46 a drag, its rest, the fling and the next rest are all the person's`() {
        cause.fingers(start)

        assertTrue(cause.isPersons(east))
        assertTrue(cause.isPersons(north))
    }

    @Test
    fun `R46 a command that is sent again keeps its cause`() {
        val commands =
            listOf(
                MapCommand.Fit(FitTarget(listOf(home), 15.0), own = false) to MoveBy.PERSON,
                MapCommand.Fit(FitTarget(listOf(home), 15.0), own = true) to MoveBy.APP,
                MapCommand.Follow(home, own = false) to MoveBy.PERSON,
                MapCommand.Follow(home, level = true, own = true) to MoveBy.APP,
                MapCommand.Show(CameraInfo(home, 12.0, 5.0)) to MoveBy.PERSON,
                // A view link somebody followed (R46: a look, as on the web).
                MapCommand.Link(LinkPlace(home, 12.0, 0.0)) to MoveBy.PERSON,
                MapCommand.ZoomIn to MoveBy.INHERIT,
                MapCommand.ZoomOut to MoveBy.INHERIT,
                MapCommand.ZoomTo(12.0) to MoveBy.INHERIT,
                MapCommand.North to MoveBy.INHERIT,
            )

        commands.forEach { (command, by) -> assertEquals("$command", by, command.by) }
    }
}
