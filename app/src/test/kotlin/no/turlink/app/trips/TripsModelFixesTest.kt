package no.turlink.app.trips

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * Regression coverage for [TripsModel] across route changes, account-scoped caching, single-point recordings,
 * review statistics and renames.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripsModelFixesTest {
    private val api = FakeBrowseApi()
    private val deps = FakeTripsDeps(api)

    private fun TestScope.model(compute: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
        TripsModel(deps, backgroundScope, compute)

    private suspend fun TestScope.settle(
        model: TripsModel,
        v: SettledView = view(),
    ) {
        model.viewSettled(v)
        advanceTimeBy(TripsModel.SETTLE_MS + 1)
        advanceUntilIdle()
    }

    private fun ghost(
        uuid: String,
        lon: Double = 10.05,
        lat: Double = 60.02,
        started: Long = 5,
    ) = Ghost(uuid, "Tur $uuid", started, 1000.0, listOf(listOf(LonLatPoint(lon, lat), LonLatPoint(lon + 0.01, lat + 0.01))))

    // ----------------------------------------------------------------------------------------------------------------
    // 1. What an answered box does to what the device kept

    @Test
    fun `a box that was answered replaces the kept ghosts inside it, on screen and on the device`() =
        runTest {
            deps.cache.putGhosts("a1", listOf(ghost("deleted-elsewhere"), ghost("far", lon = 20.0, lat = 50.0)))
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 9))) }
            val model = model()
            model.activate()
            settle(model)
            assertEquals(
                setOf("g1", "far"),
                model.state.value.ghosts
                    .map { it.uuid }
                    .toSet(),
            )
            assertEquals(
                setOf("g1", "far"),
                deps.cache
                    .ghosts("a1")
                    .map { it.uuid }
                    .toSet(),
            )
        }

    @Test
    fun `an answer the server cut at its limit prunes nothing, since a trip it left out may still be there`() =
        runTest {
            deps.cache.putGhosts("a1", listOf(ghost("old")))
            api.linesReply = { Reply(200, linesBody(*(1..100).map { ghostJson("n$it", it.toLong(), from = 10.0 to 60.0) }.toTypedArray())) }
            val model = model()
            model.activate()
            settle(model)
            assertTrue(
                model.state.value.ghosts
                    .any { it.uuid == "old" },
            )
            assertTrue(deps.cache.ghosts("a1").any { it.uuid == "old" })
        }

    @Test
    fun `a trip the server says is not readable any more is gone from the screen as well as the device`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5), ghostJson("g2", 6))) }
            api.tripReply = { Reply(404) }
            val model = model()
            settle(model)
            model.openReview("g1")
            advanceUntilIdle()
            assertEquals(
                listOf("g2"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
            assertEquals(listOf("g2"), deps.cache.ghosts("a1").map { it.uuid })
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 2 and 3. The followed flag and a switch from one route to another

    @Test
    fun `a switch to another route sends no stop to the service, and the second route is the one kept`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            assertTrue(model.startFollow("t1"))
            assertTrue(model.startFollow("t2"))
            assertEquals("no STOP may reach the service between the two FOLLOWs", 0, deps.followStopped)
            assertEquals(2, deps.followStarted)
            assertEquals("t2", deps.cache.followed("a1")?.uuid)
        }

    @Test
    fun `stopping the following clears the flag on the device, and so does a delete and a refused start`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.startFollow("t1")
            model.stopFollow()
            // The clearing is a task of the model's own scope, which `advanceUntilIdle` leaves alone (it is background work).
            testScheduler.runCurrent()
            assertNull(deps.cache.followed("a1"))
            model.startFollow("t1")
            model.remove("t1")
            assertNull(deps.cache.followed("a1"))
            deps.followStarts = false
            model.startFollow("t1")
            assertNull(deps.cache.followed("a1"))
        }

    @Test
    fun `an account that goes takes its followed flag with it`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.startFollow("t1")
            deps.login = Login("tok-b2", "b2")
            model.reset()
            testScheduler.runCurrent()
            assertNull(deps.cache.followed("a1"))
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 4. A device trip of no line or one place still opens

    @Test
    fun `a trip of the device with one visible place, or none, opens as a review with no line and its menu`() =
        runTest {
            deps.device =
                listOf(
                    DeviceTrip("one", null, 4000, 0, false, 0.0, true),
                    DeviceTrip("none", null, 3000, 0, false, 0.0, false),
                )
            deps.points = mapOf("one" to listOf(DevicePoint(10.0, 60.0, 100.0, false)))
            val model = model()
            for (uuid in listOf("one", "none")) {
                model.openReview(uuid)
                advanceUntilIdle()
                val review = model.state.value.review!!
                assertEquals(uuid, ReviewStatus.READY, review.status)
                val trip = review.trip!!
                assertTrue(trip.onDevice)
                assertTrue(trip.segments.isEmpty())
                assertNull(model.dot())
                assertFalse("nothing to follow", model.startFollow(uuid))
            }
            assertEquals("the server was not asked for a trip it does not hold", 0, api.tripsAsked.size)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 5. The originals are read once, and parsing is not the main thread's

    @Test
    fun `a ghost answer reads no originals, and a change of the device's trips reads them again`() =
        runTest {
            deps.device = (1..3).map { DeviceTrip("d$it", null, it * 1000L, 0, false, 1000.0, true) }
            deps.points = (1..3).associate { "d$it" to (0 until 4).map { i -> DevicePoint(10.0 + i * 0.001, 60.0, 1.0, false) } }
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5))) }
            val model = model()
            model.tracksView()
            assertEquals(3, deps.pointReads)
            settle(model)
            model.tracksView()
            model.finderRows()
            assertEquals("a ghost answer must not read the walks' originals", 3, deps.pointReads)
            model.invalidateDevice()
            model.tracksView()
            assertEquals(6, deps.pointReads)
        }

    @Test
    fun `the answers are parsed on the compute dispatcher and not on the caller's`() =
        runTest {
            var dispatched = 0
            val compute =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        dispatched++
                        block.run()
                    }
                }
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5))) }
            val model = model(compute)
            settle(model)
            assertTrue("TripsJson.ghosts ran on the compute dispatcher", dispatched > 0)
            assertEquals(1, model.state.value.ghosts.size)
        }

    @Test
    fun `a long line of the device is thinned evenly to the most that is drawn, the first and the last place always in`() =
        runTest {
            deps.device = listOf(DeviceTrip("long", null, 4000, 0, false, 1000.0, true))
            deps.points = mapOf("long" to (0 until 1000).map { DevicePoint(10.0 + it * 0.0001, 60.0, null, false) })
            val line = model().tracksView().lines.single()
            assertEquals("not twice the most, as a stride that rounds down gives", 300, line.size)
            assertEquals(10.0, line.first().lon, 0.0)
            assertEquals(10.0 + 999 * 0.0001, line.last().lon, 1e-12)
            val steps = line.zipWithNext { a, b -> b.lon - a.lon }
            assertTrue("evenly spaced", steps.max() - steps.min() < 0.0001 * 1.01)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 6. The owner is checked again before a copy is written

    @Test
    fun `a trip that was read for an account that is gone is not copied to the device`() =
        runTest {
            api.tripReply = {
                deps.login = Login("tok-b2", "b2")
                Reply(200, tripBody(it))
            }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            assertNull("the old account's copy", deps.cache.route("a1", "t1"))
            assertNull(deps.cache.route("b2", "t1"))
        }

    @Test
    fun `heat that was read for an account that is gone is not copied to the device`() =
        runTest {
            deps.heat = true
            api.heatReply = {
                deps.login = Login("tok-b2", "b2")
                Reply(200, org.json.JSONObject("""{"cell_m":100,"cells":{"lon":[10.0],"lat":[60.0],"n":[2]}}"""))
            }
            val model = model()
            settle(model)
            assertNull(deps.cache.heatCovering("a1", 12, false, Box(10.0, 60.0, 10.1, 60.05)))
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 8, 9, 13. What a review says of a trip

    @Test
    fun `the review of a device trip has the running time, as the web's trip runMs`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", null, 4000, 0, false, 1000.0, true, runMs = 600_000))
            deps.points = mapOf("mine" to (0 until 5).map { DevicePoint(10.0 + it * 0.001, 60.0, 100.0 + it, false) })
            val model = model()
            model.openReview("mine")
            advanceUntilIdle()
            assertEquals(
                600.0,
                model.state.value.review!!
                    .trip!!
                    .durationS!!,
                0.0,
            )
        }

    @Test
    fun `a server trip keeps its own offset from UTC, also when it is read again from the copy`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it, offsetS = 7200)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            assertEquals(
                7200,
                model.state.value.review!!
                    .trip!!
                    .utcOffsetS,
            )
            model.closeReview()
            api.tripReply = { Reply(0) }
            val fresh = model()
            fresh.openReview("t1")
            advanceUntilIdle()
            assertEquals(
                "from the copy",
                7200,
                fresh.state.value.review!!
                    .trip!!
                    .utcOffsetS,
            )
        }

    @Test
    fun `a friend's trip read offline from the copy is still not the account's to rename or delete`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it, access = "friend")) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            assertFalse(
                model.state.value.review!!
                    .trip!!
                    .onServer,
            )
            model.closeReview()
            api.tripReply = { Reply(0) }
            val fresh = model()
            fresh.openReview("t1")
            advanceUntilIdle()
            assertFalse(
                "offline, a friend's trip is still not the account's",
                fresh.state.value.review!!
                    .trip!!
                    .onServer,
            )
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 10. A walk of this device is not "on another device"

    @Test
    fun `a running trip of the device is a device row, and one of the account's list is not`() =
        runTest {
            deps.device = listOf(DeviceTrip("mine", null, 4000, 0, true, 0.0, true))
            api.pageReply = {
                Reply(
                    200,
                    org.json.JSONObject(
                        """{"trips":[{"uuid":"theirs","started_at_ms":3000,"utc_offset_s":0,"totals":{"distance_m":5}}]}""",
                    ),
                )
            }
            val model = model()
            model.loadFinder()
            advanceUntilIdle()
            val rows = model.finderRows().own.associateBy { it.uuid }
            assertTrue(rows.getValue("mine").recording)
            assertTrue(rows.getValue("mine").onDevice)
            assertTrue(rows.getValue("theirs").recording)
            assertFalse(rows.getValue("theirs").onDevice)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // 11. A rename reaches the route being followed and its copy

    @Test
    fun `a rename reaches the bar of the route being followed and the copy kept for the offline review`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.startFollow("t1")
            assertEquals(RenameResult.OK, model.rename("t1", "Nytt navn"))
            assertEquals(listOf("t1" to "Nytt navn"), deps.followRenames)
            assertEquals("Nytt navn", deps.cache.followed("a1")?.name)
            assertEquals("Nytt navn", deps.cache.route("a1", "t1")?.name)
        }
}
