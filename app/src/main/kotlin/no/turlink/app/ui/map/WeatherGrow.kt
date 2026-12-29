package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import no.turlink.app.ui.theme.Motion
import kotlin.math.roundToInt

/** How far a part of the forecast rises into its place as its wave comes (the web's 8 px). */
private val WaveRise = 8.dp

/** How many waves the forecast comes in behind the edge: now; where, the sun and the two hours; the days; the chosen day. */
internal const val WAVES = 4

/** When wave [wave] (from 0) sets out: the web's quarters of a small thing's time, one more for each. */
internal fun waveDelay(wave: Int): Int = Motion.SMALL_MS / WAVES * (wave + 1)

/** The two parts of the chip that travel to their places in the panel. */
internal enum class Travels { SYMBOL, DEGREES }

/**
 * How the weather chip and the forecast panel are one thing (R43 and R46, the web's `weather-grow.ts`). The panel is laid out at
 * its full size from the first frame; what moves is drawn: its ground from the chip's rectangle to its own, what it holds cut to
 * that ground, the symbol and the degrees from the chip's places, and on a phone all of it down to the sheet's place. The chip's
 * other words are drawn in the panel meanwhile, and fade. Nothing is laid out again on the way.
 *
 * This holds what the two tell each other: where the chip and its parts were last laid out, and how far the panel is. All places
 * are in the root's pixels.
 */
@Stable
internal class WeatherGrow {
    /** The chip as it was last laid out; it stays when the chip goes, which is what the panel grows out of. */
    var chip by mutableStateOf<Rect?>(null)
        private set

    /** For what is composed, which [chip] must not be: it moves at every frame the chip does. */
    val hasChip: Boolean by derivedStateOf { chip != null }
    private var symbol by mutableStateOf<Rect?>(null)
    private var degrees by mutableStateOf<Rect?>(null)

    /** What the chip last held, drawn in the panel while its words fade. */
    var face: ChipShown? = null

    /** The widest the chip could be where it last stood, so that its words are laid out there as they were. Plain. */
    var room: Int = Constraints.Infinity

    /** How far the panel on the screen is; null while there is none. */
    var arrival by mutableStateOf<Arrival?>(null)

    /** Where the panel is laid out, which its growth does not change. Plain: written and read while it is placed. */
    var panel: Rect = Rect.Zero

    /** Inside the panel's moving layer: what its parts' places are measured against. */
    var inside: LayoutCoordinates? = null

    /**
     * The chip is the panel's ground just now, and draws nothing of its own. From the first frame of an opening, where the ground
     * is still the chip's size: both drawn, the shadow would be doubled.
     */
    val coversChip: Boolean get() = arrival?.let { it.moving && (it.opening || it.morph.value > 0f) } == true

    fun chipAt(coordinates: LayoutCoordinates) {
        chip = coordinates.rect()
    }

    fun partAt(
        part: Travels,
        coordinates: LayoutCoordinates,
    ) {
        when (part) {
            Travels.SYMBOL -> symbol = coordinates.rect()
            Travels.DEGREES -> degrees = coordinates.rect()
        }
    }

    fun part(part: Travels): Rect? = if (part == Travels.SYMBOL) symbol else degrees

    /** The panel's ground as it is drawn now; null while there is no panel. */
    fun ground(): Rect? {
        val morph = arrival?.morph?.value ?: return null
        return lerp(origin(), panel, morph)
    }

    /**
     * What the ground grows from: the chip, or the panel's own place while no chip has been laid out, as in the first frame of
     * the first closing after the screen was made anew. The panel stands whole then, and needs its glass all the same.
     */
    fun origin(): Rect = chip ?: panel

    private fun LayoutCoordinates.rect() = Rect(positionInRoot(), size.toSize())
}

/**
 * How far one panel is on its way. Every [State] is read while the panel is placed or drawn, never while it is composed, so that
 * a movement composes and measures nothing again.
 */
