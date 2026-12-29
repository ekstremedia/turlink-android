package no.turlink.app.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * Makes the server's map styles readable for a native client (`docs/map-screen.md`, "How the app loads the style").
 *
 * `/map/outdoor.json` and `/map/satellite.json` name their sources, sprite and glyphs **relative to the site**
 * (`pmtiles:///tiles/basemap-….pmtiles`, `/map/sprites/outdoor`, `/map/glyphs/{fontstack}/{range}.pbf`), which a phone cannot resolve.
 * Every such address gets the app's own base address in front, and nothing else in the style changes. An address that is already
 * absolute is left exactly as it is: the satellite style's one foreign host (Esri, decision 8) stays Esri's.
 */
object StyleAddress {
    private const val PMTILES = "pmtiles://"

    /** [styleJson] with every site-relative address made absolute under [siteRoot] (the server's address, with or without a trailing `/`). */
    fun absolute(
        styleJson: String,
        siteRoot: String,
    ): String {
        val root = siteRoot.trimEnd('/')
        val style = JSONObject(styleJson)
        rewriteString(style, "sprite", root)
        rewriteString(style, "glyphs", root)
        style.optJSONObject("sources")?.let { sources ->
            sources.keys().forEach { name ->
                val source = sources.optJSONObject(name) ?: return@forEach
                rewriteString(source, "url", root)
                source.optJSONArray("tiles")?.let { rewriteTiles(it, root) }
            }
        }
        return style.toString()
    }

    private fun rewriteString(
        owner: JSONObject,
        key: String,
        root: String,
    ) {
        val value = owner.opt(key) as? String ?: return
        owner.put(key, address(value, root))
    }

    private fun rewriteTiles(
        tiles: JSONArray,
        root: String,
    ) {
        for (i in 0 until tiles.length()) {
            val value = tiles.opt(i) as? String ?: continue
            tiles.put(i, address(value, root))
        }
    }

    /** One address: `pmtiles:///x` becomes `pmtiles://<root>/x`, `/x` becomes `<root>/x`, anything else stays. */
    private fun address(
        value: String,
        root: String,
    ): String =
        when {
            value.startsWith(PMTILES) -> {
                val rest = value.removePrefix(PMTILES)
                if (rest.startsWith("/") && !rest.startsWith("//")) "$PMTILES$root$rest" else value
            }
            value.startsWith("/") && !value.startsWith("//") -> "$root$value"
            else -> value
        }
}
