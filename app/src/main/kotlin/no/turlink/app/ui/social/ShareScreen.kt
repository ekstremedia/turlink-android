package no.turlink.app.ui.social

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.social.FriendsForm
import no.turlink.app.social.Friendship
import no.turlink.app.social.Share
import no.turlink.app.social.ShareDefaults
import no.turlink.app.social.ShareFocus
import no.turlink.app.social.ShareKind
import no.turlink.app.social.ShareNotice
import no.turlink.app.social.ShareWhom
import no.turlink.app.social.SharesModel
import no.turlink.app.social.SharesState
import no.turlink.app.social.SharesStatus
import no.turlink.app.social.whom
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.BackArrow
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.keptWhile
import no.turlink.app.ui.map.OwnerSummary
import no.turlink.app.ui.settings.PickerRow
import no.turlink.app.ui.settings.RadioRow
import no.turlink.app.ui.settings.SwitchRow
import no.turlink.app.ui.settings.hideEndsOptions
import no.turlink.app.ui.settings.linkDaysOptions
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.KeptRows
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.Trading
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.segmentColors
import no.turlink.app.ui.theme.wordsAtStart
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The share sheet of one finished trip (`share-sheet`, `docs/map-screen.md`, "As built on Android"): a link anyone can open
 * (its expiry, GPX and hidden ends; making it is the main button, in view without scrolling, D47), sent through the system's share dialog or copied only when the person taps Copy, the links made so
 * far with Withdraw, and a share with friends (chosen ones, or every friend), changed and withdrawn on the row. The links are secrets:
 * the screen keeps them out of the recents ([SecureWindow]) and the address is in no log.
 */
