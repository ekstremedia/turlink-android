package no.turlink.app.trips

import no.turlink.app.recording.Owner
import no.turlink.app.routes.MarkedRoute

/** A trip read in full for a review or a follow: its numbers and its thinned track, as the server answered. */
data class CachedRoute(
    val uuid: String,
    val name: String?,
    val startedAtMs: Long,
    val distanceM: Double?,
    val ascentM: Double?,
    val durationS: Double?,
    val track: ServerTrack,
    /** The trip's own offset from UTC when it began, for its day name and its file name. */
    val utcOffsetS: Int = 0,
    /** `owner`, `friend` or `link`: what the account may do with it offline (a friend's trip is never renamed or deleted). */
    val access: String? = null,
    /** A route of the catalogue, which is nobody's trip: kept only while it is followed, for a guest too. Its track is the source's line. */
    val marked: MarkedRoute? = null,
    /** What the person has asked of it while it is followed. */
    val aim: FollowAim = FollowAim.NONE,
    /** Optional for an owner review. Earlier copies have only a start time. */
    val endedAtMs: Long? = null,
)

/** A ghost has a place inside [box]: the server's answer for the box would have held it, had it been readable and uncut there. */
fun Ghost.touches(box: Box): Boolean =
    lines.any { line -> line.any { it.lon >= box.west && it.lon <= box.east && it.lat >= box.south && it.lat <= box.north } }

/** The heat a box was answered with, at a zoom, with or without the friends' trips. */
data class CachedHeat(
    val z: Int,
    val friends: Boolean,
    val box: Box,
    val json: String,
) {
    companion object {
        /** All zooms share one entry. The old cell entries used 0..22 and must never be read as lines. */
        const val LINES = -1
    }
}

/**
 * What the device keeps of other trips so that the map draws them offline and a route that is followed never asks the network
 * (docs/decisions.md D31). Everything is kept for one [Owner]: another owner's is not there (R23), and an account's goes with the
 * account ([removeOwner], "Remove everything" deletes the whole database). The Room store and the tests' memory store run the same
 * `TripsCacheContractTest`, so they cannot drift apart. Nothing here is an original: only what the server answered.
 */
interface TripsCache {
    /** The owner's ghosts, the newest first. */
    suspend fun ghosts(owner: Owner): List<Ghost>

    /** Keeps [ghosts] with what is kept already (a ghost of the same trip is replaced), the newest [GHOSTS_KEPT] of the owner. */
    suspend fun putGhosts(
        owner: Owner,
        ghosts: List<Ghost>,
    )

    /**
     * A box was answered with [answered] (the full answer, [complete] unless the server cut it at its limit): the kept ghosts that
     * touch [box] and are not in the answer are gone (deleted, or cut away since), and [answered] replaces what was kept.
     */
    suspend fun replaceGhostsIn(
        owner: Owner,
        box: Box,
        answered: List<Ghost>,
        complete: Boolean,
    )

    /** A trip was renamed: the kept ghost and the kept route, the route being followed included, say the new name. */
    suspend fun rename(
        owner: Owner,
        uuid: String,
        name: String,
    )

    /**
     * A trip the person deleted: nothing of it stays, the route being followed included. A delete that is made again later leaves
     * what was kept after [keptUntilMs], when it was asked for.
     */
    suspend fun forgetTrip(
        owner: Owner,
        uuid: String,
        keptUntilMs: Long = Long.MAX_VALUE,
    )

    suspend fun route(
        owner: Owner,
        uuid: String,
    ): CachedRoute?

    /** Keeps a trip read for a review: the latest [ROUTES_KEPT] besides the route being followed. */
    suspend fun putRoute(
        owner: Owner,
        route: CachedRoute,
    )

    /** Keeps [route] as the route being followed, in one step: there is at most one for an owner, and it is never trimmed away. */
    suspend fun follow(
        owner: Owner,
        route: CachedRoute,
    )

    /** The route being followed, read from the device alone. */
    suspend fun followed(owner: Owner): CachedRoute?

    /** Following ended: a trip is an ordinary kept one again, and a marked route is gone. */
    suspend fun stopFollowing(owner: Owner)

    /** What is asked of the route that is followed has changed. Nothing where another one than [uuid] is followed by now. */
    suspend fun keepAim(
        owner: Owner,
        uuid: String,
        aim: FollowAim,
    )

    suspend fun putHeat(
        owner: Owner,
        heat: CachedHeat,
    )

    /** The newest kept heat for the same zoom and friends flag whose box holds [view], or null. */
    suspend fun heatCovering(
        owner: Owner,
        z: Int,
        friends: Boolean,
        view: Box,
    ): CachedHeat?

    /**
     * A friendship of the owner ended by the owner's own press (removed, or blocked): every route kept as a friend's (`access`
     * `friend`, the one being followed too) and every heat view that held the friends' trips are gone. Not per friend: a kept route
     * does not say whose it is, and what is dropped is read again at the next online look. The ghosts are the owner's own (no friend's
     * line is a ghost, D36), and a route read through a link is nobody's friend's: they stay. So does what was kept after
     * [keptUntilMs]: a delete that is made again later must not take the route of another friend that is followed by then.
     */
    suspend fun forgetFriends(
        owner: Owner,
        keptUntilMs: Long = Long.MAX_VALUE,
    )

    /** An account was deleted: its ghosts, routes and heat go. */
    suspend fun removeOwner(owner: Owner)

    companion object {
        const val GHOSTS_KEPT = 300
        const val ROUTES_KEPT = 12
        const val HEAT_KEPT = 8
    }
}

/** No cache: what a graph has before a store is given (and a guest's: nothing is kept for nobody). */
object NoTripsCache : TripsCache {
    override suspend fun ghosts(owner: Owner): List<Ghost> = emptyList()

    override suspend fun putGhosts(
        owner: Owner,
        ghosts: List<Ghost>,
    ) = Unit

    override suspend fun replaceGhostsIn(
        owner: Owner,
        box: Box,
        answered: List<Ghost>,
        complete: Boolean,
    ) = Unit

    override suspend fun rename(
        owner: Owner,
        uuid: String,
        name: String,
    ) = Unit

    override suspend fun forgetTrip(
        owner: Owner,
        uuid: String,
        keptUntilMs: Long,
    ) = Unit

    override suspend fun route(
        owner: Owner,
        uuid: String,
    ): CachedRoute? = null

    override suspend fun putRoute(
        owner: Owner,
        route: CachedRoute,
    ) = Unit

    override suspend fun follow(
        owner: Owner,
        route: CachedRoute,
    ) = Unit

    override suspend fun followed(owner: Owner): CachedRoute? = null

    override suspend fun stopFollowing(owner: Owner) = Unit

    override suspend fun keepAim(
        owner: Owner,
        uuid: String,
        aim: FollowAim,
    ) = Unit

    override suspend fun putHeat(
        owner: Owner,
        heat: CachedHeat,
    ) = Unit

    override suspend fun heatCovering(
        owner: Owner,
        z: Int,
        friends: Boolean,
        view: Box,
    ): CachedHeat? = null

    override suspend fun forgetFriends(
        owner: Owner,
        keptUntilMs: Long,
    ) = Unit

    override suspend fun removeOwner(owner: Owner) = Unit
}
