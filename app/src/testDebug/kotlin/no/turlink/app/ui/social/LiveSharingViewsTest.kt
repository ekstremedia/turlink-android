package no.turlink.app.ui.social

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import no.turlink.app.BuildConfig
import no.turlink.app.follow.FollowState
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.recording.LiveEnd
import no.turlink.app.social.Direction
import no.turlink.app.social.Friendship
import no.turlink.app.social.FriendshipState
import no.turlink.app.sync.LiveLink
import no.turlink.app.sync.ShareBlock
import no.turlink.app.sync.SharePhase
import no.turlink.app.sync.ShareResult
import no.turlink.app.sync.SharedWith
import no.turlink.app.sync.SharingState
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    private var friends by mutableStateOf<List<Friendship>?>(listOf(friend(1), friend(2)))
    private val state = MutableStateFlow(SharingState(uuid = "w1", running = true))

    private val followed = MutableStateFlow<FollowState?>(null)

    private val sharing =
        OwnSharing(
            state = state,
            prepare = { pressed += "prepare" },
            share = { walk, ids, all ->
                pressed += "share $walk ${ids.sorted()} all=$all"
                answer
            },
            shareOnline = { walk, ids ->
                pressed += "online $walk ${ids.sorted()}"
                answer
            },
            shareLink = { walk, mask, password, route ->
                pressed += "link $walk $mask protected=${password != null} route=${route?.id}"
                answer
            },
            stop = { pressed += "stop" },
            dismiss = { pressed += "dismiss" },
            following = followed,
        )

    private fun section(): StateRestorationTester {
        val restore = StateRestorationTester(compose)
        restore.setContent {
            TurLinkForestTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val now by state.collectAsState()
                    ShareSection(now, friends, sharing)
                }
            }
        }
        return restore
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
    fun `online replaces a previous selection and asks for a snapshot of all accepted friends`() {
        answer = ShareResult.NOBODY_ONLINE
        section()
        press("live-friend-1")
        press("live-online")
        compose.onNodeWithTag("live-friend-1").assertDoesNotExist()
        compose.onNodeWithText("30 sekundene", substring = true).assertExists()
        press("live-confirm")
        compose.onNodeWithText("Ingen venner er på nett nå.", substring = true).assertExists()
        assertEquals(listOf("online w1 [1, 2]"), pressed)
        press("live-online")
        compose.onNodeWithTag("live-confirm").assertIsNotEnabled()
    }

    @Test
    fun `a plain link needs explicit confirmation even if the list of friends could not load`() {
        friends = null
        section()
        press("live-way-link")
        compose.onNodeWithText("Alle med lenken kan følge og dele videre", substring = true).assertExists()
        compose.onNodeWithTag("live-public-password").assertDoesNotExist()
        compose.onNodeWithTag("live-confirm").assertDoesNotExist()
        // Nothing is chosen for the person, and a name alone shows nothing of the walk.
        compose.onNodeWithTag("live-public-confirm").assertIsNotEnabled()
        press("live-public-name")
        compose.onNodeWithTag("live-public-confirm").assertIsNotEnabled()
        press("live-public-path")
        compose.onNodeWithTag("live-public-shown").assertTextEquals("Gått spor · Visningsnavn")
        assertTrue(pressed.isEmpty())
        press("live-public-confirm")
        assertEquals(listOf("link w1 17 protected=false route=null"), pressed)
    }

    @Test
    fun `rotation and a failed request retain the protected choice but forget the password`() {
        answer = ShareResult.FAILED
        val restore = section()
        press("live-way-link")
        press("live-public-all")
        press("live-public-protected")
        compose.onNodeWithTag("live-public-card").assertIsOff().assertIsNotEnabled()
        val field = compose.onNodeWithTag("live-public-password")
        val create = compose.onNodeWithTag("live-public-confirm")
        field.performTextReplacement("short")
        create.assertIsNotEnabled()
        field.performTextReplacement("sample phrase")
        create.assertIsEnabled()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("live-public-protected").assertIsOn()
        create.assertIsNotEnabled()
        field.performTextReplacement("sample phrase")
        press("live-public-confirm")
        compose.onNodeWithTag("live-public-protected").assertIsOn()
        create.assertIsNotEnabled()
        assertEquals(listOf("link w1 63 protected=true route=null"), pressed)
    }

    @Test
    fun `a protected link is handed off without the password and is removed as soon as Stop is pending`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.clearPrimaryClip()
        val link = LiveLink("x".repeat(22))
        val expected = ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL) + "/w#" + link.code
        state.value = state.value.copy(phase = SharePhase.SHARING, publicLink = true, protectedLink = true, link = link)
        section()
        compose.onNodeWithText("Lenken krever passord.", substring = true).assertExists()
        compose.onNodeWithText(link.code, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("live-way-friends").assertDoesNotExist()
        press("live-public-share")
        val chooser = shadowOf(app).nextStartedActivity
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals(expected, send?.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(clipboard.hasPrimaryClip())
        press("live-public-copy")
        assertEquals(expected, clipboard.primaryClip?.getItemAt(0)?.text)
        assertTrue(clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        press("live-public-open")
        assertEquals(expected, shadowOf(app).nextStartedActivity.dataString)
        compose.onNodeWithText("Stopp delingen for å endre", substring = true).assertExists()
        compose.onNodeWithTag("live-public-settings").assertDoesNotExist()
        press("live-stop")
        assertEquals(listOf("stop"), pressed)
        state.value = state.value.copy(phase = SharePhase.STOPPING)
        compose.onNodeWithTag("live-public-copy").assertDoesNotExist()
        compose.onNodeWithTag("live-public-share").assertDoesNotExist()
        compose.onNodeWithTag("live-way-friends").assertDoesNotExist()
    }

    @Test
    fun `a last tap on a stale frame cannot copy a blocked or replaced link`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.clearPrimaryClip()
        val seen = state.value.copy(phase = SharePhase.SHARING, publicLink = true, link = LiveLink("x".repeat(22)))
        compose.setContent { TurLinkForestTheme { LiveLinkActions(seen, sharing) } }
        for (now in listOf(seen.copy(block = ShareBlock.ZONES), seen.copy(link = LiveLink("y".repeat(22))))) {
            state.value = now
            compose.onNodeWithTag("live-public-copy").performClick()
            assertFalse(clipboard.hasPrimaryClip())
        }
    }

    @Test
    fun `a restored live link with no code available can still be stopped`() {
        state.value = state.value.copy(phase = SharePhase.SHARING, publicLink = true)
        section()
        compose.onNodeWithText("Lenken virker fortsatt.", substring = true).assertExists()
        compose.onNodeWithTag("live-public-copy").assertDoesNotExist()
        compose.onNodeWithTag("live-public-share").assertDoesNotExist()
        press("live-stop")
        assertEquals(listOf("stop"), pressed)
    }

    @Test
    fun `all and none choose everything on offer, and the picture goes with the trail`() {
        section()
        press("live-way-link")
        compose.onNodeWithTag("live-public-card").assertIsNotEnabled()
        press("live-public-all")
        compose.onNodeWithTag("live-public-card").assertIsOn()
        compose.onNodeWithText("Sosiale medier kan lagre", substring = true).assertExists()
        press("live-public-path")
        press("live-public-path")
        compose.onNodeWithTag("live-public-card").assertIsOff()
        press("live-public-none")
        compose.onNodeWithTag("live-public-confirm").assertIsNotEnabled()
        press("live-public-all")
        press("live-public-confirm")
        assertEquals(listOf("link w1 127 protected=false route=null"), pressed)
    }

    private fun route(
        id: String,
        mayShow: Boolean = true,
    ) = FollowState(id, null, listOf(listOf(LonLatPoint(1.0, 2.0), LonLatPoint(3.0, 4.0))), way = null, mayShow = mayShow)

    @Test
    fun `a planned route is offered only when it is the person's to show, and another one needs a new choice`() {
        followed.value = route("friend", mayShow = false)
        section()
        press("live-way-link")
        compose.onNodeWithTag("live-public-route").assertDoesNotExist()
        followed.value = route("r1")
        press("live-public-path")
        press("live-public-route")
        compose.onNodeWithText("Ruten kan røpe", substring = true).assertExists()
        followed.value = route("r2")
        compose.onNodeWithTag("live-public-route").assertIsOff()
        press("live-public-route")
        press("live-public-confirm")
        assertEquals(listOf("link w1 1 protected=false route=r2"), pressed)
    }

    @Test
    fun `an open link is changed from what it shows now`() {
        answer = ShareResult.UNCHANGED
        state.value =
            state.value.copy(phase = SharePhase.SHARING, publicLink = true, linkMask = 3, linkRoute = true, link = LiveLink("x".repeat(22)))
        section()
        compose.onNodeWithTag("live-public-now").assertTextEquals("Gått spor · Siste posisjon · Vis planlagt rute")
        // An unknown count is no zero, and keeps its line so that nothing under it moves when the count comes.
        compose.onNodeWithText("Ser på nå: –").assertExists()
        press("live-public-settings")
        compose.onNodeWithTag("live-public-path").assertIsOn()
        compose.onNodeWithText("Den delte ruten fjernes", substring = true).assertExists()
        press("live-public-position")
        press("live-public-save")
        assertEquals(listOf("link w1 1 protected=false route=null"), pressed)
        compose.onNodeWithText("Lenken ble ikke endret", substring = true).assertExists()
        // The change that did get through elsewhere is what the choices start from.
        state.value = state.value.copy(linkMask = 5, linkRoute = false, viewers = 2)
        compose.onNodeWithTag("live-public-now").assertTextEquals("Gått spor · Turtall")
        compose.onNodeWithText("Ser på nå: 2").assertExists()
    }

    @Test
    fun `a link without contact says that those who follow are told`() {
        state.value = state.value.copy(phase = SharePhase.UNVERIFIED, publicLink = true, waits = true)
        section()
        compose.onNodeWithText("Mistet kontakten. Prøver igjen").assertExists()
        compose.onNodeWithText("De som følger lenken", substring = true).assertExists()
        state.value = state.value.copy(phase = SharePhase.STOPPING)
        compose.onNodeWithText("opptil 30 minutter. Nye posisjoner", substring = true).assertExists()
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
        compose.onNodeWithText("Deler direkte").assertExists()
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
        compose.onNodeWithText("Del turen direkte").assertExists()
        compose.onNodeWithTag("map-live-share").performClick()
        compose.onNodeWithTag("map-live-stop").assertDoesNotExist()
        assertEquals(listOf("open"), pressed)
    }

    @Test
    fun `the button says shared only while it is verified, and Stop stands until it is confirmed`() {
        state.value = SharingState(uuid = "w1", running = true, phase = SharePhase.SHARING)
        bar()
        compose.onNodeWithText("Deler direkte").assertExists()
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

    @Test
    fun `a lost change is told from the walk's state, so that leaving the screen hides nothing`() {
        state.value =
            state.value.copy(phase = SharePhase.UNVERIFIED, publicLink = true, linkMask = 7, changing = true)
        section()
        compose.onNodeWithText("TurLink sjekker om endringen kom med", substring = true).assertExists()
        state.value = state.value.copy(phase = SharePhase.SHARING, linkMask = 3, changing = false, unchanged = true)
        compose.onNodeWithText("Lenken ble ikke endret", substring = true).assertExists()
    }

    @Test
    fun `what friends would see is not said of a link`() {
        section()
        compose.onNodeWithText("Du deler sporet fra starten", substring = true).assertExists()
        press("live-way-link")
        compose.onNodeWithText("Du deler sporet fra starten", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Stopper du uten nett", substring = true).assertExists()
    }
}
