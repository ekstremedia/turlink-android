package no.turlink.app.trips

import no.turlink.app.links.AppLinks

/** The cut trip a link or a view code reads, ready to show (`docs/app-api.md`, "By link or view code"). */
data class SharedTrip(
    val name: String?,
    val ownerName: String?,
    /** The metres hidden at each end, 0 when nothing is. */
    val hideEndsM: Int,
    /** Nothing is left to show after the hidden ends. */
    val tooShort: Boolean,
    /** The share allows the GPX download. */
    val gpx: Boolean,
    val trip: ServerTrip,
) {
    /** Whether "Walk the same trip" is offered: something is left after the cut, and the line has two points to walk along. */
    val walkable: Boolean get() = !tooShort && trip.track.lon.size >= 2

    /** Set when the line the page draws (and its height profile) has fewer points than the trip: the web's "simplified track" note. */
    val simplified: SimplifiedTrack?
        get() {
            val total = trip.pointCount ?: return null
            val shown = trip.track.lon.size
            return if (total > shown) SimplifiedTrack(shown, total) else null
        }
}

/** The page's line has [shown] points of the trip's [total]: the height profile is drawn from the thinned line. */
data class SimplifiedTrack(
    val shown: Int,
    val total: Int,
)

/** What reading a code ended in. Every dead code is the one [Gone]: the app never tells withdrawn, expired and unknown apart. */
sealed interface SharedLoad {
    data class Ready(
        val trip: SharedTrip,
    ) : SharedLoad

    /** Withdrawn, expired, unknown, not finished, or not even a code: the same translated "no longer available". */
    data object Gone : SharedLoad

    /** The network, the server or the limit: not an answer about the code, so the screen offers another try. */
    data object Failed : SharedLoad
}

/** What asking for the GPX of a code ended in. */
sealed interface SharedGpx {
    data class File(
        val text: String,
    ) : SharedGpx

    /** `403 api.error.share_no_gpx`: this share does not allow the file. */
    data object NotAllowed : SharedGpx

    data object Gone : SharedGpx

    data object Failed : SharedGpx
}

/**
 * Reads a share by its code with no account (R28): the code is checked for its shape before anything is asked, and **no reason is kept
 * apart**. A `404` (and a `403` or `410` that a proxy might make of it) is [SharedLoad.Gone] whatever the body says, so the screen cannot
 * tell a withdrawn link from an expired one or one that never was. The code is a secret: it is never logged and never stored here.
 */
class SharedTripLoader(
    private val reads: SharedReads,
) {
    suspend fun load(code: String): SharedLoad {
        if (!AppLinks.CODE.matches(code)) return SharedLoad.Gone
        val reply = reads.shared(code, TripsModel.ROUTE_POINTS)
        return when (reply.status) {
            200 -> {
                val trip = TripsJson.trip(reply.body) ?: return SharedLoad.Failed
                SharedLoad.Ready(SharedTrip(trip.name, trip.ownerName, trip.cutStartM, trip.cutEmpty, trip.gpx, trip))
            }
            404, 410, 403 -> SharedLoad.Gone
            else -> SharedLoad.Failed
        }
    }

    suspend fun gpx(code: String): SharedGpx {
        if (!AppLinks.CODE.matches(code)) return SharedGpx.Gone
        val reply = reads.sharedGpx(code)
        return when {
            reply.status == 200 -> reply.text?.let { SharedGpx.File(it) } ?: SharedGpx.Failed
            reply.status == 403 && reply.message == "api.error.share_no_gpx" -> SharedGpx.NotAllowed
            reply.status == 404 || reply.status == 410 -> SharedGpx.Gone
            else -> SharedGpx.Failed
        }
    }
}
