package no.turlink.app.weather

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.turlink.app.map.MapTurn
import no.turlink.app.recording.LatLon
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import kotlin.math.abs

/**
 * The camera where it has come to rest: its [target] (the middle of the whole map view), the [zoom], the ground the whole view
 * shows, and, where a pane covers a part of it, what is left to be [Seen]. [byPerson]: the person took the map here (R46);
 * whoever does not say so is the app.
 */
data class Rest(
    val target: LatLon,
    val zoom: Double,
    val view: Box,
    val seen: Seen? = null,
    val byPerson: Boolean = false,
    val bearing: Double = 0.0,
    val tilt: Double = 0.0,
)

/** The part of the map that no pane covers: the place in its [middle], and the [ground] it shows. */
data class Seen(
    val middle: LatLon,
    val ground: Box,
)

/** Under this many degrees two places of the camera are one: a tenth of a metre. */
private const val SAME_DEGREES = 1e-6

/** Under this much the zoom, and in degrees the turn and the tilt, are as they were: a map made anew reads them back so. */
private const val SAME_ZOOM = 1e-3
private const val SAME_ANGLE = 0.1

private fun LatLon.isAt(other: LatLon) = abs(lat - other.lat) < SAME_DEGREES && abs(lon - other.lon) < SAME_DEGREES

/** Whether nothing of the camera is different. */
private fun Rest.isUnmovedFrom(other: Rest) =
    target.isAt(other.target) &&
        abs(zoom - other.zoom) < SAME_ZOOM &&
        abs(MapTurn.offNorth(bearing - other.bearing)) < SAME_ANGLE &&
        abs(tilt - other.tilt) < SAME_ANGLE

/** The name of the cell a camera's target is in ([cellOf]). */
private fun cellName(at: LatLon) = cellOf(Looked(at.lat, at.lon, 0.0))

/** The cells of a place: the one looked at, and the camera's own where a pane makes them two. */
private fun cellsOf(at: Looked) = setOfNotNull(cellOf(at), at.camera)

/**
 * The place the weather is asked for (R46): the middle of the map as it last stopped after a move. The app's map is one view
 * under its panes, which never moves it, so only the camera's own rests move this place. Where a pane covers the foot of the
 * map (the finder's, or the forecast's sheet) the middle is that of what is left to be seen, as on the web, whose map is made
 * smaller then. A camera that has not moved keeps the place whatever covers the map now, and a zoom or a turn about the
 * middle keeps it while it is still in view.
 */
class LookedAt {
    var place: Looked? = null
        private set

    /** The camera at its last rest. */
    private var last: Rest? = null

    /** Where the map is taking itself, to keep something in view: the rest there is nobody's look. */
    private var carriedTo: LatLon? = null

    /** Where the camera goes about the middle the map already has: the rest there looks nowhere new. */
    private var keptTo: LatLon? = null

    /**
     * The camera rests. [following] the person, the camera's own target is the place: it is where they are. Says whether the
     * person took the map here ([Rest.byPerson], the camera is not where it was, and the middle of the map is another), or null for a
     * rest that is no look.
     */
    fun rest(
        rest: Rest,
        following: Boolean,
    ): Boolean? {
        // A rest anywhere else (a finger stopped the move on the way) is a look like any other.
        if (carriedTo?.isAt(rest.target) == true) {
            passed(rest)
            return null
        }
        carriedTo = null
        val stays = keptTo?.isAt(rest.target) == true
        keptTo = null
        val previous = last
        last = rest
        val unmoved = previous != null && rest.isUnmovedFrom(previous)
        val aboutTheMiddle = stays || previous?.target?.isAt(rest.target) == true
        val camera = cellName(rest.target)
        val kept = place?.takeIf { unmoved || (aboutTheMiddle && holds(rest.seen?.ground ?: rest.view, it)) }
        place =
            if (kept != null) {
                kept.copy(zoom = rest.zoom, camera = camera)
            } else {
                val at = rest.seen?.middle.takeUnless { following } ?: rest.target
                Looked(at.lat, at.lon, rest.zoom, camera)
            }
        return rest.byPerson && !unmoved && !stays
    }

    /** The map takes itself to [to]. */
    fun carries(to: LatLon) {
        carriedTo = to
    }

    /** The map takes itself to [to] about the middle it already has: a view link that names it, with another zoom or bearing. */
    fun keeps(to: LatLon) {
        keptTo = to
    }

