package no.turlink.app.trips

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Owner
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verify attribution and read receipts for shared trips. Reviews use the clipped track and never request a friend's
 * private line. A guest with a valid link can follow the route.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripsModelSharedTest {
    private val api = FakeBrowseApi()
    private val deps = FakeTripsDeps(api)
    private val code = "ExampleCode0000000000x"

    private fun TestScope.model() = TripsModel(deps, backgroundScope, StandardTestDispatcher(testScheduler))

    /** The trip the review shows now. */
    private fun reviewed(model: TripsModel): ReviewTrip? {
        val review = model.state.value.review
        return review?.trip
    }

    /** A cut trip that has no place left in it: the answer for a share whose ends hide everything. */
    private fun emptyTrack(): JSONObject {
        val body = sharedTripBody("their-uuid", access = "link", points = 2, empty = true)
        val track = JSONObject()
        listOf("lon", "lat", "ele", "starts").forEach { track.put(it, JSONArray()) }
        body.put("track", track)
        return body
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The finder's group

    @Test
    fun `the finder reads what friends shared and the group has the sharer's name where the place goes`() =
        runTest {
            val first = sharedItem("s1", "Ola Nordmann")
            val second = sharedItem("s2", "Kari Hansen", name = null)
            api.sharedTripsReply = { Reply(200, sharedBody(first, second)) }
            val model = model()
            model.loadFinder()
            val rows = model.finderRows().shared
            assertEquals(listOf("s1", "s2"), rows.map { it.uuid })
            assertEquals(listOf("Ola Nordmann", "Kari Hansen"), rows.map { it.owner })
            assertEquals("Delt tur", rows[0].name)
            assertNull("an unnamed trip is named by its day, by the screen", rows[1].name)
            assertEquals(3600, rows[0].utcOffsetS)
            assertEquals(8123.4, rows[0].distanceM ?: 0.0, 1e-6)
            assertTrue(rows.all { it.openable && !it.recording && it.lines == null && it.awayM == null })
            val groups = model.finderRows()
            assertTrue("a friend's trip is never in Nearby or My tracks", groups.nearby.isEmpty() && groups.own.isEmpty())
        }

    @Test
    fun `a guest asks nothing about shared trips`() =
        runTest {
            deps.login = null
            val model = model()
            model.loadFinder()
            assertEquals(emptyList<String>(), api.sharedOrder)
            assertEquals(emptyList<FinderRow>(), model.finderRows().shared)
        }

    @Test
    fun `a list with something new is marked as seen after it was read, and only a 204 clears the count`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = true), sharedItem("s2", isNew = false))) }
            val model = model()
            model.loadFinder()
            assertEquals(listOf("list", "seen"), api.sharedOrder)
            assertEquals(1, deps.sharedSeenCount)
        }

    @Test
    fun `a new trip that is too short to show is a row that cannot be opened, and is marked as seen`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(emptySharedItem("e1"), sharedItem("s1", isNew = false))) }
            val model = model()
            model.loadFinder()
            assertEquals(listOf("e1" to false, "s1" to true), model.finderRows().shared.map { it.uuid to it.openable })
            assertEquals(listOf("list", "seen"), api.sharedOrder)
            assertEquals("the count goes, and does not come back at the next look", 1, deps.sharedSeenCount)
        }

    @Test
    fun `a new trip that no row can be made of is marked as seen too`() =
        runTest {
            val unreadable = sharedItem("s2").apply { remove("owner") }
            api.sharedTripsReply = { Reply(200, sharedBody(unreadable)) }
            val model = model()
            model.loadFinder()
            assertEquals(emptyList<FinderRow>(), model.finderRows().shared)
            assertEquals(1, deps.sharedSeenCount)
        }

    @Test
    fun `a seen call that failed leaves the count, since the trips are still new, and the next opening asks again`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = true))) }
            api.seenReply = { Reply(500) }
            val model = model()
            model.loadFinder()
            assertEquals(0, deps.sharedSeenCount)
            api.seenReply = { Reply(204) }
            model.loadFinder()
            assertEquals(1, deps.sharedSeenCount)
            assertEquals(listOf("list", "seen", "list", "seen"), api.sharedOrder)
        }

    @Test
    fun `nothing new, a list that could not be read, and a list that is empty mark nothing as seen`() =
        runTest {
            val model = model()
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = false))) }
            model.loadFinder()
            api.sharedTripsReply = { Reply(500) }
            model.loadFinder()
            api.sharedTripsReply = { Reply(0) }
            model.loadFinder()
            api.sharedTripsReply = { Reply(200, sharedBody()) }
            model.loadFinder()
            assertEquals(List(4) { "list" }, api.sharedOrder)
            assertEquals(0, deps.sharedSeenCount)
        }

    @Test
    fun `a list that cannot be read leaves the group as it was`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = false))) }
            val model = model()
            model.loadFinder()
            api.sharedTripsReply = { Reply(0) }
            model.loadFinder()
            assertEquals(listOf("s1"), model.finderRows().shared.map { it.uuid })
        }

    @Test
    fun `an answer that arrives after the account changed is dropped and marks nothing as seen`() =
        runTest {
            val hold = CompletableDeferred<Unit>()
            api.holdShared = hold
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = true))) }
            val model = model()
            val asked = launch { model.loadFinder() }
            advanceUntilIdle()
            model.reset()
            hold.complete(Unit)
            advanceUntilIdle()
            asked.join()
            assertEquals(emptyList<SharedListed>(), model.state.value.shared)
            assertEquals(listOf("list"), api.sharedOrder)
            assertEquals(0, deps.sharedSeenCount)
        }

    @Test
    fun `a trip the server says is not readable any more leaves the group and the device`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = false))) }
            api.tripReply = { Reply(404) }
            val model = model()
            model.loadFinder()
            model.openReview("s1")
            assertEquals(emptyList<FinderRow>(), model.finderRows().shared)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // A friend's trip, through the cut read

    @Test
    fun `a friend's trip opens through the one read of a trip and says whose it is and whether the file is allowed`() =
        runTest {
            api.tripReply = { Reply(200, sharedTripBody("s1", access = "friend", owner = "Ola Nordmann", gpx = true)) }
            val model = model()
            model.openReview("s1")
            val trip = reviewed(model)
            assertNotNull(trip)
            assertEquals("friend", trip?.access)
            assertEquals("Ola Nordmann", trip?.owner)
            assertEquals(true, trip?.gpx)
            assertFalse("a friend's trip is never the owner's", trip?.onServer == true)
            assertFalse(trip?.onDevice == true)
            assertEquals(listOf("s1"), api.tripsAsked)
        }

    @Test
    fun `an offline review of a friend's trip keeps access, names no sharer and offers no file`() =
        runTest {
            api.tripReply = { Reply(200, sharedTripBody("s1", access = "friend", owner = "Ola Nordmann", gpx = true)) }
            val model = model()
            model.openReview("s1")
            model.closeReview()
            model.reset()
            // The kept copy is read again with no network.
            api.tripReply = { Reply(0) }
            val again = model()
            again.openReview("s1")
            val trip = reviewed(again)
            assertNotNull(trip)
            assertEquals("friend", trip?.access)
            assertFalse(trip?.onServer == true)
            assertNull(trip?.owner)
            assertFalse(trip?.gpx == true)
            assertEquals(emptyList<MenuEntry>(), ReviewMenu.entries(trip!!))
        }

    @Test
    fun `forgetting the friends empties their trips from the screen, the memory and the device, and stops following one of them`() =
        runTest {
            api.sharedTripsReply = { Reply(200, sharedBody(sharedItem("s1", isNew = false))) }
            api.tripReply = { id ->
                if (id == "own") {
                    Reply(200, tripBody("own"))
                } else {
                    Reply(200, sharedTripBody(id, access = "friend", owner = "Ola Nordmann", gpx = true))
                }
            }
            val model = model()
            model.loadFinder()
            model.openReview("own")
            model.closeReview()
            model.openReview("s1")
            assertTrue("a friend's trip is followed from the review", model.startFollow("s1"))
            model.openReview("s1")
            assertNotNull(reviewed(model))

            model.forgetFriends()

            assertEquals("the group of shared trips is empty", emptyList<FinderRow>(), model.finderRows().shared)
            assertNull("a review of a friend's trip is closed", model.state.value.review)
            assertEquals("the route followed was a friend's: the service stops", 1, deps.followStopped)
            assertNull(deps.cache.route("a1", "s1"))
            assertNull(deps.cache.followed("a1"))
            assertNotNull("the account's own trip stays", deps.cache.route("a1", "own"))
            // Not in the memory of what was read, either: with the network gone it cannot be opened again.
            api.tripReply = { Reply(0) }
            model.openReview("s1")
            assertNull(reviewed(model))
        }

    @Test
    fun `forgetting the friends leaves an own trip's review and an own route followed alone`() =
        runTest {
            api.tripReply = { Reply(200, tripBody(it)) }
            val model = model()
            model.openReview("own")
            assertTrue(model.startFollow("own"))
            model.openReview("own")

            model.forgetFriends()

            assertNotNull(reviewed(model))
            assertEquals(0, deps.followStopped)
            assertEquals("own", deps.cache.followed("a1")?.uuid)
        }

    @Test
    fun `no ghost line is ever asked for with the friends flag, whatever the heat's switch says`() =
        runTest {
            deps.heat = true
            deps.heatFriends = true
            val model = model()
            model.viewSettled(view())
            advanceTimeBy(TripsModel.SETTLE_MS + 1)
            advanceUntilIdle()
            model.loadFinder()
            assertTrue(api.linesFriends.isNotEmpty())
            assertTrue("a friend's line reaches the screen only in a review, cut", api.linesFriends.none { it })
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Walk the same trip

    @Test
    fun `a code that is not a code asks nothing and follows nothing`() =
        runTest {
            val model = model()
            assertFalse(model.startFollowShared("nope"))
            assertFalse(model.startFollowShared(code + "x"))
            assertEquals(emptyList<String>(), api.sharedCodesAsked)
            assertEquals(0, deps.followStarted)
        }

    @Test
    fun `an account taken while the caller is asked keeps a code's follow from being written`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()

            val followed =
                model.startFollowShared(code) {
                    model.reset()
                    true
                }

            assertFalse(followed)
            assertNull(deps.cache.followed("a1"))
            assertEquals(0, deps.followStarted)
        }

    @Test
    fun `a code no longer wanted once its trip is read writes nothing and keeps the route followed before`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            assertTrue(model.startFollowShared(code))
            val earlier = deps.cache.followed("a1")?.uuid

            assertFalse(model.startFollowShared("ExampleCode0000000000y") { false })

            assertEquals(earlier, deps.cache.followed("a1")?.uuid)
            assertEquals(1, deps.followStarted)
            assertEquals(0, deps.followStopped)
        }

    @Test
    fun `a follow cancelled just before the write writes nothing, and one cancelled during it is finished`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            var before: Job? = null
            before =
                launch {
                    model.startFollowShared(code) {
                        before?.cancel()
                        true
                    }
                }
            advanceUntilIdle()
            assertNull(deps.cache.followed("a1"))
            assertEquals(0, deps.followStarted)

            val writing = CompletableDeferred<Unit>()
            val kept = MemoryTripsCache()
            val slow =
                FakeTripsDeps(
                    api,
                    object : TripsCache by kept {
                        override suspend fun follow(
                            owner: Owner,
                            route: CachedRoute,
                        ) {
                            writing.await()
                            kept.follow(owner, route)
                        }
                    },
                )
            val second = TripsModel(slow, backgroundScope, StandardTestDispatcher(testScheduler))
            val during = launch { second.startFollowShared(code) }
            advanceUntilIdle()
            during.cancel()
            writing.complete(Unit)
            advanceUntilIdle()

            assertNotNull(kept.followed("a1"))
            assertEquals("the service follows what was flagged", 1, slow.followStarted)
        }

    @Test
    fun `walking a link reads the cut trip with no account, keeps it on the device and only then starts the service`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link", owner = "Mari Berg", gpx = false)) }
            val model = model()
            assertTrue(model.startFollowShared(code))
            assertEquals(listOf(code), api.sharedCodesAsked)
            assertTrue("no token went with it", api.tokens.isEmpty())
            assertEquals(listOf("stored-then-service"), deps.order)
            val kept = deps.cache.followed("a1")
            assertNotNull(kept)
            assertEquals("link", kept?.access)
            assertEquals(5, kept?.track?.lon?.size)
        }

    @Test
    fun `the code is never kept and the followed route is named by something that is not the code`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            model.startFollowShared(code)
            val kept = deps.cache.followed("a1")
            assertNotNull(kept)
            assertNotEquals(code, kept?.uuid)
            assertFalse(kept?.uuid.orEmpty().contains(code))
            assertFalse("the owner's own trip uuid is not it either", kept?.uuid == "their-uuid")
            // The same code is the same route, so a second walk of it replaces the first and is not a second route.
            val id = kept?.uuid
            model.startFollowShared(code)
            assertEquals(id, deps.cache.followed("a1")?.uuid)
        }

    @Test
    fun `a guest can walk a link too, and a dead code or a trip with no length follows nothing and leaves the followed route alone`() =
        runTest {
            deps.login = null
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            assertTrue(model.startFollowShared(code))
            assertEquals(1, deps.followStarted)
            val kept = deps.cache.followed(deps.owner)?.uuid

            api.sharedReply = { Reply(404) }
            assertFalse(model.startFollowShared(code))
            assertEquals("a route that cannot be had does not end the one being followed", 0, deps.followStopped)
            assertEquals(kept, deps.cache.followed(deps.owner)?.uuid)

            api.sharedReply = { Reply(200, emptyTrack()) }
            assertFalse(model.startFollowShared(code))
            assertEquals(0, deps.followStopped)
            assertEquals(kept, deps.cache.followed(deps.owner)?.uuid)
            assertEquals(1, deps.followStarted)
        }

    @Test
    fun `a service the system refused leaves nothing followed`() =
        runTest {
            deps.followStarts = false
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            assertFalse(model.startFollowShared(code))
            assertNull(deps.cache.followed("a1"))
        }

    @Test
    fun `an account that went while the code was read follows nothing and keeps nothing`() =
        runTest {
            val hold = CompletableDeferred<Unit>()
            api.holdSharedRead = hold
            api.sharedReply = { Reply(200, sharedTripBody("their-uuid", access = "link")) }
            val model = model()
            var followed: Boolean? = null
            val started = launch { followed = model.startFollowShared(code) }
            advanceUntilIdle()
            // The person signs out and another signs in while the answer is on its way.
            model.reset()
            deps.login = Login("tok-b2", "b2")
            hold.complete(Unit)
            advanceUntilIdle()
            started.join()
            assertEquals(false, followed)
            assertEquals(0, deps.followStarted)
            assertNull(deps.cache.followed("a1"))
            assertNull(deps.cache.followed("b2"))
        }
}
