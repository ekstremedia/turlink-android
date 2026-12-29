package no.turlink.app.trips

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A route followed as the lines it is made of (R27) against `ways.json`, the cases `crates/turlink-core/tests/ways.rs` writes and the
 * web's unit test reads through the WebAssembly. They are never regenerated on this side, as those of [FollowTest].
 */
class WaysTest {
    private val cases: List<JSONObject> =
        JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("ways.json")) { "run scripts/sync-core-cases.sh" }
                .bufferedReader()
                .readText(),
        ).getJSONArray("ways").let { all -> (0 until all.length()).map(all::getJSONObject) }

    private fun JSONArray.numbers() = (0 until length()).map { getDouble(it) }

    private fun JSONArray.places() = (0 until length()).map { getJSONArray(it).numbers() }

    private fun ways(lines: List<List<List<Double>>>) =
        Ways.of(lines.flatMap { line -> line.mapIndexed { i, (lat, lon) -> RoutePoint(lat, lon, newSegment = i == 0) } })

    @Test
    fun `every case of the core gives the core's numbers, events and walked stretches`() {
        assertTrue("the file holds the cases of the whole rule", cases.size >= 16)
        for (case in cases) {
            val name = case.getString("name")
            val lines = case.getJSONArray("lines").let { all -> (0 until all.length()).map { all.getJSONArray(it).places() } }
            val ways = checkNotNull(ways(lines)) { name }
            assertEquals("$name: length", case.getDouble("length_m"), ways.lengthM, 0.05)
            val steps = case.getJSONArray("steps")
            for (i in 0 until steps.length()) {
                val at = "$name, step $i"
                val step = steps.getJSONObject(i)
                val (fixLat, fixLon) = step.getJSONArray("fix").numbers()
                val seen = checkNotNull(ways.fix(fixLat, fixLon)) { at }
                val says = step.getJSONObject("says")
                assertEquals("$at: off", says.getBoolean("off"), seen.off)
                assertEquals("$at: strayed", says.getBoolean("strayed"), seen.strayed)
                assertEquals("$at: returned", says.getBoolean("returned"), seen.returned)
                assertEquals("$at: away", says.getDouble("away_m"), seen.nearest.awayM, 0.05)
                val (lat, lon) = says.getJSONArray("nearest").numbers()
                assertEquals("$at: nearest lat", lat, seen.nearest.lat, 1e-6)
                assertEquals("$at: nearest lon", lon, seen.nearest.lon, 1e-6)
            }
            val walked = case.getJSONArray("walked").places()
            assertEquals("$name: walked", walked.map { it[0].toInt() }, ways.walked.map { it.line })
            walked.zip(ways.walked).forEach { (says, stretch) ->
                assertEquals("$name: walked from", says[1], stretch.fromM, 0.05)
                assertEquals("$name: walked to", says[2], stretch.toM, 0.05)
            }
        }
    }

    private val south = listOf(listOf(60.0, 10.0), listOf(60.004, 10.0))
    private val none = listOf(listOf(60.004, 10.0), listOf(60.004, 10.0))
    private val north = listOf(listOf(60.004, 10.0), listOf(60.008, 10.0))

    @Test
    fun `a line with no length is left out, and the others keep their numbers`() {
        val ways = checkNotNull(ways(listOf(south, none, north)))
        ways.fix(60.005, 10.0)
        ways.fix(60.006, 10.0)
        assertEquals(listOf(2), ways.walked.map { it.line })
        assertEquals(60.006, checkNotNull(ways.place(2, ways.walked.single().toM)).lat, 1e-9)
        assertNull(ways.place(1, 0.0))
        assertNull(ways.place(3, 0.0))
    }

    @Test
    fun `lines without a length, or with a place that is no number, are no route`() {
        assertNull(ways(emptyList()))
        assertNull(ways(listOf(none, listOf(listOf(60.0, 10.0)))))
        assertNull(ways(listOf(south, listOf(listOf(Double.NaN, 10.0), listOf(60.008, 10.0)))))
    }

    @Test
    fun `a fix that is not a number says what was last said, without its events`() {
        val ways = checkNotNull(ways(listOf(south, north)))
        assertNull(ways.fix(Double.NaN, 10.0))
        ways.fix(60.002, 10.0)
        ways.fix(60.002, 10.002)
        assertTrue(checkNotNull(ways.fix(60.002, 10.002)).strayed)
        val again = checkNotNull(ways.fix(60.002, Double.NaN))
        assertTrue(again.off)
        assertFalse(again.strayed)
    }
}
