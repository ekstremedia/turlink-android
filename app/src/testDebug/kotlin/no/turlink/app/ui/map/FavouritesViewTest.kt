package no.turlink.app.ui.map

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.unit.dp
import no.turlink.app.favourites.AccountFavourites
import no.turlink.app.favourites.Favourite
import no.turlink.app.favourites.FavouriteTrouble
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Owners
import no.turlink.app.routes.RouteWords
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.walkerBody
import no.turlink.app.routes.walkerNotice
import no.turlink.app.trips.FinderStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Favoritter" in "Mine and shared" and the star beside the ✕, as they are seen and pressed (`docs/map-screen.md` R51). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "nb-w400dp-h800dp")
class FavouritesViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(FavouritesState())
    private var query by mutableStateOf("")
    private val done = mutableListOf<String>()

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private val kept = Favourite("a", 2, RoutesJson.summaryOf(routeBody("a")))
    private val lost = Favourite("b", 1, gone = true, number = "12")

    private fun view(
        first: FavouritesState,
        signedIn: Boolean = false,
    ) {
        state = first
        compose.setContent {
            val resources = LocalResources.current
            Box(Modifier.fillMaxWidth().height(700.dp)) {
                MineAndShared(
                    groups = null,
                    query = query,
                    status = FinderStatus.READY,
                    sharedKnown = true,
                    signedIn = signedIn,
                    languageTag = "nb",
                    onQuery = { query = it },
                    onOpen = {},
                    onMine = {},
                    onSignIn = {},
                    onAdd = {},
                    favourites =
                        FavouritesUi(
                            state = state,
                            words = RouteWords(NumbersFormat.style("nb")) { id, args -> resources.getString(id, *args) },
                            position = null,
                            onOpen = { done += "open ${it.id}" },
                            onRemove = { done += "remove $it" },
                            onRetry = { done += "retry" },
                        ),
                )
            }
        }
    }

    @Test
    fun `a guest's favourites stand first, one that is gone can only be removed, and it is said where they are kept`() {
        view(FavouritesState(owner = Owners.GUEST, guest = listOf(kept, lost)))
        node("map-finder-favourites").assertTextContains("Favoritter")
        node("route-favourites-guest").assertTextContains("Favorittene ligger på denne enheten. Logg inn for å beholde dem.")
        node("route-remove-b").assertContentDescriptionEquals("Fjern fra favoritter: Rute 12").assertHeightIsAtLeast(48.dp)
        node("route-remove-b").performClick()
        compose.onNodeWithTag("route-kept-a").performClick()
        assertEquals(listOf("remove b", "open a"), done)
    }

    @Test
    fun `a favourite that a walker has made says so, and is not under the catalogue's credit`() {
        val national = RoutesJson.preview(previewBody(routeBody("a")))!!.notice
        val walkers = Favourite("w", 3, RoutesJson.summaryOf(walkerBody("w")), notice = RoutesJson.noticeOf(walkerNotice()))
        val owner = Owners.account(1)

        // A guest's own notice on each, an account's one for all.
        view(FavouritesState(owner = Owners.GUEST, guest = listOf(walkers, kept.copy(notice = national))))
        node("route-source-w").assertTextEquals("Fra turgåere")
        node("route-source-a").assertDoesNotExist()
        compose.onNodeWithText("Turrutebasen © Kartverket, bearbeidet av TurLink.").assertExists()

        state = FavouritesState(owner = owner, account = AccountFavourites(owner, listOf(walkers.copy(notice = null)), national))
        compose.waitForIdle()
        node("route-source-w").assertTextEquals("Fra turgåere")
        compose.onNodeWithText("Turrutebasen", substring = true).assertDoesNotExist()

        // As a build before this one kept it: only its notice says whose it is.
        val before = walkerBody("w") { remove("community_revision") }
        state = FavouritesState(owner = Owners.GUEST, guest = listOf(walkers.copy(result = RoutesJson.summaryOf(before))))
        compose.waitForIdle()
        node("route-source-w").assertTextEquals("Fra turgåere")
        compose.onNodeWithText("Turrutebasen", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the search filters them, its key opens the first, and nothing found is said only when nothing is`() {
        view(FavouritesState(owner = Owners.GUEST, guest = listOf(lost, kept)))
        compose.onNodeWithTag("map-finder-search").performImeAction()
        assertEquals("the first that can be opened", listOf("open a"), done)
        query = "rute a"
        compose.waitForIdle()
        node("route-kept-a").assertExists()
        node("route-lost-b").assertDoesNotExist()
        node("map-finder-empty").assertDoesNotExist()
        query = "nowhere"
        compose.waitForIdle()
        node("map-finder-favourites").assertDoesNotExist()
        node("map-finder-empty").assertExists()
    }

    @Test
    fun `an account's list that could not be read says so with another try, and an empty one is not drawn`() {
        val owner = Owners.account(1)
        view(FavouritesState(owner = owner, unread = FavouriteTrouble.UNAVAILABLE), signedIn = true)
        node("route-favourites-unread").assertTextContains("Får ikke hentet favorittene nå.")
        compose.onNodeWithTag("route-favourites-retry").performClick()
        assertEquals(listOf("retry"), done)
        state = FavouritesState(owner = owner)
        compose.waitForIdle()
        node("map-finder-favourites").assertDoesNotExist()
        node("route-favourites-guest").assertDoesNotExist()
    }

    @Test
    fun `the star beside the cross says what a press does, and shows whether it is one`() {
        var on by mutableStateOf<Boolean?>(null)
        compose.setContent {
            FinderPane(
                FinderTab.PUBLIC,
                0,
                460.dp,
                {},
                {},
                star = on?.let { value -> PaneStar(value) { on = !value } },
                public = {},
                mine = {},
            )
        }
        node("route-favourite").assertDoesNotExist()
        on = false
        compose.waitForIdle()
        compose
            .onNodeWithTag("route-favourite")
            .assertIsOff()
            .assertContentDescriptionEquals("Legg til i favoritter")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.onNodeWithTag("route-favourite").assertIsOn().assertContentDescriptionEquals("Fjern fra favoritter")
    }
}
