package no.turlink.app.ui.map

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import no.turlink.app.map.MapTurn
import no.turlink.app.recording.LatLon
import no.turlink.app.ui.theme.Motion
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/** Where a glide of the camera is headed. What is null stays as it is. */
internal data class CameraAim(
    val centre: LatLon? = null,
    val zoom: Double? = null,
    val bearing: Double? = null,
    val tilt: Double? = null,
)

/**
 * The camera centre that leaves [anchor] at its screen position as the map zooms. The projection already accounts for turn and
 * tilt. Scale the distance from the anchor to the centre in Web Mercator, where one zoom level doubles both sides.
 */
internal fun CameraInfo.zoomCentre(
    anchor: LatLon,
    toZoom: Double,
): LatLon {
    val scale = 2.0.pow(zoom - toZoom)

    fun y(lat: Double) = asinh(tan(Math.toRadians(lat)))
    val base = y(anchor.lat)
    val lat = Math.toDegrees(atan(sinh(base + (y(centre.lat) - base) * scale)))
    val lon = anchor.lon + MapTurn.offNorth(centre.lon - anchor.lon) * scale
    return LatLon(lat, MapTurn.offNorth(lon))
}

/**
 * Every move of the camera that the app starts, one frame at a time (R43). MapLibre's own camera animations set off at
 * full speed whatever they are asked (their curve only lands softly) and pay no heed to "Remove animations". A Compose animation takes
 * the curve and the length from [Motion], and the phone's setting from the coroutine it runs in.
 *
 * [now] is where the camera is, [move] puts it somewhere, and [rest] is called where it stays when the glide is over. The compass's
 * needle follows because every step is a camera that [move] tells of.
 *
 * Every move says whose it is as it starts ([MoveBy], told to [cause]), MapLibre's own too ([handOver], [fingers]): none can be
 * added that forgets to (R46).
 */
internal class CameraGlide(
    private val now: () -> CameraInfo,
    private val move: (CameraInfo) -> Unit,
    private val rest: () -> Unit,
    private val cause: CameraCause = CameraCause(),
) {
    private var job: Job? = null
    private var headed = CameraAim()

    /** The zoom that the last move handed to MapLibre was on its way to; null after any other move. */
    private var handed: Double? = null

    /** While it runs the camera has not come to rest, though each of its steps ends. */
    val running: Boolean get() = job?.isActive == true

    /** Where the glide that runs is headed, or null when none does: a second press of zoom counts from here. */
    val aim: CameraAim? get() = headed.takeIf { running }

    /**
     * The zoom the camera is on its way to, by a glide or by what took over from one ([handOver]); null when no zoom is on its way.
     * A press of a zoom button counts from here.
     */
    val zoomAim: Double? get() = if (running) headed.zoom else handed

    /**
     * The zoom that a move to the person takes the map to. When it may come [closer] and the map is, or is headed, far out: street
     * level. Else what a zoom in hand is headed for, so that no position stops it part-way, and null, as it is, without one.
     */
    fun followZoom(closer: Boolean): Double? {
        val headedFor = zoomAim
        val far = (headedFor ?: now().zoom) < MapDefaults.FOLLOW_ZOOM - 1
        return if (closer && far) MapDefaults.FOLLOW_ZOOM else headedFor
    }

    /** Takes the camera to [to], from where it is now, also in the middle of another glide (R43: it goes on from where it is). */
    fun go(
        scope: CoroutineScope,
        by: MoveBy,
        to: CameraAim,
        spec: FiniteAnimationSpec<Float> = Motion.screen(),
    ) {
        cancel()
        headed = to
        cause.begin(by, to.centre, now().centre)
        val from = now().zoom
        job =
            scope.launch {
                var done = 0f
                var shifted = 0.0
                animate(0f, 1f, animationSpec = spec) { value, _ ->
                    // The share of what is left, so that a new place in the middle of it makes no jump.
                    val share = if (done < 1f) (value - done) / (1f - done) else 1f
                    done = value
                    val shift = shiftAt(value.toDouble(), (headed.zoom ?: from) - from)
                    val across = if (shifted < 1.0) (shift - shifted) / (1.0 - shifted) else 1.0
                    shifted = shift
                    move(now().nearer(headed, share.toDouble(), across))
                }
                rest()
            }
    }

    /**
     * Turns north up and flat, where the map is or on the way to [to] at [toZoom]. A turn that runs already goes on as it was, from now
     * on to the newest place: neither a second press nor a new position of the person starts it over.
     */
    fun north(
        scope: CoroutineScope,
        by: MoveBy,
        to: LatLon? = null,
        toZoom: Double? = null,
    ) {
        val before = aim
        val next = CameraAim(to ?: before?.centre, toZoom ?: zoomAim, 0.0, 0.0)
        if (before?.bearing == 0.0 && before.tilt == 0.0) {
            headed = next
            cause.begin(by, next.centre, now().centre)
        } else {
            go(scope, by, next)
        }
    }

    /**
     * MapLibre itself takes the camera to [to], and to [toZoom] when that is given, from where the glide had it. That zoom is kept until
     * another move: the compass takes the camera over many times a second, and each time the zoom is only part of the way there.
     */
    fun handOver(
        by: MoveBy,
        to: LatLon,
        toZoom: Double? = null,
    ) {
        cancel()
        handed = toZoom
        cause.begin(by, to, now().centre)
    }

    /** The fingers take the camera. */
    fun fingers() {
        cancel()
        cause.fingers(now().centre)
    }

    /** The glide goes no further, with nothing else to take its place: the camera is where it was broken off. */
    fun cancel() {
        job?.cancel()
        handed = null
    }

    /** A finger on the map: it stops where it is, and rests there. */
    fun stop() {
        val gliding = running
        cancel()
        if (gliding) rest()
    }
}

/**
 * How far of its way the centre has to be when the zoom is [time] of its own way, [levels] zoom levels in all. The screen's scale doubles
 * with each level, so a centre that went as evenly as the zoom would seem to run off and come back; like this, a place on the screen
 * goes straight to where it ends up.
 */
private fun shiftAt(
    time: Double,
    levels: Double,
): Double = if (abs(levels) < 1e-6) time else (1 - 2.0.pow(-levels * time)) / (1 - 2.0.pow(-levels))

/** This view, [share] of the way to [aim] (the turn the short way round), its centre [across] of the way. */
private fun CameraInfo.nearer(
    aim: CameraAim,
    share: Double,
    across: Double,
): CameraInfo {
    fun way(
        from: Double,
        end: Double,
        part: Double = share,
    ) = if (part >= 1.0) end else from + (end - from) * part
    val to = aim.centre
    val heading = MapTurn.offNorth(bearing)
    return copy(
        centre = if (to == null) centre else LatLon(way(centre.lat, to.lat, across), way(centre.lon, to.lon, across)),
        zoom = aim.zoom?.let { way(zoom, it) } ?: zoom,
        bearing = aim.bearing?.let { way(heading, heading + MapTurn.offNorth(it - heading)) } ?: bearing,
        tilt = aim.tilt?.let { way(tilt, it) } ?: tilt,
    )
}
