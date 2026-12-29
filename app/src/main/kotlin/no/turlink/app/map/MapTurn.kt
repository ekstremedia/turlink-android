package no.turlink.app.map

import kotlin.math.abs

/** How the map is turned and tilted: when it is away from "north up and flat", and what it straightens to when the fingers let go (D49). */
object MapTurn {
    /** A map let go of within this many degrees of north points north, as on the web (MapLibre GL's `bearingSnap`). */
    const val SNAP_BEARING = 7.0

    /** A tilt smaller than this is a slip of two fingers and not a view anyone asked for. */
    const val SNAP_TILT = 5.0

    /** Under this nobody sees it, and the camera's own rounding is not a turn. */
    private const val SEEN = 0.5

    private const val HALF_TURN = 180.0
    private const val FULL_TURN = 360.0

    /** A camera's direction and tilt, in degrees. */
    data class Pose(
        val bearing: Double,
        val tilt: Double,
    )

    /** The signed angle from north, over -180 and up to 180: 350° is -10°. */
    fun offNorth(bearing: Double): Double {
        val round = ((bearing % FULL_TURN) + FULL_TURN) % FULL_TURN
        return if (round > HALF_TURN) round - FULL_TURN else round
    }

    /** Whether the map is anything but north up and flat, so that there is something to put back. */
    fun turned(
        bearing: Double,
        tilt: Double,
    ): Boolean = abs(offNorth(bearing)) >= SEEN || tilt >= SEEN

    /** What a map let go of at this pose straightens to, or null when it stays as it is. */
    fun settled(
        bearing: Double,
        tilt: Double,
    ): Pose? {
        val to =
            Pose(
                if (abs(offNorth(bearing)) < SNAP_BEARING) 0.0 else bearing,
                if (tilt < SNAP_TILT) 0.0 else tilt,
            )
        return to.takeIf { turned(bearing, tilt) && (it.bearing != bearing || it.tilt != tilt) }
    }
}
