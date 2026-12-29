package no.turlink.app.recording

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The smoothed heights (R44), the ascent and the profile's sampling against `ascent.json`, the cases `turlink-core`'s cargo test writes and the web's unit test
 * reads through the WebAssembly (`scripts/sync-core-cases.sh` copies the file; the copy is checked against the original by
 * `scripts/__tests__/core-cases.test.mjs`). The cases are never regenerated on this side.
 */
class NumbersTest {
    private val cases: JSONObject =
        JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("ascent.json")) { "run scripts/sync-core-cases.sh" }
                .bufferedReader()
                .readText(),
        )

    private fun JSONArray.heights(): List<Double?> = (0 until length()).map { if (isNull(it)) null else getDouble(it) }

    /** A case's runs: its heights with its times, which the file has in seconds. */
    private fun JSONObject.runs(): List<List<HeightFix>> {
        val times = getJSONArray("times_s")
        val segments = getJSONArray("segments")
        return (0 until segments.length()).map { run ->
            segments.getJSONArray(run).heights().mapIndexed { i, ele ->
                val at = times.getJSONArray(run)
                HeightFix(ele, if (at.isNull(i)) null else at.getLong(i) * 1000)
            }
        }
    }

    private fun assertHeights(
        name: String,
        expected: List<Double?>,
        actual: List<Double?>,
    ) {
        assertEquals(name, expected.size, actual.size)
        expected.zip(actual).forEachIndexed { i, (e, a) ->
            if (e == null) assertNull("$name, $i", a) else assertEquals("$name, $i", e, a!!, 1e-9)
        }
    }

    @Test
    fun `every ascent case of the core gives the core's heights, its number and the way it is shown`() {
        val list = cases.getJSONArray("ascent")
        assertTrue("the file holds the 24 cases the contract lists", list.length() >= 24)
        for (i in 0 until list.length()) {
            val case = list.getJSONObject(i)
            val runs = case.runs()
            val name = case.getString("name")
            val smooth = case.getJSONArray("smooth")
            runs.forEachIndexed { run, points -> assertHeights(name, smooth.getJSONArray(run).heights(), Numbers.smoothed(points)) }
            val ascent = Numbers.ascent(runs)
            if (case.isNull("ascent_m")) {
                assertNull(name, ascent)
            } else {
                assertEquals(name, case.getDouble("ascent_m"), ascent!!, 1e-9)
            }
            // What the screen writes: whole metres, half up, or an en dash for none.
            val shown = if (case.isNull("shown")) null else case.getString("shown")
            assertEquals(name, shown, ascent?.let { Numbers.wholeMetres(it).toString() })
        }
    }

    /** The core's cases one fix at a time, as a walk is recorded: the same numbers as the whole run at once. */
    @Test
    fun `every ascent case gives the same numbers fix by fix`() {
        val list = cases.getJSONArray("ascent")
        for (i in 0 until list.length()) {
            val case = list.getJSONObject(i)
            val name = case.getString("name")
            val runs = case.runs()
            val live = WalkHeights()
            runs.forEach { run -> run.forEachIndexed { at, fix -> live.add(fix, newSegment = at == 0) } }
            val shown = live.shown()
            val whole = Numbers.ascent(runs)
            if (whole == null) assertNull(name, shown.ascentM) else assertEquals(name, whole, shown.ascentM!!, 0.0)
            val heights = runs.flatMap(Numbers::smoothed)
            assertEquals(name, heights.lastOrNull(), shown.heightM)
            assertEquals(name, Numbers.profile(heights.filterNotNull()), shown.profile)
        }
    }

    @Test
    fun `a long walk fix by fix is bit for bit the same as the whole of it at once`() {
        val random = Random(7)
        // Mostly a fix every few seconds, now and then a long gap, a point without a time or without a height, and a pause.
        var at = 0L
        val runs = mutableListOf(mutableListOf<HeightFix>())
        val live = WalkHeights()
        var height = 500.0
        repeat(3_000) { n ->
            if (n > 0 && random.nextInt(400) == 0) runs += mutableListOf<HeightFix>()
            at += 1_000L * (1 + if (random.nextInt(30) == 0) random.nextInt(600) else random.nextInt(9))
            height += random.nextInt(-40, 41) / 7.0
            val fix = HeightFix(height.takeIf { random.nextInt(25) > 0 }, at.takeIf { n == 0 || random.nextInt(40) > 0 })
            live.add(fix, newSegment = runs.last().isEmpty())
            runs.last() += fix
            if (n % 97 == 0 || n == 2_999) {
                val shown = live.shown()
                val heights = runs.flatMap(Numbers::smoothed)
                assertEquals("after $n", Numbers.ascent(runs), shown.ascentM)
                assertEquals("after $n", heights.last(), shown.heightM)
                assertEquals("after $n", Numbers.profile(heights.filterNotNull()), shown.profile)
            }
        }
    }

    /** R44's cost bound: ten hours at a fix every two seconds, with the numbers after each, as the recorder asks for them. */
    @Test
    fun `the numbers after each fix cost the same on a walk of many hours`() {
        val live = WalkHeights()
        val started = System.nanoTime()
        repeat(18_000) { n ->
            live.add(HeightFix(100.0 + n % 50, n * 2_000L), newSegment = n == 0)
            live.shown()
        }
        val seconds = (System.nanoTime() - started) / 1e9
        println("18,000 fixes, the numbers after each: $seconds s")
        // Working the whole walk out again at each fix would be hundreds of millions of medians.
        assertTrue("took $seconds s", seconds < 10.0)
    }

    @Test
    fun `every profile case takes the samples the core takes`() {
        val list = cases.getJSONArray("profile")
        assertTrue("the file holds the 11 cases the contract lists", list.length() >= 11)
        for (i in 0 until list.length()) {
            val case = list.getJSONObject(i)
            val n = case.getInt("n")
            val taken = case.getJSONArray("taken").let { t -> (0 until t.length()).map { t.getInt(it) } }
            assertEquals("n = $n", taken, Numbers.profileSamples(List(n) { it }))
        }
    }

    @Test
    fun `the profile waits for two heights and draws from two`() {
        assertEquals(Numbers.Profile.Waiting, Numbers.profile(emptyList()))
        assertEquals(Numbers.Profile.Waiting, Numbers.profile(listOf(10.0)))
        assertEquals(Numbers.Profile.Drawn(listOf(10.0, 12.0)), Numbers.profile(listOf(10.0, 12.0)))
    }

    @Test
    fun `a height that is not a number is a fix with no height`() {
        val run = listOf(100.0, Double.NaN, Double.POSITIVE_INFINITY, 104.0).map { HeightFix(it) }
        assertEquals(4.0, Numbers.ascent(listOf(run))!!, 1e-9)
        assertEquals(listOf(100.0, null, null, 104.0), Numbers.smoothed(run))
    }

    @Test
    fun `the live numbers take the walk's height numbers, its distance and its running time`() {
        val walk = Walk(uuid = "w", owner = Owners.GUEST, startedAtMs = 1_000, distanceM = 1_496.0, runMs = 5_000, clockFromMs = 10_000)
        val heights = WalkHeights()
        listOf(100.0, 103.0).forEachIndexed { i, ele -> heights.add(HeightFix(ele, i * 5_000L), newSegment = i == 0) }
        listOf(200.0, 205.0).forEachIndexed { i, ele -> heights.add(HeightFix(ele, 60_000 + i * 5_000L), newSegment = i == 0) }
        val live = Numbers.live(walk, heights.shown(), now = 12_000)
        assertEquals(7_000, live.timeMs)
        assertEquals(1_496.0, live.distanceM, 0.0)
        assertEquals(8.0, live.ascentM!!, 1e-9)
        assertEquals(205.0, live.heightM!!, 1e-9)
        assertEquals(Numbers.Profile.Drawn(listOf(100.0, 103.0, 200.0, 205.0)), live.profile)

        // A latest fix with no height shows a dash, whatever the walk had before (R36).
        heights.add(HeightFix(null, 70_000), newSegment = false)
        assertNull(Numbers.live(walk, heights.shown(), now = 12_000).heightM)

        val without = Numbers.live(walk, Numbers.Heights(), now = 12_000)
        assertNull(without.ascentM)
        assertNull(without.heightM)
        assertEquals(Numbers.Profile.Waiting, without.profile)
    }
}