@Composable
fun ShareScreen(
    model: SharesModel,
    title: String,
    onBack: () -> Unit,
    onOpenFriends: () -> Unit,
) {
    val live by model.state.collectAsStateWithLifecycle()
    // Leaving drops the model's state at once: what is on its way out keeps what it showed.
    val state = keptWhile(live, !LocalInFront.current)
    val scope = rememberCoroutineScope()
    LaunchedEffect(model) { if (model.state.value.status == SharesStatus.IDLE) model.load() }
    LaunchedEffect(model) { model.loadWalk() }
    BackHandler(onBack = onBack)
    SecureWindow()

    // What the forms start from is the account's own settings, once they are read; what the person then chooses is theirs.
    val linkChoice = remember(state.defaults) { LinkChoice(state.defaults) }
    val friendsChoice = remember(state.defaults) { FriendsChoice(state.defaults) }
    var way by rememberSaveable { mutableStateOf(ShareWay.LINK) }
    var editing by remember { mutableStateOf<String?>(null) }

    // The focus goes where the model says when what had it is gone or waiting: never to nothing.
    val focus = remember { HashMap<String, FocusRequester>() }

    fun requester(key: String) = focus.getOrPut(key) { FocusRequester() }

    LaunchedEffect(state.focus) {
        val target =
            when (val f = state.focus) {
                null -> return@LaunchedEffect
                ShareFocus.LinksTitle -> "links-title"
                ShareFocus.FriendsTitle -> "friends-title"
                ShareFocus.FriendsMake -> "friends-make"
                ShareFocus.LinkMake -> "link-make"
                is ShareFocus.Change -> "change-${f.id}"
                is ShareFocus.EditSave -> "save-${f.id}"
                is ShareFocus.Withdraw -> "withdraw-${f.id}"
            }
        if (target.startsWith("change-")) editing = null
        requester(target).requestFocusIfAttached()
        model.focusHandled()
    }

    TurLinkForestTheme {
        Surface(modifier = Modifier.fillMaxSize().testTag("share-sheet"), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(PageGap),
            ) {
                BackArrow("share-back", onBack)
                Column {
                    AccountHeading(title = stringResource(R.string.share_sheet_title), intro = title, tag = "share-title")
                    Unfolding(state.notice) { Box(Modifier.padding(top = PageGap)) { Notice(it) } }
                }

                Trading(state.status, kind = { if (it == SharesStatus.IDLE) SharesStatus.LOADING else it }) { status ->
                    Column(verticalArrangement = Arrangement.spacedBy(PageGap)) {
                        when (status) {
                            SharesStatus.IDLE, SharesStatus.LOADING ->
                                Text(stringResource(R.string.share_sheet_loading_all), modifier = Modifier.testTag("share-loading"))
                            SharesStatus.FAILED -> {
                                Text(
                                    stringResource(R.string.share_sheet_load_failed_all),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("share-load-failed"),
                                )
                                FramedButton(
                                    onClick = { scope.launch { model.load() } },
                                    modifier = Modifier.accountButton().testTag("share-retry"),
                                ) { Text(stringResource(R.string.account_retry)) }
                            }
                            SharesStatus.READY -> {
                                WayChoice(way, links = state.links.size, friends = state.friends.size) { way = it }
                                Trading(way) { chosen ->
                                    Column(verticalArrangement = Arrangement.spacedBy(PageGap)) {
                                        when (chosen) {
                                            ShareWay.LINK ->
                                                LinkPart(
                                                    state = state,
                                                    choice = linkChoice,
                                                    requester = ::requester,
                                                    onMake = { form -> scope.launch { model.make(form) } },
                                                    onWithdraw = { id -> scope.launch { model.withdraw(id) } },
                                                )
                                            ShareWay.FRIENDS ->
                                                FriendsPart(
                                                    state = state,
                                                    choice = friendsChoice,
                                                    editing = editing,
                                                    requester = ::requester,
                                                    onOpenFriends = onOpenFriends,
                                                    onMake = { form -> scope.launch { model.makeForFriends(form) } },
                                                    onEdit = { id ->
                                                        val closed = editing
                                                        editing = id
                                                        if (id == null && closed != null) {
                                                            scope.launch {
                                                                // The button is there again from the next frame on.
                                                                withFrameNanos { }
                                                                requester("change-$closed").requestFocusIfAttached()
                                                            }
                                                        }
                                                    },
                                                    onSave = { id, hide, gpx ->
                                                        scope.launch {
                                                            if (model.change(id, hide, gpx)) {
                                                                editing =
                                                                    null
                                                            }
                                                        }
                                                    },
                                                    onWithdraw = { id -> scope.launch { model.withdraw(id) } },
                                                )
                                        }
                                    }
                                }
                                // Keep the primary action in view even on a small phone (D47).
                                Unfolding(state.walk) { walk ->
                                    OwnerSummary(walk, "share-walk-summary")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Between the parts of the sheet. */
private val PageGap = 12.dp

/** What the last action came to, announced when it appears. */
@Composable
private fun Notice(notice: ShareNotice) {
    val error = SocialText.isError(notice)
    Text(
        stringResource(SocialText.share(notice)),
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
        modifier =
            Modifier
                .testTag(if (error) "share-error" else "share-notice")
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Sharing with a link: who can open it, its three settings, Make, the link just made, and the links there are. */
@Composable
private fun LinkPart(
    state: SharesState,
    choice: LinkChoice,
    requester: (String) -> FocusRequester,
    onMake: (ShareDefaults) -> Unit,
    onWithdraw: (String) -> Unit,
) {
    val context = LocalContext.current
    val chooser = stringResource(R.string.share_sheet_chooser)
    Text(
        stringResource(R.string.share_sheet_link_lead),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("share-link-intro"),
    )
    Column {
        PickerRow(
            label = stringResource(R.string.share_sheet_expiry),
            options = linkDaysOptions(state.defaults.days, "share-expiry"),
            current = choice.days,
            tag = "share-expiry",
        ) { choice.days = it }
        PickerRow(
            label = stringResource(R.string.share_sheet_hide),
            options = hideEndsOptions(state.defaults.hideEndsM, "share-hide"),
            current = choice.hide,
            tag = "share-hide",
        ) { choice.hide = it }
        SwitchRow(stringResource(R.string.share_sheet_gpx), choice.gpx, !state.working, "share-gpx") { choice.gpx = it }
    }
    Column {
        SheetAction(
            // The main action until there is a link to send: then sending it is.
            filled = state.made == null,
            // Never disabled while a request is out (a disabled button drops the focus): the model ignores a second press.
            onClick = { onMake(ShareDefaults(choice.hide, choice.gpx, choice.days)) },
            text = stringResource(R.string.share_sheet_make),
            modifier = Modifier.focusRequester(requester("link-make")).testTag("share-make"),
        )
        Unfolding(state.made?.url) { MadeLink(it, chooser) }
    }

    // The focus comes here when a link is withdrawn: to the heading, or, when that was the last one, to what is said instead.
    val title = Modifier.focusRequester(requester("links-title")).focusable()
    val none = state.links.isEmpty()
    Column {
        Unfolding(none) {
            Text(
                stringResource(R.string.share_sheet_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = (if (none) title else Modifier).testTag("share-none"),
            )
        }
        Unfolding(state.links.takeIf { !none }) { links ->
            Column {
                SharesTitle(
                    stringResource(R.string.share_sheet_links),
                    (if (none) Modifier else title).testTag("share-links-title"),
                )
                Column(Modifier.padding(top = PageGap).testTag("share-links")) {
                    KeptRows(links, id = { it.id }) { link ->
                        Column {
                            ShareRow(link, requester("withdraw-${link.id}"), onWithdraw = { onWithdraw(link.id) }) {
                                link.url?.let { url ->
                                    TextButton(
                                        onClick = { LinkActions.send(context, url, chooser) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("share-send-${link.id}"),
                                    ) { Text(stringResource(R.string.share_sheet_send)) }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

/** The link just made, brought into view: its address, Share and Copy. */
@Composable
private fun MadeLink(
    url: String,
    chooser: String,
) {
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.share_sheet_url)
    var copied by remember(url) { mutableStateOf<Boolean?>(null) }
    val inView = remember { BringIntoViewRequester() }
    LaunchedEffect(url) {
        // The new block has its place only after a frame, and all of it once it has opened.
        withFrameNanos { }
        inView.bringIntoView()
        Animatable(0f).animateTo(1f, Motion.pane())
        withFrameNanos { }
        inView.bringIntoView()
    }
    Column(
        Modifier.bringIntoViewRequester(inView).padding(top = PageGap).testTag("share-made"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(copyLabel, style = MaterialTheme.typography.labelLarge)
        // Not selectable: a long press would offer the system's own Copy, which marks nothing sensitive and is not timed.
        Text(url, modifier = Modifier.testTag("share-url"))
        Column {
            SendAndCopy(
                sendTag = "share-send",
                onSend = { LinkActions.send(context, url, chooser) },
                onCopy = { copied = LinkActions.copy(context, url, copyLabel) },
            )
            Unfolding(copied) { done ->
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(if (done) R.string.share_sheet_copied else R.string.share_sheet_copy_failed),
                        modifier = Modifier.testTag("share-copy-status").semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (done) {
                        Text(
                            stringResource(R.string.share_sheet_copy_note),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("share-copy-note"),
                        )
                    }
                }
            }
        }
    }
}

/** Sharing with friends: the form, or why there is none, and the shares there are, each changed and withdrawn on its row. */
@Composable
private fun FriendsPart(
    state: SharesState,
    choice: FriendsChoice,
    editing: String?,
    requester: (String) -> FocusRequester,
    onOpenFriends: () -> Unit,
    onMake: (FriendsForm) -> Unit,
    onEdit: (String?) -> Unit,
    onSave: (String, Int, Boolean) -> Unit,
    onWithdraw: (String) -> Unit,
) {
    val title = Modifier.focusRequester(requester("friends-title")).focusable()
    // The focus comes to the heading of the shares, or to the first line here when the last share is withdrawn and the heading is gone.
    val lead = if (state.friends.isEmpty()) title else Modifier
    val candidates = state.candidates
    Column(Modifier.testTag("share-friends")) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                candidates == null ->
                    Text(
                        stringResource(R.string.share_sheet_friends_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = lead.testTag("share-friends-failed"),
                    )
                candidates.isEmpty() -> {
                    Text(stringResource(R.string.share_sheet_friends_none), modifier = lead.testTag("share-friends-none"))
                    TextButton(
                        onClick = onOpenFriends,
                        modifier = Modifier.wordsAtStart().heightIn(min = 48.dp).testTag("share-friends-page"),
                    ) { Text(stringResource(R.string.map_menu_friends)) }
                }
                else -> {
                    Text(
                        stringResource(R.string.share_sheet_friends_intro),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = lead.testTag("share-friends-intro"),
                    )
                    FriendsShareForm(candidates, choice, state.working, requester("friends-make"), onMake)
                }
            }
        }
        Unfolding(state.friends.takeIf { it.isNotEmpty() }) { shares ->
            Column(Modifier.padding(top = 10.dp)) {
                val heading = if (state.friends.isEmpty()) Modifier else title
                SharesTitle(stringResource(R.string.share_sheet_friends), heading.testTag("share-friends-title"))
                Column(Modifier.padding(top = 10.dp).testTag("share-friend-shares")) {
                    KeptRows(shares, id = { it.id }) { share ->
                        Column {
                            FriendShareRow(
                                share = share,
                                working = state.working,
                                editing = editing == share.id,
                                change = requester("change-${share.id}"),
                                save = requester("save-${share.id}"),
                                withdraw = requester("withdraw-${share.id}"),
                                onChange = { onEdit(share.id) },
                                onCancel = { onEdit(null) },
                                onSave = { hide, gpx -> onSave(share.id, hide, gpx) },
                                onWithdraw = { onWithdraw(share.id) },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

/** The form of a share with friends: every friend, or the ones ticked, with the hidden ends and the GPX. */
@Composable
private fun FriendsShareForm(
    candidates: List<Friendship>,
    choice: FriendsChoice,
    working: Boolean,
    make: FocusRequester,
    onMake: (FriendsForm) -> Unit,
) {
    Column(Modifier.testTag("share-friends-form"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.share_sheet_friends_who), style = MaterialTheme.typography.labelLarge)
        RadioRow(stringResource(R.string.share_sheet_friends_chosen), !choice.every, "share-friends-chosen") { choice.every = false }
        Column {
            RadioRow(stringResource(R.string.share_sheet_friends_every), choice.every, "share-friends-every") { choice.every = true }
            Unfolding(!choice.every) {
                Column(Modifier.padding(top = 8.dp).testTag("share-friend-picker")) {
                    candidates.forEach { friend ->
                        FriendCheck(friend, friend.id in choice.chosen) { on ->
                            choice.chosen = if (on) choice.chosen + friend.id else choice.chosen - friend.id
                        }
                    }
                }
            }
        }
        PickerRow(
            label = stringResource(R.string.share_sheet_hide),
            options = hideEndsOptions(choice.accountHideEndsM, "share-friends-hide"),
            current = choice.hide,
            tag = "share-friends-hide",
        ) { choice.hide = it }
        SwitchRow(stringResource(R.string.share_sheet_gpx), choice.gpx, !working, "share-friends-gpx") { choice.gpx = it }
        SheetAction(
            onClick = {
                onMake(FriendsForm(choice.every, candidates.map { it.id }.filter { it in choice.chosen }, choice.hide, choice.gpx))
            },
            // Not disabled by `working` (that would drop the focus): the model ignores a press while a request is out.
            enabled = choice.every || choice.chosen.isNotEmpty(),
            text = stringResource(R.string.share_sheet_friends_share),
            modifier = Modifier.focusRequester(make).testTag("share-friends-make"),
        )
    }
}

/** The two ways to share a trip: the sheet shows the controls of one at a time. */
internal enum class ShareWay { LINK, FRIENDS }

/** What the person has chosen for the next link; it starts from the account's settings. */
@Stable
private class LinkChoice(
    defaults: ShareDefaults,
) {
    var days by mutableStateOf(defaults.days)
    var hide by mutableIntStateOf(defaults.hideEndsM)
    var gpx by mutableStateOf(defaults.gpx)
}

/**
 * What the person has chosen for friends. It starts from the account's settings and lives as long as the sheet, not the form: looking
 * at the link and coming back loses nothing.
 */
@Stable
private class FriendsChoice(
    defaults: ShareDefaults,
) {
    val accountHideEndsM = defaults.hideEndsM
    var every by mutableStateOf(false)
    var chosen by mutableStateOf(setOf<Int>())
    var hide by mutableIntStateOf(defaults.hideEndsM)
    var gpx by mutableStateOf(defaults.gpx)
}

/** Link or friends, with how many shares there are of each: one that is there is seen from the other side too. */
@Composable
internal fun WayChoice(
    way: ShareWay,
    links: Int,
    friends: Int,
    tag: String = "share-way",
    onPick: (ShareWay) -> Unit,
) {
    val ways =
        listOf(
            Triple(ShareWay.LINK, R.string.share_sheet_way_link, links),
            Triple(ShareWay.FRIENDS, R.string.share_sheet_way_friends, friends),
        )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag(tag)) {
        ways.forEachIndexed { index, (value, label, count) ->
            val name = stringResource(label)
            SegmentedButton(
                selected = way == value,
                onClick = { onPick(value) },
                shape = SegmentedButtonDefaults.itemShape(index, ways.size),
                // The chosen way is told by its ground and its weight, as the chosen day of the warnings.
                icon = {},
                colors = segmentColors(),
                label = {
                    val words = if (count == 0) name else stringResource(R.string.share_sheet_way_count, name, count)
                    Text(words, fontWeight = if (way == value) FontWeight.Bold else FontWeight.Normal)
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag(if (value == ShareWay.LINK) "$tag-link" else "$tag-friends"),
            )
        }
    }
}

/** The heading over the shares made so far. */
@Composable
private fun SharesTitle(
    text: String,
    modifier: Modifier,
) = Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = modifier)

/** The sheet's one main action: filled, or outlined ([filled] false) when something else has become the main one. */
@Composable
private fun SheetAction(
    onClick: () -> Unit,
    text: String,
    modifier: Modifier,
    enabled: Boolean = true,
    filled: Boolean = true,
) {
    if (filled) {
        MainButton(onClick, modifier.accountButton(), enabled) { Text(text) }
    } else {
        FramedButton(onClick, modifier.accountButton(), enabled) { Text(text) }
    }
}

@Composable
private fun SendAndCopy(
    sendTag: String,
    onSend: () -> Unit,
    onCopy: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        MainButton(onClick = onSend, modifier = Modifier.heightIn(min = 52.dp).testTag(sendTag)) {
            Text(stringResource(R.string.share_sheet_send))
        }
        FramedButton(onClick = onCopy, modifier = Modifier.heightIn(min = 52.dp).testTag("share-copy")) {
            Text(stringResource(R.string.share_sheet_copy))
        }
    }
}

@Composable
private fun FriendCheck(
    friend: Friendship,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
                .testTag("share-friend-${friend.id}"),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(R.string.share_sheet_friend_one, friend.name, friend.username), modifier = Modifier.padding(start = 12.dp))
    }
}

/** What a share holds, said in a line: the hidden ends, the GPX, and when a link ends. */
@Composable
private fun describe(share: Share): String {
    val hide =
        if (share.hideEndsM == 0) {
            stringResource(R.string.share_sheet_item_hide_none)
        } else {
            stringResource(R.string.share_sheet_item_hide, share.hideEndsM)
        }
    val gpx = stringResource(if (share.gpx) R.string.share_sheet_item_gpx else R.string.share_sheet_item_no_gpx)
    val parts = mutableListOf(hide, gpx)
    if (share.kind == ShareKind.LINK) {
        val ends = share.expiresAt
        parts +=
            if (ends == null) {
                stringResource(R.string.share_sheet_item_never)
            } else {
                stringResource(R.string.share_sheet_item_expires, dayOf(ends))
            }
    }
    return parts.joinToString(" · ")
}

/** The day of an ISO time in the person's own language and zone; the text as it came where it cannot be read. */
private fun dayOf(iso: String): String =
    runCatching {
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(Locale.getDefault())
            .format(Instant.parse(iso).atZone(ZoneId.systemDefault()))
    }.getOrDefault(iso.take(DATE_CHARS))

private const val DATE_CHARS = 10

/** A link's row: what it holds, its extra button (Share) and Withdraw. */
@Composable
private fun ShareRow(
    share: Share,
    withdraw: FocusRequester,
    onWithdraw: () -> Unit,
    extra: @Composable () -> Unit,
) {
    Column(Modifier.padding(vertical = 6.dp).testTag("share-row-${share.id}")) {
        Text(describe(share), style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.wordsAtStart()) {
            extra()
            WithdrawButton(share, withdraw, onWithdraw)
        }
    }
}

/**
 * Withdraw, on a link's row and on a friend share's. Never disabled while a request is out (a disabled button drops the focus, and after
 * a failed withdrawal it is the button that gets it back): the model ignores a second press.
 */
@Composable
private fun WithdrawButton(
    share: Share,
    withdraw: FocusRequester,
    onWithdraw: () -> Unit,
) {
    TextButton(
        onClick = onWithdraw,
        modifier = Modifier.heightIn(min = 48.dp).focusRequester(withdraw).testTag("share-withdraw-${share.id}"),
    ) { Text(stringResource(R.string.share_sheet_withdraw)) }
}

/** A share with friends: whom it is for, what it holds, Change (an inline form) and Withdraw. */
@Composable
private fun FriendShareRow(
    share: Share,
    working: Boolean,
    editing: Boolean,
    change: FocusRequester,
    save: FocusRequester,
    withdraw: FocusRequester,
    onChange: () -> Unit,
    onCancel: () -> Unit,
    onSave: (Int, Boolean) -> Unit,
    onWithdraw: () -> Unit,
) {
    // Labelled by the share's kind: one whose friend could not be read is "a friend", never "all your friends".
    val whom =
        when (val who = share.whom()) {
            ShareWhom.Everyone -> stringResource(R.string.share_sheet_friend_all)
            ShareWhom.Unnamed -> stringResource(R.string.share_sheet_friend_unnamed)
            is ShareWhom.Named -> stringResource(R.string.share_sheet_friend_one, who.friend.name, who.friend.username)
        }
    var hide by remember(share) { mutableStateOf(share.hideEndsM) }
    var gpx by remember(share) { mutableStateOf(share.gpx) }
    Column(Modifier.padding(vertical = 6.dp).testTag("share-row-${share.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(whom, fontWeight = FontWeight.Bold)
        Text(describe(share), style = MaterialTheme.typography.bodyMedium)
        Trading(editing) { open ->
            if (open) {
                Column(Modifier.testTag("share-edit-${share.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickerRow(
                        label = stringResource(R.string.share_sheet_hide),
                        options = hideEndsOptions(share.hideEndsM, "share-edit-hide-${share.id}"),
                        current = hide,
                        tag = "share-edit-hide-${share.id}",
                    ) { hide = it }
                    SwitchRow(stringResource(R.string.share_sheet_gpx), gpx, !working, "share-edit-gpx-${share.id}") { gpx = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FramedButton(
                            onClick = { onSave(hide, gpx) },
                            modifier = Modifier.heightIn(min = 48.dp).focusRequester(save).testTag("share-edit-save-${share.id}"),
                        ) { Text(stringResource(R.string.share_sheet_save)) }
                        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("share-edit-cancel-${share.id}")) {
                            Text(stringResource(R.string.account_cancel))
                        }
                    }
                }
            } else {
                Row(Modifier.wordsAtStart()) {
                    TextButton(
                        onClick = onChange,
                        modifier = Modifier.heightIn(min = 48.dp).focusRequester(change).testTag("share-change-${share.id}"),
                    ) { Text(stringResource(R.string.share_sheet_change)) }
                    WithdrawButton(share, withdraw, onWithdraw)
                }
            }
        }
    }
}
