package no.turlink.app.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import no.turlink.app.ui.theme.Leaving

/**
 * Whether this part of the app is what is in front of the person. False for the map kept behind a screen, and for a screen or a page on
 * its way out: what opens a window of its own (a dialog, a menu) or acts by itself asks this first.
 */
val LocalInFront = compositionLocalOf { true }

/**
 * Whether this part is still under the sheet of page colour that a map built anew fades in from ([KeptMap]). It is in front and works,
 * but it cannot be seen yet, so what goes away by itself after a while ([LocalInFront] is true here) does not count this time.
 */
val LocalVeiled = compositionLocalOf { false }

/**
 * [content], which while [behind] is still composed but **not in front**:
 * - no finger, keyboard or screen reader reaches it ([Leaving]);
 * - its lifecycle goes no further than created, so whatever follows the lifecycle stops as it does when the app is put away: the map's
 *   drawing, the sensor and the position, the flows it collects, and its Back handlers;
 * - [LocalInFront] is false in it, for what follows no lifecycle.
 */
@Composable
internal fun Behind(
    behind: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val inFront = LocalInFront.current && !behind
    val owner = cappedLifecycle(inFront)
    CompositionLocalProvider(LocalInFront provides inFront, LocalLifecycleOwner provides owner) {
        Leaving(!inFront, modifier, content)
    }
}

/**
 * The flow's value for a part that can be [Behind]: collected as the lifecycle allows, so it stands still there, and read anew in the
 * frame the part is in front again, so that nothing acts on a value from before it was covered.
 */
@Composable
internal fun <T> StateFlow<T>.collectHere(): State<T> = key(LocalInFront.current) { collectAsStateWithLifecycle() }

/**
 * Whether the keyboard and a screen reader can reach an Android view that is part of a screen (the map, the web view): the semantics of
 * the Compose tree around it say nothing about what is inside it, so one that is [Behind] is told itself.
 */
internal fun View.reach(inFront: Boolean) {
    if (!inFront) clearFocus()
    isFocusable = inFront
    isFocusableInTouchMode = inFront
    importantForAccessibility =
        if (inFront) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

/** [value], or while [keep] what it was before that: what a part on its way out goes on showing. */
@Composable
internal fun <T> keptWhile(
    value: T,
    keep: Boolean,
): T {
    // A plain holder: it changes only along with what recomposes this.
    val last = remember { Kept(value) }
    if (!keep) last.value = value
    return last.value
}

/** What [keptWhile] last saw when it was not to keep. */
private class Kept<T>(
    var value: T,
)

/** The lifecycle around this composable, held at created while not [inFront]. */
@Composable
private fun cappedLifecycle(inFront: Boolean): LifecycleOwner {
    val parent = LocalLifecycleOwner.current
    val owner = remember(parent) { CappedOwner() }
    val front by rememberUpdatedState(inFront)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ -> owner.follow(parent.lifecycle.currentState, front) }
        parent.lifecycle.addObserver(observer)
        onDispose { parent.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(owner, inFront) {
        owner.follow(parent.lifecycle.currentState, inFront)
        onDispose {}
    }
    return owner
}

/** The lifecycle [cappedLifecycle] hands on: the parent's, but no further than created while not in front. */
private class CappedOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle get() = registry

    fun follow(
        parent: Lifecycle.State,
        inFront: Boolean,
    ) {
        val target = if (inFront || parent < Lifecycle.State.CREATED) parent else Lifecycle.State.CREATED
        // A registry cannot go from nothing straight to destroyed.
        if (target == Lifecycle.State.DESTROYED && registry.currentState == Lifecycle.State.INITIALIZED) return
        registry.currentState = target
    }
}
