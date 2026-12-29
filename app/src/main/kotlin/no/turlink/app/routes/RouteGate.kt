package no.turlink.app.routes

import no.turlink.app.trips.Box
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Gates public route searches by recording state and viewport size (`docs/route-catalogue.md`, "What leaves the device").
 * Hidden zones do not limit discovery of public routes. Requests for the user's own tracks go through
 * [no.turlink.app.trips.BoxPrivacy] instead.
 */
object RouteGate {
    /** Grid lines to a degree: a view is sent to three decimals, about 100 m. */
    private const val PER_DEGREE = 1000.0

    /** The server's limit on a side, the metre of rounding it forgives, and its degree. */
    private const val MAX_SIDE_M = 200_000.0
    private const val SIDE_GRACE_M = 1.0
    private const val DEGREE_M = 111_195.08

    /** The grid line at or below [value], whatever the multiplication rounded to: a value on a line stays where it is. */
    private fun down(value: Double): Double {
        var line = floor(value * PER_DEGREE)
        if (line / PER_DEGREE > value) {
            line -= 1
        } else if ((line + 1) / PER_DEGREE <= value) {
            line += 1
        }
        return line / PER_DEGREE + 0.0
    }

    /** The grid line at or above [value]. */
    private fun up(value: Double): Double {
        var line = ceil(value * PER_DEGREE)
        if (line / PER_DEGREE < value) {
            line += 1
        } else if ((line - 1) / PER_DEGREE >= value) {
            line -= 1
        }
        return line / PER_DEGREE + 0.0
    }

    /** [box] widened outward to the grid it is sent on. */
    fun outward(box: Box): Box = Box(down(box.west), down(box.south), up(box.east), up(box.north))

    /** Whether [box] is a rectangle on the globe. A comparison with a NaN is false, so one cannot get through. */
    private fun isView(box: Box): Boolean =
        box.west >= -180 && box.east <= 180 && box.west < box.east && box.south >= -90 && box.north <= 90 && box.south < box.north

    /** The longer side of [box] in metres, measured as the server does: the width where it is widest. */
    fun longestSideM(box: Box): Double {
        val nearestTheEquator = if (box.south <= 0 && box.north >= 0) 0.0 else min(abs(box.south), abs(box.north))
        val height = (box.north - box.south) * DEGREE_M
        val width = (box.east - box.west) * DEGREE_M * cos(Math.toRadians(nearestTheEquator))
        return max(height, width)
    }

    /** Whether what would be sent of [view] is within what the server searches. */
    fun fits(view: Box): Boolean = withinLimit(outward(view))

    private fun withinLimit(box: Box): Boolean = longestSideM(box) <= MAX_SIDE_M + SIDE_GRACE_M

    /** Why nothing at all may be asked now, or null when something may. [recording] is null when that cannot be told. */
    fun withheld(recording: Boolean?): RouteProblem? =
        when (recording) {
            false -> null
            true -> RouteProblem.RECORDING
            null -> RouteProblem.UNREAD
        }

    /** What may be sent of [view], or why it may not. A refused view is never shrunk, split or broadened. */
    fun admit(view: Box): Gated {
        if (!isView(view)) return Gated.Refused(RouteProblem.INVALID)
        val box = outward(view)
        return if (withinLimit(box)) Gated.Sent(box) else Gated.Refused(RouteProblem.TOO_WIDE)
    }

    sealed interface Gated {
        data class Sent(
            val box: Box,
        ) : Gated

        data class Refused(
            val why: RouteProblem,
        ) : Gated
    }
}

/** Why there is no answer. */
enum class RouteProblem {
    /** The gate: a walk is recorded, or it cannot be told whether one is. */
    RECORDING,
    UNREAD,

    /** The gate: no rectangle on the globe, or one larger than the server searches. */
    INVALID,
    TOO_WIDE,

    /** `409`: another publication. */
    STALE,

    /** `409`: a smaller area, or more of the name. */
    TOO_BROAD,

    /** `409`: it may not be followed after all; [RouteOutcome.Failed.reason] says why. */
    NOT_FOLLOWABLE,
    NOT_FOUND,

    /** `413` and `422`: the server does not take what was asked. */
    REJECTED,

    /** `503`, or any other answer of a server that is not well. */
    UNAVAILABLE,

    /** No answer: offline, a deadline or a cut connection. */
    NO_NETWORK,

    /** An answer of another shape than the contract's. */
    BAD_ANSWER,
    THROTTLED,
}
