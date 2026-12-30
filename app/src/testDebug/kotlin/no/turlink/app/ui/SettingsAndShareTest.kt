package no.turlink.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountSettings
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.AccountUser
import no.turlink.app.account.LinkLifetime
import no.turlink.app.account.Remote
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.Cleaned
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.SensorKey
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.Zone
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.ShareRequest
import no.turlink.app.social.SharesModel
import no.turlink.app.social.Wire
import no.turlink.app.sync.Reply
import no.turlink.app.ui.map.CleaningZone
import no.turlink.app.ui.map.Note
import no.turlink.app.ui.map.ZonesSection
import no.turlink.app.ui.map.noteText
import no.turlink.app.ui.settings.ChangelogContent
import no.turlink.app.ui.settings.Release
import no.turlink.app.ui.settings.SettingsOverview
import no.turlink.app.ui.settings.SettingsPage
import no.turlink.app.ui.social.ShareScreen
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The settings and the share sheet as drawn: rows that show what is set, a picker behind each, and the main action in view (D47). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb-w360dp-h640dp")
class SettingsAndShareTest {
    @get:Rule
    val compose = createComposeRule()

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    /** The node, once the answer that brings it is drawn. */
    private fun coming(tag: String): SemanticsNodeInteraction {
        compose.waitUntil { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        return node(tag)
    }

    // ---- The settings

    private var device by mutableStateOf(DeviceSettings())
    private val patches = mutableListOf<SettingsPatch>()
    private val opened = mutableListOf<SettingsPage>()
    private val account =
        AccountSettings(hideEndsMeters = 350, shareGpx = false, linkLifetime = LinkLifetime.Never, acceptFriendRequests = true)

    private fun signedIn(busy: Boolean = false) =
        AccountUiState.SignedIn(AccountUser(1, "Kari", "kari", "kari@example.test"), settings = Remote.Loaded(account), busy = busy)

    private fun settings(
        state: AccountUiState = signedIn(),
        zones: Int = 0,
    ) = compose.setContent {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SettingsOverview(
                state = state,
                activeLocale = AppLocale.NB,
                settings = device,
                zoneCount = zones,
                onChangeAccount = { patches += it },
                onChangeDevice = { device = it(device) },
                onRetry = {},
                onRemoveEverything = {},
                onOpen = { opened += it },
                onOpenAccount = {},
            )
        }
    }

