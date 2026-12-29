package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import kotlin.math.roundToInt

/**
 * What one [StackPart] tells its [EdgeStack]: whether it is to be out, how far out it is now (0 in place, 1 gone), and whether its height
 * has the gap to the next part in it already ([SlotPart]), and whether it stands beside what is at the other end of the screen.
 */
private class PartPlace(
    val out: Boolean,
    val away: State<Float>,
    val ownGap: Boolean,
    val aside: Boolean,
)

/**
 * One part of an [EdgeStack]. While [out] it slides over the stack's edge and can be neither pressed nor read; it stays composed, so that
 * it comes back as it was (a list where it was scrolled to). [content] is one pane, or nothing. [modifier] is room around it, which a
 * part that is leaving does not take touches in.
 */
@Composable
internal fun StackPart(
    out: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = Part(out, modifier, ownGap = false, content = content)

@Composable
private fun Part(
    out: Boolean,
    modifier: Modifier,
    ownGap: Boolean,
    aside: Boolean = false,
    content: @Composable () -> Unit,
) {
    val away = animateFloatAsState(if (out) 1f else 0f, Motion.pane(), label = "part of a stack")
    Leaving(out, modifier.layoutId(PartPlace(out, away, ownGap, aside))) { content() }
}

/**
 * A [StackPart] whose panes ([SlotPane]) come, go and take each other's place (R43). Its room follows them with the motion, from the one
 * that goes to the one that comes, so that what is stacked beyond it glides and never jumps. A pane on its way out is drawn under the one
 * coming in. [edge] is the stack's. One that is [aside] has room beside it for what stands at the other end of the screen.
 */
@Composable
internal fun SlotPart(
    edge: Motion.Edge,
    out: Boolean,
    modifier: Modifier = Modifier,
    aside: Boolean = false,
    content: @Composable () -> Unit,
) = Part(out, modifier, ownGap = true, aside = aside) { Slot(edge, content) }

/**
 * One of the panes of a [SlotPart]: a [MotionPane] that also tells the part how much room it is to have, all of it while it is shown and
 * none once it is gone.
 */
@Composable
internal fun <T : Any> SlotPane(
    shown: T?,
    enter: EnterTransition,
    exit: ExitTransition,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val room = animateFloatAsState(if (shown != null) 1f else 0f, Motion.pane(), label = "room in a slot")
    MotionPane(shown, enter, exit, Modifier.layoutId(room).then(modifier), leavesUnder = true, content = content)
}

/**
 * [SlotPane] where one thing takes another's place: each [keyOf] is a pane of its own in the [SlotPart], so the old one goes, out of
 * reach and drawn under, while the new one comes (R43). What is there when this is first composed stands there at once, as a pane does.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun <T : Any> SlotPanes(
    shown: T?,
    keyOf: (T) -> Any,
    enter: EnterTransition,
    exit: ExitTransition,
    content: @Composable (T) -> Unit,
) {
    // A plain holder: it changes only along with [shown], which is what recomposes this.
    val turns = remember { Turns<T>() }
    val now = shown?.let(keyOf)
    if (shown != null) {
        val there = turns.all.find { it.key == now }
        if (there == null) {
            turns.all.add(Turn(now!!, shown, MutableTransitionState(!turns.begun)))
        } else {
            there.value = shown
        }
    }
    turns.begun = true
    turns.all.forEach { it.visible.targetState = it.key == now }
    turns.all.removeAll { it.visible.isIdle && !it.visible.currentState }
    turns.all.forEach { turn ->
        key(turn.key) {
            val leaving = turn.key != now
            val transition = rememberTransition(turn.visible, label = "turn in a slot")
            val room = transition.animateFloat({ Motion.pane() }, label = "room in a slot") { if (it) 1f else 0f }
            transition.AnimatedVisibility(
                visible = { it },
                modifier = Modifier.layoutId(room).zIndex(if (leaving) -1f else 0f),
                enter = enter,
                exit = exit,
            ) {
                Leaving(leaving) { content(turn.value) }
            }
        }
    }
}

/** One of what [SlotPanes] has there: the one shown, or one still on its way out. */
private class Turn<T>(
    val key: Any,
    /** As it was last given: one on its way out keeps what it showed. */
    var value: T,
    val visible: MutableTransitionState<Boolean>,
)

/** What [SlotPanes] keeps. */
private class Turns<T> {
    val all = mutableListOf<Turn<T>>()

    /** It has been composed: whatever comes from now on comes with its movement. */
    var begun = false
}

@Composable
private fun Slot(
    edge: Motion.Edge,
    content: @Composable () -> Unit,
) {
    val atTop = edge == Motion.Edge.TOP
    Layout(content) { measurables, constraints ->
        val gap = StackGap.roundToPx()
        val most = if (constraints.hasBoundedHeight) (constraints.maxHeight - gap).coerceAtLeast(0) else Constraints.Infinity
        val placeables = measurables.map { it.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = most)) }
        // Between the heights of the one that goes and the one that comes, as far as the movement has come.
        var heights = 0f
        var shares = 0f
        measurables.forEachIndexed { i, measurable ->
            val share = (measurable.layoutId as State<*>).value as Float
            if (placeables[i].height > 0) {
                heights += (placeables[i].height + gap) * share
                shares += share
            }
        }
        val height = (heights / maxOf(shares, 1f)).roundToInt()
        val width = placeables.maxOfOrNull { it.width } ?: 0
        layout(width, height) {
            // Against the edge, the gap on the far side.
            placeables.forEach {
                if (atTop) it.placeRelative(0, 0) else it.placeRelative((width - it.width) / 2, height - it.height)
            }
        }
    }
}

