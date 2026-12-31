package no.turlink.app.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Measured pixels reserved for the review in the current window. */
internal class ReviewRoom {
    var head by mutableIntStateOf(0)
    var foot by mutableIntStateOf(0)

    /** An unfinished walk has no playback controls. */
    fun ready(running: Boolean): Boolean = head > 0 && (running || foot > 0)
}
