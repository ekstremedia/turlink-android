package no.turlink.app.map

import kotlinx.coroutines.test.runTest
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.recording.MapLayer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    @Test
    fun `outdoor never accepts a foreign resource including satellite tiles`() {
        listOf(
            satellite,
            outdoor.replace("/map/glyphs", "https://other.test/map/glyphs"),
            outdoor.replace("/map/sprites", "//other.test/map/sprites"),
            outdoor.replace("pmtiles:///tiles", "pmtiles://https://other.test/tiles"),
            outdoor.replace("pmtiles:///tiles", "pmtiles://$root.other.test/tiles"),
            outdoor.replace("pmtiles:///tiles", "pmtiles:///uploads"),
            outdoor.replace("/map/sprites", "file:///map/sprites"),
            """{"sources":{"a":{"type":"raster","tiles":["/tiles/a","https://other.test/tiles"]}}}""",
        ).forEach { style ->
            assertThrows(IllegalArgumentException::class.java) { StyleAddress.absolute(style, root) }
        }
    }

    @Test
    fun `a style cannot delegate its choice of host to another document`() {
        listOf(
            """{"imports":[{"url":"/style.json"}]}""",
            """{"font-faces":{"X":[{"url":"https://other.test/font"}]}}""",
            """{"sprite":[{"id":"sprite","url":"https://other.test/asset"}]}""",
            """{"sources":{"a":{"type":"vector","url":"/tiles.json"}}}""",
            """{"sources":{"a":{"type":"image","url":"https://other.test/image"}}}""",
            """{"sources":{"a":{"type":"geojson","data":"https://other.test/data"}}}""",
            """{"sources":{"a":{"type":"raster","tiles":[false]}}}""",
            """{"sources":{"a":{"type":"raster","tiles":[]}}}""",
            """{"sources":{"a":{"type":"raster","tiles":["/tiles/a"],"url":"pmtiles:///tiles/x.pmtiles"}}}""",
            """{"sources":{"a":{"type":"geojson","data":{},"urls":["https://other.test/map"]}}}""",
        ).forEach { style ->
            assertThrows(IllegalArgumentException::class.java) { StyleAddress.absolute(style, root) }
        }
    }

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
        val style = JSONObject(StyleAddress.absolute(satellite, root, MapLayer.SATELLITE))
        val sources = style.getJSONObject("sources")
        assertEquals("pmtiles://http://10.0.2.2:8140/tiles/basemap-2026-12.pmtiles", sources.getJSONObject("basemap").getString("url"))
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            sources.getJSONObject("imagery").getJSONArray("tiles").getString(0),
        )
    }

    @Test
    fun `satellite admits only the approved raster template`() {
        listOf(
            satellite.replace("https:", "http:"),
            satellite.replace("World_Imagery", "Something_Else"),
            satellite.replace("{x}", "{x}?extra"),
            satellite.replace("raster", "vector"),
            satellite.replace("/map/sprites", "https://other.test/sprites"),
        ).forEach { style ->
            assertThrows(IllegalArgumentException::class.java) { StyleAddress.absolute(style, root, MapLayer.SATELLITE) }
        }
    }

    @Test
    fun `the loader discards a refused style and can retry with the right layer`() =
        runTest {
            LoopbackHttpServer().use { server ->
                val api = server.url + "/api"
                server.answer = ScriptedAnswer(200, satellite)
                assertNull(StyleLoader.load(api, MapLayer.OUTDOOR))
                assertNotNull(StyleLoader.load(api, MapLayer.SATELLITE))
                server.answer = ScriptedAnswer(200, outdoor)
                assertNotNull(StyleLoader.load(api, MapLayer.OUTDOOR))
                assertEquals(listOf("/map/outdoor.json", "/map/satellite.json", "/map/outdoor.json"), server.requests.map { it.path })
            }
        }

    @Test
    fun `a style whose map file is gone is read again, once for each file`() =
        runTest {
            LoopbackHttpServer().use { server ->
                val api = server.url + "/api"
                server.answer = ScriptedAnswer(200, outdoor)
                val old = StyleLoader.load(api, MapLayer.OUTDOOR)
                assertEquals("kept in memory", old, StyleLoader.load(api, MapLayer.OUTDOOR))
                assertEquals(1, server.requests.size)

                val edition = StyleLoader.edition.value
                server.answer = ScriptedAnswer(200, outdoor.replace("basemap-2026-12", "basemap-2027-01"))
                StyleLoader.gone(server.url + "/tiles/basemap-2026-12.pmtiles")
                assertEquals(edition + 1, StyleLoader.edition.value)
                val fresh = JSONObject(StyleLoader.load(api, MapLayer.OUTDOOR).orEmpty()).getJSONObject("sources").getJSONObject("basemap")
                assertEquals("pmtiles://${server.url}/tiles/basemap-2027-01.pmtiles", fresh.getString("url"))

                // The pieces that were still on their way say the same, and it was heard already.
                StyleLoader.gone(server.url + "/tiles/basemap-2026-12.pmtiles")
                assertEquals(edition + 1, StyleLoader.edition.value)
            }
        }

    @Test
    fun `a relative tile template is made absolute and a site address is never touched twice`() {
        val style =
            """{"version":8,"sources":{"a":{"type":"raster","tiles":["/tiles/{z}/{x}/{y}.png","$root/{z}/{x}/{y}.png"]},
              "b":{"type":"vector","url":"pmtiles://$root/tiles/x.pmtiles"}},
              "layers":[]}"""
        val sources = rewritten(style).getJSONObject("sources")
        val tiles = sources.getJSONObject("a").getJSONArray("tiles")
        assertEquals("http://10.0.2.2:8140/tiles/{z}/{x}/{y}.png", tiles.getString(0))
        assertEquals("$root/{z}/{x}/{y}.png", tiles.getString(1))
        assertEquals("pmtiles://$root/tiles/x.pmtiles", sources.getJSONObject("b").getString("url"))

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
    fun `only the style validator names the satellite host`() {
        val references =
            java.io
                .File("src/main/kotlin")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { file -> file.readLines().filter { "arcgisonline" in it }.map { file.name to it.trim() } }
                .toList()
        val template =
            JSONObject(satellite)
                .getJSONObject("sources")
                .getJSONObject("imagery")
                .getJSONArray("tiles")
                .getString(0)
        assertEquals(listOf("StyleAddress.kt" to "private const val IMAGERY = \"$template\""), references)
    }
}
