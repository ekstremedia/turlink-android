package no.turlink.app.ui.map

import no.turlink.app.map.ScreenPlace
import no.turlink.app.recording.LatLon
import no.turlink.app.trips.Box
import no.turlink.app.weather.LookedAt
import no.turlink.app.weather.Rest
import no.turlink.app.weather.Seen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera a view link asks for, and whether it is a look for the weather (R46). */
class MapLinkTest {
    private val now = CameraInfo(LatLon(61.62, 8.28), 14.0, 5.0, bearing = 0.0, tilt = 30.0)
    private val box = Box(8.0, 61.0, 9.0, 62.0)

    private fun rest(
        aim: CameraAim,
        byPerson: Boolean,
    ) = Rest(aim.centre!!, aim.zoom!!, box, null, byPerson, aim.bearing!!, aim.tilt!!)

    /** Degrees of longitude in [px] pixels of the map at zoom 14. */
    private fun pixels(px: Double) = px * 360 / (512 * 16_384.0)

    @Test
    fun `a link takes the camera to its place, flat, with its zoom held to the map's range`() {
        val link = LinkPlace(LatLon(60.0, 10.0), 21.0, 90.0)
        assertEquals(CameraAim(LatLon(60.0, 10.0), MapDefaults.MAX_ZOOM, 90.0, 0.0), LinkAim.of(now, link, FreeMiddle()).aim)
        val far = LinkPlace(LatLon(89.0, 10.0), 0.0, 0.0)
        assertEquals(CameraAim(LatLon(85.05, 10.0), MapDefaults.MIN_ZOOM, 0.0, 0.0), LinkAim.of(now, far, FreeMiddle()).aim)
    }

    @Test
    fun `a link that names the middle the map has moves nothing, and is no look`() {
        val flat = now.copy(tilt = 0.0)
        val looked = LookedAt()
        looked.rest(Rest(flat.centre, flat.zoom, box, null, byPerson = false), following = false)

        // As the page writes its own address: within half a pixel.
        val link = LinkPlace(LatLon(flat.centre.lat, flat.centre.lon + pixels(0.4)), flat.zoom, 0.0)
        val move = LinkAim.of(flat, link, FreeMiddle())
        val aim = move.aim

        assertEquals("the middle is kept to the last decimal", flat.centre, aim.centre)
        assertNull("a camera that stays is told of to nobody", move.keeps)
        // The command is the person's all the same: an unmoved camera is no look of theirs (R46).
        assertFalse(looked.rest(rest(aim, byPerson = true), following = false) == true)
    }

    @Test
    fun `a link anywhere else is a look, as on the web`() {
        val flat = now.copy(tilt = 0.0)
        val looked = LookedAt()
        looked.rest(Rest(flat.centre, flat.zoom, box, null, byPerson = false), following = false)
        val link = LinkPlace(LatLon(flat.centre.lat, flat.centre.lon + pixels(2.0)), flat.zoom, 0.0)

        val aim = LinkAim.of(flat, link, FreeMiddle()).aim

        assertEquals(link.at, aim.centre)
        assertTrue(looked.rest(rest(aim, byPerson = true), following = false) == true)
    }

    @Test
    fun `the link's place comes to the middle of what no pane covers`() {
        val free = FreeMiddle.of(beside = 0, head = 100, covered = 900, density = 2f)
        assertEquals(FreeMiddle(0.0, -200.0), free)
        val link = LinkPlace(LatLon(60.0, 10.0), 12.0, 0.0)

        val aim = LinkAim.of(now, link, free).aim

        assertTrue("the camera is south of the place, which stands over the pane", aim.centre!!.lat < 60.0)
        val seen = ScreenPlace.at(aim.centre!!, 12.0, 0.0, free.dx, free.dy)
        assertEquals(60.0, seen.lat, 1e-4)
        assertEquals(10.0, seen.lon, 1e-9)
    }

    @Test
    fun `the middle a map already has is judged over its panes too`() {
        val free = FreeMiddle(0.0, -200.0)
        val flat = now.copy(tilt = 0.0)
        val middle = ScreenPlace.at(flat.centre, flat.zoom, 0.0, free.dx, free.dy)

        assertEquals(flat.centre, LinkAim.of(flat, LinkPlace(middle, flat.zoom, 0.0), free).aim.centre)
        // A new zoom about the same middle: the middle stays, and the camera under it moves.
        val closer = LinkAim.of(flat, LinkPlace(middle, 16.0, 0.0), free).aim
        val kept = ScreenPlace.at(closer.centre!!, 16.0, 0.0, free.dx, free.dy)
        assertEquals(middle.lat, kept.lat, 1e-6)
    }