@Immutable
internal class Arrival(
    /** 0 where the chip is, 1 the panel. */
    val morph: State<Float>,
    /** The chip's other words: 1 seen, 0 gone. */
    val words: State<Float>,
    /** How much of each wave is seen. */
    val waves: List<State<Float>>,
    /** How far of its rise each wave has still to go: 1 to 0 as it comes, and 0 on the way out. */
    val rises: List<State<Float>>,
    /** The warnings' rows, which only fade. */
    val warned: State<Float>,
    /** The panel is becoming the chip or the chip the panel, and is drawn by these. False: at rest, or coming and going as a pane. */
    val moving: Boolean,
    /** It is on its way out of the chip. */
    val opening: Boolean,
    /** The panel was open when this screen was first made: nothing of it is drawn anew. */
    val restored: Boolean,
    /** It is on its way out, grown or as a pane: still drawn, and out of reach. */
    val leaving: Boolean,
) {
    companion object {
        private val Whole = mutableStateOf(1f)
        private val None = mutableStateOf(0f)

        /** A panel that stands. */
        val Still =
            Arrival(
                Whole,
                None,
                List(WAVES) { Whole },
                List(WAVES) { None },
                Whole,
                moving = false,
                opening = false,
                restored = true,
                leaving = false,
            )
    }
}

/** A part of the forecast that comes in wave [wave] (from 0), rising a little, and goes with all the others, fading. */
internal fun Modifier.wave(
    arrival: Arrival,
    wave: Int,
): Modifier =
    if (arrival.moving) {
        graphicsLayer {
            alpha = arrival.waves[wave].value
            translationY = arrival.rises[wave].value * WaveRise.toPx()
        }
    } else {
        this
    }

/**
 * The panel's ground while it grows: the glass, the hairline and the shadow of a pane ([Pane]), drawn from the chip's rectangle
 * to the panel's own [shape], with what the panel holds cut to it. On a phone the whole of it travels down from the chip's height
 * to the sheet's place. It follows the finger too: what is cut away takes no press.
 */
internal fun Modifier.grownGround(
    grow: WeatherGrow,
    arrival: Arrival,
    shape: Shape,
    fill: Color,
    line: Color,
): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            // Read here, so that a panel that is moved by what is around it is placed again.
            coordinates?.let { grow.panel = Rect(it.positionInRoot(), it.size.toSize()) }
            placeable.placeWithLayer(0, 0) {
                val morph = arrival.morph.value
                val chip = grow.origin()
                translationY = (1 - morph) * (chip.top - grow.panel.top)
                this.shape = GrownShape(grow, chip, morph, shape)
                clip = true
                shadowElevation = GroundShadow.toPx()
            }
        }
    }.drawWithContent {
        val rect = grownRect(grow.origin(), grow.panel, arrival.morph.value, size, this, layoutDirection, shape)
        drawPath(Path().apply { addRoundRect(rect) }, fill)
        drawContent()
        val wide = GroundLine.toPx()
        val between =
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRoundRect(rect)
                addRoundRect(rect.inset(wide))
            }
        drawPath(between, line)
    }

/** A pane's shadow and hairline, as [Pane] has them. */
private val GroundShadow = 8.dp
private val GroundLine = 1.dp

/**
 * The ground [morph] of the way from the [chip] to the [panel], in the panel's own pixels once it has travelled: its top is the
 * panel's, and its left edge comes from the chip's.
 */
private fun grownRect(
    chip: Rect,
    panel: Rect,
    morph: Float,
    size: Size,
    density: Density,
    direction: LayoutDirection,
    shape: Shape,
): RoundRect {
    val left = (chip.left - panel.left) * (1 - morph)
    val width = lerp(chip.width, size.width, morph)
    val height = lerp(chip.height, size.height, morph)
    val corner = with(density) { ChipCorner.toPx() }
    val own = (shape.createOutline(size, direction, density) as? Outline.Rounded)?.roundRect

    fun towards(to: CornerRadius?) = CornerRadius(lerp(corner, to?.x ?: 0f, morph))
    return RoundRect(
        left,
        0f,
        left + width,
        height,
        towards(own?.topLeftCornerRadius),
        towards(own?.topRightCornerRadius),
        towards(own?.bottomRightCornerRadius),
        towards(own?.bottomLeftCornerRadius),
    )
}

