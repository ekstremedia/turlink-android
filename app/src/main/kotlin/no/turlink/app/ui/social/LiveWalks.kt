package no.turlink.app.ui.social

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.social.Friendship
import no.turlink.app.social.FriendshipState
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.LiveState
import no.turlink.app.social.STALE_AFTER_S
import no.turlink.app.ui.map.FriendCard
import no.turlink.app.ui.theme.FramedButton
import kotlin.math.max
import kotlin.math.min

/**
 * Tells [live] whether something on screen shows friends' walks: [shown] names the screen, and the activity must be started. So
 * nothing is asked behind another screen, in the background or with the screen off, and what was read goes then (D70). A rotation
 * is no leaving.
 */
@Composable
fun FriendsInSight(
    live: LiveFriends,
    shown: Boolean,
) = InSight(live, shown, live::use)

/**
 * Tells [model], by [use], whether something on screen shows what it reads: [shown] names the screen, and the activity must be
 * started. A rotation is no leaving.
 */
@Composable
internal fun InSight(
    model: Any,
    shown: Boolean,
    use: (Boolean) -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    LaunchedEffect(model, owner, shown) {
        if (!shown) {
            use(false)
            return@LaunchedEffect
        }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            use(true)
            try {
                awaitCancellation()
            } finally {
                if (activity?.isChangingConfigurations != true) use(false)
            }
        }
    }
}

/** How many seconds old a position is: [ageMs] old when it was asked for at [askedMs], counted on each second while it shows. */
@Composable
internal fun rememberAgeS(
    ageMs: Long,
    askedMs: Long,
    clock: () -> Long = SystemClock::elapsedRealtime,
): Long {
    fun read() = (ageMs + max(0, clock() - askedMs)) / 1000
    var age by remember(ageMs, askedMs) { mutableLongStateOf(read()) }
    LaunchedEffect(ageMs, askedMs) {
        while (true) {
            age = read()
            delay(1000)
        }
    }
    return age
}

/** "{seconds} s ago", or from 45 seconds "Last seen {seconds} s ago". */
@Composable
private fun ageWords(seconds: Long): String {
    val words = if (seconds >= STALE_AFTER_S) R.string.map_live_stale else R.string.map_live_age
    return stringResource(words, seconds.toInt())
}

/** A friend's card over their dot (`live-friend-card`): the name, and how old the position is. A tap closes it, as the dot does. */
@Composable
internal fun FriendCardView(
    card: FriendCard,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val widest = min(220f, LocalConfiguration.current.screenWidthDp * 0.65f).dp
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(10.dp),
        shadowElevation = 4.dp,
        modifier = modifier.widthIn(max = widest),
    ) {
        Column(
            Modifier
                .clickable(onClick = onClose)
                .testTag("live-friend-card")
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(card.name, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 17.sp)
            Text(
                ageWords(rememberAgeS(card.ageMs, card.askedMs)),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** A walk hidden on this phone, named from the friendship it came through; no place of it is kept. */
private data class Hidden(
    val source: String,
    val name: String,
    val username: String,
)

/**
 * "Friends out walking" (`live-walks`), the web's section of its Friends panel: a row per walk that is shared now, with Show on map
 * and Hide, and one per walk hidden here. There only when there is something to say.
 */
@Composable
internal fun LiveWalksSection(
    state: LiveState,
    friendships: List<Friendship>,
    onShow: (source: String) -> Unit,
    onHide: (source: String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hidden =
        state.hidden.mapNotNull { (source, grant) ->
            friendships
                .firstOrNull { it.id.toLong() == grant.friendshipId && it.state == FriendshipState.ACCEPTED }
                ?.takeIf { state.walks.none { walk -> walk.grant.source == source } }
                ?.let { Hidden(source, it.name, it.username) }
        }
    if (state.walks.isEmpty() && !state.failed && hidden.isEmpty()) return
    Surface(
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().testTag("live-walks"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.friends_live_walks),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (state.walks.isNotEmpty() && !state.canShow) {
                Text(stringResource(R.string.friends_live_deferred), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (state.failed) {
                Text(stringResource(R.string.friends_live_failed), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LiveButton(stringResource(R.string.account_retry), null, "live-retry", onClick = onRetry)
            }
            var first = true
            state.walks.forEach { walk ->
                key(walk.grant.source) {
                    if (!first) HorizontalDivider()
                    first = false
                    val age = walk.position?.let { walk.serverMs - it.takenMs }
                    val words =
                        if (age == null) {
                            stringResource(R.string.friends_live_missing)
                        } else {
                            ageWords(rememberAgeS(max(0, age), walk.askedMs))
                        }
                    val open = state.focused?.sameWalk(walk.grant) == true
                    val show = stringResource(if (open) R.string.friends_live_recenter else R.string.friends_live_show)
                    val hide = stringResource(R.string.friends_live_hide)
                    WalkRow(walk.name, words) {
                        LiveButton(
                            show,
                            "$show ${walk.name} @${walk.username}",
                            "live-show",
                            icon = true,
                            enabled = walk.position != null && state.canShow,
                        ) { onShow(walk.grant.source) }
                        LiveButton(hide, "$hide ${walk.name} @${walk.username}", "live-hide") { onHide(walk.grant.source) }
                    }
                }
            }
            hidden.forEach { choice ->
                key(choice.source) {
                    if (!first) HorizontalDivider()
                    first = false
                    val show = stringResource(R.string.friends_live_show)
                    WalkRow(choice.name, "@${choice.username}") {
                        LiveButton(show, "$show ${choice.name} @${choice.username}", "live-show", enabled = state.canShow) {
                            onShow(choice.source)
                        }
                    }
                }
            }
        }
    }
}

/** A name with a line under it, and its buttons, which go under each other where the words are large. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WalkRow(
    name: String,
    line: String,
    buttons: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, fontWeight = FontWeight.Bold)
        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
    }
}

@Composable
private fun LiveButton(
    text: String,
    spoken: String?,
    tag: String,
    icon: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // The web's outline button: ink text and the stronger edge, so that one that can be pressed does not look switched off.
    val ink = MaterialTheme.colorScheme.onSurface
    FramedButton(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .semantics { if (spoken != null) contentDescription = spoken }
                .testTag(tag),
    ) {
        // The locate symbol before "Show on map", as on the web.
        if (icon) {
            Icon(painterResource(R.drawable.ic_web_locate), contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text)
    }
}
