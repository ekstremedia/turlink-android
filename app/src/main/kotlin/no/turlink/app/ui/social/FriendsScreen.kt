package no.turlink.app.ui.social

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.social.Blocked
import no.turlink.app.social.Direction
import no.turlink.app.social.FriendAction
import no.turlink.app.social.FriendActions
import no.turlink.app.social.FriendsFocus
import no.turlink.app.social.FriendsFocusRules
import no.turlink.app.social.FriendsModel
import no.turlink.app.social.FriendsNotice
import no.turlink.app.social.FriendsStatus
import no.turlink.app.social.Friendship
import no.turlink.app.social.FriendshipState
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.Outcome
import no.turlink.app.social.RecentActivity
import no.turlink.app.sync.SharePhase
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.AccountField
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.BackArrow
import no.turlink.app.ui.account.FieldKind
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.DialogAnswer
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.KeptRows
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.wordsAtEnd
import no.turlink.app.ui.theme.wordsAtStart

/** A press that waits for an answer to "Are you sure?": Remove and Block end what the two shared, so they ask first. */
private data class Pending(
    val action: FriendAction,
    val friendship: Friendship,
)

/**
 * The friends and blocks screen (`friends-page`, `docs/map-screen.md`, "As built on Android"): add by exact username,
 * the requests that came and went, the friends, the blocks. **One lookup and one refusal**: the form says the same words for every name
 * that cannot be asked, and nothing here can tell why. Remove and Block ask first; Block is only on a request that came and on a friend.
 */
