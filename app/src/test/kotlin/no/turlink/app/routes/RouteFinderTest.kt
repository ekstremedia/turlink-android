package no.turlink.app.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.routes.RouteFinderState.Rest
import no.turlink.app.routes.RouteFinderState.Status
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the finder asks and when, and what it makes of the answers (`docs/map-screen.md`, "As built (the web's route finder)"). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteFinderTest {
    private val api = FakeRoutesApi()
    private var view: Box? = HERE
    private var walk: Boolean? = false
    private val starts = mutableListOf<RouteStart>()
    private var followed = false
    private var replacedBy: (RoutePick, RoutePreview) -> String? = { _, _ -> null }
    private var lostFor: (RoutePick) -> String? = { null }

    private fun finder(scope: TestScope) =
        RouteFinder(
            object : RouteFinderDeps {
                override val client = RouteClient({ api }, "https://turlink.no") { walk }

                override fun view() = this@RouteFinderTest.view

                override fun stepOut() = false

                override fun position(): LonLatPoint? = null

                override suspend fun follow(start: RouteStart) {
                    starts += start
                }

                override fun followed() = this@RouteFinderTest.followed

                override fun askedText(text: String) = text

                override fun now() = scope.testScheduler.currentTime

                override suspend fun previewed(
                    pick: RoutePick,
                    preview: RoutePreview,
                ) = replacedBy(pick, preview)

                override suspend fun lost(pick: RoutePick) = lostFor(pick)
            },
            scope.backgroundScope,
        )

    private fun test(block: suspend TestScope.(RouteFinder) -> Unit) = runTest { block(finder(this)) }

    private fun ids(finder: RouteFinder) =
        finder.state.value.rows
            ?.map { it.id }

    private fun rows(vararg ids: String) = ids.map { routeBody(it) }

    @Test
    fun `the ready map needs no area and closing the public list keeps its tiles`() =
        test { finder ->
            finder.showTiles(true)
            finder.showTiles(true)
            view = THERE
            finder.viewChanged()
            advanceTimeBy(1_000)
            assertEquals(1, api.maps)
            val first = finder.state.value.tiles
            assertNotNull(first)
            assertTrue(api.searches.isEmpty())
            finder.show(listing = true)
            runCurrent()
            finder.show(listing = false)
            assertEquals(first, finder.state.value.tiles)
            finder.tilesGone(first!!.url.substringBefore("{z}"))
            runCurrent()
            assertEquals(2, api.maps)
            assertEquals(1, api.searches.size)
            finder.showTiles(false)
            finder.online()
            advanceTimeBy(1_000)
            assertNull(finder.state.value.tiles)
            assertEquals(2, api.maps)
        }

    @Test
    fun `a running or unread recording holds back even the tile address`() =
        test { finder ->
            for (running in listOf(true, null)) {
                walk = running
                finder.showTiles(true)
                runCurrent()
                assertNull(finder.state.value.tiles)
                finder.showTiles(false)
            }
            assertEquals(0, api.maps)
        }

    @Test
    fun `switching away from the public list cancels a delayed search before it can ask for page two`() =
        test { finder ->
            api.hold = CompletableDeferred()
            api.searchReply = { Reply(200, searchBody(rows("a"), cursor = "next".takeIf { _ -> it.cursor == null })) }
            finder.show(listing = true)
            runCurrent()
            finder.show(listing = false, retained = true)
            api.hold?.complete(Unit)
            advanceTimeBy(5_000)
            assertEquals(1, api.searches.size)
            assertNull(finder.state.value.rows)
        }

    @Test
    fun `opening asks once, for walks in what the map shows`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            val asked = api.searches.single()
            assertEquals(HERE, asked.box)
            assertNull(asked.text)
            assertEquals(listOf(RouteActivity.WALKING), asked.activities)
            assertEquals(listOf("a"), ids(finder))
            assertEquals("the public list does not own the tile source", 0, api.maps)
            advanceTimeBy(60_000)
            assertEquals(1, api.searches.size)
        }

    @Test
    fun `nothing is asked while a walk is recorded, nor when that cannot be told`() =
        test { finder ->
            for (state in listOf(true, null)) {
                walk = state
                finder.show(listing = true)
                advanceTimeBy(5_000)
                assertEquals(Status.FAILED, finder.state.value.status)
                finder.show(listing = false)
            }
            assertEquals(0, api.searches.size + api.maps + api.previews.size)
        }

    @Test
    fun `an answer that comes after a walk began is not used`() =
        test { finder ->
            api.hold = CompletableDeferred()
            finder.show(listing = true)
            runCurrent()
            walk = true
            api.hold?.complete(Unit)
            runCurrent()
            assertNull(finder.state.value.rows)
            assertEquals(RouteProblem.RECORDING, finder.state.value.problem)
            assertNull(finder.state.value.tiles)
        }

    @Test
    fun `the list follows the map to another area, and not to nearly the same`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            view = Box(HERE.west + 0.005, HERE.south, HERE.east + 0.005, HERE.north)
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertEquals(1, api.searches.size)
            view = THERE
            finder.viewChanged()
            advanceTimeBy(200)
            assertEquals(1, api.searches.size)
            advanceTimeBy(1_000)
            assertEquals(THERE, api.searches.last().box)
            assertEquals(2, api.searches.size)
        }

    @Test
    fun `a walk with my position on is not sent as a row of small steps`() =
        test { finder ->
            followed = true
            finder.show(listing = true)
            runCurrent()
            for (step in 1..5) {
                view = Box(HERE.west + 0.02 * step, HERE.south, HERE.east + 0.02 * step, HERE.north)
                finder.viewChanged()
                advanceTimeBy(3_000)
            }
            assertEquals(1, api.searches.size)
            view = Box(HERE.west + 0.16, HERE.south, HERE.east + 0.16, HERE.north)
            finder.viewChanged()
            advanceTimeBy(3_000)
            assertEquals(2, api.searches.size)
        }

    @Test
    fun `the rows stay until the answer is there, and after a failure`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            api.searchReply = { Reply(0) }
            view = THERE
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertEquals(listOf("a"), ids(finder))
            assertEquals(RouteProblem.NO_NETWORK, finder.state.value.problem)
            val before = api.searches.size
            advanceTimeBy(60_000)
            assertEquals("a failure is not asked again by itself", before, api.searches.size)
            api.searchReply = { Reply(200, searchBody(rows("b"))) }
            finder.online()
            advanceTimeBy(2_000)
            assertEquals(listOf("b"), ids(finder))
            assertNull(finder.state.value.problem)
        }

    @Test
    fun `a name is one search after a pause, and another name starts a new list`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            for (typed in listOf("v", "va", "van", "vann")) {
                finder.type(typed)
                advanceTimeBy(100)
            }
            api.searchReply = { Reply(503) }
            advanceTimeBy(1_000)
            assertEquals(2, api.searches.size)
            assertEquals("vann", api.searches.last().text)
            assertNull("rows of another name do not stay", finder.state.value.rows)
        }

    @Test
    fun `those elsewhere come last and say how far from the middle they are`() =
        test { finder ->
            val far = routeBody("b") { put("marker", org.json.JSONArray(listOf(10.15, 61.1))) }
            api.searchReply = { Reply(200, searchBody(listOf(routeBody("a"), far), inArea = 1)) }
            finder.show(listing = true)
            runCurrent()
            val (here, elsewhere) = finder.state.value.rows!!
            assertNull(here.awayM)
            assertEquals(111_000.0, elsewhere.awayM!!, 500.0)
            assertFalse(finder.state.value.canWiden)
        }

    @Test
    fun `a walker's route stands first wherever it is, and says itself that it is elsewhere`() =
        test { finder ->
            // As the server orders them: walkers' in the area, walkers' elsewhere, the catalogue's in the area, the catalogue's elsewhere.
            api.searchReply = {
                val rows = listOf(walkerBody("w1"), walkerBody("w2", elsewhere = true), routeBody("a"), routeBody("b"))
                Reply(200, searchBody(rows, inArea = 2))
            }
            finder.show(listing = true)
            runCurrent()
            assertEquals(listOf("w2", "b"), elsewhere(finder))
        }

    @Test
    fun `where the first answer ends does not change which are elsewhere`() =
        test { finder ->
            val rows = listOf(walkerBody("w1"), walkerBody("w2", elsewhere = true), routeBody("a"), routeBody("b"), routeBody("c"))
            for (first in 1 until rows.size) {
                api.searchReply = {
                    if (it.cursor == null) {
                        Reply(200, searchBody(rows.take(first), total = 5, inArea = 3, cursor = "next"))
                    } else {
                        Reply(200, searchBody(rows.drop(first), total = 5, inArea = 3))
                    }
                }
                finder.restart()
                finder.show(listing = true)
                advanceTimeBy(5_000)
                assertEquals("cut after $first", listOf("w1", "w2", "a", "b", "c"), ids(finder))
                assertEquals("cut after $first", listOf("w2", "c"), elsewhere(finder))
            }
        }

    private fun elsewhere(finder: RouteFinder) =
        finder.state.value.rows!!
            .filter { it.awayM != null }
            .map { it.id }

    @Test
    fun `the rest come by themselves, each route once`() =
        test { finder ->
            api.searchReply = {
                if (it.cursor == null) {
                    Reply(200, searchBody(rows("a", "b"), total = 4, cursor = "next"))
                } else {
                    Reply(200, searchBody(rows("b", "c", "d"), total = 4))
                }
            }
            finder.show(listing = true)
            runCurrent()
            assertEquals(listOf("a", "b", "c", "d"), ids(finder))
            assertEquals(Rest.DONE, finder.state.value.rest)
            assertEquals(listOf(50, 1000), api.searches.map { it.limit })
        }

    @Test
    fun `a rest that stops keeps the rows and is asked for with a press`() =
        test { finder ->
            var fails = true
            api.searchReply = {
                when {
                    it.cursor == null -> Reply(200, searchBody(rows("a"), total = 2, cursor = "next"))
                    fails -> Reply(0)
                    else -> Reply(200, searchBody(rows("b"), total = 2))
                }
            }
            finder.show(listing = true)
            advanceTimeBy(30_000)
            assertEquals(Rest.STOPPED, finder.state.value.rest)
            assertEquals(2, api.searches.size)
            fails = false
            finder.fetchRest()
            runCurrent()
            assertEquals(listOf("a", "b"), ids(finder))
        }

    @Test
    fun `a move that ends in the same routes keeps the whole list`() =
        test { finder ->
            api.searchReply = {
                if (it.cursor == null) {
                    Reply(200, searchBody(rows("a", "b"), total = 3, cursor = "next"))
                } else {
                    Reply(200, searchBody(rows("c"), total = 3))
                }
            }
            finder.show(listing = true)
            runCurrent()
            view = THERE
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertEquals(3, api.searches.size)
            assertEquals(listOf("a", "b", "c"), ids(finder))
            assertEquals(Rest.DONE, finder.state.value.rest)
        }

    @Test
    fun `a list with a walker's route past the first answer is fetched anew after a move, as it may have been taken back`() =
        test { finder ->
            api.searchReply = {
                if (it.cursor == null) {
                    Reply(200, searchBody(rows("a"), total = 2, cursor = "next"))
                } else {
                    Reply(200, searchBody(listOf(walkerBody("w")), total = 2))
                }
            }
            finder.show(listing = true)
            runCurrent()
            view = THERE
            finder.viewChanged()
            advanceTimeBy(10_000)
            assertEquals(listOf(null, "next", null, "next"), api.searches.map { it.cursor })
            assertEquals(listOf("a", "w"), ids(finder))
        }

    @Test
    fun `a walker's route that a move leaves outside the area is told as elsewhere`() =
        test { finder ->
            var outside = false
            api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w", elsewhere = outside), routeBody("a")), inArea = 1)) }
            finder.show(listing = true)
            runCurrent()
            assertEquals(listOf("a"), elsewhere(finder))
            outside = true
            view = THERE
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertEquals(listOf("w"), elsewhere(finder))
        }

    @Test
    fun `after a wait the search is made once more`() =
        test { finder ->
            api.searchReply = { refusal(429, "account.error.throttled", 5) }
            finder.show(listing = true)
            runCurrent()
            assertEquals(5L, finder.state.value.waitS)
            api.searchReply = { Reply(200, searchBody(rows("a"))) }
            advanceTimeBy(4_000)
            assertEquals(1, api.searches.size)
            advanceTimeBy(3_000)
            assertEquals(listOf("a"), ids(finder))
            assertNull(finder.state.value.waitS)
        }

    @Test
    fun `after too many any zoom inwards asks`() =
        test { finder ->
            api.searchReply = { refusal(409, "api.error.search_too_broad") }
            finder.show(listing = true)
            advanceTimeBy(3_000)
            assertEquals(1, api.searches.size)
            view = Box(HERE.west + 0.002, HERE.south + 0.002, HERE.east - 0.002, HERE.north - 0.002)
            finder.viewChanged()
            advanceTimeBy(3_000)
            assertEquals(2, api.searches.size)
        }

    @Test
    fun `a view too large asks nothing until it can be searched`() =
        test { finder ->
            view = Box(4.0, 57.0, 31.0, 71.0)
            finder.show(listing = true)
            advanceTimeBy(3_000)
            assertEquals(0, api.searches.size)
            assertEquals(RouteProblem.TOO_WIDE, finder.state.value.problem)
            view = HERE
            finder.viewChanged()
            advanceTimeBy(3_000)
            assertEquals(1, api.searches.size)
        }

    @Test
    fun `a row is looked at in its search's revision, and nothing is asked for the map meanwhile`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            finder.select(
                RoutePick.Listed(
                    finder.state.value.rows!!
                        .single(),
                ),
            )
            runCurrent()
            assertEquals(Triple("a", "7", 3), api.previews.single())
            assertEquals(listOf("a"), api.wholes)
            assertNotNull(
                finder.state.value.open
                    ?.preview,
            )
            view = THERE
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertEquals(1, api.searches.size)
            assertTrue(finder.back())
            advanceTimeBy(5_000)
            assertEquals("the move is owed until Back", 2, api.searches.size)
            assertFalse(finder.back())
        }

    @Test
    fun `R52 a whole line that did not come is lost, not on its way`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            // The fake server has no whole line unless a test gives it one.
            finder.select(RoutePick.Unlisted("a", "Rute a", itself = true))
            runCurrent()
            val line =
                finder.state.value.open!!
                    .previewed!!
            assertEquals(PreviewedLine.Of("a", null, "7", whole = false, lost = true), line.of)
            assertEquals(
                finder.state.value.open!!
                    .preview!!
                    .lines,
                line.lines,
            )
        }

    private fun look(
        finder: RouteFinder,
        pick: RoutePick =
            RoutePick.Listed(
                finder.state.value.rows!!
                    .first(),
            ),
    ) = finder.select(pick)

    @Test
    fun `what walkers have written comes after the preview, in its revision`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            assertEquals("not before a route is looked at", 0, api.reports.size)
            api.reportsReply = { Reply(200, reportsBody(reportBody("danger"), reportBody())) }
            look(finder)
            runCurrent()
            val open = finder.state.value.open!!
            assertEquals(listOf("a" to "7"), api.reports)
            assertEquals(listOf(RouteMessage.Kind.DANGER, RouteMessage.Kind.INFO), open.messages?.map { it.kind })
            assertEquals(false, open.messagesLost)
        }

    @Test
    fun `messages that do not come are lost and not none, and take neither the preview nor its line with them`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            api.wholeReply = { Reply(200, JSONObject("""{"revision":"7","id":"a","lines":[[[10.1,60.1],[10.15,60.15],[10.2,60.2]]]}""")) }
            for (reply in listOf(Reply(0), Reply(429), refusal(409, "api.error.search_stale"), Reply(200, JSONObject()))) {
                api.reportsReply = { reply }
                look(finder)
                runCurrent()
                val open = finder.state.value.open!!
                assertNull(open.messages)
                assertTrue("$reply", open.messagesLost)
                assertNotNull(open.preview)
                assertNotNull(open.whole)
                assertNull("the panel's own wait is of what the person asks for", finder.state.value.waitS)
            }
        }

    @Test
    fun `after another publication the preview is asked for once more, of what the id is now`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            var first = true
            api.previewReply = {
                if (first) {
                    refusal(
                        409,
                        "api.error.search_stale",
                    ).also { first = false }
                } else {
                    Reply(200, previewBody(routeBody("a"), revision = "8"))
                }
            }
            finder.select(
                RoutePick.Listed(
                    finder.state.value.rows!!
                        .single(),
                ),
            )
            runCurrent()
            assertEquals(listOf("7", null), api.previews.map { it.second })
            assertEquals(
                "8",
                finder.state.value.open
                    ?.preview
                    ?.revision,
            )
        }

    @Test
    fun `a walker's route is opened in its own version, and has no part`() =
        test { finder ->
            api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w", version = "41")))) }
            api.previewReply = { Reply(200, walkerPreviewBody(it, version = "41")) }
            finder.show(listing = true)
            runCurrent()
            select(finder)
            runCurrent()
            assertEquals(listOf<Triple<String, String?, Int?>>(Triple("w", "41", null)), api.previews.toList())
            assertEquals(listOf("w" to "41"), api.reports.toList())
        }

    @Test
    fun `a walker's route with a new version meanwhile is asked for once more, as what it is now`() =
        test { finder ->
            api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w", version = "41")))) }
            api.previewReply = {
                if (api.previews.size == 1) refusal(409, "api.error.search_stale") else Reply(200, walkerPreviewBody(it, version = "42"))
            }
            finder.show(listing = true)
            runCurrent()
            select(finder)
            runCurrent()
            assertEquals(listOf("41", null), api.previews.map { it.second })
            assertEquals(
                "42",
                finder.state.value.open
                    ?.preview
                    ?.revision,
            )
        }

    @Test
    fun `a walker's route whose answer is lost is asked for again in the same version`() =
        test { finder ->
            api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w", version = "41")))) }
            api.previewReply = { if (api.previews.size == 1) Reply(0) else Reply(200, walkerPreviewBody(it, version = "41")) }
            finder.show(listing = true)
            runCurrent()
            select(finder)
            runCurrent()
            assertEquals(
                RouteProblem.NO_NETWORK,
                finder.state.value.open
                    ?.problem,
            )
            finder.retry()
            runCurrent()
            assertEquals(listOf("41", "41"), api.previews.map { it.second })
            assertNotNull(
                finder.state.value.open
                    ?.preview,
            )
        }

    private fun select(finder: RouteFinder) =
        finder.select(
            RoutePick.Listed(
                finder.state.value.rows!!
                    .first(),
            ),
        )

    @Test
    fun `a route that is gone leaves the list`() =
        test { finder ->
            api.searchReply = { Reply(200, searchBody(rows("a", "b"))) }
            finder.show(listing = true)
            runCurrent()
            api.previewReply = { Reply(404) }
            finder.select(
                RoutePick.Listed(
                    finder.state.value.rows!!
                        .first(),
                ),
            )
            runCurrent()
            assertEquals(
                RouteProblem.NOT_FOUND,
                finder.state.value.open
                    ?.problem,
            )
            finder.back()
            assertEquals(listOf("b"), ids(finder))
            assertEquals(1, finder.state.value.total)
        }

    @Test
    fun `a path that is no row leads to the outing that is all of it`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            api.previewReply = { id ->
                val outings = org.json.JSONArray("""[{"id":"tour","covers_route":true,"finish":"loop","total_m":900}]""")
                Reply(200, previewBody(routeBody(id) { if (id == "path") put("outings", outings) }))
            }
            finder.press(listOf(RoutePick.Unlisted("path", "Stien")))
            runCurrent()
            assertEquals(
                "tour",
                finder.state.value.open
                    ?.pick
                    ?.id,
            )
            assertNull("a pressed path goes with no revision", api.previews.first().second)
        }

    @Test
    fun `several routes on one spot are chosen among, those of the list first`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            finder.press(listOf(RoutePick.Unlisted("x", "Ukjent"), RoutePick.Unlisted("a", "Rute a")))
            assertEquals(
                listOf("a", "x"),
                finder.state.value.choices
                    ?.map { it.id },
            )
            assertNull(finder.state.value.open)
            finder.select(
                finder.state.value.choices!!
                    .last(),
            )
            runCurrent()
            assertTrue(finder.back())
            assertNotNull("Back from a route goes to the list it was chosen from", finder.state.value.choices)
            assertTrue(finder.back())
            assertNull(finder.state.value.choices)
        }

    @Test
    fun `a tile without a section explicitly shows the entire route when the tile knows the part count`() =
        test { finder ->
            val sections =
                """[{"section":0,"shape":"line","length_m":400,"follow":true,"lines":[[[10.11,60.11],[10.12,60.12]]]},
                {"section":1,"shape":"line","length_m":300,"follow":true,"lines":[[[10.15,60.15],[10.16,60.16]]]}]"""
            api.previewReply =
                { Reply(200, previewBody(routeBody(it) { put("shape", "sections").put("sections", 2) }, sections = sections)) }
            finder.show(listing = false, retained = true)
            val whole = PathHit("a", 0.0, parts = 2)
            val here = LonLatPoint(10.15, 60.15)
            finder.card(RoutePick.Unlisted("a", itself = true, hit = whole, at = here))
            runCurrent()
            assertNotNull(
                finder.state.value.card
                    ?.preview,
            )
            assertNull(
                finder.state.value.card
                    ?.part,
            )
            finder.card(RoutePick.Unlisted("a", itself = true, hit = whole.copy(part = 1), at = here))
            runCurrent()
            assertEquals(
                1,
                finder.state.value.card
                    ?.part,
            )
            finder.expandCard()
            assertEquals(
                1,
                finder.state.value.open
                    ?.part,
            )
        }

    @Test
    fun `a part is stepped out of before its route`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            val sections =
                """[{"section":0,"shape":"line","length_m":400,"follow":true,"lines":[[[10.11,60.11],[10.12,60.12]]]},
                {"section":1,"shape":"line","length_m":300,"follow":true,"lines":[[[10.15,60.15],[10.16,60.16]]]}]"""
            api.previewReply =
                { Reply(200, previewBody(routeBody(it) { put("shape", "sections").put("sections", 2) }, sections = sections)) }
            finder.select(
                RoutePick.Listed(
                    finder.state.value.rows!!
                        .single(),
                ),
            )
            runCurrent()
            finder.choosePart(1)
            assertEquals(
                Box(10.15, 60.15, 10.16, 60.16),
                finder.state.value.open
                    ?.bounds,
            )
            finder.choosePart(9)
            assertEquals(
                1,
                finder.state.value.open
                    ?.part,
            )
            finder.back()
            assertNull(
                finder.state.value.open
                    ?.part,
            )
            assertEquals(
                Box(10.1, 60.1, 10.2, 60.2),
                finder.state.value.open
                    ?.bounds,
            )
        }

    @Test
    fun `closing stops what is on its way and forgets what was found`() =
        test { finder ->
            api.hold = CompletableDeferred()
            finder.show(listing = true)
            runCurrent()
            finder.toggle(RouteActivity.SKIING)
            finder.type("fjell")
            finder.show(listing = false)
            api.hold?.complete(Unit)
            advanceTimeBy(10_000)
            val state = finder.state.value
            assertEquals(Status.IDLE, state.status)
            assertNull(state.rows)
            assertEquals("", state.text)
            assertEquals(listOf(RouteActivity.WALKING, RouteActivity.SKIING), state.activities)
            assertEquals(1, api.searches.size)
        }

    @Test
    fun `none chosen is every activity, and from every one a press takes that one alone`() =
        test { finder ->
            finder.toggle(RouteActivity.WALKING)
            assertTrue(finder.state.value.everyActivity)
            finder.toggle(RouteActivity.CYCLING)
            assertEquals(listOf(RouteActivity.CYCLING), finder.state.value.activities)
        }

    @Test
    fun `when nothing is published the paths go and the list says why`() =
        test { finder ->
            api.searchReply = { refusal(503, "api.error.catalogue_unavailable") }
            api.mapReply = { Reply(404) }
            finder.show(listing = true)
            runCurrent()
            assertEquals(RouteProblem.UNAVAILABLE, finder.state.value.problem)
            assertNull(finder.state.value.tiles)
        }

    // ---- Following

    private val ends = listOf(LonLatPoint(10.1, 60.1), LonLatPoint(10.2, 60.2))
    private val long = RouteAreas.metresBetween(ends.first(), ends.last())

    private fun TestScope.looking(
        finder: RouteFinder,
        change: org.json.JSONObject.() -> Unit = {},
    ) {
        api.previewReply = { Reply(200, previewBody(routeBody(it) { put("length_m", long).change() })) }
        api.geometryReply = { Reply(200, lineBody(it, ends, long)) }
        finder.show(listing = true)
        runCurrent()
        finder.select(
            RoutePick.Listed(
                finder.state.value.rows!!
                    .first(),
            ),
        )
        runCurrent()
    }

    private val RouteFinder.press get() = state.value.open?.press

    @Test
    fun `dismissing a preview cancels a pending Follow and keeps the preview until Back`() =
        test { finder ->
            looking(finder)
            val looked =
                finder.state.value.open
                    ?.preview
            finder.follow()
            finder.show(listing = false, retained = true)
            view = THERE
            finder.viewChanged()
            advanceTimeBy(5_000)
            assertTrue(starts.isEmpty())
            assertNull(finder.press)
            finder.show(listing = true)
            advanceTimeBy(5_000)
            assertEquals(
                looked,
                finder.state.value.open
                    ?.preview,
            )
            assertEquals(1, api.searches.size)
            assertTrue(finder.back())
            advanceTimeBy(5_000)
            assertEquals(2, api.searches.size)
        }

    @Test
    fun `Follow fetches the line of what is looked at, which a marked route has no direction along`() =
        test { finder ->
            looking(finder)
            val course =
                finder.state.value.open!!
                    .course!!
            assertFalse(course.directed)
            assertEquals(listOf(CourseMark.Kind.START, CourseMark.Kind.END), course.marks.map { it.kind })
            finder.follow()
            runCurrent()
            assertEquals(listOf(Triple("a", "7", null)), api.geometries)
            val start = starts.single()
            assertEquals("a", start.marked.id)
            assertNull(start.marked.finish)
            assertEquals(listOf(ends), start.line.lines)
            assertFalse(start.marked.ways)
            assertNull(finder.press)
        }

    @Test
    fun `a route that branches is followed as its lines, and the map names no ends of it`() =
        test { finder ->
            val middle = LonLatPoint(10.15, 60.15)
            val lines = listOf(listOf(middle, ends.first()), listOf(middle, ends.last()), listOf(LonLatPoint(10.1, 60.2), middle))
            looking(finder) {
                put("shape", "network").put("follow", false).put("follow_reason", "catalogue.follow.network").put("follow_lines", true)
            }
            api.geometryReply = { Reply(200, linesBody(it, lines)) }
            val open = finder.state.value.open!!
            assertTrue(open.looked!!.summary.follow)
            assertNull(open.course)
            finder.follow()
            runCurrent()
            val start = starts.single()
            assertEquals(lines, start.line.lines)
            assertTrue(start.marked.ways)
            assertEquals("route-a", start.marked.key)
        }

    @Test
    fun `a walker's route is followed in its own version, and what is kept of it says whose it is`() =
        test { finder ->
            api.searchReply = { Reply(200, searchBody(listOf(walkerBody("w", version = "41")))) }
            api.previewReply = { Reply(200, walkerPreviewBody(it, version = "41")) }
            api.geometryReply = { Reply(200, walkerLineBody(it, version = "41")) }
            finder.show(listing = true)
            runCurrent()
            select(finder)
            runCurrent()
            finder.follow()
            runCurrent()
            assertEquals(listOf(Triple("w", "41", null)), api.geometries)
            val kept = starts.single().marked.toJson()
            assertTrue(kept, kept.contains("Kari Eksempel") && kept.contains("licenses\\/by\\/4.0"))
        }

    @Test
    fun `a line that is not what the preview says is not followed`() =
        test { finder ->
            looking(finder)
            api.geometryReply = { Reply(200, lineBody(it, listOf(ends.first(), LonLatPoint(10.3, 60.2)), long)) }
            finder.follow()
            runCurrent()
            assertEquals(RoutePress.Failed(RouteProblem.BAD_ANSWER), finder.press)
            assertEquals(0, starts.size)
        }

    @Test
    fun `another publication is shown and takes another press, and a reason stands in the button's place`() =
        test { finder ->
            looking(finder)
            api.geometryReply = { refusal(409, "api.error.search_stale") }
            finder.follow()
            runCurrent()
            assertEquals(RoutePress.Updated, finder.press)
            assertEquals(2, api.previews.size)
            api.geometryReply = { refusal(409, "catalogue.follow.part_closed") }
            finder.follow()
            runCurrent()
            assertEquals(RoutePress.Failed(RouteProblem.NOT_FOLLOWABLE, "catalogue.follow.part_closed"), finder.press)
        }

    @Test
    fun `going back calls the press off, and nothing is asked while a walk is recorded`() =
        test { finder ->
            looking(finder)
            finder.follow()
            finder.back()
            runCurrent()
            assertEquals(0, starts.size)
            looking(finder)
            walk = true
            finder.follow()
            runCurrent()
            assertEquals(RoutePress.Failed(RouteProblem.RECORDING), finder.press)
            assertEquals(0, api.geometries.size)
        }

    @Test
    fun `a round trip has one mark where it begins and ends`() =
        test { finder ->
            val ring = """{"lines":[[[10.1,60.1],[10.2,60.1],[10.2,60.2],[10.1,60.1]]],"partial":false}"""
            looking(finder) { put("shape", "loop") }
            api.previewReply = {
                Reply(200, previewBody(routeBody(it) { put("shape", "loop") }).put("preview", org.json.JSONObject(ring)))
            }
            finder.back()
            finder.select(RoutePick.Unlisted("a"))
            runCurrent()
            val marks =
                finder.state.value.open!!
                    .course!!
                    .marks
            assertEquals(CourseMark(ends.first(), CourseMark.Kind.START_END), marks.single())
        }

    @Test
    fun `a favourite is looked at by its id alone, over its own view, and closing it asks nothing`() =
        test { finder ->
            finder.show(listing = true)
            runCurrent()
            // Typed in the public view just before the other view's favourite was pressed.
            finder.type("skog")
            finder.show(listing = false, retained = true)
            finder.openFavourite("fav", "Toppturen")
            runCurrent()
            // No revision and no part: of what the id is now.
            assertEquals(Triple("fav", null, null), api.previews.single())
            assertTrue(
                finder.state.value.open!!
                    .favourite,
            )
            assertTrue(finder.back())
            assertNull(finder.state.value.open)
            advanceTimeBy(5_000)
            assertEquals(1, api.searches.size)
            // It is asked for where it was typed, once that view is back.
            finder.show(listing = true)
            advanceTimeBy(5_000)
            assertEquals("skog", api.searches.last().text)
            assertEquals(2, api.searches.size)
            finder.show(listing = false, retained = true)

            finder.openFavourite("fav", null)
            runCurrent()
            finder.closeFavourite()
            assertNull(finder.state.value.open)
            // Another route that is looked at stays.
            finder.show(listing = true)
            finder.select(RoutePick.Unlisted("b", itself = true))
            runCurrent()
            finder.closeFavourite()
            assertEquals(
                "b",
                finder.state.value.open
                    ?.pick
                    ?.id,
            )
        }

    @Test
    fun `what is looked at can give way to another, when it is gone or has lapsed`() =
        test { finder ->
            finder.show(listing = false, retained = true)
            api.previewReply = { if (it == "outing") Reply(404) else Reply(200, previewBody(routeBody(it))) }
            lostFor = { pick -> "route".takeIf { pick.id == "outing" } }
            finder.openFavourite("outing", "Toppturen")
            runCurrent()
            val open = finder.state.value.open!!
            assertEquals("route", open.preview?.summary?.id)
            assertEquals(RoutePick.Unlisted("route", "Toppturen", itself = true, favourite = true), open.pick)

            replacedBy = { pick, _ -> "other".takeIf { pick.id == "lapsed" } }
            finder.openFavourite("lapsed", null)
            runCurrent()
            assertEquals(
                "other",
                finder.state.value.open
                    ?.preview
                    ?.summary
                    ?.id,
            )

            lostFor = { null }
            api.previewReply = { Reply(404) }
            finder.openFavourite("gone", null)
            runCurrent()
            assertEquals(
                RouteProblem.NOT_FOUND,
                finder.state.value.open
                    ?.problem,
            )
        }

    @Test
    fun `opening the pending card promotes its request without a second preview or area search`() =
        test { finder ->
            val request = CompletableDeferred<Unit>()
            api.previewHold = request
            val pick = RoutePick.Unlisted("a", "A", itself = true)
            finder.show(listing = false, retained = true)
            finder.card(pick)
            runCurrent()
            assertNull(finder.state.value.open)
            assertTrue(
                finder.state.value.card!!
                    .loading,
            )
            assertTrue(api.wholes.isEmpty())
            assertTrue(api.reports.isEmpty())
            finder.expandCard()
            request.complete(Unit)
            runCurrent()
            assertNull(finder.state.value.card)
            assertEquals(
                "a",
                finder.state.value.open
                    ?.preview
                    ?.summary
                    ?.id,
            )
            assertEquals(1, api.previews.size)
            assertTrue(api.searches.isEmpty())
            finder.card(pick)
            runCurrent()
            assertNull(finder.state.value.open)
            assertEquals(
                "a",
                finder.state.value.card
                    ?.preview
                    ?.summary
                    ?.id,
            )
            assertEquals(1, api.previews.size)
        }

    @Test
    fun `closing a card cancels even a late answer`() =
        test { finder ->
            val request = CompletableDeferred<Unit>()
            api.previewHold = request
            finder.show(listing = false, retained = true)
            finder.card(RoutePick.Unlisted("a", "A", itself = true))
            runCurrent()
            finder.clearSpot()
            request.complete(Unit)
            runCurrent()
            assertNull(finder.state.value.card)
            assertNull(finder.state.value.open)
            assertTrue(api.wholes.isEmpty())
            assertTrue(api.reports.isEmpty())
        }
}
