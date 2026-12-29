package no.turlink.app.ui.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.recording.LiveEnd
import no.turlink.app.social.Direction
import no.turlink.app.social.Friendship
import no.turlink.app.social.FriendshipState
import no.turlink.app.sync.ShareBlock
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.ShareResult
import no.turlink.app.sync.SharedWith
import no.turlink.app.sync.SharingState
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sharing one's own walk, as the person meets it (`docs/map-screen.md`: `map-live-share`, `map-live-stop`, `live-audience`,
 * `live-all`, `live-friend-{id}`, `live-confirm`, `live-stop`, `map-live-note`, `map-fullscreen-live`; D72), with made-up people.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class LiveSharingViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val pressed = mutableListOf<String>()
    private var answer = ShareResult.SHARED

    private fun friend(n: Int) = Friendship(n, FriendshipState.ACCEPTED, Direction.OUTGOING, "Ola Eksempel $n", "ola$n")

    private var friends by mutableStateOf(listOf(friend(1), friend(2)))
    private val state = MutableStateFlow(SharingState(uuid = "w1", running = true))

    private val sharing =
        OwnSharing(
            state = state,
            prepare = { pressed += "prepare" },
            share = { walk, ids, all ->
                pressed += "share $walk ${ids.sorted()} all=$all"
                answer
            },
            stop = { pressed += "stop" },
            dismiss = { pressed += "dismiss" },
        )

    private fun section() {
        compose.setContent {
            TurLinkForestTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val now by state.collectAsState()
                    ShareSection(now, friends, sharing)
                }
            }
        }
    }

    private fun bar() {
        compose.setContent {
            TurLinkForestTheme {
                val now by state.collectAsState()
                ShareBar(now, { pressed += "open" }, sharing.stop, sharing.dismiss)
            }
        }
    }

    private fun press(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun `before the choice it says what friends will see, also that hiding the ends does not apply`() {
        section()
        compose.onNodeWithText("Du deler sporet fra starten", substring = true).assertExists()
        compose.onNodeWithText("«Skjul start og slutt» gjelder ikke her", substring = true).assertExists()
        compose.onNodeWithTag("live-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("live-stop").assertDoesNotExist()
        assertEquals(emptyList<String>(), pressed)
    }

    @Test
    fun `the chosen friends are sent, and all of them as all`() {
        section()
        press("live-friend-2")
        press("live-confirm")
        press("live-all")
        press("live-confirm")
        assertEquals(listOf("share w1 [2] all=false", "share w1 [1, 2] all=true"), pressed)
    }

    @Test
    fun `a box ticked for one walk is not ticked for the next`() {
        section()
        press("live-friend-1")
        compose.runOnUiThread { state.value = SharingState(uuid = "w2", running = true) }
        compose.onNodeWithTag("live-confirm").assertIsNotEnabled()
    }

    @Test
    fun `a list that changed clears the choice and says so`() {
        section()
        press("live-friend-1")
        compose.onNodeWithTag("live-confirm").assertIsEnabled()
        compose.runOnUiThread { friends = listOf(friend(1)) }
        compose.onNodeWithTag("live-confirm").assertIsNotEnabled()
        compose.onNodeWithText("Listen har endret seg. Se gjennom den og velg på nytt.").assertExists()
    }

    @Test
    fun `a choice that did not end in shared says why`() {
        answer = ShareResult.OFFLINE
        section()
        press("live-friend-1")
        press("live-confirm")
        compose.onNodeWithText("Du må være på nett", substring = true).assertExists()
    }

    @Test
    fun `a walk that cannot be shared says why and offers no choice`() {
        state.value = SharingState(uuid = "w1", running = true, block = ShareBlock.ZONES)
        section()
        compose.onNodeWithTag("live-friend-1").assertDoesNotExist()
        compose.onNodeWithTag("live-confirm").assertDoesNotExist()
        compose.onNodeWithText("denne turen kan ikke deles", substring = true).assertExists()
    }

    @Test
    fun `a walk that can never be shared is told in words true whatever made it so`() {
        state.value = SharingState(uuid = "w1", running = true, block = ShareBlock.NEVER)
        section()
        compose.onNodeWithTag("live-confirm").assertDoesNotExist()
        compose.onNodeWithText("Denne turen kan ikke deles. Neste tur kan du dele.").assertExists()
    }

    @Test
    fun `uploads that are not while recording are named as the reason`() {
        state.value = SharingState(uuid = "w1", running = true, block = ShareBlock.UPLOAD)
        section()
        compose.onNodeWithTag("live-confirm").assertDoesNotExist()
        compose.onNodeWithText("Mens jeg tar opp", substring = true).assertExists()
    }

    @Test
    fun `Stop is there while a choice is on its way, and a second choice is not`() {
        state.value = SharingState(uuid = "w1", running = true, working = true)
        section()
        press("live-friend-1")
        compose.onNodeWithTag("live-confirm").assertIsNotEnabled()
        press("live-stop")
        assertEquals(listOf("stop"), pressed)
    }

    @Test
    fun `while it stands it names who sees the walk and has Stop`() {
        state.value =
            SharingState(
                uuid = "w1",
                running = true,
                phase = SharePhase.SHARING,
                audience = listOf(SharedWith(1, pending = false), SharedWith(2, pending = true)),
                untilMs = 1_766_100_000_000,
            )
        section()
        compose.onNodeWithText("Deler turen").assertExists()
        compose.onNodeWithText("Ola Eksempel 2 (@ola2) · Venter på svar", substring = true).assertExists()
        compose.onNodeWithText("Deles senest til", substring = true).assertExists()
        press("live-stop")
        assertEquals(listOf("stop"), pressed)
    }

    @Test
    fun `somebody who sees the walk and is not on the list read is not left out`() {
        state.value = SharingState(uuid = "w1", running = true, phase = SharePhase.SHARING, audience = listOf(SharedWith(9, false)))
        section()
        compose.onNodeWithText("Kunne ikke bekrefte delingen", substring = true).assertExists()
    }

    @Test
    fun `on the map the button opens the friends screen and there is no Stop while nothing is shared`() {
        bar()
        compose.onNodeWithText("Del denne turen").assertExists()
        compose.onNodeWithTag("map-live-share").performClick()
        compose.onNodeWithTag("map-live-stop").assertDoesNotExist()
        assertEquals(listOf("open"), pressed)
    }

    @Test
    fun `the button says shared only while it is verified, and Stop stands until it is confirmed`() {
        state.value = SharingState(uuid = "w1", running = true, phase = SharePhase.SHARING)
        bar()
        compose.onNodeWithText("Deler turen").assertExists()
        state.value = state.value.copy(phase = SharePhase.UNVERIFIED)
        compose.onNodeWithText("Turen kan fortsatt være delt").assertExists()
        state.value = state.value.copy(phase = SharePhase.STOPPING)
        compose.onNodeWithText("Venter på bekreftelse på stopp").assertExists()
        compose.onNodeWithTag("map-live-stop").performClick()
        assertEquals(listOf("stop"), pressed)
    }

    @Test
    fun `a sharing that stopped by itself says why until it is closed`() {
        state.value = SharingState(uuid = "w1", running = true, ended = LiveEnd.LAPSED)
        bar()
        compose.onNodeWithText("ikke fikk kontakt med TurLink i tide", substring = true).assertExists()
        compose.onNodeWithTag("map-live-note-close").assertContentDescriptionEquals("Lukk").performClick()
        assertEquals(listOf("dismiss"), pressed)
    }

    /** Stop was sent for and has no `204`: friends may still see, whatever reason is already on the walk. */
    private val stoppingWithReason =
        SharingState(uuid = "w1", running = true, phase = SharePhase.STOPPING, ended = LiveEnd.ZONES)

    @Test
    fun `the map does not say that sharing has stopped while the Stop is unconfirmed`() {
        state.value = stoppingWithReason
        bar()
        compose.onNodeWithTag("map-live-note").assertDoesNotExist()
        compose.onNodeWithText("Delingen har stoppet", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Venter på bekreftelse på stopp").assertExists()
        state.value = stoppingWithReason.copy(phase = SharePhase.OFF)
        compose.onNodeWithText("Delingen har stoppet", substring = true).assertExists()
    }

    @Test
    fun `the section does not say that sharing has stopped while the Stop is unconfirmed`() {
        state.value = stoppingWithReason
        section()
        compose.onNodeWithTag("map-live-note").assertDoesNotExist()
        compose.onNodeWithText("Delingen har stoppet", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("live-stop").assertExists()
    }

    @Test
    fun `that it is being stopped may be said before the Stop is confirmed`() {
        state.value = stoppingWithReason.copy(ended = LiveEnd.UNCONFIRMED)
        bar()
        compose.onNodeWithText("så den blir stoppet", substring = true).assertExists()
    }

    @Test
    fun `the map says that an earlier walk's Stop is unconfirmed, with no Stop for the new walk`() {
        state.value = SharingState(uuid = "w2", running = true, earlierStopping = true)
        bar()
        compose.onNodeWithTag("map-live-earlier").assertExists()
        compose.onNodeWithText("forrige tur", substring = true).assertExists()
        compose.onNodeWithTag("map-live-stop").assertDoesNotExist()
    }

    @Test
    fun `the section says that an earlier walk's Stop is unconfirmed`() {
        state.value = SharingState(uuid = "w2", running = true, earlierStopping = true)
        section()
        compose.onNodeWithText("forrige tur", substring = true).assertExists()
    }

    @Test
    fun `the sign in full screen is named for what it stands for`() {
        compose.setContent { TurLinkForestTheme { LiveSharingSign(SharePhase.UNVERIFIED) } }
        compose.onNodeWithTag("map-fullscreen-live").assertContentDescriptionEquals("Turen kan fortsatt være delt")
    }
}
