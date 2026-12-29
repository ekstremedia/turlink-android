package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.links.ViewLink
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecorderState
import no.turlink.app.sync.Reply
import no.turlink.app.trips.sharedTripBody
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A link's `walk=`: the question it asks before anything is followed (`map-link-walk`) and the permission pane it may then wait
 * behind (`docs/map-screen.md`, "As built (the map's view in a short address)").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class LinkWalkPaneTest : MapPaneHarness() {
    private val code = "ExampleCode0000000000x"

    /** The panes and the map's dialogs, after a link whose share names the walk [name]. */
    private fun asked(name: String? = "Delt tur") {
        sharedReply = {
            Reply(200, sharedTripBody("u1", access = "link").also { it.getJSONObject("trip").put("name", name ?: JSONObject.NULL) })
        }
        compose.setContent {
            val ui by model.ui.collectAsState()
            Panes()
            TurLinkForestTheme(darkTheme = false) {
                Dialogs(model, ui, RecorderState(), now = 0, language = "nb", owner = Owners.GUEST, onSignIn = {}, onLogout = {})
            }
        }
        // A slow storage, so that the answer always comes after the screen has settled, as on a busy machine.
        beforeWalksRead = { Thread.sleep(200) }
        change { model.openLink(ViewLink(walk = code)) }
        // The answer comes from a background thread to the main looper, which is this thread: it is run while waiting.
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            model.ui.value.linkAsk != null
        }
        compose.waitForIdle()
    }

    private fun closePermissionPane() {
        change { model.setPermission(PermissionNote.EXPLAIN) }
        press("map-permission-close")
    }

    @Test
    fun `the question names the walk, who shared it and what following needs`() {
        asked()

        compose.onNodeWithTag("map-link-walk").assertIsDisplayed()
        compose.onNodeWithTag("map-link-walk-name").assertTextEquals("Delt tur")
        compose.onNodeWithText("Delt av Ola Nordmann").assertIsDisplayed()
        compose.onNodeWithText("For å følge turen trenger appen posisjonen din.").assertIsDisplayed()
        // Nothing is followed, so there is nothing to replace.
        compose.onNodeWithText("Den tar plassen til ruten du følger nå.").assertDoesNotExist()
    }

    @Test
    fun `with the location allowed it says nothing of it, and a walk with no name is still asked about`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        asked(name = null)

        compose.onNodeWithTag("map-link-walk-name").assertTextEquals("En delt tur")
        compose.onNodeWithText("For å følge turen trenger appen posisjonen din.").assertDoesNotExist()
    }

    @Test
    fun `Not now closes the question and asks nothing more`() {
        asked()

        press("map-link-walk-not-now")

        compose.onNodeWithTag("map-link-walk").assertDoesNotExist()
        assertNull(model.ui.value.linkAsk)
        assertFalse(model.ui.value.walkAsk)
    }

    @Test
    fun `closing the permission pane forgets a link's walk`() {
        asked()
        press("map-link-walk-follow")
        compose.onNodeWithTag("map-link-walk").assertDoesNotExist()
        assertTrue(model.ui.value.walkAsk)

        closePermissionPane()

        assertFalse(model.ui.value.walkAsk)
    }

    @Test
    fun `closing it ends the person's own Walk the same trip too`() {
        screen()
        change { model.askWalkShared(code) }

        closePermissionPane()

        assertFalse(model.ui.value.walkAsk)
    }
}
