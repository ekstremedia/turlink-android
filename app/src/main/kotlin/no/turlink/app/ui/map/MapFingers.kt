package no.turlink.app.ui.map

import org.maplibre.android.gestures.RotateGestureDetector
import org.maplibre.android.maps.UiSettings
import kotlin.math.abs

/**
 * The map's gestures, as people know them from other maps (D49): two fingers turn it, pinch it and tilt it. MapLibre's own defaults let a
 * pinch and a turn shut each other out, so that a movement that is a bit of both does one of them; here they work together. How calm a
 * pinch may be is in `res/values/map_gestures.xml`, and the turn is [TurnGesture]. Dragging, the double tap, the double tap that is held
 * and dragged, and the tap of two fingers are MapLibre's own.
 */
internal object MapGestures {
    /** [turnable] is false while a hidden zone is placed: its circle is drawn for a map seen straight from above. */
    fun apply(
        settings: UiSettings,
        turnable: Boolean,
    ) {
        settings.isRotateGesturesEnabled = turnable
        settings.isTiltGesturesEnabled = turnable
        settings.isDisableRotateWhenScaling = false
        settings.isIncreaseScaleThresholdWhenRotating = false
    }
}

/** What [TurnGesture] needs of the map. */
internal interface Turnable {
    val turnable: Boolean

    /** Two fingers are pinching right now. */
    val pinching: Boolean

    /** The camera's direction in degrees. */
    val bearing: Double

    /** The fingers have the map: a move the app was making stops. */
    fun taken()

    /** Turns the map to [bearing] round the point ([x], [y]) of the view, which is between the fingers. */
    fun turn(
        bearing: Double,
        x: Float,
        y: Float,
    )

    /** The fingers no longer turn it. */
    fun left()
}

/**
 * Two fingers that turn the map. It stands in MapLibre's place, whose own listener ignores a turn slower than 40 degrees a second, with no
 * setting for it. A turn starts at the detector's three degrees however slow it is, and when the fingers are already pinching at
 * [WHILE_PINCHING]: no hand pinches quite straight, and a map must not be left askew by every zoom. The map takes up the turn from there
 * and does not jump.
 */
internal class TurnGesture(
    private val map: Turnable,
) : RotateGestureDetector.OnRotateGestureListener {
    private var bearing = 0.0

    override fun onRotateBegin(detector: RotateGestureDetector): Boolean {
        if (!map.turnable || (map.pinching && abs(detector.deltaSinceStart) < WHILE_PINCHING)) return false
        map.taken()
        bearing = map.bearing
        return true
    }

    override fun onRotate(
        detector: RotateGestureDetector,
        rotationDegreesSinceLast: Float,
        rotationDegreesSinceFirst: Float,
    ): Boolean {
        // Counted here and not read back: the camera answers with the last frame drawn, and there may be several touches to a frame.
        bearing += rotationDegreesSinceLast
        map.turn(bearing, detector.focalPoint.x, detector.focalPoint.y)
        return true
    }

    override fun onRotateEnd(
        detector: RotateGestureDetector,
        velocityX: Float,
        velocityY: Float,
        angularVelocity: Float,
    ) = map.left()

    companion object {
        const val WHILE_PINCHING = 10f
    }
}
