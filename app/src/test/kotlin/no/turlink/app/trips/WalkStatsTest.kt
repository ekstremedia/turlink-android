package no.turlink.app.trips

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.stats.Values
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GET and PATCH trips/{uuid}. The owner controls inclusion even if there were no walking legs. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkStatsTest {
    private fun body(
        id: String = "walk",
        access: String = "owner",
        included: Boolean = true,
    ) = tripBody(id, access = access).apply {
        getJSONObject("trip").put("in_stats", included)
        put("walk", JSONObject("""{"distance_m":5000,"moving_s":3600,"steps":null,"ascent_m":0,"active_kcal":196}"""))
    }

    @Test
    fun `only this finished owner's reply allows statistics, even if a shared response claims to have totals`() {
        fun read(json: JSONObject) = Reply(200, json).ownerStats("walk")
        assertNull(read(body(access = "friend")))
        assertNull(read(body(access = "link")))
        assertNull(read(body(id = "another")))
        assertNull(read(body().apply { getJSONObject("trip").remove("ended_at_ms") }))
        assertNull(read(body().apply { getJSONObject("trip").remove("in_stats") }))
        assertNull(Reply(403, body()).ownerStats("walk"))
        assertEquals(WalkStats(false, null), read(body(included = false).apply { remove("walk") }))
        assertEquals(Values(5000, 3600, null, 0, 196), read(body())?.totals)
        val revised =
            body().apply {
                getJSONObject("walk").put("steps", 0).put("ascent_m", JSONObject.NULL).put("active_kcal", JSONObject.NULL)
            }
        assertEquals(Values(5000, 3600, 0, null), read(revised)?.totals)
        assertNull(read(body().apply { getJSONObject("walk").put("distance_m", -1) })?.totals)
    }

    private class Api(
        val read: suspend () -> Reply,
    ) : BrowseApi by OfflineBrowseApi {
        val edits = mutableListOf<Boolean>()
        var write: suspend (Boolean) -> Reply = { Reply(0) }
        var reads = 0

        override suspend fun trip(
            token: String,
            uuid: String,
            maxPoints: Int,
        ): Reply {
            reads++
            return read()
        }

        override suspend fun countInStats(
            token: String,
            uuid: String,
            included: Boolean,
        ): Reply {
            edits += included
            return write(included)
        }
    }

    @Test
    fun `a calendar link to a server recording reads its track and totals together, and stores no totals in the cache`() =
        runTest {
            val api = Api { Reply(200, body()) }
            val model = TripsModel(FakeTripsDeps(api), backgroundScope, StandardTestDispatcher(testScheduler))
            model.openReview("walk", withStats = true)
            runCurrent()
            assertEquals(1, api.reads)
            assertEquals(
                5000L,
                model.state.value.review
                    ?.walkStats
                    ?.stats
                    ?.totals
                    ?.distance,
            )
            model.closeReview()
            model.openReview("walk")
            assertNull(
                model.state.value.review
                    ?.walkStats,
            )
        }

    @Test
    fun `a late calendar response cannot attach private totals to a reopened map review`() =
        runTest {
            val delayed = CompletableDeferred<Reply>()
            var first = true
            val api =
                Api {
                    if (first) {
                        first = false
                        delayed.await()
                    } else {
                        Reply(200, body())
                    }
                }
            val model = TripsModel(FakeTripsDeps(api), backgroundScope, StandardTestDispatcher(testScheduler))
            val calendar = launch { model.openReview("walk", withStats = true) }
            runCurrent()
            assertEquals(1, api.reads)
            model.closeReview()
            model.openReview("walk")
            // Deliver the older owner response only after the map has finished loading.
            delayed.complete(Reply(200, body()))
            calendar.join()
            val current = model.state.value.review
            assertEquals(ReviewStatus.READY, current?.status)
            assertNull(current?.walkStats)
            assertEquals(2, api.reads)
        }

    @Test
    fun `GET stats unfinished opens one fix or a growing line as a read-only snapshot, then reloads the finished walk`() =
        runTest {
            var points = 1
            var finished = false
            val api =
                Api {
                    val reply = tripBody("walk", points)
                    reply.getJSONObject("trip").apply {
                        put("in_stats", true)
                        if (!finished) remove("ended_at_ms")
                    }
                    Reply(200, reply)
                }
            val deps = FakeTripsDeps(api)
            val model = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))
            for (size in listOf(1, 4)) {
                points = size
                model.openReview("walk")
                val snapshot =
                    model.state.value.review!!
                        .trip!!
                assertTrue(snapshot.running)
                assertEquals(size, snapshot.samples.size)
                assertEquals(snapshot.samples.first().at, model.dot()?.at)
                assertNull(ReviewMenu.trim(snapshot, null, true))
                assertTrue(ReviewMenu.entries(snapshot, MenuEntry.TRIM).isEmpty())
                assertFalse(ReviewMenu.mayEdit(snapshot))
                model.walkStats()
                runCurrent()
                assertNull(
                    model.state.value.review!!
                        .walkStats,
                )
                assertFalse(model.startFollow("walk"))
                assertNull(deps.cache.route("a1", "walk"))
                model.closeReview()
            }
            finished = true
            model.openReview("walk")
            val review =
                model.state.value.review!!
                    .trip!!
            assertFalse(review.running)
            assertTrue(MenuEntry.STATS in ReviewMenu.entries(review, ReviewMenu.trim(review, null, true)))
        }

    @Test
    fun `R41 a device track gets server totals on demand and PATCH does not lose the numbers or double submit`() =
        runTest {
            val api = Api { Reply(200, body()) }
            val deps = FakeTripsDeps(api)
            deps.device = listOf(DeviceTrip("walk", null, 4000, 0, false, 8100.0, true))
            val model = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))

            fun panel() =
                model.state.value.review!!
                    .walkStats!!
            model.openReview("walk")
            assertEquals(0, api.reads)
            model.walkStats()
            runCurrent()
            assertEquals(5000L, panel().stats?.totals?.distance)
            assertEquals(1, api.reads)
            api.write = { Reply(200, body(included = it).apply { remove("walk") }) }
            model.walkStats(false)
            model.walkStats(false)
            runCurrent()
            assertFalse(panel().stats!!.included)
            assertEquals(196L, panel().stats?.totals?.calories)
            assertEquals(listOf(false), api.edits)
            assertEquals(listOf("a1"), deps.statisticsCleared)
            api.write = { Reply(401) }
            model.walkStats(true)
            runCurrent()
            assertTrue(panel().failed)
            assertFalse(panel().stats!!.included)
            assertEquals(listOf("tok-a1"), deps.refusedTokens)
            model.closeWalkStats()
            assertNull(
                model.state.value.review
                    ?.walkStats,
            )
        }

    @Test
    fun `an answer after closing a dialog cannot overwrite its replacement or a different owner's view`() =
        runTest {
            val api = Api { Reply(200, body()) }
            val deps = FakeTripsDeps(api)
            val model = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))
            val pending = CompletableDeferred<Reply>()
            api.write = { pending.await() }
            model.openReview("walk")
            model.walkStats()
            runCurrent()
            model.walkStats(false)
            runCurrent()
            model.closeWalkStats()
            model.walkStats()
            runCurrent()
            pending.complete(Reply(200, body(included = false)))
            runCurrent()
            assertTrue(
                model.state.value.review!!
                    .walkStats!!
                    .stats!!
                    .included,
            )
            api.write = {
                deps.login = Login("next", "a2")
                model.reset()
                Reply(200, body(included = it))
            }
            model.walkStats(false)
            runCurrent()
            assertNull(model.state.value.review)
        }

    @Test
    fun `a friend cannot open owner data even by invoking the action directly`() =
        runTest {
            val api = Api { Reply(200, body(access = "friend")) }
            val model = TripsModel(FakeTripsDeps(api), backgroundScope, StandardTestDispatcher(testScheduler))
            model.openReview("walk")
            model.walkStats()
            model.walkStats(false)
            runCurrent()
            assertEquals(1, api.reads)
            assertTrue(api.edits.isEmpty())
            assertNull(
                model.state.value.review
                    ?.walkStats,
            )
        }
}
