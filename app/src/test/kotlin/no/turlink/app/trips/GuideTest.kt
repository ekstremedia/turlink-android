package no.turlink.app.trips

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A route as something to look at (R27) against `guide.json`, the cases `crates/turlink-core/tests/guide.rs` writes and the web's unit
 * test reads through the WebAssembly. They are never regenerated on this side, as those of [FollowTest].
 */
class GuideTest {
    private val cases: List<JSONObject> =
        JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("guide.json")) { "run scripts/sync-core-cases.sh" }
                .bufferedReader()
                .readText(),
        ).getJSONArray("guide").objects()

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.numbers() = (0 until length()).map { getDouble(it) }

    private fun JSONObject.guide(): Guide {
        val segments = getJSONArray("segments")
        val points =
            (0 until segments.length()).flatMap { s ->
                val segment = segments.getJSONArray(s)
                (0 until segment.length()).map { i ->
                    val (lat, lon) = segment.getJSONArray(i).numbers()
                    RoutePoint(lat, lon, newSegment = i == 0)
                }
            }
        return Guide(checkNotNull(Route.of(points)) { getString("name") })
    }

    /** What a step does to the walk: a position, a goal by its name (or none), or a press on the map. */
    private fun Guide.step(step: JSONObject): Guide.Told? =
        when {
            step.has("fix") -> step.getJSONArray("fix").numbers().let { (lat, lon) -> fix(lat, lon) }
            step.has("press") -> step.getJSONArray("press").numbers().let { (lat, lon) -> aim(goalNear(lat, lon)) }
            else ->
                aim(
                    when (val end = step.getString("aim")) {
                        "start" -> Guide.Goal.Start
                        "end" -> Guide.Goal.End
                        else -> null.also { check(end == "none") { end } }
                    },
                )
        }

    @Test
    fun `every case of the core gives the core's numbers, events, goal and walked stretches`() {
        assertTrue("the file holds the cases of the whole rule", cases.size >= 15)
        for (case in cases) {
            val name = case.getString("name")
            val guide = case.guide()
            assertEquals("$name: closed", case.getBoolean("closed"), guide.closed)
            case.getJSONArray("steps").objects().forEachIndexed { i, step ->
                val at = "$name, step $i"
                val told = guide.step(step)
                if (step.isNull("says")) {
                    assertNull(at, told)
                    return@forEachIndexed
                }
                val says = step.getJSONObject("says")
                checkNotNull(told) { at }
                assertEquals("$at: off", says.getBoolean("off"), told.off)
                assertEquals("$at: strayed", says.getBoolean("strayed"), told.strayed)
                assertEquals("$at: returned", says.getBoolean("returned"), told.returned)
                assertEquals("$at: away", says.getDouble("away_m"), told.nearest.awayM, 0.05)
                val (lat, lon) = says.getJSONArray("nearest").numbers()
                assertEquals("$at: nearest lat", lat, told.nearest.lat, 1e-6)
                assertEquals("$at: nearest lon", lon, told.nearest.lon, 1e-6)
                assertEquals("$at: to the start", says.getDouble("to_start_m"), told.toStartM, 0.05)
                assertEquals("$at: to the end", says.getDouble("to_end_m"), told.toEndM, 0.05)
                val goal = says.optJSONObject("goal")
                assertEquals("$at: a goal", goal == null, told.goal == null)
                if (goal != null) {
                    val toGoal = checkNotNull(told.goal)
                    assertEquals("$at: to the goal", goal.getDouble("left_m"), toGoal.leftM, 0.05)
                    assertEquals("$at: the goal's place", goal.getDouble("at_m"), toGoal.atM, 0.05)
                    assertEquals("$at: on along the route", goal.getBoolean("forwards"), toGoal.forwards)
                    assertEquals("$at: reached", goal.getBoolean("reached"), toGoal.reached)
                }
            }
            val walked = case.getJSONArray("walked").let { all -> (0 until all.length()).map { all.getJSONArray(it).numbers() } }
            assertEquals("$name: walked", walked.size, guide.walked.size)
            walked.zip(guide.walked).forEach { (says, stretch) ->
                assertEquals("$name: walked from", says[0], stretch.fromM, 0.05)
                assertEquals("$name: walked to", says[1], stretch.toM, 0.05)
            }
        }
    }

    private fun meridian(legs: Int) =
        Guide(checkNotNull(Route.of((0..legs).map { RoutePoint(60.0 + it * 0.001, 10.0, newSegment = it == 0) })))

    @Test
    fun `a fix that is not a number says what was last said, without its events`() {
        val guide = meridian(10)
        assertNull(guide.fix(Double.NaN, 10.0))
        guide.fix(60.002, 10.0)
        guide.fix(60.002, 10.002)
        assertTrue(checkNotNull(guide.fix(60.002, 10.002)).strayed)
        val again = checkNotNull(guide.fix(60.002, Double.NaN))
        assertTrue(again.off)
        assertFalse(again.strayed)
        assertNull(guide.goalNear(Double.POSITIVE_INFINITY, 10.0))
    }

    @Test
    fun `a goal that is chosen before the first position is told of at that position`() {
        val guide = meridian(10)
        assertNull(guide.aim(Guide.Goal.End))
        assertEquals(8 * 111.195, checkNotNull(guide.fix(60.002, 10.0)?.goal).leftM, 0.1)
    }

    @Test
    fun `whoever has not come to the route is off it and has not strayed`() {
        val guide = meridian(10)
        val first = checkNotNull(guide.fix(60.002, 10.01))
        assertTrue(first.off)
        assertFalse(first.strayed)
        guide.fix(60.002, 10.0)
        assertFalse(checkNotNull(guide.fix(60.002, 10.0)).returned)
    }
}