/**
 * Panes stacked against the top or the bottom of the screen, any of which can be sent out over that edge and brought back (full screen,
 * R38). Its children are [StackPart]s, written from the top of the screen to the bottom, and it fills the screen itself.
 *
 * The parts that go move together, without fading; the ones that stay glide into the room they leave and are drawn over them; a part that
 * is all the way out is not placed. [margin] is what is kept between the edge and the first part, over the phone's own [insets]; it is part
 * of what a part slides over, so that nothing of it is left in view. [onRoom] hears how much of the screen's height is left beyond the parts
 * that stand there, as they come and go: beyond the farthest that is not aside.
 */
@Composable
internal fun EdgeStack(
    edge: Motion.Edge,
    insets: WindowInsets,
    modifier: Modifier = Modifier,
    margin: Dp = 0.dp,
    onRoom: ((Int) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        val atTop = edge == Motion.Edge.TOP
        val near = (if (atTop) insets.getTop(this) else insets.getBottom(this)) + margin.roundToPx()
        val far = if (atTop) insets.getBottom(this) else insets.getTop(this)
        val gap = StackGap.roundToPx()
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val parts = measurables.map { it.layoutId as PartPlace }

        fun gapAfter(i: Int) = if (parts[i].ownGap) 0 else gap
        // As a column does it: from the top, each gets what the ones before it have left.
        var room = height - near - far
        val placeables =
            measurables.mapIndexed { i, measurable ->
                val most = room.coerceAtLeast(0) + gap - gapAfter(i)
                val placeable = measurable.measure(Constraints(maxWidth = width, maxHeight = most))
                if (placeable.height > 0) room -= placeable.height + gapAfter(i)
                placeable
            }
        layout(width, height) {
            val fromEdge = if (atTop) placeables.indices.toList() else placeables.indices.reversed().toList()

            fun step(i: Int) = if (placeables[i].height > 0) placeables[i].height + gapAfter(i) else 0

            // The parts that are on their way, out or back, or gone. Not only those to be out: on the way back none is, and they have to
            // come the way they went.
            val goes = parts.map { it.out || it.away.value > 0f }
            // How far they have to travel together: to where the last of them is out, whatever stays beyond it.
            val last = fromEdge.indexOfLast { goes[it] && step(it) > 0 }
            val together = near + fromEdge.take(last + 1).sumOf { step(it) }
            var from = near.toFloat()
            var reach = from
            var gone = 0
            var staying = 0
            for (i in fromEdge) {
                val placeable = placeables[i]
                val part = parts[i]
                val away = part.away.value
                // Far enough to be out from behind whatever stays between it and the edge.
                val distance = maxOf(together - gone, near + staying + placeable.height)
                val at = (from - away * distance).roundToInt()
                if (!part.out || away < 1f) {
                    val x = if (atTop) 0 else (width - placeable.width) / 2
                    val y = if (atTop) at else height - at - placeable.height
                    // Among equals, the one nearer the edge is over: a pane sliding up passes under the top bar, not over its buttons.
                    val nearer = (parts.size - fromEdge.indexOf(i)) * NEARER
                    placeable.placeRelative(x, y, zIndex = (if (goes[i]) 0f else 1f) + nearer)
                }
                from += step(i) * (1f - away)
                if (step(i) > 0 && !part.aside && away < 1f) reach = from
                if (goes[i]) gone += step(i) else staying += step(i)
            }
            // The gap is what the farthest part keeps to the next, and there is none.
            onRoom?.invoke(height - far - reach.roundToInt() + gap)
        }
    }
}

/** Between two parts of a stack. */
internal val StackGap = 8.dp

/** One step of drawing order: smaller than the one between a part that goes and one that stays. */
private const val NEARER = 0.001f