    @Test
    fun `a guest can open the public release history`() {
        settings(state = AccountUiState.SignedOut())
        node("map-changelog-open").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(SettingsPage.CHANGELOG), opened)
    }

    @Test
    fun `a failed read can be retried in the selected language`() {
        val requests = mutableListOf<AppLocale>()
        compose.setContent {
            ChangelogContent(AppLocale.NN) {
                requests += it
                if (requests.size == 1) null else listOf(Release("2026-12-01", "Nettstaden", "v2026.12.01", listOf("Ny rute")))
            }
        }
        coming("map-changelog-retry").performClick()
        compose.onNodeWithText("Ny rute").assertIsDisplayed()
        assertEquals(listOf(AppLocale.NN, AppLocale.NN), requests)
    }

    @Test
    fun `a row shows what is set, and its picker changes it and closes`() {
        settings()
        node("map-setting-upload").performScrollTo().assertTextContains("Mens jeg tar opp").assertHeightIsAtLeast(48.dp)
        node("map-setting-upload-after").assertDoesNotExist()

        node("map-setting-upload").performClick()
        node("map-setting-upload-live").assertIsSelected()
        node("map-setting-upload-after").assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(UploadMode.AFTER, device.upload)
        node("map-setting-upload-after").assertDoesNotExist()
        node("map-setting-upload").assertTextContains("Etter turen")
    }

    @Test
    fun `a zone that is cleaned out of past trips says how far it has come, and no other is begun meanwhile`() {
        var cleaning by mutableStateOf<CleaningZone?>(null)
        val zones = listOf(Zone(1, 60.0, 10.0, 300.0, null, 0.0, 0.3), Zone(2, 61.0, 10.0, 300.0, null, 0.0, 0.3))
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ZonesSection(zones, cleaning, signedIn = true, onAdd = {}, onResize = { _, _ -> }, onRemove = {}) {
                    cleaning = CleaningZone(it.id)
                }
            }
        }
        val explained = "Enheten forteller serveren hvilke strekk som skal slettes, aldri hvor området ligger."
        node("map-zone-clean-note-1").assertTextEquals(explained)

        node("map-zone-clean-1").performScrollTo().performClick()
        node("map-zone-clean-note-1").assertTextEquals(explained)
        cleaning = CleaningZone(1, looked = 12, total = 150)
        compose.waitForIdle()

        node("map-zone-clean-note-1").assertTextEquals("Turer sjekket: 12 av 150.")
        node("map-zone-clean-note-2").assertTextEquals(explained)
        node("map-zone-clean-1").assertIsNotEnabled()
        node("map-zone-clean-2").assertIsNotEnabled()
        cleaning = null
        compose.waitForIdle()
        node("map-zone-clean-2").assertIsEnabled()
    }

    @Test
    fun `a clean that stopped says what was cleaned, how far it came and why`() {
        var note by mutableStateOf<Note>(
            Note.CleaningStopped(Cleaned(12, 3, Cleaned.Stopped.RATE_LIMITED, total = 150), R.string.map_error_rate_limited, key = 1),
        )
        compose.setContent { Text(noteText(note), Modifier.testTag("said")) }
        node("said").assertTextEquals("Turer renset: 3. Turer sjekket: 12 av 150. For mange forespørsler. Prøv igjen om litt.")
        note = Note.CleaningStopped(Cleaned(12, 1, Cleaned.Stopped.CHANGED, total = 150), why = null, key = 2)
        compose.waitForIdle()
        node("said").assertTextEquals("Tur renset: 1. Turer sjekket: 12 av 150.")
    }

    @Test
    fun `a value the account holds that is no preset is shown and offered, and never is a choice of its own`() {
        settings()
        node("map-setting-share-hide-ends").performScrollTo().assertTextContains("350 m").performClick()
        node("map-setting-share-hide-ends-350").assertIsSelected()
        node("map-setting-share-hide-ends-500").performClick()
        node("map-setting-share-days").performScrollTo().assertTextContains("For alltid").performClick()
        node("map-setting-share-days-never").assertIsSelected()
        node("map-setting-share-days-7").performClick()

        assertEquals(listOf(SettingsPatch(hideEndsMeters = 500), SettingsPatch(linkLifetime = LinkLifetime.Days(7))), patches)
    }

    @Test
    fun `the account's rows are never locked, and one that was refused says why under itself`() {
        settings(signedIn(busy = true).copy(refused = mapOf(SettingName.ShareGpx to AccountMessage.Generic)))
        node("map-setting-share-hide-ends").assertIsEnabled()
        node("map-setting-share-gpx").assertIsEnabled()
        node("map-setting-share-gpx-error").assertTextEquals("Noe gikk galt.")
        node("map-setting-friend-requests-error").assertDoesNotExist()
    }

    @Test
    fun `the sensors are counted on one row and the zones on another, and each opens its page`() {
        device = DeviceSettings().let { it.copy(sensors = it.sensors - SensorKey.STEPS) }
        settings(zones = 2)
        node("map-setting-sensor-steps").assertDoesNotExist()
        node("map-setting-sensors").performScrollTo().assertTextContains("5 av 6 er på").performClick()
        node("map-zones-open").performScrollTo().assertTextContains("2 områder. De ligger bare på denne enheten.").performClick()
        node("map-setting-help").performScrollTo().performClick()
        node("map-credits-open").performScrollTo().performClick()
        assertEquals(listOf(SettingsPage.SENSORS, SettingsPage.ZONES, SettingsPage.HELP, SettingsPage.CREDITS), opened)
    }

    @Test
    fun `a guest has every setting of the device, and a way to log in where the account's would be`() {
        settings(AccountUiState.SignedOut())
        node("settings-login").performScrollTo().assertIsDisplayed()
        node("map-setting-share-gpx").assertDoesNotExist()
        listOf(
            "map-setting-language",
            "map-setting-theme",
            "map-setting-layer",
            "map-zones-open",
            "map-setting-upload",
            "map-setting-network",
        ).plus(listOf("map-setting-interval", "map-setting-sensors", "map-setting-screen", "map-setting-help", "map-remove-all"))
            .forEach { node(it).performScrollTo().assertIsDisplayed() }
    }

    // ---- The share sheet

    private val api = FakeSocialApi()
    private val link = Wire.share("L1", "link", code = "ExampleCode0000000000x")

    private fun sheet() {
        val model = SharesModel(api, { "token" }, "trip-1")
        compose.setContent { ShareScreen(model, rememberCoroutineScope(), title = "Kveldstur", onBack = {}, onOpenFriends = {}) }
        coming("share-way")
    }

    @Test
    fun `Make a link is in view without scrolling on a small phone, with what the link will be above it`() {
        sheet()
        node("share-link-intro")
            .assertIsDisplayed()
            .assertTextContains("navnet ditt", substring = true)
            .assertTextContains("sende lenken videre", substring = true)
        assertEquals(0, api.made.size)
        node("share-expiry").assertIsDisplayed().assertTextContains("7 dager")
        node("share-hide").assertIsDisplayed().assertTextContains("500 m")
        node("share-gpx").assertIsDisplayed()
        node("share-make").assertIsDisplayed()
        node("share-friends").assertDoesNotExist()
    }

    @Test
    fun `the link is made with what the rows show, and comes into view with Share and Copy`() {
        api.makeReply = { Reply(201, Wire.sharesBody(link)) }
        sheet()
        node("share-expiry").performClick()
        node("share-expiry-never").performClick()
        node("share-hide").performClick()
        node("share-hide-0").performClick()
        node("share-gpx").performClick().assertIsOff()
        node("share-make").performClick()
        coming("share-send").assertIsDisplayed()

        assertEquals(ShareRequest.Link(hideEndsM = 0, gpx = false, expiresInDays = null), api.made.single())
        node("share-copy").assertIsDisplayed()
    }

    @Test
    fun `a share with friends is counted from the link's side, and what was chosen there is kept while looking at the link`() {
        val friend = Wire.share("F1", "friend", friend = Triple(12, "Ola", "ola"))
        api.sharesReply = { Reply(200, Wire.sharesBody(link, friend)) }
        api.friendsReply = { Reply(200, Wire.friendsBody(Wire.friendship(12, "ola"))) }
        sheet()
        node("share-way-friends").assertTextContains("Med venner (1)").performClick()
        node("share-make").assertDoesNotExist()
        node("share-friends-make").performScrollTo().assertIsNotEnabled()
        node("share-friends-every").performScrollTo().performClick()

        node("share-way-link").performScrollTo().assertTextContains("Med lenke (1)").performClick()
        node("share-withdraw-L1").performScrollTo().assertIsDisplayed()
        node("share-way-friends").performScrollTo().performClick()

        node("share-friends-every").performScrollTo().assertIsSelected()
        node("share-withdraw-F1").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Save closes the row's form when the share was changed, and leaves it open when it was not`() {
        val friend = Wire.share("F1", "friend", friend = Triple(12, "Ola", "ola"))
        api.sharesReply = { Reply(200, Wire.sharesBody(friend)) }
        api.friendsReply = { Reply(200, Wire.friendsBody(Wire.friendship(12, "ola"))) }
        sheet()
        node("share-way-friends").performClick()
        node("share-change-F1").performScrollTo().performClick()

        api.changeReply = { Reply(429) }
        coming("share-edit-save-F1").performScrollTo().performClick()
        coming("share-error")
        node("share-edit-F1").assertExists()

        api.changeReply = { Reply(200, JSONObject().put("share", friend)) }
        node("share-edit-save-F1").performScrollTo().performClick()
        coming("share-change-F1")
        node("share-edit-F1").assertDoesNotExist()
    }

    @Test
    fun `with the answer and the list both lost the sheet says that it is uncertain and offers to read it again`() {
        sheet()
        api.makeReply = {
            api.sharesReply = { Reply(0) }
            Reply(0)
        }
        node("share-make").performClick()
        coming("share-retry")
        node("share-error").assertTextEquals("Vi fikk ikke bekreftet endringen. Sjekk listen før du prøver igjen.")

        api.sharesReply = { Reply(200, Wire.sharesBody(Wire.share("L1", "link", code = "ExampleCode0000000000x"))) }
        node("share-retry").performClick()
        coming("share-row-L1")
        node("share-error").assertDoesNotExist()
    }

    @Test
    fun `the focus has somewhere to go when the last share is withdrawn`() {
        val everyone = Wire.share("E1", "all_friends")
        api.sharesReply = { Reply(200, Wire.sharesBody(link, everyone)) }
        api.friendsReply = { Reply(200, Wire.friendsBody(Wire.friendship(12, "ola"))) }
        sheet()
        node("share-withdraw-L1").performScrollTo().performClick()
        coming("share-none").assertIsFocused()

        node("share-way-friends").performScrollTo().performClick()
        node("share-withdraw-E1").performScrollTo().performClick()
        compose.waitUntil { compose.onAllNodesWithTag("share-friends-title").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        node("share-friends-intro").assertIsFocused()
    }
}
