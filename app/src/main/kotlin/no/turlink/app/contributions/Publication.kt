package no.turlink.app.contributions

import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.trips.Route
import no.turlink.app.trips.RoutePoint
import org.json.JSONArray
import org.json.JSONObject

/** A publication is a new copy. A different cut needs a fresh selection and consent. */
internal data class Draft(
    val cut: IntRange,
    val title: String,
    val description: String,
    val activity: String = "walking",
    val grade: String = "easy",
    val finish: String = "one_way",
    val months: Set<Int> = emptySet(),
    val suitable: Set<String> = emptySet(),
    val access: String = "",
    val places: Set<String> = emptySet(),
    val photos: Set<String> = emptySet(),
    val author: Boolean = false,
    val licence: String = "CC-BY-4.0",
    val walked: Boolean = false,
    val accepted: Boolean = false,
    val join: Boolean = false,
) {
    fun resized(range: IntRange) =
        copy(cut = range, places = emptySet(), photos = emptySet(), walked = false, accepted = false, join = false)
}

/** A selected position overlaps a protected area on this device. */
internal class HiddenLocation : Exception()

/** Distances use the recorded line, ignoring any joins. This mirrors the server's place_filter. */
internal class Publication(
    val walk: SavedWalk,
    private val hide: Int,
) {
    private val points = walk.points
    val metres = DoubleArray(points.size)
    private val breaks = IntArray(points.size)
    private val longLegs = IntArray(points.size)

    init {
        for (i in 1..points.lastIndex) {
            val gap = points[i].start
            val distance = Geodesy.between(points[i - 1].at, points[i].at)
            metres[i] = metres[i - 1] + if (gap) 0.0 else distance
            longLegs[i] = longLegs[i - 1] + if (distance > 500.0) 1 else 0
            breaks[i] = breaks[i - 1] + if (gap) 1 else 0
        }
    }

    fun initial(): Draft {
        val margin = minOf(metres.last() / 5, hide.toDouble())
        val first = metres.indexOfFirst { it >= margin }
        val last = metres.indexOfLast { metres.last() - it >= margin }
        val cut = if (first < last && metres[first] < metres[last]) first..last else points.indices
        return Draft(cut, walk.name, walk.description)
    }

    fun hasLongLeg(cut: IntRange) = longLegs[cut.last] > longLegs[cut.first]

    fun gaps(cut: IntRange) = breaks[cut.last] - breaks[cut.first]

    fun section(cut: IntRange) = points.subList(cut.first, cut.last + 1)

    fun includes(
        place: WalkPlace,
        cut: IntRange,
    ): Boolean {
        if (place.onlyForMe || (!place.showNearEnds && place.edge < hide)) return false
        val start = metres[cut.first]
        val end = metres[cut.last]
        val tiedStart = cut.first > 0 && start - metres[cut.first - 1] <= 0.01
        val tiedEnd = cut.last < points.lastIndex && metres[cut.last + 1] - end <= 0.01
        return place.along in (start - 0.01)..(end + 0.01) &&
            (!tiedStart || place.along > start + 0.01) &&
            (!tiedEnd || place.along < end - 0.01)
    }

    /** A place photo travels only with its exact marker, even if the marker is away from the path. */
    fun eligible(draft: Draft): List<WalkPhoto> {
        val route by lazy { line(draft.cut) }
        return walk.photos.filter { photo ->
            val at = photo.at ?: return@filter false
            if (photo.placeId == null) {
                (route?.locate(at.lat, at.lon, null)?.offsetM ?: Double.POSITIVE_INFINITY) <= 2.0
            } else {
                photo.placeId in draft.places && walk.places.any { it.id == photo.placeId && it.at == at && includes(it, draft.cut) }
            }
        }
    }

    private fun line(cut: IntRange) = Route.of(section(cut).map { RoutePoint(it.at.lat, it.at.lon, false) })

    fun loopAllowed(cut: IntRange) = Geodesy.between(points[cut.first].at, points[cut.last].at) <= 50

    /** Moving a photo elsewhere does not bump the walk revision. Require another preview if any selected pin changed. */
    fun checkAlbum(
        ids: Set<String>,
        latest: List<WalkPhoto>,
    ) {
        val current = latest.associateBy { it.id }
        if (walk.photos.any { it.id in ids && current[it.id] != it }) throw ContributionFailure(412)
    }

    /** Recompute with fresh zones on every send, including a retry after a lost response. */
    fun body(
        draft: Draft,
        terms: String,
        locale: String,
        zones: List<Zone>,
    ): JSONObject {
        val cut = draft.cut
        require(draft.walked && draft.accepted && (gaps(cut) == 0 || draft.join))
        require(cut.last - cut.first in 1..99999 && draft.title.isNotBlank() && (draft.finish != "loop" || loopAllowed(cut)))
        val places = walk.places.filter { it.id in draft.places && includes(it, cut) }
        val photos = eligible(draft).filter { it.id in draft.photos }
        require(places.size == draft.places.size && photos.size == draft.photos.size)
        val selected = section(cut)

        fun hidden(point: LatLon) = Zones.insideAny(zones, point, Geodesy)
        if (!Zones.usable(zones) ||
            places.any { hidden(it.at) } ||
            photos.any { hidden(requireNotNull(it.at)) || it.gps?.let(::hidden) == true } ||
            selected.any { hidden(it.at) }
        ) {
            throw HiddenLocation()
        }
        val coordinates = JSONArray()
        selected.forEach { coordinates.put(JSONArray().put(it.at.lon).put(it.at.lat).put(it.height ?: JSONObject.NULL)) }
        val publicPlaces = JSONArray()
        places.forEach {
            publicPlaces.put(
                JSONObject()
                    .put("kind", it.kind)
                    .put("lat", it.at.lat)
                    .put("lon", it.at.lon)
                    .put("name", it.name.ifEmpty { null })
                    .put("note", it.note.ifEmpty { null }),
            )
        }
        val route =
            JSONObject()
                .put("title", draft.title.trim())
                .put("description", draft.description)
                .put("segments", JSONArray().put(coordinates))
                .put("source", "walk")
                .put("places", publicPlaces)
        return JSONObject()
            .put("route", route)
            .put("trip_id", walk.id)
            .put("trip_revision", walk.revision)
            .put("from_index", cut.first)
            .put("to_index", cut.last)
            .put("join_gaps", draft.join)
            .put("activity", draft.activity)
            .put("grade", draft.grade)
            .put("finish", draft.finish)
            .put("months", JSONArray(draft.months.sorted()))
            .put("suitable", JSONArray(draft.suitable.sorted()))
            .put("access", draft.access)
            .put("changes", "")
            .put("show_author", draft.author)
            .put("licence", draft.licence)
            .put("terms", terms)
            .put("locale", locale)
            .put("accepted", true)
            .put("walked", true)
            .put("photo_ids", JSONArray(draft.photos.sorted()))
    }
}

/** A bridge can pass through a zone even if neither endpoint is inside. Consent never overrides hidden fixes. */
internal class CrossesZone : Exception()

internal fun Publication.crosses(
    cut: IntRange,
    zones: List<Zone>,
): Boolean {
    if (zones.isEmpty()) return false
    val path = Route.of(section(cut).map { RoutePoint(it.at.lat, it.at.lon, false) }) ?: return true
    return zones.any {
        val circle = Zones.checkedCircle(it) ?: return@any true
        path.locate(circle.centre.lat, circle.centre.lon, null).offsetM <= circle.radius
    }
}
