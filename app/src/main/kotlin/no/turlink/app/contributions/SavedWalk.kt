package no.turlink.app.contributions

import no.turlink.app.recording.LatLon
import org.json.JSONArray
import org.json.JSONObject

/** A full-resolution sample. Its index, including at a segment boundary, is the index used by the server. */
internal data class WalkPoint(
    val at: LatLon,
    val time: Long,
    val height: Double?,
    val start: Boolean,
)

/** Keep the original edge distance distinct from the distance along the edited walk. */
internal data class WalkPlace(
    val id: String,
    val kind: String,
    val at: LatLon,
    val name: String,
    val note: String,
    val onlyForMe: Boolean,
    val showNearEnds: Boolean,
    val edge: Double,
    val along: Double = 0.0,
)

/** The camera position stays with both images even if the owner moves the pin. */
internal data class WalkPhoto(
    val id: String,
    val at: LatLon?,
    val method: String?,
    val gps: LatLon?,
    val placeId: String?,
    val takenAt: Long?,
)

/** The server's private, already clipped walk. Never build a submission from an export or the review cache. */
internal data class SavedWalk(
    val id: String,
    val revision: String,
    val name: String,
    val description: String,
    val points: List<WalkPoint>,
    val places: List<WalkPlace>,
    val photos: List<WalkPhoto>,
)

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun JSONObject.position() = LatLon(getDouble("lat"), getDouble("lon"))

/** Read the editor response and album together. Missing privacy flags or incomplete coordinates stop the read. */
internal fun savedWalk(
    id: String,
    data: JSONObject,
    album: JSONObject,
): SavedWalk {
    val trip = data.getJSONObject("trip")
    require(trip.getString("uuid") == id && !trip.isNull("ended_at_ms"))
    val track = data.getJSONObject("track")
    val starts = track.getJSONArray("starts")
    val boundaries = List(starts.length()) { starts.getInt(it) }.toSet()
    val lat = track.getJSONArray("lat")
    val lon = track.getJSONArray("lon")
    val times = track.getJSONArray("t")
    val ele = track.getJSONArray("ele")
    val points =
        List(track.getInt("count")) { i ->
            WalkPoint(
                LatLon(lat.getDouble(i), lon.getDouble(i)),
                times.getLong(i),
                if (ele.isNull(i)) null else ele.getDouble(i),
                i == 0 || i in boundaries,
            )
        }
    require(
        points.isNotEmpty() && trip.getJSONObject("totals").getInt("point_count") == points.size && data.getString("revision").isNotBlank(),
    )
    val places =
        data.optJSONArray("places")?.objects().orEmpty().map {
            WalkPlace(
                it.getString("uuid"),
                it.getString("kind"),
                it.position(),
                (it.opt("name") as? String).orEmpty(),
                (it.opt("note") as? String).orEmpty(),
                it.getBoolean("only_for_me"),
                it.getBoolean("show_near_ends"),
                it.getDouble("edge_m"),
                it.getDouble("along_m"),
            )
        }
    return SavedWalk(
        id,
        data.getString("revision"),
        (trip.opt("name") as? String).orEmpty(),
        (data.opt("description") as? String).orEmpty(),
        points,
        places,
        albumPhotos(album),
    )
}

internal fun albumPhotos(album: JSONObject): List<WalkPhoto> =
    album.getJSONArray("photos").objects().map {
        WalkPhoto(
            it.getString("id"),
            if (it.isNull("lat")) null else it.position(),
            it.opt("method") as? String,
            if (it.isNull("gps")) null else it.getJSONObject("gps").position(),
            it.opt("place_id") as? String,
            (it.opt("taken_at_ms") as? Number)?.toLong(),
        )
    }
