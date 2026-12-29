package no.turlink.app.map

import no.turlink.app.recording.DeviceSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a person can take off either base map in the layers panel (R35): a flag for each, on while it shows. The paths are off until
 * switched on, because volunteers draw them: a marked trail, a rough sketch and a pavement all have the same red line. The contour
 * lines are off until switched on in the app (the web's are on), because they cost power while the map is moved (D63).
 */
data class MapDetails(
    /** OpenStreetMap's footpaths, trails and steps, and the names along them. The brown farm and forest tracks always stay. */
    val paths: Boolean = false,
    val contours: Boolean = false,
    val huts: Boolean = true,
    val peaks: Boolean = true,
)

/** The map details as this device has them. */
val DeviceSettings.details: MapDetails get() = MapDetails(paths = paths, contours = contours, huts = huts, peaks = peaks)

/** One thing to do to a layer of the style for [MapDetails]. */
sealed interface DetailChange {
    val layer: String

    /** A layer that is one detail and nothing else. */
    data class Shown(
        override val layer: String,
        val shown: Boolean,
    ) : DetailChange

    /** A layer that holds a detail among other things; [filter] is its whole filter now, as the style writes one. */
    data class Filtered(
        override val layer: String,
        val filter: String,
    ) : DetailChange
}

/**
 * The web's `showDetails` (`live-style.ts`): the server's style files are not changed (trip pages and `/gpx` draw them whole), so each
 * client hides the layers itself. Both styles, Outdoor and Satellite, name these layers alike.
 */
object DetailRules {
    private class Shared(
        val layer: String,
        val on: (MapDetails) -> Boolean,
        /** What is let through while the detail is off. */
        val others: String,
    )

    private val SHARED =
        listOf(
            // A path's name would stand on bare ground without its line.
            Shared("road-name", MapDetails::paths, """["!=",["get","class"],"path"]"""),
            Shared("poi", MapDetails::huts, """["!",["in",["get","subclass"],["literal",["alpine_hut","wilderness_hut"]]]]"""),
        )

    private val OWN: Map<String, (MapDetails) -> Boolean> =
        mapOf(
            "steps" to MapDetails::paths,
            "trail-casing" to MapDetails::paths,
            "trail" to MapDetails::paths,
            "peak" to MapDetails::peaks,
        )

    /**
     * What [details] asks of the layers that [styleJson] has; nothing for a style without them (the offline stand-in). A shared layer
     * goes back to its own filter from [styleJson], so this is asked with the style as the server wrote it.
     */
    fun changes(
        styleJson: String,
        details: MapDetails,
    ): List<DetailChange> {
        val layers = JSONObject(styleJson).optJSONArray("layers") ?: return emptyList()
        return (0 until layers.length()).mapNotNull { at ->
            val layer = layers.optJSONObject(at) ?: return@mapNotNull null
            val id = layer.optString("id")
            val own = OWN[id]
            val shared = SHARED.firstOrNull { it.layer == id }
            val filter = layer.optJSONArray("filter")
            when {
                own != null -> DetailChange.Shown(id, own(details))
                shared != null && filter != null -> DetailChange.Filtered(id, filtered(filter, shared, details))
                else -> null
            }
        }
    }

    private fun filtered(
        own: JSONArray,
        shared: Shared,
        details: MapDetails,
    ): String =
        if (shared.on(details)) {
            own.toString()
        } else {
            JSONArray()
                .put("all")
                .put(own)
                .put(JSONArray(shared.others))
                .toString()
        }
}
