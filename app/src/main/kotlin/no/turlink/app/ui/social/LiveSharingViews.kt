package no.turlink.app.ui.social

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.follow.FollowState
import no.turlink.app.recording.LiveEnd
import no.turlink.app.social.Friendship
import no.turlink.app.sync.PlannedRoute
import no.turlink.app.sync.ShareBlock
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.ShareResult
import no.turlink.app.sync.SharingState
import no.turlink.app.ui.map.CloseCross
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.Unfolding
import java.util.Date

/** The person's own live sharing as the screens use it: where it stands, and what they can ask of it (D72). */
class OwnSharing(
    val state: StateFlow<SharingState>,
    /** The section was opened: the walk's first upload is made, so that it can be chosen for. */
    val prepare: () -> Unit,
    /** [uuid] is the walk the person was shown when they pressed. */
    val share: suspend (uuid: String, friends: List<Int>, all: Boolean) -> ShareResult,
    /** The server selects the friends whose map checked in recently, from precisely this list. */
    val shareOnline: suspend (uuid: String, friends: List<Int>) -> ShareResult,
    /** A null password is the explicit choice of a link anyone can use. */
    val shareLink: suspend (uuid: String, mask: Int, password: String?, route: PlannedRoute?) -> ShareResult,
    val stop: () -> Unit,
    /** The person has read why it stopped. */
    val dismiss: () -> Unit,
    /** Asks once how many have the link open. */
    val countViewers: suspend () -> Unit = {},
    /** The route that is followed, which a link can show. */
    val following: StateFlow<FollowState?> = MutableStateFlow(null),
)

/** What the button of the walk and the section say of [phase]: "shared" only while the server's answer covers the moment. */
@StringRes
internal fun sharingWords(
    phase: SharePhase,
    waits: Boolean = false,
): Int =
    when (phase) {
        SharePhase.OFF -> R.string.map_live_share
        SharePhase.SHARING -> R.string.map_live_sharing
        SharePhase.UNVERIFIED if waits -> R.string.map_live_lost
        SharePhase.STARTING, SharePhase.UNVERIFIED -> R.string.map_live_unverified
        SharePhase.STOPPING -> R.string.map_live_stopping
    }

/** Why a sharing stopped by itself. */
@StringRes
internal fun endedWords(why: LiveEnd): Int =
    when (why) {
        LiveEnd.ZONES -> R.string.map_live_ended_zones
        LiveEnd.LAPSED -> R.string.map_live_ended_lapsed
        LiveEnd.EXPIRED -> R.string.map_live_ended_expired
        LiveEnd.NOBODY -> R.string.map_live_ended_nobody
        LiveEnd.UPLOAD -> R.string.map_live_ended_upload
        LiveEnd.UNCONFIRMED -> R.string.map_live_ended_unconfirmed
        LiveEnd.FAILED -> R.string.map_live_ended_failed
    }

/** "The walk is no longer shared, because …", with its close button (`map-live-note`, `map-live-note-close`). */
@Composable
internal fun ShareEndedNote(
    why: LiveEnd,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().testTag("map-live-note"),
    ) {
        Row(Modifier.padding(start = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(endedWords(why)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Assertive },
            )
            CloseCross(stringResource(R.string.map_live_close), "map-live-note-close", onClose)
        }
    }
}

/**
 * The walk's sharing on the map, above the walk bar: `map-live-share` (which opens the friends screen, and says where the sharing
 * stands), `map-live-stop` beside it while there is a sharing to stop, and the note over them when it stopped by itself.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShareBar(
    state: SharingState,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** False while a route is followed (R27): the walk's sheet has the buttons, and the notes alone are over the map. */
    buttons: Boolean = true,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Unfolding(state.endedToTell) { Box(Modifier.padding(bottom = 6.dp)) { ShareEndedNote(it, onDismiss) } }
        Unfolding(state.earlierStopping) { Box(Modifier.padding(bottom = 6.dp)) { EarlierStopNote() } }
        if (!buttons) return@Column
        // Each has half of what is between them on both its sides, so that the two stay in the middle while one comes or goes.
        FlowRow(horizontalArrangement = Arrangement.Center, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.running) {
                val standing = state.phase != SharePhase.OFF
                FramedButton(
                    onClick = onOpen,
                    // Over the map it has a ground of its own, the raised one while somebody sees the walk.
                    ground = MaterialTheme.colorScheme.run { if (standing) primaryContainer else surface },
                    modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp).testTag("map-live-share"),
                ) {
                    Icon(
                        painterResource(if (standing) R.drawable.ic_web_users else R.drawable.ic_web_share_2),
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp).size(16.dp),
                    )
                    Text(
                        stringResource(sharingWords(state.phase, state.waits)),
                        modifier =
                            Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                    )
                }
            }
            MotionPane(
                state.phase != SharePhase.OFF,
                expandHorizontally(Motion.pane()) + Motion.fade(),
                shrinkHorizontally(Motion.pane()) + Motion.fadeAway(),
            ) { StopButton(onStop, Modifier.padding(horizontal = 4.dp).testTag("map-live-stop")) }
        }
    }
}