/** The outline [grownRect] gives, for the layer's cut and shadow. A new one for each step, which is what moves them. */
private class GrownShape(
    private val grow: WeatherGrow,
    private val chip: Rect,
    private val morph: Float,
    private val open: Shape,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline = Outline.Rounded(grownRect(chip, grow.panel, morph, size, density, layoutDirection, open))
}

private fun RoundRect.inset(by: Float): RoundRect {
    fun less(corner: CornerRadius) = CornerRadius((corner.x - by).coerceAtLeast(0f), (corner.y - by).coerceAtLeast(0f))
    return RoundRect(
        left + by,
        top + by,
        right - by,
        bottom - by,
        less(topLeftCornerRadius),
        less(topRightCornerRadius),
        less(bottomRightCornerRadius),
        less(bottomLeftCornerRadius),
    )
}

/**
 * The panel's symbol or degrees, which set out from the chip's and grow to their own size. They are matched by their left edge
 * and their middle, so that the letters stand alike in both.
 */
internal fun Modifier.fromChip(
    grow: WeatherGrow,
    arrival: Arrival,
    part: Travels,
): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            val own = coordinates
            val inside = grow.inside?.takeIf { it.isAttached }
            val at = if (own != null && inside != null) inside.localPositionOf(own, Offset.Zero) else null
            placeable.placeWithLayer(0, 0) {
                val chip = grow.chip
                val from = grow.part(part)
                if (at == null || chip == null || from == null || placeable.width == 0) return@placeWithLayer
                val left = 1 - arrival.morph.value
                val scale = from.width / placeable.width
                // Where the chip's part is, seen from the panel once that stands at the chip's height.
                val x = from.left - grow.panel.left
                val y = from.center.y - chip.top - scale * placeable.height / 2
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = (x - at.x) * left
                translationY = (y - at.y) * left
                scaleX = lerp(1f, scale, left)
                scaleY = scaleX
            }
        }
    }

/**
 * The chip's other words in the panel while the two are one: they stand where the chip's did, at the top of the ground, fade, and
 * are nothing to a finger or a screen reader. Fill the panel with it.
 */
@Composable
internal fun ChipWords(
    grow: WeatherGrow,
    arrival: Arrival,
    modifier: Modifier = Modifier,
) {
    val face = grow.face ?: return
    Box(modifier.clearAndSetSemantics {}) {
        Box(
            Modifier
                .layout { measurable, constraints ->
                    // With the room the chip had, not its width: a sentence given just its own width may wrap, and be lost.
                    val placeable = measurable.measure(Constraints(maxWidth = grow.room))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place((grow.chip?.left ?: 0f).roundToInt() - grow.panel.left.roundToInt(), 0)
                    }
                }.graphicsLayer { alpha = arrival.words.value },
        ) { ChipFace(face, travelled = false) }
    }
}

/** Where the chip is laid out, for the panel to grow out of; and nothing of it is drawn while the panel is its ground. */
internal fun Modifier.asGroundOf(grow: WeatherGrow): Modifier =
    layout { measurable, constraints ->
        grow.room = constraints.maxWidth
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }.onGloballyPositioned(grow::chipAt)
        // Always there, and read in the layer: a panel that sets out tells it after this is composed, and before it is drawn.
        .graphicsLayer { alpha = if (grow.coversChip) 0f else 1f }

/**
 * The forecast panel's place in a [SlotPart]: a [SlotPane] whose pane is the weather chip grown. While [grows] (there is a chip to
 * grow out of or to go back to) it neither slides nor fades as a whole: [content] is drawn by its [Arrival]. Else it comes and
 * goes by [enter] and [exit], as any pane. On its way out it keeps what it showed, is drawn under its siblings and is out of reach;
 * a change of mind turns it round from where it is.
 */
