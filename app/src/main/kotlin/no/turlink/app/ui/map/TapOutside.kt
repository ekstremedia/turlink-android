package no.turlink.app.ui.map

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput

/*
 * A tap outside the forecast (map-screen R46) and the layers panel (R35) closes them, and does what it would have done anyway.
 *
 * Two hear it. What is pressed over the map is heard here, by a watcher round the whole screen that takes nothing from what is under
 * the finger. The map itself tells of its own taps (`MapCanvas`, its click listener), which MapLibre gives only when they were no
 * drag, no pinch and no double tap. A screen reader's press is no touch, and closes nothing by itself.
 */

/** What a tap outside it closes. */
internal enum class TapClosed { FORECAST, LAYERS }

/** The parts of the screen that a tap is not simply "outside" on. */
internal enum class TouchedPart(
    /** What a tap here leaves open. */
    val leaves: Set<TapClosed>,
) {
    /** The map tells of its own taps. */
    MAP(TapClosed.entries.toSet()),
    FORECAST(setOf(TapClosed.FORECAST)),
    LAYERS(setOf(TapClosed.LAYERS)),

    /** The radar's strip (R54): the forecast has a switch for it so that the two are seen together. */
    RADAR(setOf(TapClosed.FORECAST)),

    /** The button toggles its own panel. Closing it first here would immediately reopen it. */
    LAYERS_BUTTON(setOf(TapClosed.LAYERS)),
}

/** Which parts the finger that is down began on: they say so themselves ([touchedAs]), so that no rectangle has to be compared. */
internal class TapOutside {
    private val touched = mutableSetOf<TouchedPart>()

    fun begins() = touched.clear()

    fun on(part: TouchedPart) {
        touched += part
    }

    /** What of [open] the tap was outside of. */
    fun closes(open: Set<TapClosed>): Set<TapClosed> = open - touched.flatMap { it.leaves }.toSet()
}

/** Tells [taps] of each finger that goes down on this [part], and takes nothing from what is under it. */
internal fun Modifier.touchedAs(
    part: TouchedPart,
    taps: TapOutside,
): Modifier =
    pointerInput(part, taps) {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.changedToDownIgnoreConsumed() }) taps.on(part)
            }
        }
    }

/** Round the map and all that lies over it: closes what [model] has open when a tap ends outside it. */
internal fun Modifier.closingTaps(
    taps: TapOutside,
    model: MapScreenModel,
): Modifier =
    pointerInput(taps, model) {
        awaitEachGesture {
            // The first pass goes from the outside in: this is heard before the parts under the finger say which they are.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            taps.begins()
            // Count only panels that were open when this gesture began.
            val open = model.closedByTap()
            // Before what is pressed has its click, so that Fit has the whole map.
            if (open.isNotEmpty() && tapped(down)) model.closeByTap(taps.closes(open))
        }
    }

/** Whether the finger of [down] goes up again alone and where it went down, however long that takes. */
private suspend fun AwaitPointerEventScope.tapped(down: PointerInputChange): Boolean {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val finger = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: return false
        if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop) return false
        // One that is consumed before anyone has had it is a touch that was called off.
        if (finger.changedToUpIgnoreConsumed()) return !finger.isConsumed
    }
}

/**
 * How many pixels at the foot of the map are covered, for what is framed above them: the [finder] on a phone, the [forecast]'s sheet
 * while it is open (one that is closed still slides out), or the [trimmer].
 */
internal fun footCovered(
    finder: Int?,
    forecast: Int,
    forecastOpen: Boolean,
    trimmer: Int?,
): Int = finder ?: forecast.takeIf { forecastOpen && it > 0 } ?: trimmer ?: 0
