package no.turlink.app.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize

/** Keep the last measurements across rotation. A card that still fits need not report a new size. */
internal class ReviewRoom {
    var header by mutableIntStateOf(0)
    var card by mutableIntStateOf(0)
    var foot by mutableStateOf(IntSize.Zero)
        private set
    var credits by mutableIntStateOf(0)

    private var measuredIn = IntSize.Zero

    /** The room the controls take when open. Folding them gives a lower height in the same [window], which must not move the map. */
    fun controls(
        size: IntSize,
        window: IntSize,
    ) {
        val folding = window == measuredIn && size.width == foot.width
        foot = if (folding) IntSize(size.width, maxOf(size.height, foot.height)) else size
        measuredIn = window
    }

    /**
     * [base] includes the navigation bar and credits. When the tools and cutout take [right] pixels
     * beside the card, the controller stands there too, leaving the whole lower left for the walk.
     */
    fun frame(
        window: IntSize,
        running: Boolean,
        base: Int,
        left: Int = 0,
        right: Int = 0,
    ): ReviewFrame? {
        if (header == 0 || card == 0 || !running && foot.height == 0) return null
        val controls = if (running) IntSize.Zero else foot
        val column = if (right > 0) MapColumn(beside = left, foot = base, playback = right + controls.width) else null
        val bottom =
            when {
                column != null -> base
                running -> 0
                else -> base + controls.height
            }
        return ReviewFrame(window, header + card, bottom, column)
    }
}

/** Kept out of the map's large layout function, which has no registers to spare (D91). */
@Composable
internal fun ReviewRoom.measureControls(): Modifier {
    val window = LocalWindowInfo.current.containerSize
    return Modifier.onSizeChanged { controls(it, window) }
}

/** A change to the window alone must also trigger a fresh fit. All measurements are pixels. */
internal data class ReviewFrame(
    val window: IntSize,
    val top: Int,
    val bottom: Int,
    val column: MapColumn?,
)
