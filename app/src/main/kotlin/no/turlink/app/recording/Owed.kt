package no.turlink.app.recording

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.turlink.app.sync.LoginSource
import no.turlink.app.trips.TripsCache

/** What is still to be done, each thing with the moment it was asked for. */
interface OwedStore {
    fun all(): Map<String, Long>

    fun owe(
        what: String,
        askedMs: Long,
    )

    fun done(what: String)
}

/**
 * [OwedStore] in preferences of its own: a small file, which can find room where the database does not. With no room for it either
 * the framework still holds what was written for as long as the process lives. "Remove everything" takes it with the rest.
 */
class PreferencesOwed(
    private val preferences: SharedPreferences,
) : OwedStore {
    override fun all(): Map<String, Long> = preferences.all.mapNotNull { (what, at) -> (at as? Long)?.let { what to it } }.toMap()

    override fun owe(
        what: String,
        askedMs: Long,
    ) = preferences.edit(commit = true) { putLong(what, askedMs) }

    override fun done(what: String) {
        if (preferences.contains(what)) preferences.edit(commit = true) { remove(what) }
    }

    companion object {
        const val PREFS_NAME = "turlink_owed"
    }
}

/** [OwedStore] in memory: what a graph that was given none has. */
class MemoryOwed(
    private val kept: MutableMap<String, Long> = mutableMapOf(),
) : OwedStore {
    override fun all() = synchronized(kept) { kept.toMap() }

    override fun owe(
        what: String,
        askedMs: Long,
    ) = synchronized(kept) { kept[what] = askedMs }

    override fun done(what: String) {
        synchronized(kept) { kept.remove(what) }
    }
}

/**
 * What a full storage refused and nobody can be asked to press again: the end of a walk when its account leaves, what a deleted
 * account leaves and the copies that were to go. Each is written down in [store] and done again ([settle]) when the app starts, in the upload's rounds,
 * before a walk is taken up and whenever the map asks. **A later try does what was asked for then**: what was kept since stays.
 */
class Owed(
    private val store: OwedStore,
    private val walks: WalkStore,
    private val copies: TripsCache,
    private val login: LoginSource,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
) {
    /** One at a time, so that a try that ends does not cross out what was asked for meanwhile. */
    private val turn = Mutex()

    /** The walk [uuid] is over since [endedAtMs], which could not be written. */
    suspend fun endWalk(
        uuid: String,
        endedAtMs: Long,
    ) = withContext(io) { store.owe("$END/$uuid", endedAtMs) }

    /**
     * Whether [walk] is over though the database says that it runs: its end is owed, by itself or with all of its account's
     * ([endWalks]), or the erase of the account it belongs to.
     */
    fun isOver(walk: Walk): Boolean {
        val all = store.all()
        val left = all["$WALKS/${walk.owner}"]
        return "$END/${walk.uuid}" in all || "$ACCOUNT/${walk.owner}" in all || (left != null && walk.startedAtMs <= left)
    }

    /**
     * Ends the walks of [owner], who logs out, also one that no recorder has, as where a full storage kept it from being taken up. Says
     * whether that was done, as the next three do.
     */
    suspend fun endWalks(owner: Owner): Boolean = now("$WALKS/$owner", clock.now())

    /** Removes what the database holds for [owner] ([WalkStore.removeOwner]). */
    suspend fun removeOwner(owner: Owner): Boolean = now("$ACCOUNT/$owner")

    /** Deletes the kept copies of one trip. */
    suspend fun forgetTrip(
        owner: Owner,
        uuid: String,
    ): Boolean = now("$TRIP/$owner/$uuid")

    /** Deletes the kept copies of friends' trips. */
    suspend fun forgetFriends(owner: Owner): Boolean = now("$FRIENDS/$owner")

    private suspend fun now(
        what: String,
        askedMs: Long = Long.MAX_VALUE,
    ): Boolean =
        turn.withLock {
            val done = did(what, askedMs)
            withContext(io) { if (done) store.done(what) else store.owe(what, clock.now()) }
            done
        }

    /** Does what is owed. Says whether anything of it was done. */
    suspend fun settle(): Boolean {
        if (store.all().isEmpty()) return false
        return turn.withLock {
            val signedIn = "$ACCOUNT/${login.current()?.owner}"
            var any = false
            for ((what, askedMs) in store.all()) {
                // An account that is signed in is there after all, and what the device holds for it is its own.
                val done = what == signedIn || did(what, askedMs)
                // Written down once more where it was refused again: the first time may have been in memory alone.
                withContext(io) { if (done) store.done(what) else store.owe(what, askedMs) }
                any = any || done
            }
            any
        }
    }

    /** Whether [what], asked for at [askedMs], was carried out. */
    private suspend fun did(
        what: String,
        askedMs: Long,
    ): Boolean {
        val parts = what.split('/', limit = 3)
        try {
            when (parts[0]) {
                END -> end(parts[1], askedMs)
                WALKS -> endWalks(parts[1], askedMs)
                ACCOUNT -> walks.removeOwner(parts[1])
                TRIP -> copies.forgetTrip(parts[1], parts[2], askedMs)
                FRIENDS -> copies.forgetFriends(parts[1], askedMs)
            }
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return false
        }
    }

    /** One that never had a fix is nothing to keep, as where a walk ends at a press ([Recorder.stop]). */
    private suspend fun end(
        uuid: String,
        endedAtMs: Long,
    ) {
        val walk = walks.walk(uuid)?.takeIf { it.running } ?: return
        if (walk.nextN == 0) walks.deleteWalk(uuid) else walks.updateWalk(uuid) { it.over(endedAtMs) }
    }

    /** Where each walk stopped: at its pause, else at its last position. One whose own end is owed has a better moment. */
    private suspend fun endWalks(
        owner: Owner,
        askedMs: Long,
    ) = walks
        .walks(owner)
        .filter { it.running && it.startedAtMs <= askedMs && "$END/${it.uuid}" !in store.all() }
        .forEach { end(it.uuid, it.pausedAtMs ?: it.lastFixMs) }

    private companion object {
        const val END = "end"
        const val WALKS = "walks"
        const val ACCOUNT = "account"
        const val TRIP = "trip"
        const val FRIENDS = "friends"
    }
}
