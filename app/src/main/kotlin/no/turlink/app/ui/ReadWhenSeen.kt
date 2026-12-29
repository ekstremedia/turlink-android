package no.turlink.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Calls [onRead] once all of this has been on the screen, in front, and again when what it [says] changes. It is how a line that
 * says why something failed counts as read: one scrolled out of sight, cut by a list that is folding, or drawn by a page on its
 * way out does not.
 */
@Composable
internal fun Modifier.readWhenSeen(
    says: Any?,
    onRead: () -> Unit,
): Modifier {
    var seen by remember { mutableStateOf(false) }
    val read by rememberUpdatedState(onRead)
    val inFront = LocalInFront.current
    LaunchedEffect(says, seen, inFront) { if (seen && inFront) read() }
    // The bounds in the window are what every parent leaves of it; a pixel is the rounding of a half one.
    return onGloballyPositioned { seen = it.size.height > 0 && it.boundsInWindow().height >= it.size.height - 1 }
}
