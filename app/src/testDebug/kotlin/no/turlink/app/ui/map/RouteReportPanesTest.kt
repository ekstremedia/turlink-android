package no.turlink.app.ui.map

import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owners
import no.turlink.app.routes.FakeReports
import no.turlink.app.routes.FakeRoutesApi
import no.turlink.app.routes.HERE
import no.turlink.app.routes.ReportingState
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.version
import no.turlink.app.sync.Login
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A report of a route (`docs/map-screen.md`, "The preview") through the map's own model and panes: when a press marks, what Back does, whose it is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class RouteReportPanesTest : WarningPanesHarness() {
    private val reports = FakeReports()
    private val mari = Owners.account(MARI.id)
    private val place = LatLon(60.1, 10.1)

    override fun routesApi() = FakeRoutesApi()

    override fun reportsApi() = reports

    private val draft get() = model.reports.state.value.draft

    /** A route's panel, with a report begun that waits for a press on the map. */
    private fun waiting() {
        login = Login("mari", mari)
        screen()
        change {
            model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false)
            model.setOwner(mari)
        }
        change { model.setFinder(true) }
        change { model.routes.groundSeen(HERE) }
        settle()
        ask()
    }

    /** The route's panel comes on show again, and the button that waits for a press on the map is pressed. */
    private fun ask() {
        change { model.setFinder(true) }
        if (model.routes.state.value.open == null) change { model.cards.select(RoutePick.Unlisted("a", "Rute a", itself = true)) }
        settle()
        here("route-preview-title")
        change {
            model.reports.write(
                model.routes.state.value.open!!
                    .preview!!
                    .version,
            )
            model.reports.type("Broa er borte.")
            model.reports.pick(true)
        }
        assertTrue(draft!!.picking)
    }

    @Test
    fun `a press on the map marks the place for the panel that is on show, and the report is sent and thanked for`() {
        waiting()
        assertTrue(model.placeReport(place))
        change { model.reports.send() }
        settle()
        assertEquals(
            place.lat,
            reports.sent
                .single()
                .second
                .getDouble("lat"),
            0.0,
        )
        assertEquals(
            "a",
            model.reports.state.value.thanked
                ?.id,
        )
    }

    @Test
    fun `it marks nothing once the panel is put away, by full screen, a hidden zone, the other tab or a closed finder`() {
        waiting()
        val away =
            mapOf<String, Pair<() -> Unit, () -> Unit>>(
                "full screen" to ({ model.setFullscreen(true) } to { model.setFullscreen(false) }),
                "a zone" to ({ model.startPlacing() } to { model.cancelPlacing() }),
                "the finder" to ({ model.setFinder(false) } to { model.setFinder(true) }),
                "the tab" to ({ model.setFinderTab(FinderTab.MINE) } to { model.setFinderTab(FinderTab.PUBLIC) }),
            )
        for ((what, ways) in away) {
            val (goes, comes) = ways
            change(goes)
            assertFalse(what, model.placeReport(place))
            change(comes)
            settle()
            assertFalse("$what, and it has to be asked for again", model.placeReport(place))
            assertEquals(what, "Broa er borte.", draft?.text)
            ask()
        }
    }

    @Test
    fun `Back closes what is open over the map, then ends the wait, and then goes to the list`() {
        waiting()
        change { model.setLayers(true) }
        back()
        assertFalse(model.ui.value.layers)
        assertTrue("the wait goes on", draft!!.picking)
        back()
        assertFalse(draft!!.picking)
        here("route-preview-title")
        back()
        here("route-row-a")
        assertEquals("Broa er borte.", draft?.text)
    }

    @Test
    fun `what somebody wrote goes with their login`() {
        waiting()
        val ends =
            listOf(
                AccountUiState.SignedIn(MARI.copy(id = MARI.id + 1)),
                AccountUiState.SignedOut(),
                AccountUiState.SignedOut(message = AccountMessage.DeviceErased),
            )
        for (then in ends) {
            change { model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = false) }
            ask()
            change { model.sessionNow(then, mapCovered = false) }
            assertEquals("$then", ReportingState(), model.reports.state.value)
        }
    }
}
