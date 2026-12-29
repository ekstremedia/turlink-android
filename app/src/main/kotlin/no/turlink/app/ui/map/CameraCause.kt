package no.turlink.app.ui.map

import no.turlink.app.recording.LatLon
import no.turlink.app.weather.Looked
import no.turlink.app.weather.cellOf

/** Whose move of the camera starts (R46). */
internal enum class MoveBy {
    /** Something the person chose that takes the map somewhere. */
    PERSON,

    /** The app, by itself. */
    APP,

    /** Takes the map nowhere (a zoom button, north up, straightening): it stays whose the move before was. */
    INHERIT,
}

/** Whose move a command starts; said of each, so that a resent one says the same. */
internal val MapCommand.by: MoveBy
    get() =
        when (this) {
            is MapCommand.Fit -> if (own) MoveBy.APP else MoveBy.PERSON
            is MapCommand.Follow -> if (own) MoveBy.APP else MoveBy.PERSON
            // Back to what was on the screen before a route was looked at.
            is MapCommand.Show -> MoveBy.PERSON
            // A link somebody followed looks where it names, as on the web. One that names the middle the map has moves nothing.
            is MapCommand.Link -> MoveBy.PERSON
            MapCommand.ZoomIn, MapCommand.ZoomOut, is MapCommand.ZoomTo, MapCommand.North -> MoveBy.INHERIT
        }

/**
 * Whose move the map's camera is making (R46, docs/decisions.md D68). Noted as a move starts and kept until another starts, not
 * spent by a rest: after a drag comes a fling, and both rests are the person's. A new map's is the app's.
 *
 * [brokeOff] hears where one move was taken over by the next before it had arrived: the camera has been there, and the person
 * did not take it there.
 */
internal class CameraCause(
    private val brokeOff: (LatLon) -> Unit = {},
) {
    private var person = false

    /** Where the move in hand is headed; null for the fingers, which go where they go. */
    private var headed: LatLon? = null

    /** A move to [to] starts, with the camera at [now]. An inherited one changes nothing. */
    fun begin(
        by: MoveBy,
        to: LatLon?,
        now: LatLon,
    ) {
        if (by == MoveBy.INHERIT) return
        leave(now)
        // What the person chose has somewhere to go: without one there is nothing to arrive at, and it is not theirs.
        person = by == MoveBy.PERSON && to != null
        headed = to
    }

    /** The fingers take the camera, at [now]. */
    fun fingers(now: LatLon) {
        leave(now)
        person = true
        headed = null
    }

    /** Whether the person took the map to [at], where it rests. */
    fun isPersons(at: LatLon): Boolean = person && headed?.let { sameCell(it, at) } != false

    private fun leave(now: LatLon) {
        val to = headed ?: return
        if (!sameCell(to, now)) brokeOff(now)
    }
}

/** Whether [a] and [b] are in one and the same of the cells the weather is asked by. */
internal fun sameCell(
    a: LatLon,
    b: LatLon,
) = cellOf(Looked(a.lat, a.lon, 0.0)) == cellOf(Looked(b.lat, b.lon, 0.0))