    private val pane = FreeMiddle(0.0, -200.0)

    /** What a flat map shows in the middle of what [pane] leaves of it. */
    private fun under(
        centre: LatLon,
        zoom: Double,
    ) = ScreenPlace.at(centre, zoom, 0.0, pane.dx, pane.dy)

    /** The canvas tells what it keeps before it moves, and the camera then rests under the pane, as the person's move. */
    private fun takes(
        looked: LookedAt,
        move: LinkMove,
    ): Boolean? {
        move.keeps?.let(looked::keeps)
        val aim = move.aim
        val seen = Seen(under(aim.centre!!, aim.zoom!!), box)
        return looked.rest(Rest(aim.centre!!, aim.zoom!!, box, seen, true, aim.bearing!!, aim.tilt!!), following = false)
    }

    private fun lookedUnderPane(
        centre: LatLon,
        seen: LatLon?,
    ) = LookedAt().also { it.rest(Rest(centre, 14.0, box, seen?.let { at -> Seen(at, box) }, byPerson = false), following = false) }

    @Test
    fun `under a pane, a link that names the visible middle with another zoom is no look`() {
        val flat = now.copy(tilt = 0.0)
        val middle = under(flat.centre, 14.0)
        val looked = lookedUnderPane(flat.centre, middle)

        val move = LinkAim.of(flat, LinkPlace(middle, 16.0, 0.0), pane, seen = middle)

        assertFalse(takes(looked, move) == true)
        assertEquals(middle.lat, looked.place!!.lat, 1e-6)
        assertEquals("the zoom is the new one", 16.0, looked.place!!.zoom, 0.0)

        // The same where the pane came over a still map after its last rest.
        val before = lookedUnderPane(flat.centre, null)
        assertFalse(takes(before, move) == true)
        assertEquals(flat.centre.lat, before.place!!.lat, 1e-6)
    }

    @Test
    fun `a link that names the middle the map had before its own finder opened is no look`() {
        val flat = now.copy(tilt = 0.0)
        val looked = lookedUnderPane(flat.centre, null)

        val link = LinkPlace(flat.centre, 14.0, 0.0)
        val move = LinkAim.of(flat, link, pane, seen = under(flat.centre, 14.0), had = flat.centre)

        // The finder takes the foot, and the place comes to the middle of the rest.
        assertEquals(flat.centre.lat, under(move.aim.centre!!, 14.0).lat, 1e-6)
        assertFalse(takes(looked, move) == true)
        assertEquals(flat.centre.lat, looked.place!!.lat, 1e-6)
    }

    @Test
    fun `on a tilted map the middle is the one the map draws, not a flat reckoning`() {
        // As a tilted map reads it: farther north than the flat arithmetic says.
        val seen = ScreenPlace.at(now.centre, 14.0, 0.0, 0.0, -260.0)

        val move = LinkAim.of(now, LinkPlace(seen, 14.0, 0.0), pane, seen = seen)

        assertEquals(seen.lat, under(move.aim.centre!!, 14.0).lat, 1e-6)
        assertEquals(0.0, move.aim.tilt!!, 0.0)
        assertNotNull("the map lies down about the middle it has: no look", move.keeps)
    }

    @Test
    fun `without a pane there is no offset, whatever the header covers`() {
        assertEquals(FreeMiddle(), FreeMiddle.of(beside = 0, head = 100, covered = 0, density = 2f))
        assertEquals(FreeMiddle(200.0, 50.0), FreeMiddle.of(beside = 800, head = 200, covered = 0, density = 2f))
    }

    @Test
    fun `a place on the screen turns with the map`() {
        val centre = LatLon(0.0, 0.0)
        // North up: to the right is east, below is south.
        assertTrue(ScreenPlace.at(centre, 5.0, 0.0, 10.0, 0.0).lon > 0)
        assertTrue(ScreenPlace.at(centre, 5.0, 0.0, 0.0, 10.0).lat < 0)
        // East up: to the right is south, below is west.
        assertTrue(ScreenPlace.at(centre, 5.0, 90.0, 10.0, 0.0).lat < 0)
        assertTrue(ScreenPlace.at(centre, 5.0, 90.0, 0.0, 10.0).lon < 0)
        // One world is 512 dp at zoom 0.
        assertEquals(90.0, ScreenPlace.at(centre, 0.0, 0.0, 128.0, 0.0).lon, 1e-9)
    }
}
