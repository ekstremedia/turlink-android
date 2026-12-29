package no.turlink.app.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the app gives MapLibre the server's styles (map-screen, "How the app loads the style"): every address that is relative to
 * the site is made absolute with the app's own base address, and nothing else in the style changes.
 */
class StyleAddressTest {
    private val root = "http://10.0.2.2:8140"

    /** The shape of `public/map/outdoor.json` in the server repository, with synthetic names. */
    private val outdoor =
        """
        {"version":8,"name":"Outdoor","sprite":"/map/sprites/outdoor","glyphs":"/map/glyphs/{fontstack}/{range}.pbf",
         "sources":{
           "basemap":{"type":"vector","url":"pmtiles:///tiles/basemap-2026-12.pmtiles","attribution":"x"},
           "terrain":{"type":"raster-dem","url":"pmtiles:///tiles/terrain-2026-12.pmtiles","encoding":"terrarium"}},
         "layers":[{"id":"bg","type":"background"},{"id":"water","type":"fill","source":"basemap","source-layer":"water"}]}
        """.trimIndent()

    private val satellite =
        """
        {"version":8,"sprite":"/map/sprites/outdoor","glyphs":"/map/glyphs/{fontstack}/{range}.pbf",
         "sources":{
           "basemap":{"type":"vector","url":"pmtiles:///tiles/basemap-2026-12.pmtiles"},
           "imagery":{"type":"raster","tiles":["https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"],"tileSize":256}},
         "layers":[]}
        """.trimIndent()

    private fun rewritten(
        style: String,
        base: String = root,
    ) = JSONObject(StyleAddress.absolute(style, base))

    @Test
    fun `the pmtiles address keeps its scheme and gets the site's address between the scheme and the path`() {
        val sources = rewritten(outdoor).getJSONObject("sources")
        assertEquals("pmtiles://http://10.0.2.2:8140/tiles/basemap-2026-12.pmtiles", sources.getJSONObject("basemap").getString("url"))
        assertEquals("pmtiles://http://10.0.2.2:8140/tiles/terrain-2026-12.pmtiles", sources.getJSONObject("terrain").getString("url"))
    }

    @Test
    fun `sprite and glyphs get the address in front and keep their placeholders`() {
        val style = rewritten(outdoor)
        assertEquals("http://10.0.2.2:8140/map/sprites/outdoor", style.getString("sprite"))
        assertEquals("http://10.0.2.2:8140/map/glyphs/{fontstack}/{range}.pbf", style.getString("glyphs"))
    }

    @Test
    fun `the satellite style is rewritten the same way and its one foreign host is left exactly as it is`() {
        val style = rewritten(satellite)
        val sources = style.getJSONObject("sources")
        assertEquals("pmtiles://http://10.0.2.2:8140/tiles/basemap-2026-12.pmtiles", sources.getJSONObject("basemap").getString("url"))
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            sources.getJSONObject("imagery").getJSONArray("tiles").getString(0),
        )
    }

    @Test
    fun `a relative tile template is made absolute and an absolute address is never touched twice`() {
        val style =
            """{"version":8,"sources":{"a":{"type":"raster","tiles":["/tiles/{z}/{x}/{y}.png","https://example.test/{z}/{x}/{y}.png"]},
              "b":{"type":"vector","url":"pmtiles://https://example.test/x.pmtiles"},"c":{"type":"vector","url":"https://example.test/tiles.json"}},
              "layers":[]}"""
        val sources = rewritten(style).getJSONObject("sources")
        val tiles = sources.getJSONObject("a").getJSONArray("tiles")
        assertEquals("http://10.0.2.2:8140/tiles/{z}/{x}/{y}.png", tiles.getString(0))
        assertEquals("https://example.test/{z}/{x}/{y}.png", tiles.getString(1))
        assertEquals("pmtiles://https://example.test/x.pmtiles", sources.getJSONObject("b").getString("url"))
        assertEquals("https://example.test/tiles.json", sources.getJSONObject("c").getString("url"))

        // Rewriting what was rewritten changes nothing: the layers screen may be asked twice.
        val once = StyleAddress.absolute(outdoor, root)
        assertEquals(once, StyleAddress.absolute(once, root))
    }

    @Test
    fun `a trailing slash on the site's address does not double up`() {
        val style = rewritten(outdoor, "https://turlink.no/")
        assertEquals("https://turlink.no/map/sprites/outdoor", style.getString("sprite"))
        assertEquals(
            "pmtiles://https://turlink.no/tiles/basemap-2026-12.pmtiles",
            style.getJSONObject("sources").getJSONObject("basemap").getString("url"),
        )
    }

    @Test
    fun `nothing but the addresses changes (the layers, the names, the inline data)`() {
        val inline =
            """{"version":8,"name":"x","sources":{"mine":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}},
              "layers":[{"id":"a","type":"background"}]}"""
        val after = rewritten(inline)
        assertEquals("x", after.getString("name"))
        assertEquals(1, after.getJSONArray("layers").length())
        val data = after.getJSONObject("sources").getJSONObject("mine").getJSONObject("data")
        assertEquals("FeatureCollection", data.getString("type"))
        assertEquals(rewritten(outdoor).getJSONArray("layers").toString(), JSONObject(outdoor).getJSONArray("layers").toString())
    }

    @Test
    fun `the one demo style the first version shipped is gone`() {
        // Zero third-party hosts: the style the app draws comes from the server (D8 is replaced by D24).
        assertTrue(!java.io.File("src/main/kotlin/no/turlink/app/map/OfflineDemoStyle.kt").exists())
    }

    @Test
    fun `no source of the app names the satellite host, only the server's style does`() {
        // The satellite layer's photographs come from Esri, but the host is in the server's satellite.json only: the app writes no address
        // of its own to it (AGENTS.md, "Privacy and zero third-party hosts"), so a new place that knows it is a failure.
        val offences =
            java.io
                .File("src/main/kotlin")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .filter { file -> file.readLines().any { it.contains("arcgisonline") } }
                .map { it.name }
                .toList()
        assertTrue(offences.toString(), offences.isEmpty())
    }
}
