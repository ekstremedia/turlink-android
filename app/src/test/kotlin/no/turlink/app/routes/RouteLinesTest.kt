package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

private const val LAT = 60.0
private const val DEGREE_M = 111_195.0
private val EAST_M = DEGREE_M * cos(Math.toRadians(LAT))

/** So many metres east and north of a made-up place. */
private fun spot(
    east: Double,
    north: Double,
) = LonLatPoint(8 + east / EAST_M, LAT + north / DEGREE_M)

private fun spot(
    east: Int,
    north: Int,
) = spot(east.toDouble(), north.toDouble())

/** The line that is fetched to follow is held against what the person saw, and thinned to be drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteLinesTest {
    private val line = listOf(spot(0, 0), spot(500, 0), spot(1000, 0))

    private fun json(points: List<LonLatPoint>) = JSONArray(points.map { JSONArray(listOf(it.lon, it.lat)) })

    private fun looked(
        points: List<LonLatPoint> = line,
        change: JSONObject.() -> Unit = {},
    ): RoutePreview {
        val body = previewBody(routeBody("a") { put("length_m", 1000).change() })
        body.put("preview", JSONObject().put("lines", JSONArray(listOf(json(listOf(points.first(), points.last()))))).put("partial", false))
        return RoutesJson.preview(body)!!
    }

    private fun answer(
        points: List<LonLatPoint> = line,
        change: JSONObject.() -> Unit = {},
    ): RouteLine? {
        val body = lineBody("a", points, 1000.0).apply(change)
        return RoutesJson.line(body, "a", "7")
    }

    private fun holds(
        answer: RouteLine?,
        looked: RoutePreview = looked(),
    ) = RouteLines.isOf(answer!!, looked)

    @Test
    fun `the line of the preview is taken, and one that is of something else is not`() {
        assertTrue(holds(answer()))
        assertNull("another publication", RoutesJson.line(lineBody("a", line, 1000.0), "a", "8"))
        assertFalse("another activity", holds(answer { put("activity", "skiing") }))
        assertFalse("a direction, which no route has", holds(answer { put("finish", "one_way") }))
        assertFalse("another length", holds(answer { put("total_m", 1200) }))
        assertFalse("another end", holds(answer(line.dropLast(1) + spot(1000, 40))))
        assertFalse("a jump in the middle", holds(answer(listOf(spot(0, 0), spot(500, 300), spot(1000, 0)))))
        assertFalse("another route's part", holds(answer { put("route_id", "b") }))
    }

    @Test
    fun `an outing that goes back the same way is as long back as out and ends where it began`() {
        fun outing(change: JSONObject.() -> Unit = {}) =
            looked {
                put("kind", "outing")
                put("route_id", "r")
                put("finish", "return_same_way")
                put("start", json(listOf(line.first())).getJSONArray(0))
                put("end", json(listOf(line.last())).getJSONArray(0))
                change()
            }

        val there = line + line.dropLast(1).reversed()

        fun home(turns: Int) =
            answer(there) {
                put("route_id", "r")
                put("total_m", 2000)
                put("finish", "return_same_way")
                put("turns_at", turns)
            }
        assertTrue(holds(home(2), outing()))
        assertFalse(holds(home(1), outing()))
        assertFalse(holds(home(2), outing { put("finish", "loop") }))
    }

    @Test
    fun `a part is looked at as a route of its own`() {
        val parts =
            """[{"section":4,"shape":"loop","length_m":900,"follow":true,"lines":[[[8.0,61.0],[8.01,61.0],[8.0,61.0]]]}]"""
        val whole = RoutesJson.preview(previewBody(routeBody("a") { put("shape", "sections").put("follow", false) }, sections = parts))!!
        val part = RouteLines.lookedAt(whole, 0)
        assertEquals(RouteShape.LOOP, part.summary.shape)
        assertEquals(900.0, part.summary.lengthM!!, 0.0)
        assertTrue(part.summary.follow)
        assertEquals(whole, RouteLines.lookedAt(whole, null))
    }

    @Test
    fun `the drawn line is within a metre of the one that is followed, with far fewer points`() {
        val winding = (0..15_000).map { spot(it * 2.0, 40 * sin(it / 25.0)) }
        val drawn = RouteLines.drawn(winding)
        assertTrue("${drawn.size}", drawn.size <= RouteLines.DRAWN_POINTS)
        assertEquals(winding.first(), drawn.first())
        assertEquals(winding.last(), drawn.last())
        assertEquals(listOf(spot(0, 0), spot(1000, 0)), RouteLines.drawn(line))
    }

    /** Three lines that meet 500 m along the first test's line, on a ground of 1000 by 600 m. */
    private val branches =
        listOf(
            listOf(spot(500, 0), spot(0, 0)),
            listOf(spot(500, 0), spot(1000, 0)),
            listOf(spot(500, 600), spot(500, 300), spot(500, 0)),
        )

    private fun branching(change: JSONObject.() -> Unit = {}) =
        looked {
            put("shape", "network").put("follow", false).put("follow_lines", true)
            val (west, south) = spot(0, 0).let { it.lon to it.lat }
            val (east, north) = spot(1000, 600).let { it.lon to it.lat }
            put("bounds", JSONArray(listOf(west, south, east, north)))
            change()
        }

    private fun lines(
        of: List<List<LonLatPoint>> = branches,
        totalM: Double = 1600.0,
        change: JSONObject.() -> Unit = {},
    ): RouteLine? = RoutesJson.line(linesBody("a", of, totalM).apply(change), "a", "7")

    @Test
    fun `the lines of a route that branches are taken in any order, and not cut, moved or of something else`() {
        assertTrue(holds(lines(), branching()))
        assertTrue(holds(lines(branches.reversed().map { it.reversed() }), branching()))
        assertTrue("in parts, and unclear", listOf("sections", "unclear").all { holds(lines(), branching { put("shape", it) }) })
        assertFalse("a line is gone", holds(lines(branches.drop(1)), branching()))
        assertFalse(
            "outside the ground of the route",
            holds(
                lines(
                    branches.map { line ->
                        line.map { LonLatPoint(it.lon, it.lat + 0.01) }
                    },
                ),
                branching(),
            ),
        )
        assertFalse("a direction", holds(lines { put("finish", "one_way") }, branching()))
        assertFalse("another route's", holds(lines { put("route_id", "b") }, branching()))
        assertFalse("another activity", holds(lines { put("activity", "skiing") }, branching()))
    }

    /** The picture of a part has its share of a few hundred points: bends go, and whole short lines. */
    @Test
    fun `the lines of a part are held against the whole route's ground, as its picture is coarser than they are`() {
        val whole = branching { put("shape", "sections").put("follow_lines", false) }
        val parts =
            """[{"section":0,"shape":"network","length_m":1600,"follow":false,"follow_lines":true,
            "lines":[${json(listOf(spot(0, 0), spot(1000, 0)))}]}]"""
        val body = previewBody(routeBody("a"), sections = parts)
        val looked = RouteLines.lookedAt(whole.copy(parts = RoutesJson.preview(body)!!.parts), 0)
        assertTrue(looked.summary.follow)
        assertTrue("a branch of 600 m that the picture has not", holds(lines(), looked))
        assertFalse(holds(lines(branches.map { line -> line.map { LonLatPoint(it.lon, it.lat + 0.01) } }), looked))
    }

    @Test
    fun `one line is no answer for a route that branches, nor lines for one that does not`() {
        assertFalse(holds(answer(), branching()))
        assertFalse(holds(lines(listOf(line), 1000.0), looked()))
    }

    @Test
    fun `the lines are read whole or not at all`() {
        assertNull("both", lines { put("line", json(line)) })
        assertNull("none", lines(emptyList()))
        assertNull("a line of one point", lines(branches + listOf(listOf(spot(0, 0)))))
        val long = (0 until 10_000).map { spot(it, 0) }
        assertNotNull(lines(listOf(long, long)))
        assertNull("too many together", lines(listOf(long, long, line)))
    }

    @Test
    fun `lines are thinned as coarsely as one another, and some thousand short ones are not drawn straight`() {
        fun winding(from: Int) = (0..5_000).map { spot(it * 2.0, from + 40 * sin(it / 25.0)) }
        val drawn = RouteLines.drawnLines((0..2).map { winding(it * 100) })
        assertTrue(drawn.sumOf { it.size } <= RouteLines.DRAWN_POINTS + 6)
        assertEquals(1, drawn.map { it.size }.distinct().size)
        assertEquals(winding(0).last(), drawn.first().last())
        // A bend of 5 m in each of 2,500 lines: 5,000 ends, and 2,500 points between them.
        val short = (0 until 2_500).map { listOf(spot(it * 10, 0), spot(it * 10 + 5, 5), spot(it * 10, 10)) }
        assertEquals(short, RouteLines.drawnLines(short))
        assertEquals(
            "a line of nothing is left where it is",
            listOf(line.take(1), emptyList()),
            RouteLines.drawnLines(listOf(line.take(1), emptyList())),
        )
    }

    @Test
    fun `what is kept of a followed route is read back as it was`() {
        val loop = MarkedRoute("a", 2, closed = true, sourceDay = "2026-12-15")
        val outing = MarkedRoute("b", finish = RouteFinish.RETURN_SAME_WAY, turnsAt = 7)
        val ways = MarkedRoute("c", ways = true)
        val named = MarkedRoute("d", finish = RouteFinish.ONE_WAY, walker = RouteNotice("Kari Eksempel", BY, "", null))
        val untold = MarkedRoute("e", finish = RouteFinish.ONE_WAY, walker = RouteNotice.WALKERS)
        listOf(loop, outing, ways, named, untold).forEach { assertEquals(it, MarkedRoute.ofJson(it.toJson())) }
        assertEquals("route-a#2", loop.key)
        // As a build before D89 kept it, with the way it was gone.
        assertEquals(MarkedRoute("a"), MarkedRoute.ofJson("""{"id":"a","closed":false,"way":{"back":true,"settle":"done"}}"""))
        // As a build before this kept a walker's: the way it ends, and no day of any source.
        assertEquals(untold, MarkedRoute.ofJson("""{"id":"e","finish":"one_way","closed":false,"ways":false}"""))
        assertNotNull(runCatching { MarkedRoute.ofJson("{}") }.exceptionOrNull())
        assertTrue("it has no ends to name", ways.marks(line).isEmpty())
    }
}
