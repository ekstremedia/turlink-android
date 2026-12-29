package no.turlink.app.map

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the layers panel's map details do to the server's style (R35, the website's `showDetails` in `live-style.ts`): the layers that
 * are one detail are shown or hidden, and the two that hold a detail among other things are filtered.
 */
class MapDetailsTest {
    private val roadName = """["has","name"]"""
    private val poi = """["in",["get","subclass"],["literal",["alpine_hut","wilderness_hut","camp_site","shelter"]]]"""

    /** The ids and the two shared filters of the server's styles, which both name these layers alike. */
    private val style =
        JSONObject()
            .put("version", 8)
            .put(
                "layers",
                JSONArray(
                    listOf(
                        layer("background"),
                        layer("steps"),
                        layer("track"),
                        layer("trail-casing"),
                        layer("trail"),
                        layer("road-name", roadName),
                        layer("peak"),
                        layer("poi", poi),
                        layer("place-small"),
                    ),
                ),
            ).toString()

    private fun layer(
        id: String,
        filter: String? = null,
    ) = JSONObject().put("id", id).apply { filter?.let { put("filter", JSONArray(it)) } }

    private fun shown(details: MapDetails) =
        DetailRules.changes(style, details).filterIsInstance<DetailChange.Shown>().associate { it.layer to it.shown }

    private fun filters(details: MapDetails) =
        DetailRules.changes(style, details).filterIsInstance<DetailChange.Filtered>().associate { it.layer to it.filter }

    private fun assertJson(
        expected: String,
        actual: String?,
    ) = assertEquals(JSONArray(expected).toString(), JSONArray(actual).toString())

    @Test
    fun `at first the paths are off and huts and peaks on, as on the web`() {
        assertEquals(
            mapOf("steps" to false, "trail-casing" to false, "trail" to false, "peak" to true),
            shown(MapDetails()),
        )
        // A path's name would stand on bare ground without its line.
        assertJson("""["all",$roadName,["!=",["get","class"],"path"]]""", filters(MapDetails())["road-name"])
        assertJson(poi, filters(MapDetails())["poi"])
    }

    @Test
    fun `paths switched on show their lines and names, and the farm tracks are never touched`() {
        val details = MapDetails(paths = true)
        assertEquals(mapOf("steps" to true, "trail-casing" to true, "trail" to true, "peak" to true), shown(details))
        assertJson(roadName, filters(details)["road-name"])
        assertTrue(DetailRules.changes(style, details).none { it.layer == "track" })
        assertTrue(DetailRules.changes(style, MapDetails()).none { it.layer == "track" })
    }

    @Test
    fun `huts switched off leave camp sites and shelters, and peaks switched off are hidden`() {
        val details = MapDetails(huts = false, peaks = false)
        assertEquals(false, shown(details)["peak"])
        assertJson(
            """["all",$poi,["!",["in",["get","subclass"],["literal",["alpine_hut","wilderness_hut"]]]]]""",
            filters(details)["poi"],
        )
    }

    @Test
    fun `a style without the layers, the offline stand-in, is left alone`() {
        assertEquals(emptyList<DetailChange>(), DetailRules.changes(MapStyles.choose(null).json, MapDetails()))
    }
}
