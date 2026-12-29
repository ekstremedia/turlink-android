package no.turlink.app.ui.social

import android.app.Application
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.Wire
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.FakeBrowseApi
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The phone is turned (or goes dark, or changes its language) while the share sheet or the friends screen waits for an answer. The
 * screen is then made anew, with its own coroutines gone, while [SocialViewModel] and what runs in its scope live on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class TurnedPhoneTest {
    @get:Rule
    val compose = createComposeRule()

    private val phone = StateRestorationTester(compose)
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val api = FakeSocialApi()
    private val account = Owners.account(1)
    private val target = SocialViewModel.ShareTarget("trip-1", "Kveldstur", account)
    private val link = Wire.share("L1", "link", code = "ExampleCode0000000000x")
    private val social by lazy { SocialViewModel(app) }

    @Before
    fun setUp() {
        val stores = MemoryStores()
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                browse = FakeBrowseApi(),
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { Login("tok-a1", account) },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                social = api,
            ),
        )
    }

    @After
    fun tearDown() {
        RecordingGraph.install(null)
    }

    private fun turn() = phone.emulateSavedInstanceStateRestore()

    /** The node, once the answer that brings it is drawn. */
    private fun coming(tag: String): SemanticsNodeInteraction {
        compose.waitUntil(tag) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        return compose.onNodeWithTag(tag)
    }

    private fun sheet() =
        phone.setContent {
            ShareScreen(social.shares(target), social.viewModelScope, title = target.title, onBack = {}, onOpenFriends = {})
        }

    @Test
    fun `a sheet that was turned while it loaded reads its shares anew`() {
        val hold = CompletableDeferred<Unit>()
        api.holdShares = hold
        api.sharesReply = { Reply(200, Wire.sharesBody(link)) }
        sheet()
        coming("share-loading").assertIsDisplayed()
        turn()
        hold.complete(Unit)
        coming("share-row-L1")
        compose.onNodeWithTag("share-loading").assertDoesNotExist()
    }

    @Test
    fun `a link whose answer comes after the turn is shown, and only one is made`() {
        sheet()
        coming("share-make")
        val hold = CompletableDeferred<Unit>()
        api.holdMake = hold
        api.makeReply = { Reply(201, Wire.sharesBody(link)) }
        compose.onNodeWithTag("share-make").performClick()
        compose.waitForIdle()
        turn()
        // The person presses again while the first is on its way: it is not sent.
        coming("share-make").performClick()
        hold.complete(Unit)
        coming("share-url").assertTextEquals("https://turlink.no/t/ExampleCode0000000000x")
        coming("share-notice").assertTextEquals("Lenken er laget.")
        coming("share-row-L1")
        assertEquals(1, api.made.size)
    }

    @Test
    fun `a link whose answer is lost after the turn is in the list, and the sheet says that it is uncertain`() {
        sheet()
        coming("share-make")
        val hold = CompletableDeferred<Unit>()
        api.holdMake = hold
        api.makeReply = {
            api.sharesReply = { Reply(200, Wire.sharesBody(link)) }
            Reply(0)
        }
        compose.onNodeWithTag("share-make").performClick()
        compose.waitForIdle()
        turn()
        hold.complete(Unit)
        coming("share-row-L1")
        coming("share-error").assertTextEquals("Vi fikk ikke bekreftet endringen. Sjekk listen før du prøver igjen.")
    }

    @Test
    fun `a friend request accepted while the phone is turned makes a friend`() {
        api.friendsReply = { Reply(200, Wire.friendsBody(Wire.friendship(13, "kari", state = "pending"))) }
        phone.setContent { FriendsScreen(social.friends, social.viewModelScope, onBack = {}, onSignedOut = {}) }
        coming("friend-accept-13")
        val hold = CompletableDeferred<Unit>()
        api.holdAccept = hold
        api.acceptReply = { Reply(200, JSONObject().put("friendship", Wire.friendship(13, "kari"))) }
        compose.onNodeWithTag("friend-accept-13").performScrollTo().performClick()
        compose.waitForIdle()
        turn()
        hold.complete(Unit)
        coming("friend-remove-13")
        coming("friends-notice").assertTextEquals("Du og Kari er nå venner.")
        assertEquals(1, api.calls.count { it == "accept 13" })
    }
}
