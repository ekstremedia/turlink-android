package no.turlink.app.ui.social

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owners
import no.turlink.app.social.Direction
import no.turlink.app.social.FakeLiveApi
import no.turlink.app.social.Friendship
import no.turlink.app.social.FriendshipState
import no.turlink.app.social.LiveDeps
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.LiveGrant
import no.turlink.app.social.LivePosition
import no.turlink.app.social.LiveState
import no.turlink.app.social.LiveWalk
import no.turlink.app.social.liveSource
import no.turlink.app.social.liveUuid
import no.turlink.app.sync.Login
import no.turlink.app.ui.map.FriendCard
import no.turlink.app.ui.map.FriendCardPane
import no.turlink.app.ui.map.FriendsOnMap
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.EmptyCoroutineContext

/** An activity that can be in the middle of a rotation. */
internal class TurningActivity : ComponentActivity() {
    var turning = false

    override fun isChangingConfigurations() = turning
}

/**
 * "Friends out walking" on the friends screen and the card over a friend's dot (`docs/map-screen.md`: `live-walks`, `live-show`,
 * `live-hide`, `live-retry`, `live-friend-card`; D70), with made-up people and places.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class LiveWalksTest {
    @get:Rule
    val compose = createComposeRule()

    private val pressed = mutableListOf<String>()

    private fun walk(
        n: Int,
        age: Long? = 3,
    ) = LiveWalk(
        grant = LiveGrant(liveUuid(n), liveSource(n), epoch = 1, friendshipId = n.toLong()),
        name = "Kari Eksempel $n",
        username = "kari$n",
        projectionVersion = 1,
        position = age?.let { LivePosition(LatLon(61.63, 8.30), 1_000_000 - it * 1000) },
        serverMs = 1_000_000,
        validUntilMs = 1_030_000,
        askedMs = Long.MAX_VALUE,
    )

    private fun friend(n: Int) = Friendship(n, FriendshipState.ACCEPTED, Direction.OUTGOING, "Ola Eksempel $n", "ola$n")

    private fun section(
        state: LiveState,
        friendships: List<Friendship> = emptyList(),
    ) {
        compose.setContent {
            TurLinkForestTheme {
                LiveWalksSection(
                    state = state,
                    friendships = friendships,
                    onShow = { pressed += "show $it" },
                    onHide = { pressed += "hide $it" },
                    onRetry = { pressed += "retry" },
                )
            }
        }
    }

    /** An owner whose state the test moves, as the activity's is by the background and the screen going off. */
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** A model of a signed-in person's friends, over [fake], that reads as soon as it is told something shows it. */
    private fun model(
        fake: FakeLiveApi,
        scope: CoroutineScope,
    ): LiveFriends {
        val account = Owners.account(1)
        val deps =
            object : LiveDeps {
                override val api = fake

                override suspend fun login() = Login("tok", account)

                override suspend fun recording() = false

                override fun refused(
                    owner: no.turlink.app.recording.Owner,
                    accountDeleted: Boolean,
                ) = Unit

                override fun releaseFollow() = Unit

                override fun frame(points: List<LatLon>) = Unit
            }
        return LiveFriends(scope, deps, { 0 }, EmptyCoroutineContext).apply { setOwner(account) }
    }

    @Test
    fun `a rotation does not put the friends away, and going out of sight after it does`() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val live = model(FakeLiveApi(), scope)
        val owner = Owner()
        val activity = Robolectric.buildActivity(TurningActivity::class.java).create().get()
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalActivity provides activity) {
                FriendsInSight(live, shown = true)
            }
        }

        fun state(to: Lifecycle.State) {
            compose.runOnUiThread { owner.registry.currentState = to }
            compose.waitForIdle()
        }

        state(Lifecycle.State.STARTED)
        assertEquals(1, live.state.value.walks.size)
        val cuts = live.state.value.cuts
        activity.turning = true
        state(Lifecycle.State.CREATED)
        assertEquals("kept over the rotation", 1, live.state.value.walks.size)
        assertEquals(cuts, live.state.value.cuts)

        state(Lifecycle.State.STARTED)
        activity.turning = false
        state(Lifecycle.State.CREATED)
        assertEquals(emptyList<LiveWalk>(), live.state.value.walks)
        scope.cancel()
    }

    @Test
    fun `nothing is asked or kept in the background, with the screen off or behind another screen`() {
        val api = FakeLiveApi()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val live = model(api, scope)
        val owner = Owner()
        var shown by mutableStateOf(true)
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { FriendsInSight(live, shown) }
        }

        fun state(to: Lifecycle.State) {
            compose.runOnUiThread { owner.registry.currentState = to }
            compose.waitForIdle()
        }

        compose.waitForIdle()
        assertEquals("not yet started", emptyList<String>(), api.calls)
        state(Lifecycle.State.STARTED)
        assertEquals(1, live.state.value.walks.size)
        state(Lifecycle.State.CREATED)
        assertEquals(emptyList<LiveWalk>(), live.state.value.walks)
        assertNull(live.state.value.trail)
        state(Lifecycle.State.STARTED)
        assertEquals(1, live.state.value.walks.size)
        shown = false
        compose.waitForIdle()
        assertEquals(emptyList<LiveWalk>(), live.state.value.walks)
        scope.cancel()
    }

    @Test
    fun `with nothing to say there is no section`() {
        section(LiveState(canShow = true))
        compose.onNodeWithTag("live-walks").assertDoesNotExist()
    }

    @Test
    fun `a walk says who and how old, and its buttons say whom they are for`() {
        section(LiveState(walks = listOf(walk(1)), canShow = true))
        compose.onNodeWithText("Venner på tur").assertExists()
        compose.onNodeWithText("Kari Eksempel 1").assertExists()
        compose.onNodeWithText("For 3 s siden").assertExists()
        compose.onNodeWithTag("live-show").assertContentDescriptionEquals("Vis på kartet Kari Eksempel 1 @kari1").performClick()
        compose.onNodeWithTag("live-hide").assertContentDescriptionEquals("Skjul Kari Eksempel 1 @kari1").performClick()
        assertEquals(listOf("show ${liveSource(1)}", "hide ${liveSource(1)}"), pressed)
    }

    @Test
    fun `an old position is said to be last seen, and without one there is nothing to show`() {
        section(LiveState(walks = listOf(walk(1, age = 90), walk(2, age = null)), canShow = true))
        compose.onNodeWithText("Sist sett for 90 s siden").assertExists()
        compose.onNodeWithText("Ingen synlig posisjon").assertExists()
        val show = compose.onAllNodesWithTag("live-show")
        show[0].assertIsEnabled()
        show[1].assertIsNotEnabled()
    }

    @Test
    fun `while the map is not free it says so and Show waits`() {
        section(LiveState(walks = listOf(walk(1)), canShow = false))
        compose.onNodeWithText("Du kan vise turen når kartet er ledig.").assertExists()
        compose.onNodeWithTag("live-show").assertIsNotEnabled()
        compose.onNodeWithTag("live-hide").assertIsEnabled()
    }

    @Test
    fun `the open walk is centred again`() {
        section(LiveState(walks = listOf(walk(1)), focused = walk(1).grant, canShow = true))
        compose.onNodeWithText("Sentrer igjen").assertExists()
    }

    @Test
    fun `a failed read says so and can be tried again`() {
        section(LiveState(failed = true, canShow = true))
        compose.onNodeWithText("Kunne ikke bekrefte delingen. Oppdater for å prøve igjen.").assertExists()
        compose.onNodeWithTag("live-retry").performClick()
        assertEquals(listOf("retry"), pressed)
    }

    @Test
    fun `a hidden walk is named from the friendship and can be shown again, and one of nobody known is not listed`() {
        val hidden = mapOf(liveSource(1) to walk(1).grant, liveSource(2) to walk(2).grant)
        section(LiveState(hidden = hidden, canShow = true), listOf(friend(1)))
        compose.onNodeWithText("Ola Eksempel 1").assertExists()
        compose.onNodeWithText("@ola1").assertExists()
        compose.onNodeWithTag("live-show").performClick()
        compose.onNodeWithTag("live-hide").assertDoesNotExist()
        assertEquals(listOf("show ${liveSource(1)}"), pressed)
    }

    /** The card over its dot, with a walk open; the test moves what it is told. */
    private fun cardOnMap(): MutableStateFlow<LiveState> {
        val state = MutableStateFlow(LiveState(walks = listOf(walk(1)), focused = walk(1).grant))
        compose.setContent {
            TurLinkForestTheme {
                FriendCardPane(FriendsOnMap(state, {}, {}), remember { mutableIntStateOf(0) }) { Offset(300f, 500f) }
            }
        }
        compose.onNodeWithTag("live-friend-card").assertExists()
        compose.mainClock.autoAdvance = false
        return state
    }

    private fun drawnCards() = compose.onAllNodesWithTag("live-friend-card", useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `a withdrawn card shrinks away, out of reach meanwhile, and is then gone`() {
        val state = cardOnMap()
        compose.runOnUiThread { state.value = LiveState() }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("still on its way out", 1, drawnCards())
        compose.onNodeWithTag("live-friend-card").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(Motion.SMALL_MS + 100L)
        assertEquals(0, drawnCards())
    }

    @Test
    fun `a card that has to go at once does not shrink`() {
        val state = cardOnMap()
        compose.runOnUiThread { state.value = LiveState(cuts = 1) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, drawnCards())
    }

    @Test
    fun `going out of sight while the card shrinks takes it at once`() {
        val state = cardOnMap()
        compose.runOnUiThread { state.value = LiveState() }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, drawnCards())
        compose.runOnUiThread { state.value = LiveState(cuts = 1) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, drawnCards())
    }

    @Test
    fun `the card says the name and the age, and a press closes it`() {
        var closed = 0
        compose.setContent {
            TurLinkForestTheme {
                FriendCardView(FriendCard(liveSource(1), LatLon(61.63, 8.30), "Kari Eksempel", 50_000, Long.MAX_VALUE), { closed++ })
            }
        }
        compose.onNodeWithText("Kari Eksempel").assertExists()
        compose.onNodeWithText("Sist sett for 50 s siden").assertExists()
        compose.onNodeWithTag("live-friend-card").performClick()
        assertEquals(1, closed)
    }
}
