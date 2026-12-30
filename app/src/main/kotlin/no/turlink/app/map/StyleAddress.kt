package no.turlink.app.map

import no.turlink.app.recording.MapLayer
import org.json.JSONArray
import org.json.JSONObject

/**
 * Checks every resource in TurLink's map styles before MapLibre sees it (R8, D24).
 * A style may point at the configured site. Satellite alone can also name Esri's imagery tiles.
 */
object StyleAddress {
    private const val PMTILES = "pmtiles://"
    private val archive = Regex("""/tiles/[A-Za-z0-9_-][A-Za-z0-9_.-]*\.pmtiles""")

    // Compare the template supplied by the site. Never add an imagery source to a style ourselves.
    private const val IMAGERY = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"

    /** Whether [url] is that of a photograph for the satellite map. */
    fun isImagery(url: String): Boolean = url.startsWith(IMAGERY.substringBefore('{'))

    /** Resolve relative addresses under [siteRoot]. Reject the entire style on an unsupported resource so [StyleLoader] can fall back. */
    fun absolute(
        styleJson: String,
        siteRoot: String,
        layer: MapLayer = MapLayer.OUTDOOR,
    ): String {
        val root = siteRoot.trimEnd('/')
        val style = JSONObject(styleJson)
        require(!style.has("imports") && !style.has("font-faces"))
        for (key in listOf("sprite", "glyphs")) {
            if (style.has(key)) style.put(key, root + sitePath(style.opt(key), root))
        }
        if (style.has("sources")) {
            val sources = requireNotNull(style.optJSONObject("sources"))
            sources.keys().forEach { name ->
                rewriteSource(requireNotNull(sources.optJSONObject(name)), root, layer)
            }
        }
        return style.toString()
    }

    private fun rewriteSource(
        source: JSONObject,
        root: String,
        layer: MapLayer,
    ) {
        val type = source.opt("type")
        require(!source.has("urls"))
        if (type == "geojson") {
            require(source.opt("data") is JSONObject && !source.has("url") && !source.has("tiles"))
            return
        }
        require(type == "vector" || type == "raster" || type == "raster-dem")
        require(!source.has("data") && source.has("url") != source.has("tiles"))
        if (source.has("url")) {
            // A TileJSON document could introduce further hosts after this check. TurLink uses local PMTiles archives.
            val url = source.opt("url")
            require(url is String && url.startsWith(PMTILES))
            val path = sitePath(url.removePrefix(PMTILES), root)
            require(archive.matches(path))
            source.put("url", "$PMTILES$root$path")
        } else {
            val tiles = requireNotNull(source.optJSONArray("tiles"))
            rewriteTiles(tiles, root, layer == MapLayer.SATELLITE && type == "raster")
        }
    }

    private fun rewriteTiles(
        tiles: JSONArray,
        root: String,
        allowImagery: Boolean,
    ) {
        require(tiles.length() > 0)
        for (i in 0 until tiles.length()) {
            val value = tiles.opt(i)
            if (allowImagery && value == IMAGERY) continue
            tiles.put(i, root + sitePath(value, root))
        }
    }

    /** Leave MapLibre's braces intact. A slash must separate the complete site address from the path. */
    private fun sitePath(
        value: Any?,
        root: String,
    ): String {
        require(value is String)
        val path = value.removePrefix(root)
        require(path.startsWith("/") && !path.startsWith("//") && '\\' !in path && path.none { it.isISOControl() })
        return path
    }
}