@Composable
fun FriendsScreen(
    model: FriendsModel,
    /** Where a press runs: it outlives the screen, so that a turned phone does not lose the answer. */
    presses: CoroutineScope,
    onBack: () -> Unit,
    onSignedOut: () -> Unit,
    /** Friends' live walks, the screen's first section (D70). */
    live: LiveFriends? = null,
    /** "Show on map" was done: the map is what is to be seen. */
    onShown: () -> Unit = {},
    /** Sharing one's own walk, the first section while a walk is recorded or paused (D72). */
    sharing: OwnSharing? = null,
    /** What others did, the screen's last section (D73). */
    recent: RecentActivity? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    // Like the friends' walks below: never an old word of who can see the person.
    val shared = sharing?.state?.collectAsState()
    LaunchedEffect(shared?.value?.uuid) { if (shared?.value?.running == true) sharing.prepare() }
    val scope = rememberCoroutineScope()
    // Not held back by the lifecycle: what may no longer be shown is gone before the screen is seen again.
    val walks = live?.state?.collectAsState()
    val activity = recent?.state?.collectAsState()
    var username by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pending?>(null) }
    val noticeFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }

    // A press that ended in "signed out" sends the person to sign in; the screen itself holds nothing of the account to lose. The add
    // form's own refusal is said at the field, so the field gets the focus back (the rest is said on the status line, which takes it).
    fun settle(outcome: Outcome) {
        if (outcome == Outcome.SIGNED_OUT) onSignedOut()
        if (FriendsFocusRules.after(outcome) == FriendsFocus.ADD_FIELD) fieldFocus.requestFocusIfAttached()
    }

    /** Sends a press. [then] is for the screen that was pressed: one that was turned or left meanwhile has nothing to settle. */
    fun press(
        request: suspend () -> Outcome,
        then: (Outcome) -> Unit = ::settle,
    ) {
        val answer =
            presses.async {
                request().also {
                    // It may have retired an entry, or made one (a lost reply to a crossed request too).
                    if (it == Outcome.DONE || it == Outcome.FAILED) recent?.reload()
                }
            }
        scope.launch { then(answer.await()) }
    }

    fun add() =
        press({ model.ask(username) }) {
            if (it == Outcome.DONE) username = ""
            settle(it)
        }
    // The model is kept across a rotation, so what was read is not asked for again; a screen opened anew has a fresh model.
    LaunchedEffect(model) { if (model.state.value.status != FriendsStatus.READY) model.load() }
    BackHandler(onBack = onBack)
    // Names of people and the requests between them: out of the recents.
    SecureWindow()

    TurLinkForestTheme {
        Surface(modifier = Modifier.fillMaxSize().testTag("friends-page"), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(PageGap),
            ) {
                BackArrow("friends-back", onBack)
                AccountHeading(title = stringResource(R.string.friends_title), tag = "friends-title")
                Text(stringResource(R.string.friends_explain), modifier = Modifier.testTag("friends-explain"))

                // What comes and goes here brings its own room, so that nothing takes a step.
                Column {
                    val mine = shared?.value?.takeIf { it.running || it.sign != SharePhase.OFF || it.endedToTell != null }
                    Unfolding(mine.takeIf { sharing != null }) { own ->
                        Box(Modifier.padding(bottom = PageGap)) {
                            ShareSection(
                                state = own,
                                friends =
                                    state.friendships
                                        .filter { it.state == FriendshipState.ACCEPTED }
                                        .takeIf { state.status == FriendsStatus.READY },
                                sharing = checkNotNull(sharing),
                            )
                        }
                    }
                    if (live != null && walks != null) {
                        LiveWalksSection(
                            state = walks.value,
                            friendships = state.friendships,
                            onShow = { source -> scope.launch { if (live.show(source)) onShown() } },
                            onHide = live::hide,
                            onRetry = live::retry,
                            modifier = Modifier.padding(bottom = PageGap),
                        )
                    }
                    AccountField(
                        value = username,
                        onValueChange = { username = it },
                        label = stringResource(R.string.friends_add_label),
                        tag = "friends-add-field",
                        modifier = Modifier.focusRequester(fieldFocus),
                        kind = FieldKind.Username,
                        last = true,
                        onDone = ::add,
                    )
                    Unfolding(state.error) { key ->
                        Text(
                            stringResource(SocialText.fieldError(key)),
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier.padding(top = 6.dp).testTag("friends-error").semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                Column {
                    FramedButton(
                        // Never disabled while a request is out (a disabled button drops the focus): the model ignores a second press.
                        onClick = ::add,
                        modifier = Modifier.accountButton().testTag("friends-add"),
                    ) { Text(stringResource(R.string.friends_add)) }

                    // The status line is focusable: once the pressed button is gone with its row, the focus lands here, never nowhere.
                    Unfolding(state.notice) { notice ->
                        LaunchedEffect(notice) { noticeFocus.requestFocusIfAttached() }
                        NoticeLine(notice, Modifier.padding(top = PageGap).focusRequester(noticeFocus).focusable())
                    }

                    Trading(state.status) { status ->
                        Column {
                            when (status) {
                                FriendsStatus.LOADING ->
                                    Text(
                                        stringResource(R.string.friends_loading),
                                        modifier = Modifier.padding(top = PageGap).testTag("friends-loading"),
                                    )
                                FriendsStatus.FAILED -> {
                                    Text(
                                        stringResource(R.string.friends_load_failed),
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(vertical = PageGap).testTag("friends-load-failed"),
                                    )
                                    FramedButton(
                                        // As the web: "Refresh list" reads the activity again with the lists.
                                        onClick = {
                                            recent?.reload()
                                            scope.launch { model.load() }
                                        },
                                        modifier = Modifier.accountButton().testTag("friends-retry"),
                                    ) { Text(stringResource(R.string.account_retry)) }
                                }
                                FriendsStatus.READY -> {
                                    val pendingOnes = state.friendships.filter { it.state == FriendshipState.PENDING }
                                    val incoming = pendingOnes.filter { it.direction == Direction.INCOMING }
                                    val outgoing = pendingOnes.filter { it.direction == Direction.OUTGOING }
                                    val friends = state.friendships.filter { it.state == FriendshipState.ACCEPTED }
                                    val row: @Composable (Friendship) -> Unit = {
                                        PersonRow(it, model, { request -> press(request) }) { p -> pending = p }
                                    }
                                    Section(R.string.friends_requests_in, "friends-requests-in", incoming, row)
                                    Section(R.string.friends_requests_out, "friends-requests-out", outgoing, row)
                                    Section(R.string.friends_list, "friends-list", friends, row)
                                    Unfolding(state.friendships.isEmpty()) {
                                        Text(
                                            stringResource(R.string.friends_empty),
                                            modifier = Modifier.padding(top = PageGap).testTag("friends-empty"),
                                        )
                                    }
                                    Unfolding(state.blocks.takeIf { it.isNotEmpty() }) { blocks ->
                                        BlockedSection(blocks) { block -> press({ model.unblock(block) }) }
                                    }
                                    // As the web: once the lists are read.
                                    if (recent != null && activity != null) {
                                        Column(Modifier.padding(top = PageGap), verticalArrangement = Arrangement.spacedBy(PageGap)) {
                                            ActivitySection(
                                                state = activity.value,
                                                onMark = recent::mark,
                                                onMore = recent::more,
                                                onRetry = recent::retry,
                                                onEmptyFocus = { fieldFocus.requestFocusIfAttached() },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                // Outside the branches above: it is there before its words are, which come once the lists are read.
                if (activity != null) ActivityAnnouncement(activity.value.announced.takeIf { state.status == FriendsStatus.READY })
            }
        }
        // A dialog is a window of its own: a screen on its way out takes it along at once.
        pending?.takeIf { LocalInFront.current }?.let { ask ->
            ConfirmDialog(
                ask,
                working = state.working,
                onYes = {
                    press({ if (ask.action == FriendAction.BLOCK) model.block(ask.friendship) else model.end(ask.friendship) }) {
                        pending = null
                        settle(it)
                    }
                },
                onNo = { pending = null },
            )
        }
    }
}

@Composable
private fun NoticeLine(
    notice: FriendsNotice,
    modifier: Modifier,
) {
    val text =
        when (notice) {
            is FriendsNotice.Done -> stringResource(SocialText.done(notice.kind), notice.name)
            FriendsNotice.Failed -> stringResource(R.string.friends_failed)
            FriendsNotice.Uncertain -> stringResource(R.string.friends_uncertain)
            is FriendsNotice.Refused -> stringResource(SocialText.refusal(notice.key))
        }
    Text(
        text,
        color = if (notice is FriendsNotice.Done) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
        modifier = modifier.testTag("friends-notice").semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Between the parts of the page. */
private val PageGap = 14.dp

/** One list of the page with its heading, there only while it has rows. */
@Composable
private fun Section(
    heading: Int,
    tag: String,
    rows: List<Friendship>,
    row: @Composable (Friendship) -> Unit,
) = Unfolding(rows.takeIf { it.isNotEmpty() }) { shown ->
    Column(Modifier.padding(top = PageGap).testTag(tag)) {
        Text(stringResource(heading), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        KeptRows(shown, id = { it.id }) { UnderlinedRow { row(it) } }
    }
}

/** A row of the page's lists with the line under it. */
@Composable
private fun UnderlinedRow(row: @Composable () -> Unit) =
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        row()
        HorizontalDivider()
    }

/** A person's row: the name and the username, and the buttons their state has. The accessible name of each says whom it is for. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonRow(
    friendship: Friendship,
    model: FriendsModel,
    press: (suspend () -> Outcome) -> Unit,
    ask: (Pending) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        Text(friendship.name, fontWeight = FontWeight.Bold)
        Text("@${friendship.username}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(Modifier.wordsAtStart(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FriendActions.of(friendship).forEach { action ->
                val verb = stringResource(SocialText.action(action))
                val spoken = stringResource(R.string.friends_action_for, verb, friendship.name)
                TextButton(
                    onClick = {
                        when (action) {
                            FriendAction.ACCEPT -> press { model.accept(friendship) }
                            FriendAction.DECLINE, FriendAction.CANCEL -> press { model.end(friendship) }
                            FriendAction.REMOVE, FriendAction.BLOCK -> ask(Pending(action, friendship))
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = spoken }
                            .testTag(SocialText.actionTag(action, friendship.id)),
                ) { Text(verb) }
            }
        }
    }
}

@Composable
private fun BlockedSection(
    blocks: List<Blocked>,
    onUnblock: (Blocked) -> Unit,
) {
    Column(Modifier.padding(top = PageGap).testTag("friends-blocked")) {
        Text(stringResource(R.string.friends_blocked), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            stringResource(R.string.friends_blocked_note),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
        KeptRows(blocks, id = { it.id }) { block ->
            UnderlinedRow {
                val verb = stringResource(R.string.friends_unblock)
                val spoken = stringResource(R.string.friends_action_for, verb, block.name)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(block.name, fontWeight = FontWeight.Bold)
                        Text(
                            "@${block.username}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { onUnblock(block) },
                        modifier =
                            Modifier
                                .wordsAtEnd()
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = spoken }
                                .testTag("friend-unblock-${block.id}"),
                    ) { Text(verb) }
                }
            }
        }
    }
}

/** "Remove {name}?" or "Block {name}?" with what it does; Yes waits while a request is out, so a double press is one request. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ConfirmDialog(
    ask: Pending,
    working: Boolean,
    onYes: () -> Unit,
    onNo: () -> Unit,
) {
    val name = ask.friendship.name
    val block = ask.action == FriendAction.BLOCK
    AppDialog(
        tag = "friend-confirm",
        title = stringResource(if (block) R.string.friends_confirm_block_title else R.string.friends_confirm_remove_title, name),
        onDismiss = onNo,
        answers = {
            val yes = stringResource(if (block) R.string.friends_block else R.string.friends_remove)
            DialogAnswer(yes, "friend-confirm-yes", onYes, main = true, danger = true, enabled = !working)
            DialogAnswer(stringResource(R.string.friends_confirm_no), "friend-confirm-no", onNo)
        },
    ) { Text(stringResource(if (block) R.string.friends_confirm_block else R.string.friends_confirm_remove, name)) }
}
