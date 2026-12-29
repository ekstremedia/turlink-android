package no.turlink.app.ui.social

import androidx.compose.ui.focus.FocusRequester

/** A list refresh can remove the target between scheduling a focus change and the next frame. */
internal fun FocusRequester.requestFocusIfAttached() {
    try {
        requestFocus()
    } catch (_: IllegalStateException) {
        // The requester no longer has a mounted focus target.
    }
}
