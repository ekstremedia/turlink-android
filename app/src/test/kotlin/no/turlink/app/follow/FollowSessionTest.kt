package no.turlink.app.follow

import kotlinx.coroutines.runBlocking
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.ServerTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a followed route says after each position (R27): where the person is seen from it, whichever way they go, and **nothing told that was
 * not asked for**. The core's own rules are pinned by `GuideTest`.
 */
class FollowSessionTest {
    /** A line due north from (10, 60), 100 m between points, ten legs: about 1 km. */
    private fun route(
        points: Int = 11,
        aim: FollowAim = FollowAim.NONE,
    ): CachedRoute {
        val track = ServerTrack(List(points) { 10.0 }, List(points) { at(it) }, List(points) { null }, listOf(0))
        return CachedRoute("t1", "Fjelltur", 1, 1000.0, null, null, track, aim = aim)
    }

    private fun at(index: Int) = 60.0 + index * 100.0 / 111_195.0

    /** About 110 m east of the line. */
    private val far = 10.0 + 0.002
    private var clock = 0L

    /** The next position, two seconds after the last. */
    private fun FollowSession.fix(
        index: Int,
        lon: Double = 10.0,
    ): List<FollowEvent> {
        clock += 2_000
        return take(at(index), lon, clock)
    }

    private fun following(aim: FollowAim = FollowAim.NONE) = FollowSession.of(route(aim = aim))!!

    @Test
    fun `a trip with no length is not a route`() {
        assertNull(FollowSession.of(route(points = 1)))
        assertNotNull(FollowSession.of(route()))
    }

    @Test
    fun `it starts with the line to draw, and claims nothing before the first position`() {
        val state = following().state
        assertEquals("t1", state.uuid)
        assertEquals("Fjelltur", state.name)
        assertNull(state.seen)
        assertNull(state.toGoal)
        assertFalse(state.calls)
        assertEquals(11, state.segments.single().size)
        assertEquals(1000.0, state.way!!.lengthM, 5.0)
    }

    @Test
    fun `a position on the route says how far each end is, and nothing of what is left`() {
        val session = following()
        assertTrue(session.fix(2).isEmpty())
        val seen = session.state.seen!!
        assertFalse(seen.off)
        assertEquals(200.0, seen.along!!.toStartM, 5.0)
        assertEquals(800.0, seen.along!!.toEndM, 5.0)
        assertNull(session.state.toGoal)
    }

    @Test
    fun `whoever did not ask is not told that they left the route, and the bar still has how far it is`() {
        val session = following()
        session.fix(1)
        repeat(4) { assertTrue(session.fix(2, far).isEmpty()) }
        assertTrue(session.state.seen!!.off)
        assertEquals(111.0, session.state.seen!!.awayM, 3.0)
        assertEquals(
            LonLatPoint(10.0, at(2)).lat,
            session.state.seen!!
                .nearest.lat,
            1e-6,
        )
        assertFalse("a full screen is left alone", session.state.calls)
        repeat(3) { assertTrue(session.fix(2).isEmpty()) }
        assertEquals(0, session.state.strays + session.state.returns)
    }

    @Test
    fun `whoever asked is told once that they left it, and once that they are back`() {
        val session = following()
        session.tell(true)
        session.fix(1)
        assertEquals(listOf(FollowEvent.STRAYED), (1..4).flatMap { session.fix(2, far) })
        assertEquals(1, session.state.strays)
        assertTrue(session.state.calls)
        assertEquals(listOf(FollowEvent.RETURNED), (1..4).flatMap { session.fix(2) })
        assertEquals(1, session.state.returns)
        assertFalse(session.state.calls)
    }

    @Test
    fun `it is walked the opposite way as well, and the walked part is what was walked`() {
        val session = following()
        for (i in 8 downTo 4) session.fix(i)
        assertEquals(
            400.0,
            session.state.seen!!
                .along!!
                .toStartM,
            5.0,
        )
        assertFalse(session.state.seen!!.off)
        val walked = session.state.walked.single()
        assertEquals(at(4), walked.first().lat, 1e-4)
        assertEquals(at(8), walked.last().lat, 1e-4)
    }

    @Test
    fun `a goal has its distance and its arrows from the person, turns the telling on, and goes with it`() {
        val session = following()
        session.fix(6)
        session.aim(Guide.Goal.Start)
        assertEquals(FollowAim(Guide.Goal.Start, tell = true), session.state.aim)
        assertEquals(600.0, session.state.toGoal!!.leftM, 5.0)
        val arrows = session.state.towards.single()
        assertEquals("from the person", at(6), arrows.first().lat, 1e-4)
        assertEquals("to the goal", at(0), arrows.last().lat, 1e-4)
        session.aim(null)
        assertEquals(FollowAim.NONE, session.state.aim)
        assertNull(session.state.toGoal)
        assertTrue(session.state.towards.isEmpty())
    }

