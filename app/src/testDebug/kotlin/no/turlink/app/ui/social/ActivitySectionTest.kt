package no.turlink.app.ui.social

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import no.turlink.app.recording.Owners
import no.turlink.app.social.ActivityDeps
import no.turlink.app.social.ActivityItem
import no.turlink.app.social.ActivityKind
import no.turlink.app.social.ActivityState
import no.turlink.app.social.Announced
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.FriendsModel
import no.turlink.app.social.RecentActivity
import no.turlink.app.social.Wire
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Recent activity" on the friends screen (`docs/map-screen.md`: `friends-activity`, `activity-announcement`,
 * `activity-read-{id}`, `friends-activity-retry`, `friends-activity-more`; D73), with made-up people.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class ActivitySectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val pressed = mutableListOf<String>()
    private var state by mutableStateOf(ActivityState())

    private fun item(
        id: Long,
        kind: ActivityKind = ActivityKind.REQUEST,
        read: Boolean = false,
    ) = ActivityItem(id, kind, "Kari Eksempel", "kari$id", read)

    /** With [keyboard], as a person who tabs: a button takes the focus, which it does not under a finger. */
    private fun section(
        initial: ActivityState,
        keyboard: Boolean = false,
    ) {
        state = initial
        compose.setContent {
            WithInput(keyboard) {
                TurLinkForestTheme {
                    Column {
                        ActivityAnnouncement(state.announced)
                        ActivitySection(
                            state = state,
                            onMark = { pressed += "mark $it" },
                            onMore = { pressed += "more" },
                            onRetry = { pressed += "retry" },
                            onEmptyFocus = { pressed += "empty" },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun WithInput(
        keyboard: Boolean,
        content: @Composable () -> Unit,
    ) {
        val touch = LocalInputModeManager.current
        val keys =
            object : InputModeManager {
                override val inputMode = InputMode.Keyboard

                override fun requestInputMode(inputMode: InputMode) = true
            }
        CompositionLocalProvider(LocalInputModeManager provides if (keyboard) keys else touch, content = content)
    }

    private fun none(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(count: Int) =
        assertEquals(count, fetchSemanticsNodes().size)

    @Test
    fun `a removed activity row can receive a late focus request without failing`() {
        FocusRequester().requestFocusIfAttached()
    }

    @Test
    fun `an entry says who and what, and only an unread one can be marked`() {
        section(
            ActivityState(items = listOf(item(3), item(2, ActivityKind.ACCEPTED), item(1, ActivityKind.SHARE, read = true))),
        )
        compose.onNodeWithText("Siste aktivitet").assertExists()
        compose.onNodeWithText("Kari Eksempel (@kari3) sendte deg en venneforespørsel.").assertExists()
        compose.onNodeWithText("Kari Eksempel (@kari2) godtok venneforespørselen din.").assertExists()
        compose.onNodeWithText("Kari Eksempel (@kari1) delte en tur med deg.").assertExists()
        compose.onNodeWithText("Lest").assertExists()
        none("activity-read-1")
        compose
            .onNodeWithTag("activity-read-3")
            .assertContentDescriptionEquals("Merk som lest: Kari Eksempel (@kari3) sendte deg en venneforespørsel.")
            .performClick()
        assertEquals(listOf("mark 3"), pressed)
        // The sentence is not pressable: an entry opens nothing.
        val words = compose.onNodeWithText("Kari Eksempel (@kari2) godtok venneforespørselen din.").fetchSemanticsNode()
        assertEquals(false, SemanticsActions.OnClick in words.config)
        none("friends-activity-more")
        none("friends-activity-retry")
    }

    @Test
    fun `with nothing to list nothing is drawn but the screen reader's line, which says nothing`() {
        section(ActivityState())
        none("friends-activity")
        compose.onNodeWithText("Siste aktivitet").assertDoesNotExist()
        val line = compose.onNodeWithTag("activity-announcement").fetchSemanticsNode()
        assertEquals(false, SemanticsProperties.ContentDescription in line.config)
    }

    @Test
    fun `new entries are said once to a screen reader, several as one`() {
        section(ActivityState(items = listOf(item(2), item(1)), announced = Announced(item(2), 2)))
        compose
            .onNodeWithTag("activity-announcement")
            .assertContentDescriptionEquals("2 nye hendelser. Nyeste: Kari Eksempel (@kari2) sendte deg en venneforespørsel.")
        state = state.copy(announced = Announced(item(3, ActivityKind.SHARE), 1))
        compose.onNodeWithTag("activity-announcement").assertContentDescriptionEquals("Kari Eksempel (@kari3) delte en tur med deg.")
    }

    @Test
    fun `a read that failed says so and offers to read again, and older entries are asked for by their button`() {
        section(ActivityState(failed = true))
        compose.onNodeWithText("Kunne ikke oppdatere aktiviteten. Prøv igjen.").assertExists()
        compose.onNodeWithText("Oppdater listen").performClick()
        state = ActivityState(items = listOf(item(5)), older = 5)
        compose.onNodeWithTag("friends-activity-more").performClick()
        assertEquals(listOf("retry", "more"), pressed)
    }

    @Test
    fun `the focus goes from the button to the word that took its place`() {
        section(ActivityState(items = listOf(item(3))), keyboard = true)
        compose.onNodeWithTag("activity-read-3").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag("activity-read-3").assertIsFocused()
        compose.onNodeWithTag("activity-read-3").performClick()
        state = ActivityState(items = listOf(item(3, read = true)))
        compose.waitForIdle()
        compose.onNodeWithText("Lest").assertIsFocused()
    }

    @Test
    fun `what had to go at once is gone in the next frame, with no fade`() {
        section(ActivityState(items = listOf(item(3))))
        val words = "Kari Eksempel (@kari3) sendte deg en venneforespørsel."
        compose.mainClock.autoAdvance = false

        fun change(to: ActivityState) {
            compose.runOnUiThread {
                state = to
                Snapshot.sendApplyNotifications()
            }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
        }
        // An ordinary emptying fades: the section is still drawn on its way out.
        change(ActivityState())
        compose.onNodeWithText("Siste aktivitet", useUnmergedTree = true).assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Siste aktivitet", useUnmergedTree = true).assertDoesNotExist()
        change(ActivityState(items = listOf(item(3))))
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(words, useUnmergedTree = true).assertExists()
        change(ActivityState(cuts = 1))
        compose.onNodeWithText(words, useUnmergedTree = true).assertDoesNotExist()
    }

    private val api = FakeSocialApi()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun tearDown() = scope.cancel()

    /** The friends screen of a signed-in person, over [api], with [keyboard] as a person who tabs. */
    private fun friendsScreen(keyboard: Boolean = false): RecentActivity {
        val account = Owners.account(1)
        val recent =
            RecentActivity(
                scope,
                object : ActivityDeps {
                    override val api = this@ActivitySectionTest.api

                    override suspend fun login() = Login("tok", account)

                    override fun refused(
                        owner: no.turlink.app.recording.Owner,
                        accountDeleted: Boolean,
                    ) = Unit
                },
            ).apply {
                setOwner(account)
                use(true)
            }
        val friends = FriendsModel(api, { "tok" })
        compose.setContent {
            WithInput(keyboard) { FriendsScreen(friends, rememberCoroutineScope(), onBack = {}, onSignedOut = {}, recent = recent) }
        }
        return recent
    }

    private fun activity(
        vararg ids: Long,
        next: Long? = null,
    ) = Reply(200, Wire.activityBody(*ids.map { Wire.activityItem(it) }.toTypedArray(), next = next))

    private val announcement get() = compose.onNodeWithTag("activity-announcement").fetchSemanticsNode()

    @Test
    fun `the screen reader's line is there, empty, before the words come to it`() {
        api.activityReply = { activity(3) }
        val lists = CompletableDeferred<Unit>()
        api.holdFriends = lists
        friendsScreen()
        compose.onNodeWithTag("friends-loading").assertExists()
        val before = announcement
        assertEquals(false, SemanticsProperties.ContentDescription in before.config)

        lists.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithTag("friends-activity").assertExists()
        assertEquals("the same line, so that a screen reader hears it change", before.id, announcement.id)
        compose
            .onNodeWithTag("activity-announcement")
            .assertContentDescriptionEquals("Kari Eksempel 3 (@kari3) sendte deg en venneforespørsel.")
    }

    @Test
    fun `Refresh list of the lists reads the activity again too`() {
        api.friendsReply = { Reply(500) }
        api.activityReply = { activity(3) }
        friendsScreen()
        compose.onNodeWithTag("friends-load-failed").assertExists()
        val asked = api.calls.count { it == "activity" }
        api.friendsReply = { Reply(200, Wire.friendsBody()) }
        compose.onNodeWithTag("friends-retry").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(asked + 1, api.calls.count { it == "activity" })
    }

    @Test
    fun `a first page of kinds this app does not know still offers the older ones`() {
        api.activityReply = { before ->
            if (before == null) {
                Reply(200, Wire.activityBody(Wire.activityItem(9, "wave"), next = 9))
            } else {
                activity(3)
            }
        }
        friendsScreen()
        compose.onNodeWithTag("friends-activity-more").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Kari Eksempel 3 (@kari3) sendte deg en venneforespørsel.").assertExists()
    }

    /** Presses [tag] with the focus on it, as a person who tabs does. */
    private fun press(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private val failedWords = "Kunne ikke oppdatere aktiviteten. Prøv igjen."

    @Test
    fun `a mark that fails takes the focus to Refresh list`() {
        api.activityReply = { activity(3) }
        api.readReply = { Reply(500) }
        friendsScreen(keyboard = true)
        press("activity-read-3")
        compose.onNodeWithTag("friends-activity-retry").assertIsFocused()
    }

    @Test
    fun `under a finger, where a button takes no focus, a failed mark takes it to what says so`() {
        api.activityReply = { activity(3) }
        api.readReply = { Reply(500) }
        friendsScreen()
        compose.onNodeWithTag("activity-read-3").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(failedWords).assertIsFocused()
    }

    @Test
    fun `a mark of an entry that is gone takes the focus to the section`() {
        api.activityReply = { activity(3, 2) }
        api.readReply = { Reply(404) }
        friendsScreen(keyboard = true)
        api.activityReply = { activity(2) }
        press("activity-read-3")
        compose.onNodeWithText("Siste aktivitet").assertIsFocused()
    }

    @Test
    fun `and to the add field where nothing is left of the section`() {
        api.activityReply = { activity(3) }
        api.readReply = { Reply(404) }
        friendsScreen()
        api.activityReply = { activity() }
        compose.onNodeWithTag("activity-read-3").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("friends-activity").assertDoesNotExist()
        compose.onNodeWithTag("friends-add-field").assertIsFocused()
    }

    @Test
    fun `Show older that brings the last page, or that fails, takes the focus along too`() {
        api.activityReply = { before -> if (before == null) activity(5, next = 5) else activity(4) }
        friendsScreen(keyboard = true)
        press("friends-activity-more")
        compose.onNodeWithText("Siste aktivitet").assertIsFocused()
    }

    @Test
    fun `Show older that fails takes the focus to Refresh list`() {
        api.activityReply = { before -> if (before == null) activity(5, next = 5) else Reply(500) }
        friendsScreen(keyboard = true)
        press("friends-activity-more")
        compose.onNodeWithTag("friends-activity-retry").assertIsFocused()
    }

    @Test
    fun `a read that fails on its own leaves the focus where it is`() {
        api.activityReply = { activity(3, next = 3) }
        val recent = friendsScreen(keyboard = true)
        press("activity-read-3")
        compose.onNodeWithTag("friends-add").performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        api.activityReply = { Reply(500) }
        compose.runOnUiThread { recent.reload() }
        compose.waitForIdle()
        compose.onNodeWithText(failedWords).assertExists()
        compose.onNodeWithTag("friends-add").assertIsFocused()
    }

    @Test
    fun `the friends screen lists activity under the blocked, and a press of its own reads it again`() {
        val api = FakeSocialApi()
        val account = Owners.account(1)
        api.blocksReply = { Reply(200, Wire.blocksBody(3 to "troll")) }
        api.friendsReply = {
            Reply(200, Wire.friendsBody(Wire.friendship(12, "kari3", state = "pending")))
        }
        api.acceptReply = { Reply(200, org.json.JSONObject().put("friendship", Wire.friendship(12, "kari3"))) }
        api.activityReply = { Reply(200, Wire.activityBody(Wire.activityItem(3, username = "kari3"))) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val recent =
            RecentActivity(
                scope,
                object : ActivityDeps {
                    override val api = api

                    override suspend fun login() = Login("tok", account)

                    override fun refused(
                        owner: no.turlink.app.recording.Owner,
                        accountDeleted: Boolean,
                    ) = Unit
                },
            ).apply {
                setOwner(account)
                use(true)
            }
        val friends = FriendsModel(api, { "tok" })
        compose.setContent { FriendsScreen(friends, rememberCoroutineScope(), onBack = {}, onSignedOut = {}, recent = recent) }

        compose.onNodeWithTag("friends-activity").performScrollTo().assertExists()
        val blocked =
            compose
                .onNodeWithTag("friends-blocked")
                .fetchSemanticsNode()
                .positionInRoot.y
        val activity =
            compose
                .onNodeWithTag("friends-activity")
                .fetchSemanticsNode()
                .positionInRoot.y
        assertEquals("under the blocked", true, activity > blocked)
        assertEquals(1, api.calls.count { it == "activity" })
        compose.onNodeWithTag("activity-read-3").performScrollTo().performClick()
        compose.onNodeWithText("Lest").assertExists()
        assertEquals(1, api.calls.count { it == "read 3" })
        assertEquals("a mark reads nothing again", 1, api.calls.count { it == "activity" })

        compose.onNodeWithTag("friend-accept-12").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("the person's own press does", 2, api.calls.count { it == "activity" })
        scope.cancel()
    }
}
