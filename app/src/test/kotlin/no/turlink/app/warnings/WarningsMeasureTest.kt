package no.turlink.app.warnings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.map.areaGeoJson
import no.turlink.app.ui.map.drawnAreas
import no.turlink.app.ui.map.warningsAt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the heavy work costs at the sizes that are met: Varsom's 46 regions with about 9 400 points, 40 weather areas of
 * 2 000 points each as MET sends them, unthinned, and a route of 5 000 points. All made up. The times are written to the
 * test's log and nothing is asserted of them: they are this machine's JVM, not a phone.
 */
class WarningsMeasureTest {
    /** A ring of [points] points around ([lon], [lat]) with a ragged edge, closed. */
    private fun ring(
        lon: Double,
        lat: Double,
        wide: Double,
        high: Double,
        points: Int,
    ): String =
        (0..points).joinToString(",", "[", "]") {
            val turn = 2 * PI * (it % points) / points
            val ragged = 1.0 + 0.08 * sin(turn * 17) + 0.04 * sin(turn * 53)
            "[${lon + wide * ragged * cos(turn)},${lat + high * ragged * sin(turn)}]"
        }

    private fun feature(
        id: Int,
        ring: String,
    ) = """{"type":"Feature","id":$id,"properties":{"name":"Testfjell $id","type":"A"},""" +
        """"geometry":{"type":"MultiPolygon","coordinates":[[$ring]]}}"""

    private fun collection(features: List<String>) = features.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}")

    private val regionsText =
        collection((0 until 46).map { feature(3000 + it, ring(5.0 + (it % 8) * 1.5, 59.0 + (it / 8), 0.75, 0.5, 204)) })

    private val weatherText =
        collection((0 until 40).map { feature(it, ring(5.0 + (it % 8) * 1.5, 59.0 + (it % 6), 1.6, 1.1, 2000)) })

    /** From the south-west to the north-east across the grid, weaving. */
    private fun route(points: Int = 5_000): List<WarnedLine> {
        val way =
            (0 until points).map {
                val done = it.toDouble() / points
                LonLatPoint(5.0 + 10.0 * done, 59.0 + 4.0 * done + 0.05 * sin(done * 400))
            }
        return listOf(WarnedLine(way))
    }

    private fun <T> timed(
        what: String,
        work: () -> T,
    ): T {
        var result: T? = null
        val times =
            (1..5).map {
                val start = System.nanoTime()
                result = work()
                (System.nanoTime() - start) / 1e6
            }
        println("MEASURED %s: first %.1f ms, best of five %.1f ms".format(java.util.Locale.ROOT, what, times[0], times.min()))
        return result!!
    }

    @Test
    fun `the heavy work at full size`() {
        val regions = timed("46 regions read from text (9 430 points)") { WarningRead.regions(JSONObject(regionsText))!! }
        val outlines = timed("40 weather areas read from text (80 040 points)") { WarningRead.outlines(JSONObject(weatherText))!! }
        assertEquals(46, regions.size)
        assertEquals(40, outlines.size)

        val days = days().map { it.copy(levels = regions.associate { region -> region.number to 3 }) }
        val warnings = (0 until 40).map { met("$it") }
        val shown =
            shownAll(
                avalanche = shownAvalanche().copy(days = days, regions = regions),
                weather = shownAreas(warnings, outlines),
            )

        // What the live map is given: made off the main thread, when the list, the shapes, the day or the switches change.
        val drawn = timed("46 regions picked for the map") { drawnAreas(shown, setOf(Source.AVALANCHE), 0) }
        val data = timed("46 regions written as map data") { areaGeoJson(Source.AVALANCHE, drawn.getValue(Source.AVALANCHE)) }
        println("MEASURED the map data of 46 regions: ${data.length} characters")
        assertEquals(46, JSONObject(data).getJSONArray("features").length())
        assertTrue(timed("a press against 46 regions") { warningsAt(drawn, 9.5, 61.0) }.isNotEmpty())

        val at = timed("one place against all of it") { warnedAt(shown, 9.5, 61.0) }
        assertTrue(at.weather!!.isNotEmpty())
        // A line of its own each time: an area remembers what it found of a line.
        val along =
            timed("a route of 5 000 points against all of it") {
                runBlocking { warnedAlong(shown, route(), on = Dispatchers.Unconfined) }
            }
        assertTrue(along.avalanche.found.isNotEmpty() && along.weather.found.isNotEmpty())
        val line = route()
        runBlocking { warnedAlong(shown, line, on = Dispatchers.Unconfined) }
        timed("the same route again") { runBlocking { warnedAlong(shown, line, on = Dispatchers.Unconfined) } }
        timed("a route of 5 000 points made ready") { route() }
    }
}
