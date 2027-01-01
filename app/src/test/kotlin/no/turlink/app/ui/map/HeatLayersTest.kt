package no.turlink.app.ui.map

import no.turlink.app.trips.HeatPart
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TripsJson
import no.turlink.app.trips.heatJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Rendering keeps geometry, gaps and strength from the grouped reply. Pointer hits remain local. */
class HeatLayersTest {
    private val trail = TripsJson.heat(JSONObject(heatJson()))!!.single()

    @Test
    fun `two glows and a light edge sit under the solid line and dots`() {
        assertEquals(listOf(0.15f, 0.20f, 0.85f, 1f, 1f), HEAT_STRENGTHS.values.toList())
    }

    @Test
    fun `the legend follows the same seven counts and widths as the map`() {
        assertEquals(listOf(1, 2, 3, 4, 6, 8, 12), HEAT_STOPS.map { it.visits })
        assertEquals(listOf(1.9f, 2.4f, 2.9f, 3.4f, 4f, 4.6f, 5.4f), HEAT_STOPS.map { it.width })
        assertEquals(listOf(0f, 3f, 5f, 7f, 9f, 11f, 13f), HEAT_STOPS.map { it.glow })
    }

    @Test
    fun eachPartHasItsOwnShapeStrengthAndLocalIndex() {
        val dot = HeatPart(1, listOf(LonLatPoint(10.2, 60.2)))
        val split = trail.copy(parts = trail.parts + dot + trail.parts.single().copy(n = 12))
        val drawn = heatLines(listOf(split), 42)
        val features = JSONObject(drawn).getJSONArray("features")
        assertEquals(3, features.length())
        assertEquals(
            listOf("LineString", "Point", "LineString"),
            (0..2).map {
                features.getJSONObject(it).getJSONObject("geometry").getString("type")
            },
        )
        assertEquals(listOf(2, 1, 12), (0..2).map { features.getJSONObject(it).getJSONObject("properties").getInt("n") })
        assertEquals(42, features.getJSONObject(0).getJSONObject("properties").getInt("generation"))
        assertEquals(0, features.getJSONObject(0).getJSONObject("properties").getInt("trail"))
        assertEquals(
            10.2,
            features
                .getJSONObject(1)
                .getJSONObject("geometry")
                .getJSONArray("coordinates")
                .getDouble(0),
            0.0,
        )
        assertFalse(drawn.contains("Test"))
        assertFalse(drawn.contains("h1"))
        val highlight = JSONObject(heatHighlight(split.parts.map { it.line })).getJSONArray("features")
        for (i in 0..2) {
            assertEquals(
                features.getJSONObject(i).getJSONObject("geometry").toString(),
                highlight.getJSONObject(i).getJSONObject("geometry").toString(),
            )
        }
    }

    @Test
    fun aSingleWalkOpensEvenWhenTheNativeMapReturnsItFromMultipleTiles() {
        val pages = trailsHere((trail.walks + trail.walks).map { Trail.Walk(it, 0.0) })
        assertEquals("h1", (pages.single() as Trail.Walk).row.uuid)
    }

    @Test
    fun thousandsOfWalksShareTheirPathAndRemainIndividuallySelectable() {
        val many = trail.copy(walks = List(5000) { trail.walks.first().copy(uuid = "walk-$it", startedAtMs = it.toLong()) })
        val heat = HeatWalks(listOf(many))
        val start = System.nanoTime()
        val geo = heatLines(heat.trails, heat.generation)
        val drawn = System.nanoTime()
        val pages = trailsHere(many.walks.map { Trail.Walk(it, 0.0) })
        val picked = System.nanoTime()
        println(
            "5000 grouped walks: ${geo.length} GeoJSON chars, ${(drawn - start) / 1000} us to draw, ${(picked - drawn) / 1000} us to choose",
        )
        assertEquals(1, JSONObject(geo).getJSONArray("features").length())
        assertEquals(5000, pages.size)
        assertEquals("walk-4999", (pages.first() as Trail.Walk).row.uuid)
        assertEquals(
            RouteView.Step.PICK,
            RouteView.Map
                .press(
                    pages,
                    many.parts
                        .first()
                        .line
                        .first(),
                ).step,
        )
    }
}
