package no.turlink.app.ui.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.links.browserIntent
import no.turlink.app.links.opened
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.sync.LiveLinkParts
import no.turlink.app.sync.LiveSharing
import no.turlink.app.sync.PlannedRoute
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.SharingState
import no.turlink.app.sync.validLivePassword
import no.turlink.app.ui.account.AccountField
import no.turlink.app.ui.account.FieldKind
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Unfolding

/** The choices in the website's order, each with its test tag. */
private val linkChoices =
    listOf(
        Triple(LiveLinkParts.TRAIL, R.string.friends_public_path, "live-public-path"),
        Triple(LiveLinkParts.POSITION, R.string.friends_public_position, "live-public-position"),
        Triple(LiveLinkParts.SUMMARY, R.string.friends_public_stats, "live-public-stats"),
        Triple(LiveLinkParts.GRAPHS, R.string.friends_public_graphs, "live-public-graphs"),
        Triple(LiveLinkParts.NAME, R.string.friends_public_name, "live-public-name"),
        Triple(LiveLinkParts.USERNAME, R.string.friends_public_username, "live-public-username"),
        Triple(LiveLinkParts.PICTURE, R.string.friends_public_card, "live-public-card"),
    )

/** The route that is followed now, when it is the person's to show. */
@Composable
internal fun plannedRoute(sharing: OwnSharing): PlannedRoute? {
    val followed by sharing.following.collectAsState()
    val own = followed?.takeIf { it.mayShow } ?: return null
    return remember(own.uuid, own.segments) { PlannedRoute(own.uuid, own.segments) }
}

/** What the link is to show: nothing is chosen for the person, and what they chose is said in one line (`live-public-preview`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkChoices(
    mask: Int,
    route: Boolean,
    protected: Boolean,
    routeOffered: Boolean,
    onChange: (mask: Int, route: Boolean) -> Unit,
) {
    fun set(
        next: Int,
        withRoute: Boolean = route,
    ) = onChange(LiveLinkParts.settled(next, protected), withRoute)

    Column(Modifier.fillMaxWidth()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FramedButton(
                onClick = { set(LiveLinkParts.all(protected), routeOffered) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("live-public-all"),
            ) { Text(stringResource(R.string.friends_public_all)) }
            FramedButton(
                onClick = { set(0, false) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("live-public-none"),
            ) { Text(stringResource(R.string.friends_public_none)) }
        }
        linkChoices.forEachIndexed { i, (bit, label, tag) ->
            if (i > 0) HorizontalDivider()
            // The picture is of the trail, and anybody could see it without the password.
            val offered = bit != LiveLinkParts.PICTURE || (!protected && mask and LiveLinkParts.TRAIL != 0)
            Choice(stringResource(label), tag, mask and bit != 0, offered) { on -> set(if (on) mask or bit else mask and bit.inv()) }
        }
        Unfolding(mask and LiveLinkParts.PICTURE != 0) {
            Text(stringResource(R.string.friends_public_card_note), style = MaterialTheme.typography.bodySmall)
        }
        Unfolding(routeOffered) {
            Column {
                HorizontalDivider()
                Choice(stringResource(R.string.friends_public_route), "live-public-route", route) { set(mask, it) }
            }
        }
        Unfolding(route) { Text(stringResource(R.string.friends_public_route_info), style = MaterialTheme.typography.bodySmall) }
        Column(Modifier.padding(top = 8.dp).testTag("live-public-preview").semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(R.string.friends_public_preview), fontWeight = FontWeight.Bold)
            Text(shownWords(mask, route), modifier = Modifier.testTag("live-public-shown"))
        }
    }
}

@Composable
private fun shownWords(
    mask: Int,
    route: Boolean,
): String {
    val chosen = linkChoices.filter { (bit, _, _) -> mask and bit != 0 }.map { (_, label, _) -> stringResource(label) }
    return (chosen + listOfNotNull(if (route) stringResource(R.string.friends_public_route) else null)).joinToString(" · ")
}

/** A password is transient. Restoring a protected choice after rotation requires a fresh password. */
@Composable
internal fun LiveLinkForm(
    working: Boolean,
    requiresPassword: Boolean,
    planned: PlannedRoute?,
    onProtected: (Boolean) -> Unit,
    onCreate: (mask: Int, password: String?, route: PlannedRoute?) -> Unit,
) {
    val focus = LocalFocusManager.current
    var password by remember { mutableStateOf("") }
    var mask by rememberSaveable { mutableIntStateOf(0) }
    // Which route was chosen, so that another one followed later is not shared for it.
    var routeId by rememberSaveable { mutableStateOf<String?>(null) }
    val route = planned?.takeIf { it.id == routeId }
    Column(Modifier.fillMaxWidth().testTag("live-public"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.friends_public_info), style = MaterialTheme.typography.bodyMedium)
        LinkChoices(mask, route != null, requiresPassword, planned != null) { next, withRoute ->
            mask = next
            routeId = if (withRoute) planned?.id else null
        }
        Choice(stringResource(R.string.friends_public_protected), "live-public-protected", requiresPassword) {
            password = ""
            mask = LiveLinkParts.settled(mask, it)
            onProtected(it)
        }
        if (requiresPassword) {
            AccountField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(R.string.friends_public_password),
                tag = "live-public-password",
                kind = FieldKind.Password,
                last = true,
                onDone = { focus.clearFocus() },
            )
            Text(stringResource(R.string.friends_public_password_help), style = MaterialTheme.typography.bodySmall)
        }
        MainButton(
            onClick = {
                focus.clearFocus()
                onCreate(mask, if (requiresPassword) password else null, route)
                password = ""
            },
            enabled = !working && LiveLinkParts.valid(mask, requiresPassword) && (!requiresPassword || validLivePassword(password)),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("live-public-confirm"),
        ) { Text(stringResource(R.string.friends_public_create)) }
    }
}