    @Test
    fun `a press beside the route chooses the place on it`() {
        val session = following()
        session.fix(2)
        session.aimNear(LonLatPoint(10.0004, at(5)))
        assertEquals(300.0, session.state.toGoal!!.leftM, 5.0)
        assertEquals(500.0, (session.state.aim.goal as Guide.Goal.At).alongM, 5.0)
    }

    @Test
    fun `a goal that is reached is told once and goes by itself, and the walk goes on`() {
        val session = following()
        session.fix(2)
        session.aim(Guide.Goal.At(500.0))
        assertEquals(listOf(FollowEvent.REACHED), (3..7).flatMap { session.fix(it) })
        assertEquals(FollowAim.NONE, session.state.aim)
        assertNull(session.state.toGoal)
        assertTrue(session.state.towards.isEmpty())
        assertFalse(session.over)
    }

    @Test
    fun `with no position for a while nothing old is said, until the next one`() {
        val session = following(FollowAim(tell = true))
        session.fix(2)
        session.lose()
        assertTrue(session.state.lost)
        assertTrue(session.state.calls)
        session.fix(2)
        assertFalse(session.state.lost)
    }

    @Test
    fun `it is over ten minutes after somebody who came to its end left it, and not while they walk on it`() {
        val session = following()
        for (i in 0..10) session.fix(i)
        clock += FollowSession.OVER_MS
        session.fix(9)
        assertFalse("back along it", session.over)
        repeat(3) { session.fix(9, far) }
        assertFalse(session.over)
        clock += FollowSession.OVER_MS
        session.fix(9, far)
        assertTrue(session.over)
    }

    @Test
    fun `it is not over for whoever left it before its end, or still wants something of it`() {
        val early = following()
        for (i in 0..5) early.fix(i)
        repeat(3) { early.fix(5, far) }
        clock += FollowSession.OVER_MS
        early.fix(5, far)
        assertFalse(early.over)

        val asked = following(FollowAim(tell = true))
        for (i in 0..10) asked.fix(i)
        repeat(3) { asked.fix(10, far) }
        clock += FollowSession.OVER_MS
        asked.fix(10, far)
        assertFalse(asked.over)
    }

    @Test
    fun `after a kill it is taken up again with what was asked of it, for that owner only`() =
        runBlocking {
            val cache = MemoryTripsCache()
            assertNull("nothing flagged, nothing to follow", FollowSession.resume(cache, "a1"))
            cache.follow("a1", route())
            val asked = FollowAim(Guide.Goal.At(700.0), tell = true)
            cache.keepAim("a1", "t1", asked)
            val again = FollowSession.resume(cache, "a1")!!
            assertEquals(asked, again.state.aim)
            again.fix(2)
            assertEquals(500.0, again.state.toGoal!!.leftM, 5.0)
            assertNull("another account's route is not this one's", FollowSession.resume(cache, "a2"))
            cache.stopFollowing("a1")
            assertNull("a route that was stopped does not come back", FollowSession.resume(cache, "a1"))
            cache.follow("a1", route(points = 1))
            assertNull("a route with no length is not followed", FollowSession.resume(cache, "a1"))
        }

    @Test
    fun `a failure is no buzz in the pocket, and each of the others is one of its own`() {
        assertNull(FollowHaptics.pattern(FollowEvent.FAILED))
        val told = listOf(FollowEvent.STRAYED, FollowEvent.RETURNED, FollowEvent.REACHED).map { FollowHaptics.pattern(it)!!.toList() }
        assertEquals(3, told.toSet().size)
    }

    @Test
    fun `a rename reaches the bar and the service's next fix does not take it back`() {
        FollowHost.clear()
        val session = following()
        FollowHost.set(session.state)
        FollowHost.rename("t1", "Nytt navn")
        assertEquals("Nytt navn", FollowHost.state.value?.name)
        session.fix(2)
        FollowHost.set(session.state)
        assertEquals("the fix's state carries the old name, the host the new", "Nytt navn", FollowHost.state.value?.name)
        FollowHost.rename("another", "Ikke denne")
        assertEquals("Nytt navn", FollowHost.state.value?.name)
        FollowHost.clear()
        FollowHost.set(session.state)
        assertEquals("a cleared host forgets the rename", "Fjelltur", FollowHost.state.value?.name)
        FollowHost.clear()
    }

