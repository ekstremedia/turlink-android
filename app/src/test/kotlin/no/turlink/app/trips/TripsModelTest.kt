package no.turlink.app.trips

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import no.turlink.app.sync.LiveSharing
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the map does with other trips (R19, R27, R30, R39, R41, R23), driven with fakes: what is asked of the server and when, what a
 * box may say, what an answer that comes late may do, what the finder lists, what a review and a follow keep on the device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripsModelTest {
    private val api = FakeBrowseApi()
    private val deps = FakeTripsDeps(api)

    // The parsing runs on the test's own dispatcher, so that the virtual clock is the only clock.
    private fun TestScope.model() = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))

    private suspend fun TestScope.settle(
        model: TripsModel,
        v: SettledView = view(),
    ) {
        model.viewSettled(v)
        advanceTimeBy(TripsModel.SETTLE_MS + 1)
        advanceUntilIdle()
    }

    private val home = Zone(1, 60.05, 10.1, 300.0, "home", 0.0, 0.0)

    // ----------------------------------------------------------------------------------------------------------------
    // A refused token

    @Test
    fun `every request made with the login's token has its 401 heard`() =
        runTest {
            val refused = { Reply(401) }
            api.linesReply = refused
            api.heatReply = refused
            api.pageReply = refused
            api.sharedTripsReply = refused
            api.tripReply = { Reply(401) }
            api.renameReply = refused
            deps.heat = true
            val model = model()
            val tokens = { deps.refusedTokens.toList().also { deps.refusedTokens.clear() } }

            settle(model)
            assertEquals("the ghosts and the heat", listOf("tok-a1", "tok-a1"), tokens())
            model.loadFinder()
            advanceUntilIdle()
            assertEquals("the list, what friends shared and the newest lines", List(3) { "tok-a1" }, tokens())
            model.openReview("t1")
            assertEquals("the trip", listOf("tok-a1"), tokens())
            model.rename("t1", "Ny")
            assertEquals("the new name", listOf("tok-a1"), tokens())

            api.sharedTripsReply = { Reply(200, JSONObject("""{"trips":[${sharedItem("s1")}]}""")) }
            api.seenReply = refused
            api.pageReply = { Reply(200, JSONObject("""{"trips":[]}""")) }
            api.linesReply = { Reply(200, linesBody()) }
            model.loadFinder()
            advanceUntilIdle()
            assertEquals("marking them seen", listOf("tok-a1"), tokens())
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Ghosts

    @Test
    fun `a settled view asks for ghosts in a box half a view larger on each side and keeps them on the device`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("g2", 9))) }
            val model = model()
            settle(model)
            assertEquals(1, api.linesAsked.size)
            val box = api.linesAsked.single()
            assertEquals(9.9, box.west, 1e-9)
            assertEquals(59.95, box.south, 1e-9)
            assertEquals(
                listOf("g2", "g1"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
            assertEquals(listOf("g2", "g1"), deps.cache.ghosts("a1").map { it.uuid })
            assertEquals("tok-a1", api.tokens.single())
        }

    @Test
    fun `a view inside the box asked for a minute ago asks nothing, and one outside it does`() =
        runTest {
            val model = model()
            settle(model)
            settle(model, view(10.05, 60.02, 10.15, 60.08))
            assertEquals(1, api.linesAsked.size)
            settle(model, view(12.0, 62.0, 12.2, 62.1))
            assertEquals(2, api.linesAsked.size)
            deps.clock += 61_000
            // The cover has run out by the clock the deps keep, whatever the test scheduler says.
            settle(model, view(10.05, 60.02, 10.15, 60.08))
            assertEquals(3, api.linesAsked.size)
        }

    @Test
    fun `nothing about other trips is asked while a walk is recorded, a guest, or with My tracks off`() =
        runTest {
            val model = model()
            deps.isWalking = true
            settle(model)
            deps.isWalking = false
            deps.login = null
            settle(model, view(11.0, 61.0, 11.2, 61.1))
            deps.login = Login("tok-a1", "a1")
            deps.tracks = false
            settle(model, view(12.0, 62.0, 12.2, 62.1))
            assertEquals(0, api.asked)
        }

    @Test
    fun `with the zones unread nothing is asked at all (fail closed)`() =
        runTest {
            deps.hiddenZones = null
            deps.heat = true
            val model = model()
            settle(model)
            assertEquals(0, api.asked)
        }

    @Test
    fun `a small view that reaches a hidden zone is not sent, a large one is sent as a region on the grid`() =
        runTest {
            deps.hiddenZones = listOf(home)
            val model = model()
            settle(model)
            assertEquals("a view of a few km round the zone names it", 0, api.asked)
            // A view of 3 degrees reaches the zone and is large: the box sent is on the 0.25 degree grid, never the view's own.
            settle(model, view(9.0, 58.9, 12.0, 61.9, zoom = 8.0))
            val sent = api.linesAsked.single()
            assertEquals(0.0, sent.west % BoxPrivacy.REGION_GRID_DEG, 1e-9)
            assertEquals(0.0, sent.south % BoxPrivacy.REGION_GRID_DEG, 1e-9)
            assertTrue(sent.west <= 9.0 - 1.5 && sent.east >= 12.0 + 1.5 - 0.25)
        }

    @Test
    fun `an answer that comes after the account changed is dropped and writes nothing`() =
        runTest {
            val held = CompletableDeferred<Unit>()
            api.holdLines = held
            api.linesReply = { Reply(200, linesBody(ghostJson("late", 5))) }
            val model = model()
            model.viewSettled(view())
            advanceTimeBy(TripsModel.SETTLE_MS + 1)
            runCurrentTasks()
            assertEquals(1, api.linesAsked.size)
            deps.login = Login("tok-b2", "b2")
            model.reset()
            held.complete(Unit)
            advanceUntilIdle()
            assertTrue(
                model.state.value.ghosts
                    .isEmpty(),
            )
            assertTrue(deps.cache.ghosts("a1").isEmpty())
            assertTrue(deps.cache.ghosts("b2").isEmpty())
        }

    private fun TestScope.runCurrentTasks() = testScheduler.runCurrent()

    @Test
    fun `a trip the person deleted and the server has not heard of is not shown again`() =
        runTest {
            deps.gone = setOf("g1")
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("g2", 9))) }
            val model = model()
            settle(model)
            assertEquals(
                listOf("g2"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
        }

    @Test
    fun `a refusal or a failed network keeps what was known and shows nothing new`() =
        runTest {
            val model = model()
            deps.cache.putGhosts(
                "a1",
                listOf(Ghost("kept", "Lagret", 3, 100.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))),
            )
            model.activate()
            api.linesReply = { Reply(0) }
            settle(model)
            assertEquals(
                listOf("kept"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
        }

    @Test
    fun `the ghosts kept on the device are shown at once when the account is opened, with no network`() =
        runTest {
            deps.cache.putGhosts(
                "a1",
                listOf(Ghost("kept", "Lagret", 3, 100.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))),
            )
            deps.cache.putGhosts(
                "b2",
                listOf(Ghost("theirs", "Deres", 3, 100.0, listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))))),
            )
            val model = model()
            model.activate()
            advanceUntilIdle()
            assertEquals(
                listOf("kept"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
            assertEquals(0, api.asked)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Heat

    @Test
    fun `zooming in on the same walks does not replace their heat`() =
        runTest {
            deps.heat = true
            val model = model()
            settle(model, view(zoom = 9.0))
            settle(model, view(zoom = 14.0))
            assertEquals(1, api.heatAsked.size)
        }

    @Test
    fun `the heatmap asks for walks at the whole zoom and says ready`() =
        runTest {
            deps.heat = true
            val model = model()
            settle(model, view(zoom = 12.7))
            assertEquals(12, api.heatAsked.single().second)
            assertEquals(HeatStatus.READY, model.state.value.heat.status)
            assertEquals(
                1,
                model.state.value.heat.trails
                    ?.size,
            )
            assertNotNull(deps.cache.heatCovering("a1", CachedHeat.LINES, false, Box(10.01, 60.01, 10.19, 60.09)))
        }

    @Test
    fun `forgetting the friends clears a heat that held their trips, on the screen and on the device, and asks fresh next`() =
        runTest {
            deps.heat = true
            deps.heatFriends = true
            val model = model()
            settle(model, view(zoom = 12.7))
            assertNotNull(model.state.value.heat.trails)
            assertNull(deps.cache.heatCovering("a1", CachedHeat.LINES, true, Box(10.01, 60.01, 10.19, 60.09)))

            model.forgetFriends()

            assertNull("the answer included friends", model.state.value.heat.trails)
            assertNull(deps.cache.heatCovering("a1", CachedHeat.LINES, true, Box(10.01, 60.01, 10.19, 60.09)))
            settle(model, view(zoom = 12.7))
            assertEquals("the same view is asked for again, not taken as covered", 2, api.heatAsked.size)
        }

    @Test
    fun `forgetting the friends leaves a heat of the account's own trips alone`() =
        runTest {
            deps.heat = true
            deps.heatFriends = false
            val model = model()
            settle(model, view(zoom = 12.7))

            model.forgetFriends()

            assertNotNull(model.state.value.heat.trails)
            assertNotNull(deps.cache.heatCovering("a1", CachedHeat.LINES, false, Box(10.01, 60.01, 10.19, 60.09)))
        }

    @Test
    fun `with the heatmap off nothing is asked and the status is off`() =
        runTest {
            val model = model()
            settle(model)
            assertTrue(api.heatAsked.isEmpty())
            assertEquals(HeatStatus.OFF, model.state.value.heat.status)
        }

    @Test
    fun `a view too wide for the server says so, and a failure says failed, and the walks kept are shown offline`() =
        runTest {
            deps.heat = true
            val model = model()
            api.heatReply = { Reply(422, JSONObject("""{"errors":{"bbox":["api.error.out_of_range"]}}""")) }
            settle(model)
            assertEquals(HeatStatus.TOO_WIDE, model.state.value.heat.status)
            deps.cache.putHeat(
                "a1",
                CachedHeat(CachedHeat.LINES, false, Box(9.0, 59.0, 11.0, 61.0), heatJson(7)),
            )
            api.heatReply = { Reply(0) }
            settle(model, view(10.0, 60.0, 10.1, 60.05, zoom = 12.0))
            assertEquals("a copy kept on the device is drawn when the network is gone", HeatStatus.READY, model.state.value.heat.status)
            assertEquals(
                7,
                model.state.value.heat.trails
                    ?.single()
                    ?.parts
                    ?.single()
                    ?.n,
            )
        }

    @Test
    fun `the same rounded region is sent with and without a zone, even when zoomed right in`() =
        runTest {
            deps.heat = true
            val model = model()
            val close = view(10.099, 60.049, 10.101, 60.051, zoom = 22.0)
            settle(model, close)
            deps.hiddenZones = listOf(home)
            model.refresh()
            advanceTimeBy(1)
            assertEquals(2, api.heatAsked.size)
            assertEquals(api.heatAsked.first(), api.heatAsked.last())
            val (box, z) = api.heatAsked.first()
            assertEquals(Box(9.875, 59.875, 10.375, 60.375), box)
            assertTrue(Boxes.heatFits(box, z))
            assertFalse(Boxes.heatFits(box, z + 1))
        }

    @Test
    fun `a walk in progress or paused never sends a heat request`() =
        runTest {
            deps.isWalking = true
            deps.heat = true
            val model = model()
            settle(model)
            assertTrue(api.heatAsked.isEmpty())
        }

    @Test
    fun `an isolated heat visit opens a dot and the chooser sees its new name`() =
        runTest {
            deps.heat = true
            val model = model()
            api.heatReply = { Reply(200, JSONObject(heatJson().replace(",[10.1,60.1]", ""))) }
            api.tripReply = { Reply(200, tripBody(it, points = 1)) }
            settle(model)
            model.openReview("h1")
            assertEquals(
                ReviewStatus.READY,
                model.state.value.review
                    ?.status,
            )
            assertNotNull(model.dot())
            assertFalse(model.startFollow("h1"))
            assertEquals(RenameResult.OK, model.rename("h1", "Birch"))
            assertEquals(
                "Birch",
                model.state.value.heat.trails!!
                    .single()
                    .walks
                    .single()
                    .name,
            )
            assertNull(deps.cache.heatCovering("a1", CachedHeat.LINES, false, view().box))
        }

    @Test
    fun `opening a shared walk checks the cut again and losing access clears the path`() =
        runTest {
            deps.heat = true
            deps.heatFriends = true
            api.heatReply = {
                val answer = JSONObject(heatJson())
                answer
                    .getJSONArray("trails")
                    .getJSONObject(0)
                    .getJSONArray("walks")
                    .getJSONObject(0)
                    .put("owner_name", "Ada")
                Reply(200, answer)
            }
            val model = model()
            api.tripReply = { Reply(200, sharedTripBody(it)) }
            model.openReview("h1")
            model.closeReview()
            settle(model)
            assertEquals(
                "Ada",
                model.state.value.heat.trails!!
                    .single()
                    .walks
                    .single()
                    .owner,
            )
            api.tripReply = { Reply(404) }
            model.openReview("h1")
            assertEquals(
                ReviewStatus.FAILED,
                model.state.value.review
                    ?.status,
            )
            assertNull(model.state.value.heat.trails)
            assertNull(deps.cache.route("a1", "h1"))
        }

    @Test
    fun `a retained heat page still checks the shared cut after a pan and drops it on revocation`() =
        runTest {
            deps.heat = true
            deps.heatFriends = true
            api.tripReply = { Reply(200, sharedTripBody(it)) }
            var page: String? = null
            val model = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler), heatPage = { it == page })
            model.openReview("h1")
            model.closeReview()
            settle(model)
            page = "h1"
            api.heatReply = { Reply(200, JSONObject("""{"trails":[]}""")) }
            settle(model, view(12.0, 62.0, 12.2, 62.1))
            assertEquals(api.heatAsked.last().first, model.state.value.heat.confirmed)
            assertTrue(
                model.state.value.heat.trails!!
                    .isEmpty(),
            )
            api.tripReply = { Reply(403) }
            model.openReview("h1")
            assertEquals(
                ReviewStatus.FAILED,
                model.state.value.review
                    ?.status,
            )
            assertEquals(HeatStatus.OFF, model.state.value.heat.status)
            assertNull(deps.cache.route("a1", "h1"))
        }

    @Test
    fun `a shared reply on the way cannot restore withdrawn access and zooming does not duplicate it`() =
        runTest {
            deps.heat = true
            deps.heatFriends = true
            api.holdHeat = CompletableDeferred()
            val model = model()
            settle(model)
            settle(model, view(zoom = 14.0))
            assertEquals(1, api.heatAsked.size)
            model.forgetFriends()
            api.holdHeat!!.complete(Unit)
            advanceTimeBy(1)
            assertNull(model.state.value.heat.trails)
        }

    @Test
    fun `the heat of a large view is asked one zoom out when the grid widens it past 64 tiles, and once`() =
        runTest {
            deps.heat = true
            val model = model()
            // A tilted view wider than 64 tiles of its zoom (5.6 degrees at 12): keep the entire region.
            val wide = view(5.0, 59.0, 11.5, 60.5, zoom = 12.0)
            settle(model, wide)
            val (sent, zoom) = api.heatAsked.single()
            assertEquals(11, zoom)
            assertTrue(Boxes.within(wide.box, sent))
            assertTrue(Boxes.heatFits(sent, zoom))
            assertEquals(HeatStatus.READY, model.state.value.heat.status)
            assertNotNull("the same lines are drawn", model.state.value.heat.trails)

            // The same view settles again: what was asked is compared with the view's own zoom, so nothing is asked anew.
            settle(model, wide)
            assertEquals(1, api.heatAsked.size)
        }

    @Test
    fun `switching the heatmap off clears it and asks again fresh when it is switched on`() =
        runTest {
            deps.heat = true
            val model = model()
            settle(model)
            deps.heat = false
            model.refresh()
            advanceUntilIdle()
            assertEquals(HeatStatus.OFF, model.state.value.heat.status)
            deps.heat = true
            model.refresh()
            advanceUntilIdle()
            assertEquals(2, api.heatAsked.size)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The finder

    @Test
    fun `nearby rows are those within ten km of the position and both lists are newest first`() =
        runTest {
            deps.place = LatLon(60.0, 10.0)
            api.linesReply = {
                Reply(
                    200,
                    linesBody(
                        ghostJson("far", 9, from = 14.0 to 62.0),
                        ghostJson("near", 3, from = 10.05 to 60.0),
                        ghostJson("nearer", 1, from = 10.01 to 60.0),
                    ),
                )
            }
            // The account's list names the far trip; a ghost that is neither near nor listed is no row (the web's rule).
            api.pageReply = {
                Reply(200, JSONObject("""{"trips":[{"uuid":"far","name":"Langt unna","started_at_ms":9,"ended_at_ms":10}]}"""))
            }
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            val rows = model.finderRows()
            assertEquals(listOf("near", "nearer"), rows.nearby.map { it.uuid })
            assertEquals(listOf("far", "near", "nearer"), rows.own.map { it.uuid })
            assertTrue(rows.hasPosition)
            assertEquals(FinderStatus.READY, model.state.value.finder)
        }

    @Test
    fun `a newly saved nearby walk appears before the network replies and stays first`() =
        runTest {
            val fix = LatLon(60.0, 10.0)
            for (lateFix in listOf(false, true)) {
                deps.place = fix.takeUnless { lateFix }
                deps.device = listOf(DeviceTrip("fresh", "Morning", 4000, 0, false, 1000.0, false))
                deps.points = mapOf("fresh" to listOf(DevicePoint(10.01, 60.0, null, false), DevicePoint(10.02, 60.0, null, false)))
                val server = CompletableDeferred<Unit>()
                api.holdLines = server
                api.linesReply = { Reply(200, linesBody(ghostJson("older", 5, from = 10.0 to 60.0))) }
                val model = model()
                val loading = launch { model.loadFinder() }
                advanceUntilIdle()
                if (lateFix) {
                    deps.place = fix
                    launch { model.positionChanged(fix) }
                    advanceUntilIdle()
                }
                try {
                    assertFalse(loading.isCompleted)
                    assertEquals(listOf("fresh"), model.finderRows().nearby.map { it.uuid })
                } finally {
                    server.complete(Unit)
                }
                loading.join()
                assertEquals(listOf("fresh", "older"), model.finderRows().nearby.map { it.uuid })
            }
        }

    @Test
    fun `the nearby box is on the grid and never the place itself`() =
        runTest {
            deps.place = LatLon(60.0123, 10.0456)
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            val nearby = api.linesAsked.last()
            assertEquals(0.0, nearby.west % BoxPrivacy.NEARBY_GRID_DEG, 1e-9)
            assertEquals(0.0, nearby.north % BoxPrivacy.NEARBY_GRID_DEG, 1e-9)
        }

    @Test
    fun `the list of the account gives rows for trips this device does not hold, and the device's own come first`() =
        runTest {
            api.pageReply = {
                Reply(
                    200,
                    JSONObject(
                        """{"trips":[{"uuid":"srv","name":"Fra mobilen","started_at_ms":5000,"utc_offset_s":3600,"ended_at_ms":6000,
                        "totals":{"distance_m":900.0}},{"uuid":"mine","name":"Dobbel","started_at_ms":4000,"ended_at_ms":4500}]}""",
                    ),
                )
            }
            deps.device = listOf(DeviceTrip("mine", "Min tur", 4000, 0, false, 1000.0, true))
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            val mine = model.finderRows().own
            assertEquals(listOf("srv", "mine"), mine.map { it.uuid })
            assertEquals("Min tur", mine.last().name)
            assertEquals("Fra mobilen", mine.first().name)
        }

    @Test
    fun `no list is asked for a guest, and the finder still says ready with the device's trips`() =
        runTest {
            deps.login = null
            deps.device = listOf(DeviceTrip("g", null, 4000, 0, false, 1000.0, false))
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            assertEquals(0, api.asked)
            assertEquals(listOf("g"), model.finderRows().own.map { it.uuid })
        }

    @Test
    fun `a trip being recorded is a row that cannot be opened`() =
        runTest {
            deps.device = listOf(DeviceTrip("run", null, 4000, 0, true, 0.0, false))
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            assertFalse(
                model
                    .finderRows()
                    .own
                    .single()
                    .openable,
            )
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The review

    @Test
    fun `a trip of the server opens as a review with its numbers, its line and the profile's samples`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it, points = 400)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            val review = model.state.value.review!!
            assertEquals(ReviewStatus.READY, review.status)
            val trip = review.trip!!
            assertEquals("Fjelltur", trip.name)
            assertEquals(2000L, trip.endedAtMs)
            assertEquals(1200.5, trip.distanceM!!, 1e-9)
            assertEquals(1, trip.segments.size)
            assertEquals(300, trip.samples.size)
            assertEquals(trip.samples.last().alongM, trip.samples.last().alongM, 0.0)
            assertTrue(trip.samples.last().alongM > trip.samples.first().alongM)
            assertTrue(trip.onServer)
            assertFalse(trip.onDevice)
        }

    @Test
    fun `a trip of the device is read from its own points, and the server is not asked`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", null, 4000, 0, false, 1000.0, true, runMs = 1000, endedAtMs = 9000))
            deps.points = mapOf("mine" to (0 until 5).map { DevicePoint(10.0 + it * 0.001, 60.0, 100.0 + it, false) })
            val model = model()
            model.openReview("mine")
            advanceUntilIdle()
            val trip =
                model.state.value.review!!
                    .trip!!
            assertTrue(trip.onDevice)
            assertEquals(9000L, trip.endedAtMs)
            assertEquals(1.0, trip.durationS!!, 0.0)
            assertEquals(0, api.tripsAsked.size)
            assertEquals(5, trip.segments.single().size)
        }

    @Test
    fun `a trip whose ends were cut is read again where it is shown, and a trip deleted elsewhere is shown nowhere`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", null, 4000, 0, false, 1000.0, true))
            deps.points = mapOf("mine" to (0 until 5).map { DevicePoint(10.0 + it * 0.001, 60.0, 100.0 + it, false) })
            val model = model()
            model.openReview("mine")
            advanceUntilIdle()
            model.setProgress(0.5)

            deps.device = listOf(DeviceTrip("mine", null, 5000, 0, false, 700.0, true))
            deps.points = mapOf("mine" to (1 until 4).map { DevicePoint(10.0 + it * 0.001, 60.0, 100.0 + it, false) })
            model.reread("mine")
            advanceUntilIdle()
            val review = model.state.value.review!!
            assertEquals(ReviewStatus.READY, review.status)
            assertEquals(700.0, review.trip!!.distanceM!!, 0.0)
            assertEquals(
                3,
                review.trip!!
                    .segments
                    .single()
                    .size,
            )
            assertEquals(
                3,
                model
                    .tracksView()
                    .lines
                    .single()
                    .size,
            )

            deps.device = emptyList()
            model.goneElsewhere("mine")
            assertNull(model.state.value.review)
            assertEquals(emptyList<Any>(), model.tracksView().lines)
        }

    /** Five seconds a point, level at 100 m, with one bad height in the middle. */
    private val spiked = List(9) { if (it == 4) 160.0 else 100.0 }

    @Test
    fun `a trip of the device draws and counts its smoothed heights, and keeps the recorded ones`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", null, 4000, 0, false, 1000.0, true))
            deps.points =
                mapOf("mine" to spiked.mapIndexed { i, ele -> DevicePoint(10.0 + i * 0.001, 60.0, ele, false, i * 5_000L) })
            val model = model()
            model.openReview("mine")
            advanceUntilIdle()
            val trip =
                model.state.value.review!!
                    .trip!!
            assertEquals(List(9) { 100.0 }, trip.samples.map { it.ele })
            assertEquals(0.0, trip.ascentM!!, 0.0)
            assertEquals(spiked, trip.track.ele)
        }

    @Test
    fun `a trip of the server is smoothed by its points' times, and its ascent is the server's`() =
        runTest {
            api.tripReply = { uuid ->
                val body = tripBody(uuid, points = 9)
                val track = body.getJSONObject("track")
                track.put("ele", JSONArray(spiked))
                track.put("t", JSONArray(List(9) { it * 5_000L }))
                Reply(200, body)
            }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            val trip =
                model.state.value.review!!
                    .trip!!
            assertEquals(List(9) { 100.0 }, trip.samples.map { it.ele })
            assertEquals(40.0, trip.ascentM!!, 0.0)
            assertEquals(spiked, trip.track.ele)
        }

    @Test
    fun `a trip that cannot be read fails, and a trip the network cannot reach is read from the copy kept`() =
        runTest {
            val model = model()
            model.openReview("nope")
            advanceUntilIdle()
            assertEquals(
                ReviewStatus.FAILED,
                model.state.value.review!!
                    .status,
            )
            api.tripReply = { Reply(200, tripBody(it)) }
            model.openReview("t1")
            advanceUntilIdle()
            model.closeReview()
            api.tripReply = { Reply(0) }
            model.openReview("t1")
            advanceUntilIdle()
            assertEquals(
                "offline, the review comes from the device",
                ReviewStatus.READY,
                model.state.value.review!!
                    .status,
            )
        }

    @Test
    fun `a trip that finishes loading after its review closes stays closed`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            // Run up to the first suspension. The test dispatcher holds the parser until join.
            val request = launch(start = CoroutineStart.UNDISPATCHED) { model.openReview("t1") }
            assertEquals(
                ReviewStatus.LOADING,
                model.state.value.review
                    ?.status,
            )
            model.closeReview()
            request.join()
            assertNull(model.state.value.review)
        }

    @Test
    fun `a review does not open while a walk is recorded`() =
        runTest {
            deps.isWalking = true
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            assertNull(model.state.value.review)
        }

    @Test
    fun `the handle moves the dot, and the dot is where the progress says`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it, points = 5)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            model.setProgress(0.5)
            val review = model.state.value.review!!
            assertEquals(0.5, review.progress, 1e-9)
            val at = model.dot()!!
            assertEquals(10.002, at.at.lon, 1e-9)
            assertTrue(at.alongM > 0)
            model.setProgress(7.0)
            assertEquals(
                1.0,
                model.state.value.review!!
                    .progress,
                1e-9,
            )
        }

    @Test
    fun `play takes thirty seconds, stops at the end, a touch on the handle stops it, and a second press at the end starts over`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            model.togglePlay()
            assertTrue(
                model.state.value.review!!
                    .playing,
            )
            advanceTimeBy(15_000)
            assertEquals(
                0.5,
                model.state.value.review!!
                    .progress,
                0.05,
            )
            model.setProgress(0.2)
            assertFalse(
                model.state.value.review!!
                    .playing,
            )
            model.togglePlay()
            advanceTimeBy(TripsModel.PLAY_MS + 500)
            assertEquals(
                1.0,
                model.state.value.review!!
                    .progress,
                1e-9,
            )
            assertFalse(
                model.state.value.review!!
                    .playing,
            )
            model.togglePlay()
            assertEquals(
                0.0,
                model.state.value.review!!
                    .progress,
                0.01,
            )
            assertTrue(
                model.state.value.review!!
                    .playing,
            )
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Following

    @Test
    fun `following keeps the route on the device before the service is asked to start`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            assertTrue(model.startFollow("t1"))
            assertEquals(listOf("stored-then-service"), deps.order)
            assertEquals("t1", deps.cache.followed("a1")?.uuid)
            assertNull(model.state.value.review)
        }

    @Test
    fun `drop lets go of what is in memory and writes nothing to the device, which may be being erased`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            assertTrue(model.startFollow("t1"))
            model.openReview("t1")
            advanceUntilIdle()

            model.drop()
            advanceUntilIdle()

            assertEquals(TripsState(), model.state.value)
            assertEquals("the kept route is the erase's to take", "t1", deps.cache.followed("a1")?.uuid)
            assertEquals(0, deps.followStopped)
        }

    @Test
    fun `a view remembered asks nothing until the switches ask again`() =
        runTest {
            val model = model()

            model.keepView(view())
            advanceTimeBy(TripsModel.SETTLE_MS + 1)
            advanceUntilIdle()
            assertEquals(0, api.linesAsked.size)

            model.refresh()
            advanceUntilIdle()
            assertEquals(1, api.linesAsked.size)
        }

    @Test
    fun `drop forgets the view, which a change of account keeps`() =
        runTest {
            val model = model()
            settle(model)
            assertEquals(1, api.linesAsked.size)

            model.reset()
            model.refresh()
            advanceUntilIdle()
            assertEquals("another account is asked about the same view", 2, api.linesAsked.size)

            model.drop()
            model.refresh()
            advanceUntilIdle()
            assertEquals(2, api.linesAsked.size)
        }

    @Test
    fun `a route being followed never asks the network again, and starts from the copy when the network is gone`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            val before = api.tripsAsked.size
            assertTrue(model.startFollow("t1"))
            assertEquals("the review's copy is used", before, api.tripsAsked.size)
            model.stopFollow()
            api.tripReply = { Reply(0) }
            val fresh = model()
            assertTrue("from the copy kept on the device", fresh.startFollow("t1"))
        }

    @Test
    fun `a trip with no length, or one that cannot be read, cannot be followed and the route being followed goes on untouched`() =
        runTest {
            // Following never depends on the network (the plan): a failed read of the next route must not end the hike in progress.
            api.tripReply = { if (it == "gone") Reply(404) else Reply(200, tripBody(it, points = if (it == "short") 1 else 5)) }
            val model = model()
            assertTrue(model.startFollow("t1"))
            assertEquals(1, deps.followStarted)
            assertFalse(model.startFollow("short"))
            assertFalse("not found", model.startFollow("gone"))
            assertEquals("no STOP reached the service", 0, deps.followStopped)
            assertEquals("no new FOLLOW either", 1, deps.followStarted)
            assertEquals("the route kept on the device is still the first", "t1", deps.cache.followed("a1")?.uuid)
        }

    @Test
    fun `a trip with no length that nothing was following ends nothing and starts nothing`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it, points = 1)) }
            val model = model()
            assertFalse(model.startFollow("t1"))
            assertEquals(0, deps.followStopped)
            assertEquals(0, deps.followStarted)
        }

    @Test
    fun `when the service cannot start the follow is not begun`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            deps.followStarts = false
            val model = model()
            assertFalse(model.startFollow("t1"))
            assertNull("a route that does not run is not kept as the one followed", deps.cache.followed("a1"))
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The trip's menu

    @Test
    fun `a rename is tidied, sent, and changes what the lists and the review say`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5))) }
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            settle(model)
            model.openReview("g1")
            advanceUntilIdle()
            assertEquals(RenameResult.OK, model.rename("g1", "  Ny   tur \u0007"))
            assertEquals("g1" to "Ny   tur", api.renamed.single())
            assertEquals(
                "Ny   tur",
                model.state.value.ghosts
                    .single()
                    .name,
            )
            assertEquals(
                "Ny   tur",
                model.state.value.review!!
                    .trip!!
                    .name,
            )
            assertEquals(
                "Ny   tur",
                deps.cache
                    .ghosts("a1")
                    .single()
                    .name,
            )
        }

    @Test
    fun `an empty name is invalid and nothing is sent, a 404 is gone and a lost network failed`() =
        runTest {
            val model = model()
            assertEquals(RenameResult.INVALID, model.rename("g1", "   "))
            assertTrue(api.renamed.isEmpty())
            api.renameReply = { Reply(404) }
            assertEquals(RenameResult.GONE, model.rename("g1", "Navn"))
            api.renameReply = { Reply(0) }
            assertEquals(RenameResult.FAILED, model.rename("g1", "Navn"))
            api.renameReply = { Reply(LiveSharing.RENAME_WHILE_SHARED) }
            assertEquals(RenameResult.SHARED, model.rename("g1", "Navn"))
            deps.login = null
            assertEquals(RenameResult.FAILED, model.rename("g1", "Navn"))
        }

    @Test
    fun `a delete takes the trip out of the lists, the review, the follow and the copies on the device`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("g2", 6))) }
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            settle(model)
            model.openReview("g1")
            advanceUntilIdle()
            model.startFollow("g1")
            model.remove("g1")
            assertEquals(listOf("g1"), deps.deleted)
            assertEquals(
                listOf("g2"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
            assertNull(model.state.value.review)
            assertNull(deps.cache.followed("a1"))
            assertEquals(listOf("g2"), deps.cache.ghosts("a1").map { it.uuid })
            assertTrue(deps.followStopped > 0)
        }

    @Test
    fun `reset forgets everything of the account and ends the review`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5))) }
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            settle(model)
            model.openReview("g1")
            advanceUntilIdle()
            model.reset()
            assertTrue(
                model.state.value.ghosts
                    .isEmpty(),
            )
            assertNull(model.state.value.review)
            assertEquals(FinderStatus.IDLE, model.state.value.finder)
        }

    @Test
    fun `the ghosts and the footprints of My tracks, one footprint at each start`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", "Min tur", 4000, 0, false, 1000.0, true))
            deps.points = mapOf("mine" to (0 until 5).map { DevicePoint(10.0 + it * 0.001, 60.0, null, false) })
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("mine", 4000))) }
            val model = model()
            settle(model)
            val tracks = model.tracksView()
            assertEquals(setOf("mine", "g1"), tracks.markers.map { it.uuid }.toSet())
            assertEquals("the device holds its own: it is drawn from the originals, once", 1, tracks.markers.count { it.uuid == "mine" })
            assertEquals(tracks.lines.size, tracks.owners.size)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The person's own list, and which tracks are on the map (D48)

    private fun page(
        vararg uuids: String,
        next: String? = null,
    ) = Reply(
        200,
        JSONObject()
            .put(
                "trips",
                JSONArray(uuids.map { JSONObject("""{"uuid":"$it","name":"$it","started_at_ms":${it.drop(1)},"ended_at_ms":99}""") }),
            ).apply { if (next != null) put("next_cursor", next) },
    )

    @Test
    fun `the own list is every page of the account's trips, and the finder asks for the first alone`() =
        runTest {
            api.pageReply = { page("t9", "t8", next = "c1") }
            api.nextPages = mapOf("c1" to { page("t7", next = "c2") }, "c2" to { page("t6") })
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            assertEquals(listOf<String?>(null), api.cursors)
            assertFalse(model.state.value.listComplete)

            api.cursors.clear()
            model.loadFinder(everything = true)
            advanceUntilIdle()
            assertEquals(listOf(null, "c1", "c2"), api.cursors)
            assertEquals(listOf("t9", "t8", "t7", "t6"), model.finderRows().own.map { it.uuid })
            assertTrue(model.state.value.listComplete)

            // Read again, and a trip was deleted elsewhere meanwhile: the rows stay until the new list is whole, and then it is gone.
            api.nextPages = mapOf("c1" to { page("t7") })
            model.loadFinder(everything = true)
            advanceUntilIdle()
            assertEquals(listOf("t9", "t8", "t7"), model.finderRows().own.map { it.uuid })
        }

    @Test
    fun `a list that stops half way is not called whole, and the lines the device kept are rows meanwhile`() =
        runTest {
            api.pageReply = { page("t9", next = "c1") }
            api.nextPages = mapOf("c1" to { Reply(0) })
            api.linesReply = { Reply(200, linesBody(ghostJson("old", 1))) }
            val model = model()
            model.loadFinder(everything = true)
            advanceUntilIdle()
            assertFalse(model.state.value.listComplete)
            assertEquals(FinderStatus.READY, model.state.value.finder)
            assertEquals(listOf("t9", "old"), model.finderRows().own.map { it.uuid })
        }

    @Test
    fun `nobody has shared anything is known only when the list was read`() =
        runTest {
            api.sharedTripsReply = { Reply(0) }
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            assertFalse(model.state.value.sharedKnown)

            api.sharedTripsReply = { Reply(200, sharedBody()) }
            model.loadFinder()
            advanceUntilIdle()
            assertTrue(model.state.value.sharedKnown)
        }

    @Test
    fun `one track is shown while the rest are hidden, one is hidden while the rest are shown, and its line is asked for`() =
        runTest {
            deps.device = listOf("d1", "d2").map { DeviceTrip(it, null, 4000, 0, false, 1000.0, true) }
            deps.points = listOf("d1", "d2").associateWith { (0 until 3).map { i -> DevicePoint(10.0 + i * 0.001, 60.0, null, false) } }
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("g2", 6))) }

            suspend fun shown(model: TripsModel) =
                model
                    .tracksView()
                    .markers
                    .map { it.uuid }
                    .toSet()

            deps.tracks = false
            val model = model()
            settle(model)
            assertEquals("nobody wants a line: none is asked for", 0, api.linesAsked.size)

            deps.choices = mapOf("d2" to true, "g1" to true)
            model.refresh()
            advanceUntilIdle()
            assertEquals(1, api.linesAsked.size)
            assertEquals(setOf("d2", "g1"), shown(model))

            deps.tracks = true
            deps.choices = mapOf("d2" to false, "g1" to false)
            assertEquals(setOf("d1", "g2"), shown(model))
        }

    @Test
    fun `of more trips than are drawn from the phone, those chosen by hand are drawn, and the server's lines stand in for the rest`() =
        runTest {
            val held = (1..40).map { "d$it" }
            deps.device = held.map { DeviceTrip(it, null, 4000, 0, false, 1000.0, true) }
            deps.points = held.associateWith { (0 until 3).map { i -> DevicePoint(10.0 + i * 0.001, 60.0, null, false) } }
            deps.choices = mapOf("d40" to true)
            val model = model()
            val alone = model.tracksView().markers.map { it.uuid }
            assertEquals(30, alone.size)
            assertTrue("$alone", "d40" in alone)

            // d35 did not fit; the account has it, and the server's line is drawn. d1 is drawn from the phone, and once.
            api.linesReply = { Reply(200, linesBody(ghostJson("d35", 5), ghostJson("d1", 6))) }
            settle(model)
            val all = model.tracksView().markers.map { it.uuid }
            assertTrue("$all", "d35" in all)
            assertEquals(all.toSet().size, all.size)
        }
}
