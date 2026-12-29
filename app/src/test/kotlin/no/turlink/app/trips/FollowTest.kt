package no.turlink.app.trips

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The follow rules of R27 against `follow.json`, the cases `crates/turlink-core/tests/follow.rs` writes and the web's unit test reads
 * through the WebAssembly (`scripts/sync-core-cases.sh` copies the file, `scripts/__tests__/core-cases.test.mjs` checks the copy).
 * They are never regenerated on this side: when the core's rules move, the file moves and these fail until the port follows.
 */
class FollowTest {
    private val cases: JSONArray =
        JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("follow.json")) { "run scripts/sync-core-cases.sh" }
                .bufferedReader()
                .readText(),
        ).getJSONArray("follow")

    private fun JSONObject.route(): List<RoutePoint> {
        val segments = getJSONArray("segments")
        return (0 until segments.length()).flatMap { s ->
            val segment = segments.getJSONArray(s)
            (0 until segment.length()).map { i ->
                val place = segment.getJSONArray(i)
                RoutePoint(place.getDouble(0), place.getDouble(1), newSegment = i == 0)
            }
        }
    }

    private fun tenth(value: Double) = Math.round(value * 10.0) / 10.0

    @Test
    fun `every case of the core gives the core's numbers and events fix by fix`() {
        assertTrue("the file holds the cases of the whole rule, not only the oldest eleven", cases.length() >= 50)
        for (c in 0 until cases.length()) {
            val case = cases.getJSONObject(c)
            val name = case.getString("name")
            val follower = Follower(checkNotNull(Route.of(case.route())) { name })
            val fixes = case.getJSONArray("fixes")
            for (i in 0 until fixes.length()) {
                val expected = fixes.getJSONObject(i)
                val status = follower.fix(expected.getDouble("lat"), expected.getDouble("lon"))
                val at = "$name, fix $i"
                // The core writes the numbers rounded to a tenth of a metre.
                assertEquals("$at: left", expected.getDouble("left_m"), tenth(status.leftM), 1e-9)
                assertEquals("$at: offset", expected.getDouble("offset_m"), tenth(status.offsetM), 1e-9)
                assertEquals("$at: off_route", expected.getBoolean("off_route"), status.offRoute)
                assertEquals("$at: went_off", expected.getBoolean("went_off"), status.wentOff)
                assertEquals("$at: back_on", expected.getBoolean("back_on"), status.backOn)
                assertEquals("$at: arrived", expected.getBoolean("arrived"), status.arrived)
                assertEquals("$at: just_arrived", expected.getBoolean("just_arrived"), status.justArrived)
            }
        }
    }

    @Test
    fun `the backward wobble, standing still and the out and back cases are in the file and pass`() {
        val names = (0 until cases.length()).map { cases.getJSONObject(it).getString("name") }
        val wanted =
            listOf("standing still", "step back of two metres", "step back of three metres", "out-and-back", "loop does not arrive")
        for (part in wanted) assertTrue("a case about \"$part\"", names.any { part in it })
    }

    private fun meridian(legs: Int) = (0..legs).map { RoutePoint(60.0 + it * 0.001, 10.0, newSegment = it == 0) }

    @Test
    fun `a line with no length is no route and a break adds no length`() {
        assertNull(Route.of(emptyList()))
        assertNull(Route.of(listOf(RoutePoint(60.0, 10.0, true))))
        assertNull(Route.of(listOf(RoutePoint(60.0, 10.0, true), RoutePoint(60.0, 10.0, false))))
        assertNull(Route.of(listOf(RoutePoint(60.0, 10.0, true), RoutePoint(Double.NaN, 10.0, false))))
        val broken = meridian(2) + listOf(RoutePoint(61.0, 10.0, true), RoutePoint(61.001, 10.0, false))
        assertEquals(3 * 111.195, checkNotNull(Route.of(broken)).lengthM, 0.01)
    }

    @Test
    fun `the nearest point is the foot of the perpendicular and never past an end`() {
        val route = checkNotNull(Route.of(meridian(10)))
        val beside = route.locate(60.0045, 10.0005, null)
        assertEquals(27.8, beside.offsetM, 0.1)
        assertEquals(4.5 * 111.195, beside.alongM, 0.1)
        assertEquals(0.0, route.locate(59.999, 10.0, null).alongM, 0.0)
        assertEquals(0.0, route.locate(60.011, 10.0, null).leftM, 1e-9)
    }

    @Test
    fun `the distance to a line is to its nearest point, not its start`() {
        val points = meridian(10)
        assertEquals(27.8, checkNotNull(distanceToLine(points, 60.0045, 10.0005)), 0.1)
        assertNull(distanceToLine(points.take(1), 60.0, 10.0))
    }

    @Test
    fun `a fix that is not a number counts for nothing, so two of them are no stray and none arrives`() {
        val follower = Follower(checkNotNull(Route.of(meridian(10))))
        val before = follower.fix(60.002, 10.0)
        repeat(3) {
            val status = follower.fix(Double.NaN, 10.0)
            assertFalse(status.offRoute || status.wentOff || status.arrived)
            // The last good place still says how far is left.
            assertEquals(before.leftM, status.leftM, 1e-9)
        }
    }
}
