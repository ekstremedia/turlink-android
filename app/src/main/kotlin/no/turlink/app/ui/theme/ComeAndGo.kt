package no.turlink.app.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/** Opens downwards while it fades in: what makes room for itself among other things on a page. */
fun Motion.unfold(): EnterTransition = expandVertically(pane()) + fade()

/** Closes up while it fades out: [unfold] backwards. */
fun Motion.fold(): ExitTransition = shrinkVertically(pane()) + fadeAway()

/**
 * A line, a row or a part of a page that comes and goes: [MotionPane] with [Motion.unfold] and [Motion.fold].
 *
 * In a column with `spacedBy` it would bring that step with it all at once. So it stands in one plain `Column` with what it belongs to,
 * and has the room to its neighbour as padding of its own content.
 */
@Composable
fun <T : Any> Unfolding(
    shown: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) = MotionPane(shown, Motion.unfold(), Motion.fold(), modifier, content = content)

/** [Unfolding] for what has nothing of its own to remember. */
@Composable
fun Unfolding(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = MotionPane(visible, Motion.unfold(), Motion.fold(), modifier, content = content)

/**
 * One place that shows one of several things, as a list that is loading, has failed, or is there: the old one fades as the new one comes,
 * and the room goes from the height of the one to that of the other. It moves when the [kind] of [state] changes, and never for a change
 * within one kind. [content] stands in a box: more than one thing needs a column.
 */
@Composable
fun <T> Trading(
    state: T,
    modifier: Modifier = Modifier,
    kind: (T) -> Any? = { it },
    content: @Composable (T) -> Unit,
) {
    val now = kind(state)
    // Plain, not a state: it changes only along with [state], which is what recomposes this.
    val last = remember { HashMap<Any?, T>() }
    last[now] = state
    AnimatedContent(
        targetState = now,
        modifier = modifier,
        transitionSpec = { (Motion.fade() togetherWith Motion.fadeAway()) using SizeTransform(clip = false) { _, _ -> Motion.pane() } },
        label = "things that trade places",
    ) { shown ->
        Leaving(shown != now) { content(if (shown == now) state else last.getValue(shown)) }
    }
}

/**
 * The rows of a short list that is not lazy: one that comes opens, and one that goes closes up, drawn as it was, instead of the others
 * jumping. The rows that are there when the list is first drawn stand there at once. With [divided] there is a line between them.
 *
 * A list that can be empty stands in an [Unfolding] of its rows, heading and all, so that the last one goes together with the heading.
 */
@Composable
fun <T : Any> KeptRows(
    rows: List<T>,
    id: (T) -> Any,
    divided: Boolean = false,
    row: @Composable (T) -> Unit,
) {
    val kept = remember { Kept<T>() }
    rows.forEach { kept.rows[id(it)] = it }
    val now = rows.map(id)
    kept.order = keepPlaces(kept.order, now)
    SideEffect { kept.opening = false }

    Column {
        var over = false
        kept.order.forEach { at ->
            key(at) {
                val here = remember { MutableTransitionState(kept.opening) }
                here.targetState = at in now
                val line = divided && over
                if (here.currentState || here.targetState) over = true
                AnimatedVisibility(visibleState = here, enter = Motion.unfold(), exit = Motion.fold()) {
                    Leaving(leaving = !here.targetState) {
                        Column {
                            if (line) HorizontalDivider()
                            kept.rows[at]?.let { row(it) }
                        }
                    }
                }
            }
        }
    }
}

/** What [KeptRows] has drawn since the list opened. */
private class Kept<T> {
    val rows = HashMap<Any, T>()
    var order = emptyList<Any>()
    var opening = true
}

/** [now] in its own order, and each that is gone from [before] still after the one it stood after. */
internal fun <K> keepPlaces(
    before: List<K>,
    now: List<K>,
): List<K> {
    val stays = now.toSet()
    val places = now.toMutableList()
    before.forEachIndexed { at, id ->
        // The one over it is in the list already: it stays, or was put back a step ago.
        if (id !in stays) places.add(if (at == 0) 0 else places.indexOf(before[at - 1]) + 1, id)
    }
    return places
}