@Composable
internal fun <T : Any> GrownPane(
    shown: T?,
    grow: WeatherGrow,
    grows: Boolean,
    enter: EnterTransition,
    exit: ExitTransition,
    modifier: Modifier = Modifier,
    content: @Composable (T, Arrival) -> Unit,
) {
    val room = animateFloatAsState(if (shown != null) 1f else 0f, Motion.pane(), label = "room in a slot")
    // A plain holder, as [no.turlink.app.ui.theme.MotionPane] has it.
    val last = remember { Held<T>() }
    if (shown != null) last.value = shown
    val leaving = shown == null
    // How it sets out is how it goes, whatever becomes of the chip on the way; opening it again drops this.
    val setOut = remember { Held<Boolean>() }
    if (!leaving) {
        setOut.value = null
    } else if (setOut.value == null) {
        setOut.value = grows
    }
    val growing = setOut.value ?: grows
    AnimatedVisibility(
        visible = !leaving,
        enter = if (growing) EnterTransition.None else enter,
        exit = if (growing) ExitTransition.None else exit,
        modifier = Modifier.layoutId(room).then(modifier).zIndex(if (leaving) -1f else 0f),
    ) {
        val arrival = rememberArrival(grow, growing)
        DisposableEffect(arrival) {
            grow.arrival = arrival
            onDispose { if (grow.arrival === arrival) grow.arrival = null }
        }
        last.value?.let { content(it, arrival) }
    }
}

/** A value kept between compositions without composing anything again when it changes. */
private class Held<T> {
    var value: T? = null
}

/**
 * The movement itself, on the transition of the pane, which is kept until all of it is over: the growth on the screens' length,
 * the chip's words and the waves on the small one, and the warnings' rows on the panes' as the web's have it.
 */
@Composable
private fun AnimatedVisibilityScope.rememberArrival(
    grow: WeatherGrow,
    grows: Boolean,
): Arrival {
    val way = transition
    val restored = remember { way.currentState == EnterExitState.Visible }
    // A pane that comes or goes by itself stands whole all the way.
    val whole = { state: EnterExitState -> state == EnterExitState.Visible || !grows }
    val morph =
        way.animateFloat({ Motion.screen() }, label = "the chip into the panel") { if (whole(it)) 1f else 0f }
    val words =
        way.animateFloat(
            { if (targetState == EnterExitState.Visible) Motion.small() else Motion.small(Motion.SCREEN_MS - Motion.SMALL_MS) },
            label = "the chip's words",
        ) { if (whole(it)) 0f else 1f }
    val waves =
        List(WAVES) { wave ->
            way.animateFloat(
                { if (targetState == EnterExitState.Visible) Motion.small(waveDelay(wave)) else Motion.small() },
                label = "a wave of the forecast",
            ) { if (whole(it)) 1f else 0f }
        }
    val rises =
        List(WAVES) { wave ->
            way.animateFloat(
                { if (targetState == EnterExitState.Visible) Motion.small(waveDelay(wave)) else Motion.small() },
                label = "the rise of a wave",
            ) { if (it == EnterExitState.PreEnter && grows) 1f else 0f }
        }
    val warned =
        way.animateFloat(
            { if (targetState == EnterExitState.Visible) Motion.pane() else Motion.small() },
            label = "the warnings in the panel",
        ) { if (whole(it)) 1f else 0f }
    val moving =
        grows && (way.currentState != EnterExitState.Visible || way.targetState != EnterExitState.Visible)
    val opening = moving && way.targetState == EnterExitState.Visible
    val leaving = way.targetState != EnterExitState.Visible
    return remember(moving, opening, leaving) { Arrival(morph, words, waves, rises, warned, moving, opening, restored, leaving) }
}