    @Test
    fun `a position that is not a number changes nothing`() {
        val session = following()
        session.fix(2)
        val before = session.state
        assertTrue(session.take(Double.NaN, 10.0, clock).isEmpty())
        assertEquals(before, session.state)
    }

    /**
     * Three lines that meet at (10, 60.004), each of four legs of about 111 m: one from the south, one on to the north, and one from the
     * east, which is drawn towards the junction.
     */
    private fun branching(aim: FollowAim = FollowAim.NONE): CachedRoute {
        val south = (0..4).map { LonLatPoint(10.0, 60.0 + it * 0.001) }
        val north = (4..8).map { LonLatPoint(10.0, 60.0 + it * 0.001) }
        val east = (4 downTo 0).map { LonLatPoint(10.0 + it * 0.002, 60.004) }
        val all = south + north + east
        val track = ServerTrack(all.map { it.lon }, all.map { it.lat }, emptyList(), listOf(0, 5, 10))
        val marked = MarkedRoute("n", ways = true)
        return CachedRoute(marked.key, "Nett", 0, null, null, null, track, access = "route", marked = marked, aim = aim)
    }

    private fun FollowSession.go(
        lat: Double,
        lon: Double = 10.0,
    ): List<FollowEvent> {
        clock += 60_000
        return take(lat, lon, clock)
    }

    @Test
    fun `a route that branches has all its lines, and no ends, no direction and no length to go`() {
        val session = FollowSession.of(branching())!!
        assertEquals(listOf(5, 5, 5), branching().track.starts.zip(listOf(5, 10, 15)) { from, until -> until - from })
        assertEquals("each as it is drawn", 3, session.state.segments.size)
        assertNull(session.state.way)
        assertTrue(session.state.marks.isEmpty())
        session.go(60.002, 10.0005)
        val seen = session.state.seen!!
        assertEquals(27.8, seen.awayM, 0.5)
        assertEquals(60.002, seen.nearest.lat, 1e-6)
        assertFalse(seen.off)
        assertNull(seen.along)
    }

    @Test
    fun `from one branch into another what is walked is drawn on each, up to where they meet, and the third stays`() {
        val session = FollowSession.of(branching())!!
        session.go(60.002)
        session.go(60.003)
        session.go(60.004, 10.001)
        session.go(60.004, 10.003)
        val (south, east) = session.state.walked
        assertEquals(2, session.state.walked.size)
        assertEquals(60.002, south.first().lat, 1e-6)
        assertEquals(LonLatPoint(10.0, 60.004), south.last())
        assertEquals(10.003, east.first().lon, 1e-6)
        assertEquals(LonLatPoint(10.0, 60.004), east.last())
    }

    @Test
    fun `it takes no goal, not from a press on it and not from what was kept, and still tells whoever asked`() {
        val session = FollowSession.of(branching(FollowAim(Guide.Goal.End, tell = true)))!!
        assertEquals(FollowAim(tell = true), session.state.aim)
        session.go(60.002)
        session.aim(Guide.Goal.Start)
        session.aimNear(LonLatPoint(10.0, 60.003))
        assertEquals(FollowAim(tell = true), session.state.aim)
        assertNull(session.state.toGoal)
        assertEquals(listOf(FollowEvent.STRAYED), (1..3).flatMap { session.go(60.002, 10.002) })
        assertTrue(session.state.calls)
        assertEquals(listOf(FollowEvent.RETURNED), (1..3).flatMap { session.go(60.002) })
    }

    /** It has no end to have come to, so nothing tells a walk that is over from a rest (R27). */
    @Test
    fun `it is followed until somebody stops it, also after all of a line was walked and left`() {
        val session = FollowSession.of(branching())!!
        for (i in 4..8) session.go(60.0 + i * 0.001)
        repeat(30) { session.go(60.02) }
        assertTrue(session.state.seen!!.off)
        assertFalse(session.over)
    }

    @Test
    fun `it is taken up again after a kill as the lines it was`() =
        runBlocking {
            val cache = MemoryTripsCache()
            cache.follow("a1", branching())
            cache.keepAim("a1", branching().uuid, FollowAim(tell = true))
            val session = FollowSession.resume(cache, "a1")!!
            assertNull(session.state.way)
            assertEquals(3, session.state.segments.size)
            assertEquals(FollowAim(tell = true), session.state.aim)
        }

    @Test
    fun `lines without any length are no route`() {
        val nowhere = ServerTrack(List(4) { 10.0 }, List(4) { 60.0 }, emptyList(), listOf(0, 2))
        assertNull(FollowSession.of(branching().copy(track = nowhere)))
    }
}