/**
 * What the link shows now, and for an open one the way to change it under the same address (`live-public-settings`). Saving also
 * brings back an address that this phone has lost.
 */
@Composable
internal fun LiveLinkSettings(
    state: SharingState,
    sharing: OwnSharing,
    onSave: (mask: Int, route: PlannedRoute?) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.friends_public_preview), fontWeight = FontWeight.Bold)
        Text(shownWords(state.linkMask, state.linkRoute), modifier = Modifier.testTag("live-public-now"))
        if (state.protectedLink) {
            Text(stringResource(R.string.friends_public_locked), style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        val planned = plannedRoute(sharing)
        // What the link shows moved on: a choice made for what it showed before is not kept.
        var open by rememberSaveable(state.uuid, state.linkMask, state.linkRoute) { mutableStateOf(false) }
        var mask by rememberSaveable(state.uuid, state.linkMask, state.linkRoute) { mutableIntStateOf(state.linkMask) }
        var routeId by rememberSaveable(state.uuid, state.linkMask, state.linkRoute, state.linkRouteId) {
            mutableStateOf(state.linkRouteId)
        }
        val route = planned?.takeIf { it.id == routeId }
        FramedButton(
            onClick = { open = !open },
            modifier = Modifier.heightIn(min = 48.dp).testTag("live-public-settings"),
        ) { Text(stringResource(R.string.friends_public_settings)) }
        Unfolding(open) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkChoices(mask, route != null, protected = false, routeOffered = planned != null) { next, withRoute ->
                    mask = next
                    routeId = if (withRoute) planned?.id else null
                }
                if (state.linkRoute && route == null) {
                    Text(stringResource(R.string.friends_public_route_remove), style = MaterialTheme.typography.bodySmall)
                }
                MainButton(
                    onClick = { onSave(mask, route) },
                    enabled = !state.working && !state.changing && LiveLinkParts.valid(mask, protected = false),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("live-public-save"),
                ) { Text(stringResource(R.string.friends_public_save)) }
            }
        }
    }
}

/** Only the link goes to the chosen app or to the sensitive clipboard. Keep the code out of visible and saved text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveLinkActions(
    state: SharingState,
    sharing: OwnSharing,
) {
    val link = state.link
    val context = LocalContext.current
    val title = stringResource(R.string.share_sheet_chooser)
    val label = stringResource(R.string.share_sheet_url)
    var notice by remember(link) { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxWidth().testTag("live-public"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(if (state.protectedLink) R.string.friends_public_private_active else R.string.friends_public_active))
        LaunchedEffect(state.uuid) {
            while (true) {
                sharing.countViewers()
                delay(LiveSharing.VIEWERS_EVERY_MS)
            }
        }
        // The line is there before the count is: the choices under it must never move away from under a finger.
        Text(
            stringResource(R.string.friends_public_viewers, state.viewers?.toString() ?: "–"),
            modifier = Modifier.testTag("live-public-viewers"),
        )
        if (link == null) {
            val words = if (state.protectedLink) R.string.friends_public_lost else R.string.friends_public_recover
            Text(stringResource(words), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }

        // Stop, expiry or a change of account can land between the last frame and a tap.
        fun currentUrl(): String? {
            val now = sharing.state.value
            if (!now.running || now.block != null || now.phase != SharePhase.SHARING) return null
            if (now.uuid != state.uuid || now.link !== link || !now.publicLink || now.protectedLink != state.protectedLink) return null
            return ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL) + link.path
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FramedButton(
                onClick = {
                    val url = currentUrl() ?: return@FramedButton
                    notice = if (LinkActions.send(context, url, title)) null else R.string.friends_public_error
                },
                modifier = Modifier.heightIn(min = 52.dp).testTag("live-public-share"),
            ) { Text(stringResource(R.string.share_sheet_send)) }
            FramedButton(
                onClick = {
                    val url = currentUrl() ?: return@FramedButton
                    notice = if (LinkActions.copy(context, url, label)) R.string.share_sheet_copied else R.string.friends_public_error
                },
                modifier = Modifier.heightIn(min = 52.dp).testTag("live-public-copy"),
            ) { Text(stringResource(R.string.share_sheet_copy)) }
            FramedButton(
                onClick = {
                    val url = currentUrl() ?: return@FramedButton
                    notice = if (context.opened(browserIntent(url))) null else R.string.friends_public_error
                },
                modifier = Modifier.heightIn(min = 52.dp).testTag("live-public-open"),
            ) { Text(stringResource(R.string.friends_public_open)) }
        }
        notice?.let {
            Text(
                stringResource(it),
                modifier = Modifier.testTag("live-public-notice").semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (it ==
                R.string.share_sheet_copied
            ) {
                Text(stringResource(R.string.share_sheet_copy_note), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
