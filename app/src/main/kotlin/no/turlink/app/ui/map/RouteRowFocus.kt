package no.turlink.app.ui.map

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import no.turlink.app.ui.social.requestFocusIfAttached

/** A list row can be disposed while its route or review is open. Remember its key, never its view or its position. */
internal class RouteRowFocus {
    private var origin: String? = null
    var returning by mutableStateOf<String?>(null)
        private set

    fun open(tag: String) {
        origin = tag
        returning = null
    }

    /** Only Back to the list restores a row. A closed finder starts a new visit. */
    fun show(step: RouteView.Step) {
        returning = origin.takeIf { step == RouteView.Step.LIST }
        if (step == RouteView.Step.LIST || step == RouteView.Step.MAP) origin = null
    }

    fun restored() {
        returning = null
    }
}

/** A review, the list of favourites and the public list share the return point for this visit. */
internal val LocalRouteRowFocus = staticCompositionLocalOf<RouteRowFocus?> { null }

@Composable
internal fun rememberRouteRowFocus(step: RouteView.Step): RouteRowFocus {
    val focus = remember { RouteRowFocus() }
    LaunchedEffect(step) { focus.show(step) }
    return focus
}

/** Wait until the departing heading releases its focus and the lazy row has been laid out. */
@Composable
internal fun Modifier.opensRouteRow(
    tag: String,
    enabled: Boolean = true,
    trail: Trail? = null,
    onOpen: () -> Unit,
): Modifier {
    val rows = LocalRouteRowFocus.current
    val interactions = rememberTrailSource(trail.takeIf { enabled })
    val target = remember(tag) { FocusRequester() }
    if (enabled && rows?.returning == tag) {
        LaunchedEffect(rows, tag) {
            withFrameNanos { }
            if (rows.returning == tag) {
                target.requestFocusIfAttached()
                rows.restored()
            }
        }
    }
    return focusRequester(
        target,
    ).clickable(interactionSource = interactions, indication = LocalIndication.current, enabled = enabled, role = Role.Button) {
        rows?.open(tag)
        onOpen()
    }
}
