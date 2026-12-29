package no.turlink.app.follow

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint

/** What a person may want of the route they follow (R27). */
sealed interface FollowAsk {
    /** A goal, or with null none. */
    data class Aim(
        val goal: Guide.Goal?,
    ) : FollowAsk

    /** A press on the route: the goal is that place on it. */
    data class AimNear(
        val at: LonLatPoint,
    ) : FollowAsk

    /** "Tell me if I leave the route". */
    data class Tell(
        val on: Boolean,
    ) : FollowAsk
}

/**
 * The meeting place of the follow service and the screens (as `RecordingHost` is the recording's): the service puts the state of the
 * route being followed here after every fix, and the map draws the route and the follow bar from it. Null while nothing is followed.
 * It lives as long as the process; after a kill the sticky service is started again by the system and takes the route the device still
 * flags as followed (D35), which puts the state here again.
 */
object FollowHost {
    private val current = MutableStateFlow<FollowState?>(null)

    /** The route being followed, with how far it has got. */
    val state: StateFlow<FollowState?> = current.asStateFlow()

    /**
     * Whose route [state] is. The service and its route outlive the screen, so a screen that opens later asks here whether the
     * account it finds signed in is the one that follows.
     */
    @Volatile
    var owner: Owner = Owners.GUEST
        internal set

    /** A name the person gave the route being followed while it runs: the service's next fix does not take it back. */
    @Volatile
    private var renamed: Pair<String, String>? = null

    internal fun set(state: FollowState?) {
        val rename = renamed
        current.value = if (state != null && rename != null && rename.first == state.uuid) state.copy(name = rename.second) else state
    }

    /** The trip [uuid] was renamed: the bar says [name] at once, and at every fix after it. */
    fun rename(
        uuid: String,
        name: String,
    ) {
        renamed = uuid to name
        current.value = current.value?.takeIf { it.uuid == uuid }?.copy(name = name) ?: current.value
    }

    /** What the person asks of the route that is followed, from its sheet or the map. */
    private val asked = MutableSharedFlow<FollowAsk>(extraBufferCapacity = 4)
    internal val asks: SharedFlow<FollowAsk> = asked.asSharedFlow()

    /** Asks the service that follows; nothing hears it when nothing is followed. */
    fun ask(what: FollowAsk) {
        asked.tryEmit(what)
    }

    private val stops = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * The person pressed Stop in the notification, which only the service hears of. Not said of the app's own ending of a follow
     * ([FollowService.stop]).
     */
    internal val personStops: SharedFlow<Unit> = stops.asSharedFlow()

    internal fun stoppedByPerson() {
        stops.tryEmit(Unit)
    }

    /** What the service decided last that the screen should say once ("back on the route"): a counter that moves at each. */
    private val noted = MutableStateFlow<FollowEvent?>(null)

    /** The latest event of the walk, for the screen's note; it moves on at each event. */
    val lastEvent: StateFlow<FollowEvent?> = noted.asStateFlow()

    internal fun emit(event: FollowEvent) {
        // A new instance of the same event must still be seen: the screen compares the state's counts, not this value, for "again".
        noted.value = event
    }

    internal fun clear() {
        renamed = null
        current.value = null
        owner = Owners.GUEST
        noted.value = null
    }
}