    /** A rest that is nobody's look at a place: where the camera went is remembered, and the place is where it was. */
    fun passed(rest: Rest) {
        carriedTo = null
        keptTo = null
        last = rest
    }

    /** The place is forgotten and the camera is not: a rest where it was is still known for one. */
    fun forgetPlace() {
        place = null
        carriedTo = null
        keptTo = null
    }

    fun clear() {
        forgetPlace()
        last = null
    }

    private fun holds(
        box: Box,
        at: Looked,
    ) = at.lon >= box.west && at.lon <= box.east && at.lat >= box.south && at.lat <= box.north
}

/** The weather of the map screen: where it looks, whether the map is in use, and the client that asks. */
class MapWeather(
    private val client: WeatherClient,
) {
    val shown: StateFlow<Shown?> = client.shown

    /** The rain at the start of the previewed outing ([WeatherClient.start]). */
    val ahead: StateFlow<Ahead?> = client.ahead
    private val looked = LookedAt()
    private var used = false
    private val mutablePlace = MutableStateFlow<Looked?>(null)

    /** The place looked at (R46), which is the warnings' too (R52). It asks nothing of the server by itself. */
    val place: StateFlow<Looked?> = mutablePlace.asStateFlow()

    /** The camera has come to rest after a move. */
    fun rested(
        rest: Rest,
        following: Boolean,
    ) {
        val before = looked.place
        val persons = looked.rest(rest, following)
        val place = looked.place
        mutablePlace.value = place
        // Told before the look: the app's own stop is neither a move nor one to ask about while cells are held or quiet.
        if (persons == false && place != null) client.appWent(cellsOf(place), stoodOn = before?.let(::cellsOf).orEmpty())
        // The map comes to rest once a second while it follows a walk. The client hears of it only where its answer could be
        // another: each look reads the zones from the database and withholds coordinates from Yr until it has. Where the last
        // one could not read them, this stop looks again, as every stop does on the web.
        if (used && (client.unread || place?.let(::judged) != before?.let(::judged))) client.look(place)
    }

    /** A rest under the trimmer: nobody's look at a place. */
    fun passed(rest: Rest) = looked.passed(rest)

    /** A move was broken off at [at] before it arrived: the person did not take the map there. */
    fun brokeOff(at: LatLon) = client.appWent(setOf(cellName(at)), stoodOn = looked.place?.let(::cellsOf).orEmpty())

    /** The map takes itself to [to], to keep something in view: see [LookedAt.carries]. */
    fun carries(to: LatLon) = looked.carries(to)

    /** The map takes itself to [to] about the middle it has: see [LookedAt.keeps]. */
    fun keeps(to: LatLon) = looked.keeps(to)

    /** A map made anew ([WeatherMemory.newLoad]). */
    fun newLoad() = client.newLoad()

    /** What of a place decides what is asked: its cell, whether it is near enough to be one, and whether it is in Norway. */
    private fun judged(at: Looked) = Triple(cellOf(at), at.zoom >= WEATHER_MIN_ZOOM, Norway.contains(at.lon, at.lat))

    /**
     * The map is in use and there is room for the weather, or not: while it is not, nothing is asked and a request on its way is
     * taken back.
     */
    fun use(on: Boolean) {
        used = on
        client.look(looked.place.takeIf { on })
    }

    /**
     * A preview of a reviewed outing that begins [at] is before the person, or null. It is not the map's look, and needs no
     * room for the chip.
     */
    fun start(at: LonLatPoint?) = client.start(at)

    /** Yr's daily forecast or home page, using only a freshly cleared forecast cell (R46). */
    suspend fun yrForecastAddress(language: String): String = yrAddress(language, client.cellForYr())

    /** The precipitation map on Yr, using the same clearance as the forecast link (R54). */
    suspend fun yrRadarAddress(language: String): String = radarAddress(language, client.cellForYr())

    /** The hidden zones have been read again: the map's place, if it is in use, and a start on show are judged again. */
    fun zonesChanged() = client.zonesChanged()

    /** The map's place is forgotten: what it looked at is another owner's, or the camera is cleared. */
    fun moveForgotten() {
        looked.clear()
        mutablePlace.value = null
        client.moveForgotten()
    }

    /** "Remove everything from this device". A map that stays in front has the camera it had. */
    fun forget() {
        looked.forgetPlace()
        mutablePlace.value = null
        client.forget()
    }
}
