package no.turlink.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import no.turlink.app.account.AccountViewModel
import no.turlink.app.account.ApiResult
import no.turlink.app.account.FakeAccountApi
import no.turlink.app.account.FakeLocalData
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.Session
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.sync.FakeServer
import no.turlink.app.ui.map.MapScreenModel
import no.turlink.app.ui.settings.SettingsPage
import no.turlink.app.ui.settings.SettingsScreen
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The settings' own pages (R43): one slides in over the overview, and out again on Back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class SettingsSlidesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var model: MapScreenModel
    private var page by mutableStateOf(SettingsPage.OVERVIEW)
    private val api = FakeAccountApi()
    private lateinit var account: AccountViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        val stores = MemoryStores()
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { null },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
            ),
        )
        model = MapScreenModel(app)
        val store = InMemorySessionStore().also { it.stored = Session(api.issueToken(), api.user) }
        account = AccountViewModel(api, store, FakeLocalData(), { "Phone" }, Dispatchers.Main.immediate)
        compose.setContent {
            SettingsScreen(
                viewModel = account,
                device = model,
                activeLocale = AppLocale.NB,
                page = page,
                onPage = { page = it },
                onBack = {},
                onOpenAccount = {},
                onAddZone = {},
            )
        }
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        RecordingGraph.install(null)
    }

    private fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun left(tag: String) = drawn(tag).getUnclippedBoundsInRoot().left

    private fun finish() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun `a reason a setting was not saved is gone once the settings that showed it are left`() {
        api.failure = ApiResult.Throttled
        compose.onNodeWithTag("map-setting-share-gpx").performScrollTo().performClick()
        drawn("map-setting-share-gpx-error").assertExists()

        // The line came below the window: it has not been read, and leaving does not take it away.
        compose.runOnUiThread { account.clearMessage() }
        drawn("map-setting-share-gpx-error").assertExists()

        drawn("map-setting-share-gpx-error").performScrollTo()
        compose.waitForIdle()
        compose.runOnUiThread { account.clearMessage() }

        drawn("map-setting-share-gpx-error").assertDoesNotExist()
    }

    @Test
    fun `a page of the settings slides in over the overview, and out to the right on Back`() {
        val rest = left("map-settings")
        compose.mainClock.autoAdvance = false

        compose.runOnUiThread {
            page = SettingsPage.ZONES
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)

        val coming = left("map-zones")
        assertTrue("$coming", coming > rest && coming < 360.dp)
        drawn("map-settings").assertExists()
        compose.onNodeWithTag("map-settings").assertDoesNotExist()
        finish()
        drawn("map-settings").assertDoesNotExist()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("settings-back").performClick()
        compose.mainClock.advanceTimeBy(150)

        val going = left("map-zones")
        assertTrue("$going", going > rest && going < 360.dp)
        compose.onNodeWithTag("map-zones").assertDoesNotExist()
        compose.onNodeWithTag("map-settings").assertExists()
        finish()
        drawn("map-zones").assertDoesNotExist()
    }
}
