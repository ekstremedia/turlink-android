package no.turlink.app.trips

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.MemoryOwed
import no.turlink.app.recording.Owner
import no.turlink.app.sync.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Other trips on a phone whose storage is full: a route that cannot be kept is not followed, and what is deleted leaves the screen
 * at once, and the device as soon as it takes writes again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripsModelStorageTest {
    /** The cache's writes that are told of when they fail ([no.turlink.app.data.db.RoomTripsCache]). */
    private class FullCache(
        private val kept: TripsCache = MemoryTripsCache(),
    ) : TripsCache by kept {
        var full = false

        /** The database cannot even be read. */
        var closed = false

        private fun mayWrite() {
            if (full || closed) error("disk full")
        }

        override suspend fun followed(owner: Owner): CachedRoute? = if (closed) error("cannot be opened") else kept.followed(owner)

        override suspend fun follow(
            owner: Owner,
            route: CachedRoute,
        ) {
            mayWrite()
            kept.follow(owner, route)
        }

        override suspend fun stopFollowing(owner: Owner) {
            mayWrite()
            kept.stopFollowing(owner)
        }

        override suspend fun forgetTrip(
            owner: Owner,
            uuid: String,
            keptUntilMs: Long,
        ) {
            mayWrite()
            kept.forgetTrip(owner, uuid, keptUntilMs)
        }

        override suspend fun forgetFriends(
            owner: Owner,
            keptUntilMs: Long,
        ) {
            mayWrite()
            kept.forgetFriends(owner, keptUntilMs)
        }
    }

    private var now = 1_000_000L
    private val api = FakeBrowseApi()
    private val cache = FullCache(MemoryTripsCache { now })
    private val owed = MemoryOwed()
    private var deps = FakeTripsDeps(api, cache, owed)

    private fun TestScope.model() = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun later() {
        now += 60_000
        deps.clock = now
    }

    /** The map settles on another view, which is when the server is asked again. */
    private fun TestScope.settle(model: TripsModel) {
        model.viewSettled(view())
        advanceTimeBy(TripsModel.SETTLE_MS + 1)
        advanceUntilIdle()
    }

    @Test
    fun `a route that cannot be kept is not followed, whichever way it was asked, and the one followed goes on`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            api.sharedReply = { Reply(200, sharedTripBody("theirs", access = "link")) }
            val model = model()
            assertTrue(model.startFollow("t1"))
            val marked = cache.followed("a1")!!.copy(uuid = "marked")
            cache.full = true

            assertFalse(model.startFollow("t2"))
            assertFalse(model.startFollowShared("abcdefghijklmnopqrstuv"))
            assertFalse(model.startFollowRoute(marked))

            assertEquals("the service was not asked", 1, deps.followStarted)
            assertEquals(0, deps.followStopped)
            assertEquals("t1", cache.followed("a1")?.uuid)
        }

    @Test
    fun `a service that is refused on a full storage answers no`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            deps.followStarts = false
            deps.beforeStart = { cache.full = true }

            assertFalse(model.startFollow("t1"))
        }

    @Test
    fun `a deleted trip leaves the screen at once, and its copy goes when there is room`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.openReview("t1")
            advanceUntilIdle()
            assertNotNull(cache.route("a1", "t1"))
            cache.full = true

            model.remove("t1")

            assertNull(model.state.value.review)
            assertNotNull("it could not be deleted yet", cache.route("a1", "t1"))
            settle(model)
            assertNotNull(cache.route("a1", "t1"))
            cache.full = false
            settle(model)
            assertNull(cache.route("a1", "t1"))
        }

    @Test
    fun `a trip that is gone from the server leaves the screen though its copy cannot be deleted yet`() =
        runTest {
            api.linesReply = { Reply(200, linesBody(ghostJson("g1", 5))) }
            val model = model()
            settle(model)
            assertEquals(
                listOf("g1"),
                model.state.value.ghosts
                    .map { it.uuid },
            )
            cache.full = true

            model.openReview("g1")
            advanceUntilIdle()

            assertEquals(emptyList<Ghost>(), model.state.value.ghosts)
        }

    @Test
    fun `an ended friendship empties the screen at once, and the device when there is room`() =
        runTest {
            api.tripReply = { Reply(200, sharedTripBody(it, access = "friend")) }
            val model = model()
            model.openReview("s1")
            advanceUntilIdle()
            cache.full = true

            model.forgetFriends()

            assertNull(model.state.value.review)
            cache.full = false
            settle(model)
            assertNull(cache.route("a1", "s1"))
        }

    @Test
    fun `an ended friendship ends the following of the friend's route though the device cannot say whose it is`() =
        runTest {
            api.tripReply = { Reply(200, sharedTripBody(it, access = "friend")) }
            val model = model()
            assertTrue(model.startFollow("s1"))
            cache.closed = true

            model.forgetFriends()

            assertEquals(1, deps.followStopped)
            cache.closed = false
            settle(model)
            assertNull(cache.route("a1", "s1"))
        }

    @Test
    fun `a copy that was to go when the app ended goes at the next start`() =
        runTest {
            api.tripReply = { Reply(200, if (it == "s1") sharedTripBody(it, access = "friend") else tripBody(it)) }
            val before = model()
            before.openReview("s1")
            before.openReview("t1")
            advanceUntilIdle()
            cache.full = true
            before.forgetFriends()
            before.remove("t1")

            // The process is another one: only what was written down is left of the two deletes.
            deps = FakeTripsDeps(api, cache, owed)
            later()
            cache.full = false
            settle(model())

            assertNull("a former friend's trip", cache.route("a1", "s1"))
            assertNull("a deleted trip", cache.route("a1", "t1"))
        }

    @Test
    fun `an ended friendship that is dealt with later leaves the friend's route that is followed since`() =
        runTest {
            api.tripReply = { Reply(200, sharedTripBody(it, access = "friend")) }
            val model = model()
            model.openReview("ann")
            advanceUntilIdle()
            cache.full = true
            model.forgetFriends()
            cache.full = false
            later()
            assertTrue(model.startFollow("bo"))

            settle(model)

            assertNull(cache.route("a1", "ann"))
            assertEquals("bo", cache.followed("a1")?.uuid)
        }
}
