package no.turlink.app.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex

/**
 * The one motion of the app (R43): one ease in and out, and three lengths. What comes, goes or changes place takes its curve and its
 * length from here, and no other file sets its own numbers.
 *
 * "Remove animations" on the phone needs nothing from a caller of Compose's animations: the window's recomposer reads the animator
 * duration scale, and at 0 everything here switches at once (`MotionRemovedTest`). Animations that are not Compose's (the map's
 * camera) have to ask for themselves.
 */
object Motion {
    /** Small things: a button that comes or goes. */
    const val SMALL_MS = 180

    /** Panes, and whatever makes room for them. */
    const val PANE_MS = 250

    /** Whole screens, and the pages inside them. */
    const val SCREEN_MS = 320

    /** Starts softly and lands softly. */
    val Ease: Easing = FastOutSlowInEasing

    /** [SMALL_MS] for any animated value (`Float`, `Dp`, `IntOffset`, `IntSize`...). */
    fun <T> small(delayMillis: Int = 0): TweenSpec<T> = tween(SMALL_MS, delayMillis, Ease)

    /** [PANE_MS] for any animated value. */
    fun <T> pane(delayMillis: Int = 0): TweenSpec<T> = tween(PANE_MS, delayMillis, Ease)

    /** [SCREEN_MS] for any animated value. */
    fun <T> screen(delayMillis: Int = 0): TweenSpec<T> = tween(SCREEN_MS, delayMillis, Ease)

    /**
     * Time itself, [ms] long, for what is drawn part by part: one clock that runs evenly, from which each part takes its own way
     * on the one curve with [part].
     */
    fun clock(ms: Int): TweenSpec<Float> = tween(ms, easing = LinearEasing)

    /** How far (0 to 1) a part that begins at [fromMs] of a [clock] and takes [ms] has come when the clock says [at]. */
    fun part(
        at: Float,
        fromMs: Float,
        ms: Int,
    ): Float = Ease.transform(((at - fromMs) / ms).coerceIn(0f, 1f))

    /**
     * In over [edge], from as far out as the thing is big, without fading. A margin between it and the edge has to be inside what
     * moves, or given as [beyond] (pixels further out), or the last of it vanishes from in view. Screens:
     * `slideIn(Edge.RIGHT, Motion.screen())`.
     */
    fun slideIn(
        edge: Edge,
        spec: FiniteAnimationSpec<IntOffset> = pane(),
        beyond: Int = 0,
    ): EnterTransition =
        when (edge) {
            Edge.TOP -> slideInVertically(spec) { -it - beyond }
            Edge.BOTTOM -> slideInVertically(spec) { it + beyond }
            Edge.LEFT -> slideInHorizontally(spec) { -it - beyond }
            Edge.RIGHT -> slideInHorizontally(spec) { it + beyond }
        }

    /** Out over [edge]: [slideIn] backwards. */
    fun slideOut(
        edge: Edge,
        spec: FiniteAnimationSpec<IntOffset> = pane(),
        beyond: Int = 0,
    ): ExitTransition =
        when (edge) {
            Edge.TOP -> slideOutVertically(spec) { -it - beyond }
            Edge.BOTTOM -> slideOutVertically(spec) { it + beyond }
            Edge.LEFT -> slideOutHorizontally(spec) { -it - beyond }
            Edge.RIGHT -> slideOutHorizontally(spec) { it + beyond }
        }

    /** In where it stands: a note. */
    fun fade(): EnterTransition = fadeIn(pane())

    /** Out where it stands: [fade] backwards. */
    fun fadeAway(): ExitTransition = fadeOut(pane())

    /** Grows out of [origin] (of itself) while it fades in: the compass, and a menu out of its button. */
    fun growIn(
        origin: TransformOrigin = TransformOrigin.Center,
        spec: FiniteAnimationSpec<Float> = small(),
    ): EnterTransition = scaleIn(spec, transformOrigin = origin) + fadeIn(spec)

    /** Shrinks into [origin] while it fades out: [growIn] backwards. */
    fun shrinkAway(
        origin: TransformOrigin = TransformOrigin.Center,
        spec: FiniteAnimationSpec<Float> = small(),
    ): ExitTransition = scaleOut(spec, transformOrigin = origin) + fadeOut(spec)

    /** The edge of the screen something slides over. */
    enum class Edge { TOP, BOTTOM, LEFT, RIGHT }
}

/**
 * Something that comes and goes with a movement. It is there while [shown] is not null and [content] draws it. When [shown] turns
 * null it moves out by [exit] still drawn with the last value, and [Leaving] keeps it from being pressed or read meanwhile. A change
 * of mind half-way turns it round from where it is (Compose finishes that on a spring, so that the speed carries over).
 *
 * Whatever [content] shows that goes away with the pane belongs in [shown]: state it reads by itself is read as it is now.
 *
 * [leavesUnder] is for two panes that trade places in one `Box`: the one on its way out is drawn under its siblings, so that the one
 * coming in can be pressed from the first frame whichever of them was written first.
 */
@Composable
fun <T : Any> MotionPane(
    shown: T?,
    enter: EnterTransition,
    exit: ExitTransition,
    modifier: Modifier = Modifier,
    leavesUnder: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    // A plain holder: it changes only along with [shown], which is what recomposes this.
    val last = remember { Last<T>() }
    if (shown != null) last.value = shown
    val leaving = shown == null
    AnimatedVisibility(
        visible = !leaving,
        enter = enter,
        exit = exit,
        modifier = if (leaving && leavesUnder) modifier.zIndex(-1f) else modifier,
    ) {
        // Inside what moves, so that what stops the fingers moves with it.
        Leaving(leaving) { last.value?.let { content(it) } }
    }
}

/** [MotionPane] for a pane that has nothing of its own to remember: it is there while [visible]. */
@Composable
fun MotionPane(
    visible: Boolean,
    enter: EnterTransition,
    exit: ExitTransition,
    modifier: Modifier = Modifier,
    leavesUnder: Boolean = false,
    content: @Composable () -> Unit,
) = MotionPane(Unit.takeIf { visible }, enter, exit, modifier, leavesUnder) { content() }

/**
 * While [leaving], [content] is still drawn but is out of reach: a finger, a keyboard and a screen reader get nothing from it.
 * [MotionPane] does this by itself; an `AnimatedContent` wraps each state in it, with `leaving = state != target`, where `target`
 * is what the `AnimatedContent` was given.
 */
@Composable
fun Leaving(
    leaving: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    // What had the focus lets go of it, or Enter would still press it.
    LaunchedEffect(leaving) { if (leaving && focused) focus.clearFocus() }
    Box(
        modifier
            .then(if (leaving) OutOfReach else Modifier)
            .onFocusChanged { focused = it.hasFocus }
            .focusProperties { if (leaving) onEnter = { cancelFocusChange() } }
            .focusGroup(),
        propagateMinConstraints = true,
    ) { content() }
}

/** Takes every touch before what is inside sees it, and leaves a screen reader nothing to find. */
private val OutOfReach =
    Modifier
        .clearAndSetSemantics {}
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }

/** The last thing a [MotionPane] was given to show. */
private class Last<T> {
    var value: T? = null
}
