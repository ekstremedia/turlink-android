package no.turlink.app.trips

import no.turlink.app.recording.Owner

/**
 * [TripsCache] in memory, with the rules of the Room store, for the model's tests. `TripsCacheContractTest` runs the same cases
 * against this and against the Room store so that the two cannot drift apart.
 */
class MemoryTripsCache(
    private val clock: () -> Long = { 0 },
) : TripsCache {
    /** When each copy was kept, by its key in [ghosts] or [routes], or the heat view itself. */
    private val savedAt = mutableMapOf<Any, Long>()

    private fun saved(copy: Any) {
        savedAt[copy] = clock()
    }

    private fun keptUntil(
        copy: Any,
        until: Long,
    ) = savedAt.getValue(copy) <= until

    private val ghosts = mutableMapOf<Pair<Owner, String>, Ghost>()
    private val routes = LinkedHashMap<Pair<Owner, String>, Pair<CachedRoute, Boolean>>()
    private val heat = mutableListOf<Pair<Owner, CachedHeat>>()

    override suspend fun ghosts(owner: Owner): List<Ghost> =
        ghosts.filterKeys { it.first == owner }.values.sortedWith(compareByDescending<Ghost> { it.startedAtMs }.thenBy { it.uuid })

    override suspend fun putGhosts(
        owner: Owner,
        ghosts: List<Ghost>,
    ) {
        ghosts.forEach {
            this.ghosts[owner to it.uuid] = it
            saved("ghost" to (owner to it.uuid))
        }
        val keep = ghosts(owner).take(TripsCache.GHOSTS_KEPT).map { it.uuid }.toSet()
        this.ghosts.keys.removeAll { it.first == owner && it.second !in keep }
    }

    override suspend fun replaceGhostsIn(
        owner: Owner,
        box: Box,
        answered: List<Ghost>,
        complete: Boolean,
    ) {
        if (complete) {
            val answeredUuids = answered.map { it.uuid }.toSet()
            ghosts.entries.removeAll { (key, kept) -> key.first == owner && kept.uuid !in answeredUuids && kept.touches(box) }
        }
        putGhosts(owner, answered)
    }

    override suspend fun rename(
        owner: Owner,
        uuid: String,
        name: String,
    ) {
        heat.removeAll { it.first == owner && uuid in it.second.json }
        ghosts[owner to uuid]?.let { ghosts[owner to uuid] = it.copy(name = name) }
        routes[owner to uuid]?.let { (route, followed) -> routes[owner to uuid] = route.copy(name = name) to followed }
    }

    override suspend fun forgetTrip(
        owner: Owner,
        uuid: String,
        keptUntilMs: Long,
    ) {
        val key = owner to uuid
        heat.removeAll { it.first == owner && uuid in it.second.json && keptUntil(it, keptUntilMs) }
        if (key in ghosts && keptUntil("ghost" to key, keptUntilMs)) ghosts.remove(key)
        if (key in routes && keptUntil("route" to key, keptUntilMs)) routes.remove(key)
    }

    override suspend fun route(
        owner: Owner,
        uuid: String,
    ): CachedRoute? = routes[owner to uuid]?.first

    override suspend fun putRoute(
        owner: Owner,
        route: CachedRoute,
    ) {
        val followed = routes[owner to route.uuid]?.takeIf { it.second }?.first
        routes.remove(owner to route.uuid)
        routes[owner to route.uuid] = route.copy(aim = followed?.aim ?: FollowAim.NONE) to (followed != null)
        saved("route" to (owner to route.uuid))
        val others = routes.filter { it.key.first == owner && !it.value.second }.keys.toList()
        others.dropLast(TripsCache.ROUTES_KEPT).forEach { routes.remove(it) }
    }

    override suspend fun follow(
        owner: Owner,
        route: CachedRoute,
    ) {
        stopFollowing(owner)
        routes.remove(owner to route.uuid)
        routes[owner to route.uuid] = route to true
        saved("route" to (owner to route.uuid))
    }

    override suspend fun followed(owner: Owner): CachedRoute? {
        val found = routes.entries.firstOrNull { it.key.first == owner && it.value.second }
        return found?.value?.first
    }

    override suspend fun stopFollowing(owner: Owner) {
        routes.keys.filter { it.first == owner }.forEach { routes[it] = routes.getValue(it).first.copy(aim = FollowAim.NONE) to false }
        routes.entries.removeAll { (key, kept) -> key.first == owner && kept.first.marked != null }
    }

    override suspend fun keepAim(
        owner: Owner,
        uuid: String,
        aim: FollowAim,
    ) {
        val (kept, followed) = routes[owner to uuid] ?: return
        if (followed) routes[owner to uuid] = kept.copy(aim = aim) to true
    }

    override suspend fun putHeat(
        owner: Owner,
        heat: CachedHeat,
    ) {
        this.heat.removeAll { it.first == owner && it.second.z == heat.z && it.second.friends == heat.friends && it.second.box == heat.box }
        this.heat.add(0, owner to heat)
        saved(owner to heat)
        val mine = this.heat.filter { it.first == owner }
        mine.drop(TripsCache.HEAT_KEPT).forEach { drop -> this.heat.removeAll { it === drop } }
    }

    override suspend fun heatCovering(
        owner: Owner,
        z: Int,
        friends: Boolean,
        view: Box,
    ): CachedHeat? {
        val found =
            heat.firstOrNull { (who, kept) ->
                who == owner && kept.z == z && kept.friends == friends && Boxes.within(view, kept.box)
            }
        return found?.second
    }

    override suspend fun forgetFriends(
        owner: Owner,
        keptUntilMs: Long,
    ) {
        routes.entries.removeAll { (key, kept) ->
            key.first == owner && kept.first.access == "friend" && keptUntil("route" to key, keptUntilMs)
        }
        heat.removeAll { it.first == owner && it.second.friends && keptUntil(it, keptUntilMs) }
    }

    override suspend fun removeOwner(owner: Owner) {
        ghosts.keys.removeAll { it.first == owner }
        routes.keys.removeAll { it.first == owner }
        heat.removeAll { it.first == owner }
    }
}