/** An earlier walk's Stop has no `204` yet and friends may still see it (`map-live-earlier`). It is repeated by itself. */
@Composable
private fun EarlierStopNote() {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("map-live-earlier"),
    ) {
        Text(
            stringResource(R.string.map_live_stopping_earlier),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** "Stop sharing", red as on the web. */
@Composable
private fun StopButton(
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MainButton(
        onClick = onStop,
        danger = true,
        modifier = modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.map_live_stop)) }
}

/** The people icon beside the walk's circle in full screen (`map-fullscreen-live`, R38). A sign, not a button. */
@Composable
internal fun LiveSharingSign(
    phase: SharePhase,
    modifier: Modifier = Modifier,
) {
    val words = stringResource(sharingWords(phase))
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(50),
        modifier = modifier.semantics { contentDescription = words }.testTag("map-fullscreen-live"),
    ) {
        Icon(
            painterResource(R.drawable.ic_web_users),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(3.dp).size(14.dp),
        )
    }
}

/** What a choice that did not end in "shared" says. */
@StringRes
internal fun resultWords(result: ShareResult): Int? =
    when (result) {
        // NEVER: the section's own line under it says why, from the walk's state.
        ShareResult.SHARED, ShareResult.NEVER -> null
        ShareResult.CHANGED -> R.string.friends_changed
        ShareResult.NOBODY_ONLINE -> R.string.friends_live_none_online
        ShareResult.OFFLINE -> R.string.friends_live_unavailable
        ShareResult.UNCONFIRMED -> R.string.map_live_ended_unconfirmed
        ShareResult.ROUTE -> R.string.friends_public_route_failed
        ShareResult.UNCHANGED -> R.string.friends_public_unchanged
        ShareResult.UNSETTLED -> R.string.friends_public_unsettled
        ShareResult.UNAVAILABLE, ShareResult.FAILED -> R.string.friends_live_failed
    }

@StringRes
private fun blockWords(block: ShareBlock): Int =
    when (block) {
        ShareBlock.UPLOAD -> R.string.friends_live_upload
        ShareBlock.NOT_UPLOADED -> R.string.friends_live_unavailable
        ShareBlock.NEVER -> R.string.friends_live_never
        ShareBlock.ZONES -> R.string.friends_live_zones
    }

