package no.turlink.app.trips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * What is drawn along a route that is followed (R27), as the web's `tests/unit/follow-drawn.test.ts` has it: the walked stretches and the
 * way to a goal, cut out of the line the map has, which is lighter and somewhat shorter than the one the core counts along.
 */
class DrawnRouteTest {
    private val narrow = cos(Math.toRadians(60.0))

    /** Metres north and east of a made-up place. */
    private fun at(
        north: Int,
        east: Int = 0,
    ) = LonLatPoint(10 + east / (111_195 * narrow), 60 + north / 111_195.0)

    private fun along(
        alongM: Int,
        at: LonLatPoint,
    ) = AlongRoute(alongM.toDouble(), at)

    private fun goal(
        atM: Int,
        at: LonLatPoint,
        forwards: Boolean = true,
    ) = Guide.ToGoal(0.0, atM.toDouble(), at.lat, at.lon, forwards, reached = false)

    /** The lines as metres north and east, to read them. */
    private fun metres(lines: List<List<LonLatPoint>>) =
        lines.map { line -> line.map { ((it.lat - 60) * 111_195).roundToInt() to ((it.lon - 10) * 111_195 * narrow).roundToInt() } }

    /** Straight north for a kilometre, with one point on the way. */
    private val line = listOf(at(0), at(600), at(1000))

    private fun route(
        lengthM: Int,
        vararg lines: List<LonLatPoint>,
        closed: Boolean = false,
        returns: Boolean = false,
    ) = DrawnRoute(lines.toList(), lengthM.toDouble(), closed, returns)

    @Test
    fun `the stretches that have been walked are drawn, whichever way, each once`() {
        val route = route(1000, line)
        val walked =
            route.walked(
                listOf(
                    along(800, at(800)) to along(500, at(500)),
                    along(100, at(100)) to along(200, at(200)),
                    along(150, at(150)) to along(300, at(300)),
                ),
            )
        assertEquals(listOf(listOf(100 to 0, 300 to 0), listOf(500 to 0, 600 to 0, 800 to 0)), metres(walked))
        assertEquals(emptyList<Any>(), route.walked(emptyList()))
    }

    @Test
    fun `it lies on the drawn line though that is shorter than the one the core has`() {
        // The route winds: 1,300 m of it along the kilometre that is drawn.
        val way = route(1300, line).towards(along(800, at(640, 12)), goal(1300, at(1000)))
        assertEquals(listOf(listOf(640 to 0, 1000 to 0)), metres(way))
    }

    @Test
    fun `a small ring is drawn as it was walked, all of it or half, though it ends where it begins`() {
        // A turning place of 80 m at the end of a path: every part of it is close to where any place on it should be.
        val ring = route(80, listOf(at(0), at(20), at(20, 20), at(0, 20), at(0)))

        fun walked(
            from: AlongRoute,
            to: AlongRoute,
        ) = metres(ring.walked(listOf(from to to)))
        assertEquals(listOf(listOf(0 to 0, 20 to 0, 20 to 20, 0 to 20, 0 to 0)), walked(along(0, at(0)), along(80, at(0))))
        assertEquals(listOf(listOf(10 to 20, 0 to 20, 0 to 0)), walked(along(50, at(10, 20)), along(80, at(0))))
        assertEquals(listOf(listOf(0 to 0, 20 to 0, 20 to 10)), walked(along(0, at(0)), along(30, at(20, 10))))
    }

    @Test
    fun `the leg that is walked is taken where the route passes the same place twice`() {
        // North, a loop out to the east, and back over the first point: 200 m is on both legs.
        val route = route(5400, listOf(at(0), at(400), at(400, 2000), at(200, 2000), at(200), at(200, -600)))
        assertEquals(listOf(listOf(200 to 0, 0 to 0)), metres(route.towards(along(200, at(200)), goal(0, at(0), forwards = false))))
        assertEquals(listOf(listOf(200 to 0, 200 to -600)), metres(route.towards(along(4800, at(200)), goal(5400, at(200, -600)))))
    }

    @Test
    fun `the arrows go from the walker to the goal, forwards and back`() {
        val route = route(1000, line)
        val here = along(500, at(500))
        assertEquals(listOf(listOf(500 to 0, 600 to 0, 1000 to 0)), metres(route.towards(here, goal(1000, at(1000)))))
        assertEquals(listOf(listOf(500 to 0, 0 to 0)), metres(route.towards(here, goal(0, at(0), forwards = false))))
    }

    @Test
    fun `round a loop they go over where its line begins, either way`() {
        val route = route(4000, listOf(at(0), at(1000), at(1000, 1000), at(0, 1000), at(0)), closed = true)
        val over = route.towards(along(3500, at(0, 500)), goal(500, at(500)))
        assertEquals(listOf(listOf(0 to 500, 0 to 0), listOf(0 to 0, 500 to 0)), metres(over))
        val back = route.towards(along(500, at(500)), goal(3500, at(0, 500), forwards = false))
        assertEquals(listOf(listOf(500 to 0, 0 to 0), listOf(0 to 0, 0 to 500)), metres(back))
    }

    @Test
    fun `an outing that comes back the same way has only the way out`() {
        val route = route(2000, line, returns = true)
        // Out over the turn and a little home: all of it from where it began has been seen.
        val round = route.walked(listOf(along(700, at(700)) to along(1100, at(900))))
        assertEquals(listOf(listOf(700 to 0, 1000 to 0)), metres(round))
        // On the way home the start is behind the walker; on the way out it is over the turn, which is shown.
        val home = goal(2000, at(0))
        assertEquals(listOf(listOf(500 to 0, 0 to 0)), metres(route.towards(along(1500, at(500)), home)))
        assertEquals(listOf(listOf(500 to 0, 600 to 0, 1000 to 0)), metres(route.towards(along(500, at(500)), home)))
    }

    @Test
    fun `the gap of a trip that was paused stays empty`() {
        val route = route(700, listOf(at(0), at(400)), listOf(at(700), at(1000)))
        assertEquals(
            listOf(listOf(300 to 0, 400 to 0), listOf(700 to 0, 1000 to 0)),
            metres(route.towards(along(300, at(300)), goal(700, at(1000)))),
        )
    }

    @Test
    fun `the way to another place is said clockwise from north, and how far it is`() {
        val ways = listOf(at(100), at(0, 100), at(-100), at(0, -100)).map { DrawnRoute.bearingTo(at(0), it) }
        assertEquals(listOf(0, 90, 180, 270), ways.map { (it.roundToInt() + 360) % 360 })
        assertEquals(50.0, DrawnRoute.metresApart(at(0), at(30, 40)), 0.1)
    }

    @Test
    fun `nearest point skips empty and isolated segments and never projects onto a gap`() {
        val start = listOf(at(0), at(100))
        val end = listOf(at(400), at(450))
        val lines = listOf(start, emptyList(), listOf(at(200)), end)
        assertEquals(at(100), DrawnRoute.nearestOf(lines, at(200)))
        assertNull(DrawnRoute.nearestOf(listOf(emptyList(), listOf(at(200))), at(200)))
    }

    @Test
    fun `the nearest place of the lines is on a leg and not only at its points`() {
        assertEquals(listOf(listOf(300 to 0)), metres(listOf(listOfNotNull(DrawnRoute.nearestOf(listOf(line), at(300, 80))))))
        assertNull(DrawnRoute.nearestOf(emptyList(), at(0)))
    }
}
