package no.turlink.app.recording

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which of the person's own trips are drawn on the map ("Mine spor", D48): [all] of them or none, and what was chosen for single ones
 * ([choices], by trip). A trip nobody chose for follows [all], so a new one shows when the others do.
 */
data class TrackVisibility(
    val all: Boolean,
    val choices: Map<String, Boolean> = emptyMap(),
) {
    fun shows(uuid: String): Boolean = choices[uuid] ?: all

    /** Whether any trip can be on the map: nothing is asked of the server for lines nobody wants to see. */
    val any: Boolean get() = all || choices.containsValue(true)
}

/**
 * The choices for single trips, kept on this device for each owner: another account's trips are not touched by a choice made in this
 * one. They never go to the server. They are uuids of trips, so they go with the account ([forget]) and with "Remove everything".
 */
interface TrackChoicesStore {
    val choices: StateFlow<Map<Owner, Map<String, Boolean>>>

    /** Shows or hides one trip of [owner], whatever the others do. */
    fun choose(
        owner: Owner,
        uuid: String,
        shown: Boolean,
    )

    /** One trip is gone: its choice is not kept. */
    fun forgetTrip(
        owner: Owner,
        uuid: String,
    )

    /** Show all, hide all, or a deleted account: no single choice of [owner] is left. */
    fun forget(owner: Owner)
}

/** What every [TrackChoicesStore] does with a choice; [keep] is where it goes. */
abstract class TrackChoicesHolder(
    initial: Map<Owner, Map<String, Boolean>> = emptyMap(),
) : TrackChoicesStore {
    private val mutable = MutableStateFlow(initial)
    override val choices: StateFlow<Map<Owner, Map<String, Boolean>>> = mutable.asStateFlow()

    /** Keeps all of [owner]'s choices as they are now; none is nothing to keep. */
    protected abstract fun keep(
        owner: Owner,
        choices: Map<String, Boolean>,
    )

    private fun change(
        owner: Owner,
        next: (Map<String, Boolean>) -> Map<String, Boolean>,
    ) {
        synchronized(this) {
            val now = mutable.value[owner].orEmpty()
            val then = next(now)
            if (then == now) return
            keep(owner, then)
            mutable.value = if (then.isEmpty()) mutable.value - owner else mutable.value + (owner to then)
        }
    }

    override fun choose(
        owner: Owner,
        uuid: String,
        shown: Boolean,
    ) = change(owner) { it + (uuid to shown) }

    override fun forgetTrip(
        owner: Owner,
        uuid: String,
    ) = change(owner) { it - uuid }

    override fun forget(owner: Owner) = change(owner) { emptyMap() }
}

/** [TrackChoicesStore] in preferences of its own: one set for each owner, a trip with `+` before it when shown and `-` when hidden. */
class PreferencesTrackChoices(
    private val preferences: SharedPreferences,
) : TrackChoicesHolder(read(preferences)) {
    override fun keep(
        owner: Owner,
        choices: Map<String, Boolean>,
    ) = preferences.edit(commit = true) {
        if (choices.isEmpty()) {
            remove(owner)
        } else {
            putStringSet(owner, choices.map { (uuid, shown) -> (if (shown) SHOWN else HIDDEN) + uuid }.toSet())
        }
    }

    companion object {
        const val PREFS_NAME = "turlink_track_choices"
        private const val SHOWN = "+"
        private const val HIDDEN = "-"

        /** What is kept; an entry that is not one of ours is left out, never a crash. */
        private fun read(preferences: SharedPreferences): Map<Owner, Map<String, Boolean>> =
            preferences.all
                .mapNotNull { (owner, kept) ->
                    val choices =
                        (kept as? Set<*>)
                            .orEmpty()
                            .filterIsInstance<String>()
                            .filter { it.startsWith(SHOWN) || it.startsWith(HIDDEN) }
                            .associate { it.drop(1) to it.startsWith(SHOWN) }
                    if (choices.isEmpty()) null else owner to choices
                }.toMap()
    }
}

/** [TrackChoicesStore] in memory: what a graph that was given none has. */
class MemoryTrackChoices(
    initial: Map<Owner, Map<String, Boolean>> = emptyMap(),
) : TrackChoicesHolder(initial) {
    override fun keep(
        owner: Owner,
        choices: Map<String, Boolean>,
    ) = Unit
}
