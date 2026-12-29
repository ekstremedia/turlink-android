package no.turlink.app.map

import android.hardware.GeomagneticField
import android.view.Surface
import no.turlink.app.recording.LatLon
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The way the person holding the phone faces, for the map that turns with them (D49). Shown only: never kept and never sent. */
object Heading {
    private const val FULL_TURN = 360.0

    /** Under this the direction is a guess: the phone lies on its back over the head, or the matrix is empty. */
    private const val LEAST = 0.1

    /**
     * Degrees clockwise from magnetic north, from the platform's rotation matrix ([r], nine numbers, phone to world) and the screen's
     * rotation ([Surface.ROTATION_0] and so on); null when the matrix points nowhere.
     *
     * The direction is the sum of two: the one the top of the screen points, which is right for a phone held flat and useless for one held
     * upright, and the one the back of the phone looks, which is the other way about. The sum is right for every way between, with no
     * jump where one takes over from the other.
     */
    fun of(
        r: FloatArray,
        screenRotation: Int,
    ): Double? {
        if (r.size < MATRIX) return null
        // Which of the phone's own axes points to the top of the screen.
        val (axis, sign) =
            when (screenRotation) {
                Surface.ROTATION_90 -> 0 to 1f
                Surface.ROTATION_180 -> 1 to -1f
                Surface.ROTATION_270 -> 0 to -1f
                else -> 1 to 1f
            }
        val east = (sign * r[axis] - r[2]).toDouble()
        val north = (sign * r[ROW + axis] - r[ROW + 2]).toDouble()
        if (!east.isFinite() || !north.isFinite() || hypot(east, north) < LEAST) return null
        return round(Math.toDegrees(atan2(east, north)))
    }

    /** How far magnetic north is from the map's north at a place (east is positive), from the platform's own model: no request is made. */
    fun declination(
        at: LatLon,
        nowMs: Long,
    ): Double = GeomagneticField(at.lat.toFloat(), at.lon.toFloat(), 0f, nowMs).declination.toDouble()

    /** Any angle as 0 up to but not 360. */
    fun round(degrees: Double): Double = ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN

    private const val MATRIX = 9
    private const val ROW = 3
}

/**
 * Takes the shake out of a compass. A hand is never still and the sensor speaks many times a second: each reading moves the direction a
 * part of the way ([PULL]), and only a change that can be seen ([STEP]) is passed on, so a phone held still leaves the map still.
 */
class HeadingSmoother {
    private var x = 0.0
    private var y = 0.0
    private var said: Double? = null

    /** The direction to show after this reading, or null when it is the one already shown. */
    fun next(degrees: Double): Double? {
        val rad = Math.toRadians(degrees)
        val last = said
        // As a point on a circle and not as a number: the middle of 359° and 1° is north.
        x += (if (last == null) 1.0 else PULL) * (cos(rad) - x)
        y += (if (last == null) 1.0 else PULL) * (sin(rad) - y)
        val now = Heading.round(Math.toDegrees(atan2(y, x)))
        if (last != null && abs(MapTurn.offNorth(now - last)) < STEP) return null
        said = now
        return now
    }

    companion object {
        const val PULL = 0.2
        const val STEP = 1.5
    }
}
