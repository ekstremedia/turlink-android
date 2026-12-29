package no.turlink.app.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import no.turlink.app.recording.Clock
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.WalkStore
import org.json.JSONObject

/**
 * When the one note about sending is due (R46): a finished trip of the signed-in account that is **still** not on the server
 * after [LATE_MS] in which the app could have sent it. A trip the server refused or no longer has is not counted: it has a
 * note of its own.
 *
 * Each trip's wait starts when it is first seen finished, unsent and with a network the upload may use: at the finish, at the
 * network's return, or when the guest's trip is given to the account. It is **not** the walk's `endedAtMs`, which after
 * "Still recording?" or a restart lies where the movement ended, maybe hours before the trip was finished. The starts are
 * kept in the store, so a process that dies does not start the wait over; without such a network they are all forgotten.
 */
class LateUpload(
    private val walks: WalkStore,
    private val clock: Clock,
) {
    /**
     * Says whether [owner] has a late trip, and sleeps until the next one is due. [canSend] is false while there is no network
     * the upload may use, or while uploading is off. Cancel it and call it again whenever the network, the setting, the account
     * or a walk changes. Nothing is polled: it sleeps once, until the moment it is due, and ends.
     */
    suspend fun watch(
        owner: Owner,
        canSend: Boolean,
        say: (late: Boolean) -> Unit,
    ) {
        while (true) {
            val left = left(owner, canSend)
            say(left == 0L)
            if (left == null || left == 0L) return
            delay(left)
        }
    }

    /** The account was left: its trips' waits start over when it is back. */
    suspend fun forget(owner: Owner) {
        left(owner, canSend = false)
    }

    /**
     * Brings the kept starts in line with the trips as they are, and says how long until the first is due: zero when one is,
     * null when none waits. A store that fails says null: the note is a help, never a reason to crash.
     */
    private suspend fun left(
        owner: Owner,
        canSend: Boolean,
    ): Long? =
        try {
            if (owner == Owners.GUEST) null else countFrom(owner, canSend)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    private suspend fun countFrom(
        owner: Owner,
        canSend: Boolean,
    ): Long? {
        val now = clock.now()
        val kept = decode(walks.meta(owner, SINCE))
        val since =
            if (canSend) {
                walks
                    .walks(owner)
                    .filter { !it.running && !it.endSent && it.failed == null }
                    // A clock that was set back must not put a start in the future.
                    .associate { it.uuid to minOf(kept[it.uuid] ?: now, now) }
            } else {
                emptyMap()
            }
        if (since != kept) walks.putMeta(owner, SINCE, JSONObject(since).toString())
        val first = since.values.minOrNull() ?: return null
        return (first + LATE_MS - now).coerceAtLeast(0)
    }

    private fun decode(text: String?): Map<String, Long> {
        if (text == null) return emptyMap()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.optLong(it) }
    }

    companion object {
        /** Ten minutes (R46, the contract's choice). */
        const val LATE_MS = 10 * 60_000L

        /** The store's small answer for an owner: a JSON object of uuid to the start of its wait, UTC milliseconds. */
        private const val SINCE = "upload-waiting-since"
    }
}
