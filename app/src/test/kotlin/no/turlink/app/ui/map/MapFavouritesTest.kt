package no.turlink.app.ui.map

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.favourites.FakeFavouritesApi
import no.turlink.app.favourites.Favourite
import no.turlink.app.favourites.FavouritesJson
import no.turlink.app.favourites.MemoryGuestFavourites
import no.turlink.app.recording.Library
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.Walk
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.refusal
import no.turlink.app.routes.routeBody
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the map's model does with the favourite routes (`docs/map-screen.md` R51, R10a and R23). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapFavouritesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val stores = MemoryStores()
    private val api = FakeFavouritesApi()
    private val kept = MemoryGuestFavourites()
    private var stored: Login? = null
    private val models = mutableListOf<MapScreenModel>()
    private val mari = Owners.account(MARI.id)
    private val member = AccountUiState.SignedIn(MARI)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        RecordingGraph.install(
            RecordingGraph(
                walks = stores.walks,
                queue = stores.queue,
                originals = stores.originals,
                settings = MemorySettingsStore(),
                login = { stored },
                api = FakeServer(),
                clock = TestClock(),
                io = Dispatchers.Unconfined,
                favourites = api,
                guestFavourites = kept,
            ),
        )
    }

    @After
    fun tearDown() {
        runBlocking { models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        RecordingGraph.install(null)
        Dispatchers.resetMain()
    }

    private fun model() = MapScreenModel(app).also { models += it }

    private fun <T : Any> eventually(block: () -> T?): T {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(10)
        }
        error("did not happen")
    }

    private fun idle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun preview(id: String) = RoutesJson.preview(previewBody(routeBody(id)))!!

    /** The guest's favourites, the newest first, saved at rising times. */
    private fun guestHas(vararg ids: String) {
        kept.write(FavouritesJson.write(ids.mapIndexed { at, id -> Favourite(id, 10_000L - at, preview(id).summary) }))
    }

    private fun onPhone() = FavouritesJson.read(kept.read()).map { it.id }

    private fun MapScreenModel.signIn() {
        stored = Login("mari", mari)
        sessionNow(member, mapCovered = false)
        setOwner(mari)
    }

    private fun MapScreenModel.signOut() {
        stored = null
        sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        setOwner(Owners.GUEST)
    }

    private fun MapScreenModel.asked() = eventually { ui.value.adopt }

    /** How far Mari's account has been asked about, as the device has it. */
    private fun mark() = runBlocking { Library(stores.walks, stores.queue, FakeServer(), { null }).favouritesAskedUntil(mari) }

    /** A yes whose request has arrived, and whose answer waits for what is returned. */
    private fun MapScreenModel.saysYesAndWaits(): CompletableDeferred<Unit> {
        guestHas("a")
        signIn()
        asked()
        val answer = CompletableDeferred<Unit>()
        api.hold = answer
        adopt(true)
        eventually { api.calls.firstOrNull { it.startsWith("POST") } }
        return answer
    }

    @Test
    fun `a move answered while or after remove everything runs leaves no mark`() {
        for (over in listOf(false, true)) {
            val model = model()
            val answer = model.saysYesAndWaits()
            model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
            if (over) model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
            // The login is left as it was, so that nothing but the wipe stands in the way.
            answer.complete(Unit)
            idle()
            assertNull("erase over: $over", mark())
            api.calls.clear()
            model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        }
    }

    @Test
    fun `a move answered after the account was deleted leaves no mark, whether or not the map has heard of it`() {
        for (heard in listOf(false, true)) {
            val model = model()
            val answer = model.saysYesAndWaits()
            // As the app does it: the login goes, then what the device held for the account.
            stored = null
            runBlocking { stores.walks.removeOwner(mari) }
            if (heard) model.sessionNow(AccountUiState.SignedOut(message = AccountMessage.AccountDeleted), mapCovered = true)
            answer.complete(Unit)
            idle()
            assertNull("heard: $heard", mark())
            api.calls.clear()
        }
    }

    @Test
    fun `while a walk is recorded the sign-in asks about the trips and not about the favourites`() {
        runBlocking {
            stores.walks.putWalk(Walk("done", Owners.GUEST, startedAtMs = 5_000, running = false, endedAtMs = 6_000))
            // The account's own, as a guest's would do too: it is taken up again under the account (R10a).
            stores.walks.putWalk(Walk("running", mari, startedAtMs = 7_000, running = true))
        }
        guestHas("a")
        val model = model()
        model.signIn()
        val asked = model.asked()
        assertEquals(1, asked.trips)
        assertNull(asked.favourites)
    }

    @Test
    fun `the sign-in asks about trips and favourites in one, and a yes moves both once`() {
        runBlocking { stores.walks.putWalk(Walk("w1", Owners.GUEST, startedAtMs = 5_000, running = false, endedAtMs = 6_000)) }
        guestHas("b", "a")
        val model = model()
        model.signIn()
        val asked = model.asked()
        assertEquals(1, asked.trips)
        assertEquals(listOf("b", "a"), asked.favourites?.ids)

        model.adopt(true)
        eventually { onPhone().takeIf { it.isEmpty() } }
        assertEquals(listOf("b", "a"), api.of("mari"))
        eventually { runBlocking { stores.walks.walks(mari) }.takeIf { it.size == 1 } }
        assertEquals(10_000L, eventually { mark() })

        // The next sign-in asks nothing.
        model.signOut()
        model.signIn()
        idle()
        assertNull(model.ui.value.adopt)
        assertEquals(1, api.calls.count { it.startsWith("POST") })
    }

    @Test
    fun `a no is kept, and only what is saved after it is asked about`() {
        guestHas("a")
        val model = model()
        model.signIn()
        val asked = model.asked()
        assertEquals(0, asked.trips)
        model.adopt(false)
        idle()
        model.signOut()
        model.signIn()
        idle()
        assertNull(model.ui.value.adopt)

        model.signOut()
        kept.write(FavouritesJson.write(listOf(Favourite("b", 20_000, preview("b").summary)) + FavouritesJson.read(kept.read())))
        model.signIn()
        assertEquals(listOf("b"), model.asked().favourites?.ids)
        assertEquals(listOf("b", "a"), onPhone())
    }

    @Test
    fun `a move that fails is said, keeps everything and is asked again`() {
        guestHas("a")
        val model = model()
        model.signIn()
        model.asked()
        api.offline = true
        model.adopt(true)
        val note = eventually { model.ui.value.note as? Note.Text }
        assertEquals(R.string.map_adopt_failed, note.res)
        assertEquals("map-note-adopt-favourites", note.tag)
        assertEquals(listOf("a"), onPhone())

        api.offline = false
        model.signOut()
        model.signIn()
        model.asked()
        model.adopt(true)
        eventually { onPhone().takeIf { it.isEmpty() } }
        assertEquals(listOf("a"), api.of("mari"))
    }

    @Test
    fun `a question that waits when the account is left is not answered for the next`() {
        guestHas("a")
        val model = model()
        model.signIn()
        model.asked()
        model.signOut()
        assertNull(model.ui.value.adopt)
        model.adopt(true)
        idle()
        assertEquals(listOf("a"), onPhone())
        assertEquals(emptyList<String>(), api.calls)
    }

    @Test
    fun `the open finder reads the list of whoever is signed in, and shows no other's`() {
        api.of("mari") += "a"
        guestHas("g")
        val model = model()
        model.signIn()
        model.asked()
        model.adopt(false)
        model.setFinder(true)
        eventually {
            model.favourites.state.value.list
                ?.takeIf { list -> list.map { it.id } == listOf("a") }
        }

        model.setFinderTab(FinderTab.FAVOURITES)
        model.setQuery("Granlia")
        model.signOut()
        assertEquals("", model.ui.value.query)
        assertEquals(FinderTab.FAVOURITES, model.ui.value.finderTab)
        eventually {
            model.favourites.state.value.list
                ?.takeIf { list -> list.map { it.id } == listOf("g") }
        }
        assertNull(model.favourites.state.value.account)
    }

    @Test
    fun `a press of the star that does not go through is said`() {
        val model = model()
        model.signIn()
        model.setFinder(true)
        eventually { model.favourites.state.value.list }
        api.offline = true
        model.star(preview("a"), true)
        val note = eventually { model.ui.value.note as? Note.Text }
        assertEquals(R.string.routes_favourite_failed, note.res)
        assertEquals("map-note-favourite", note.tag)
    }

    /**
     * The note to log in again is up, and it is the only one that was posted: which of two would be on top depends on how the press
     * was resumed, so that another was never posted is what is asked.
     */
    private fun MapScreenModel.assertOnlyNoteIsToLogInAgain() {
        val note = ui.value.note as? Note.Text
        assertEquals("map-note-sign-in-again", note?.tag)
        assertEquals("notes posted", 1L, note?.key)
    }

    @Test
    fun `a press refused with the login that is there adds nothing to the note to log in again`() {
        val model = model()
        model.signIn()
        model.setFinder(true)
        eventually { model.favourites.state.value.list }
        api.refusal = refusal(401, "Unauthenticated.")
        model.star(preview("a"), true)
        eventually { api.calls.firstOrNull { it.startsWith("PUT") } }
        idle()
        model.assertOnlyNoteIsToLogInAgain()
    }

    @Test
    fun `a move refused with the login that is there adds nothing to the note to log in again`() {
        guestHas("a")
        val model = model()
        model.signIn()
        model.asked()
        api.refusal = refusal(401, "Unauthenticated.")
        model.adopt(true)
        eventually { api.calls.firstOrNull { it.startsWith("POST") } }
        idle()
        model.assertOnlyNoteIsToLogInAgain()
        assertEquals(listOf("a"), onPhone())
        assertNull(mark())
    }

    @Test
    fun `remove everything lets go of what was held`() {
        guestHas("a")
        val model = model()
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = false)
        model.setFinder(true)
        eventually { model.favourites.state.value.list }

        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered = true)
        assertNull(model.favourites.state.value.list)
        // The erase takes the preferences.
        kept.write("[]")
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        model.setFinder(true)
        val read = eventually { model.favourites.state.value.list }
        assertEquals(emptyList<Favourite>(), read)
        assertNotNull(model.favourites.state.value.owner)
    }
}