/** One walk at a time. Switching between a link and friends requires a confirmed Stop so nobody stays in by accident. */
@Composable
internal fun ShareSection(
    state: SharingState,
    /** The accepted friends, in the list's order. Null while loading or unavailable. */
    friends: List<Friendship>?,
    sharing: OwnSharing,
) {
    val scope = rememberCoroutineScope()
    var way by rememberSaveable(state.uuid) { mutableStateOf(ShareWay.FRIENDS) }
    // Keep the choice through a failed request. Retrying must never silently create an unprotected link.
    var requiresPassword by rememberSaveable(state.uuid) { mutableStateOf(false) }
    var result by remember(state.uuid) { mutableStateOf<ShareResult?>(null) }
    val active = state.phase != SharePhase.OFF
    // A lost answer is settled by itself, also while the person is elsewhere: the walk's state says how it stands and how it ended.
    val told =
        when {
            state.changing && !state.working -> ShareResult.UNSETTLED
            result == null || result == ShareResult.UNSETTLED -> ShareResult.UNCHANGED.takeIf { state.unchanged }
            else -> result
        }

    Surface(
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("live-audience"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.map_live_share),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            state.endedToTell?.let { ShareEndedNote(it, sharing.dismiss) }
            if (state.earlierStopping) EarlierStopNote()
            // Keep Stop above even a long list of recipients. A decision in flight can still be cancelled.
            if (active || state.working) StopButton(sharing.stop, Modifier.fillMaxWidth().testTag("live-stop"))
            if (active) Standing(state, friends)
            if (state.running && !active) {
                // A link shows what is chosen for it, and says so itself.
                if (way == ShareWay.FRIENDS) {
                    Text(stringResource(R.string.friends_live_consent), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.friends_live_hide_ends), style = MaterialTheme.typography.bodyMedium)
            }
            told?.let(::resultWords)?.let {
                Text(
                    stringResource(it),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val block = state.block
            if (block != null) {
                Text(
                    stringResource(blockWords(block)),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (!state.running || state.uuid == null || state.phase == SharePhase.STOPPING || state.phase == SharePhase.STARTING) {
                return@Column
            }
            if (active) Text(stringResource(R.string.friends_live_switch), style = MaterialTheme.typography.bodySmall)
            if (state.publicLink) {
                if (state.phase == SharePhase.SHARING && block == null) {
                    LiveLinkActions(state, sharing)
                    LiveLinkSettings(state, sharing) { mask, route ->
                        result = null
                        scope.launch { result = sharing.shareLink(state.uuid, mask, null, route) }
                    }
                }
                return@Column
            }
            if (block != null || state.phase == SharePhase.UNVERIFIED) return@Column
            if (!active) {
                WayChoice(way, links = 0, friends = 0, tag = "live-way") {
                    way = it
                    result = null
                }
            }
            key(state.uuid) {
                Trading(if (active) ShareWay.FRIENDS else way) { choice ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (choice) {
                            ShareWay.LINK ->
                                LiveLinkForm(
                                    state.working,
                                    requiresPassword,
                                    plannedRoute(sharing),
                                    onProtected = { requiresPassword = it },
                                ) { mask, password, route ->
                                    scope.launch { result = sharing.shareLink(state.uuid, mask, password, route) }
                                }
                            ShareWay.FRIENDS ->
                                FriendAudience(state, friends, sharing, scope, onResult = { result = it })
                        }
                    }
                }
            }
        }
    }
}

/** The online snapshot and individual choices are mutually exclusive. A changed list invalidates either confirmation. */
@Composable
private fun FriendAudience(
    state: SharingState,
    friends: List<Friendship>?,
    sharing: OwnSharing,
    scope: CoroutineScope,
    onResult: (ShareResult?) -> Unit,
) {
    var chosen by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var all by rememberSaveable { mutableStateOf(false) }
    var online by rememberSaveable { mutableStateOf(false) }
    var seen by rememberSaveable { mutableStateOf<List<Int>?>(null) }
    if (friends == null) return
    val ids = friends.map { it.id }
    if (ids != seen) {
        if (seen != null && (chosen.isNotEmpty() || online)) onResult(ShareResult.CHANGED)
        chosen = emptyList()
        all = false
        online = false
        seen = ids
    }
    if (friends.isEmpty()) {
        Text(stringResource(R.string.friends_empty))
        return
    }
    if (state.phase == SharePhase.SHARING) {
        Text(stringResource(R.string.friends_live_replace), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.friends_live_consent), style = MaterialTheme.typography.bodyMedium)
    }
    Choice(stringResource(R.string.friends_live_online_now), "live-online", online) {
        online = it
        all = false
        chosen = emptyList()
        onResult(null)
    }
    if (online) {
        Text(stringResource(R.string.friends_live_online_info), style = MaterialTheme.typography.bodyMedium)
    } else {
        Choice(stringResource(R.string.friends_live_all), "live-all", all) {
            all = it
            onResult(null)
            chosen = if (it) ids else emptyList()
        }
        friends.forEach { friend ->
            val label = stringResource(R.string.share_sheet_friend_one, friend.name, friend.username)
            Choice(label, "live-friend-${friend.id}", friend.id in chosen) { on ->
                all = false
                onResult(null)
                chosen = if (on) chosen + friend.id else chosen - friend.id
            }
        }
    }
    MainButton(
        onClick = {
            val walk = state.uuid ?: return@MainButton
            val who = chosen
            val everyone = all
            val now = online
            scope.launch {
                val answer = if (now) sharing.shareOnline(walk, ids) else sharing.share(walk, who, everyone)
                onResult(answer)
                if (answer == ShareResult.SHARED) {
                    chosen = emptyList()
                    all = false
                    online = false
                }
            }
        },
        enabled = (chosen.isNotEmpty() || online) && !state.working,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("live-confirm"),
    ) { Text(stringResource(R.string.friends_live_confirm)) }
}

/** Where the sharing stands, who sees the walk, and until when. */
@Composable
private fun Standing(
    state: SharingState,
    friends: List<Friendship>?,
) {
    Text(
        stringResource(sharingWords(state.phase, state.waits)),
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    // Who follows the link is told the same. After a Stop with no network it is what the person has to know.
    if (state.waits && state.phase == SharePhase.UNVERIFIED) Text(stringResource(R.string.friends_public_waiting))
    if (state.waits && state.phase == SharePhase.STOPPING) Text(stringResource(R.string.friends_public_stopping))
    if (friends != null) {
        state.audience.forEach { person ->
            val friend = friends.firstOrNull { it.id == person.id }
            // Somebody who sees the walk and is not on the list read is never left out silently.
            val label =
                friend?.let { stringResource(R.string.share_sheet_friend_one, it.name, it.username) }
                    ?: stringResource(R.string.friends_live_failed)
            Text(if (person.pending) "$label · ${stringResource(R.string.friends_live_pending)}" else label)
        }
    }
    state.untilMs?.let {
        val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(it))
        Text(stringResource(R.string.friends_live_until, time), style = MaterialTheme.typography.bodySmall)
    }
}

/** One live sharing option with a full-width touch target. */
@Composable
internal fun Choice(
    label: String,
    tag: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
                .testTag(tag),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label, modifier = Modifier.padding(start = 12.dp).alpha(if (enabled) 1f else 0.5f))
    }
}
