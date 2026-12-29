package no.turlink.app.radar

/** One line of what the strip has to say of the pictures (R54). */
sealed interface RadarNote {
    /** Nothing is drawn, and nothing is said of the rain. */
    data object Unavailable : RadarNote

    /** The phone has no network, and what is wanted is not here. */
    data object Offline : RadarNote

    data object Fetching : RadarNote

    /** What Play or the handle asked for could not be had. */
    data object Lost : RadarNote

    /** The newest picture is old, and from [at]. */
    data class Old(
        val at: Long,
    ) : RadarNote

    /** These radars are out, and would have seen some of the view. */
    data class Out(
        val names: List<String>,
    ) : RadarNote

    /** No radar sees the middle of the map. */
    data object UnseenHere : RadarNote

    /** No radar sees some of what the map shows. Nothing is drawn there, which must not be read as dry. */
    data object UnseenSome : RadarNote

    data object DryHere : RadarNote
}

/** What the notes are worked out from. */
data class RadarFacts(
    /** How new the newest picture is; null while the first list is on its way. */
    val state: RadarState?,
    val newest: RadarTime? = null,
    /** The phone knows that it has no network. */
    val offline: Boolean = false,
    /** What is wanted has been on its way for longer than one that is near takes. */
    val slow: Boolean = false,
    val lost: Boolean = false,
    /** The names of the radars that are out and would have seen some of the view. */
    val out: List<String> = emptyList(),
    /** What the newest picture says of the view; null until it has been read. */
    val seen: RadarSeen? = null,
    /** The newest picture is the one on the map, and the hour does not play. */
    val resting: Boolean = false,
)

/**
 * What there is to say, a line for each thing: never a silent blank. **"No precipitation here" is said only where all of the view is seen**, no
 * radar that covers it is out, and only of a newest picture that is not old, while that one rests on the map.
 */
fun radarNotes(of: RadarFacts): List<RadarNote> {
    // Without a network it is that, and not the server, that keeps the pictures away.
    if (of.state == RadarState.UNAVAILABLE) return listOf(if (of.offline) RadarNote.Offline else RadarNote.Unavailable)
    return buildList {
        when {
            of.offline && (of.slow || of.lost) -> add(RadarNote.Offline)
            of.slow -> add(RadarNote.Fetching)
            of.lost -> add(RadarNote.Lost)
        }
        val newest = of.newest ?: return@buildList
        if (of.state == RadarState.OLD) add(RadarNote.Old(newest.at))
        if (of.out.isNotEmpty()) add(RadarNote.Out(of.out))
        val seen = of.seen ?: return@buildList
        when {
            seen.middle -> add(RadarNote.UnseenHere)
            seen.unseen -> add(RadarNote.UnseenSome)
            of.state == RadarState.OK && of.resting && of.out.isEmpty() && !seen.wet && !seen.blind -> add(RadarNote.DryHere)
        }
    }
}
