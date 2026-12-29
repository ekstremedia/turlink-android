package no.turlink.app.recording

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.sync.TripApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the device does with the walks it holds (the web's `library.test.ts`, `discards.test.ts`): the guest limit, adopting a guest's
 * trips, discards, the account's trip list, and a hidden zone added later (map-screen R10, R13, R21, R24).
 */
class LibraryTest {
    private class Rig {
        val stores = MemoryStores()
        val server = FakeServer()
        var login: Login? = Login("tok-a1", "a1")
        val library = Library(stores.walks, stores.queue, server, { login })
        private var tick = 0L

        /** A walk of [points] queued fixes, [at] seconds after the start. */
        suspend fun seed(
            uuid: String,
            owner: Owner = "a1",
            points: Int = 3,
            running: Boolean = false,
            at: Long = tick++,
            build: (Walk) -> Walk = { it },
        ): Walk {
            val walk =
                build(
                    Walk(
                        uuid = uuid,
                        owner = owner,
                        startedAtMs = TestClock.START + at * 100_000,
                        running = running,
                        endedAtMs = if (running) null else TestClock.START + at * 100_000 + 60_000,
                        nextN = points,
                    ),
                )
            stores.walks.putWalk(walk)
            (0 until points).forEach { stores.queue.append(uuid, QueueEntry(it, fixAt(at * 100 + it, metresNorth = it * 100.0 + 10_000))) }
            return walk
        }

        suspend fun uuids(owner: Owner) =
            stores.walks
                .walks(owner)
                .map { it.uuid }
                .toSet()
    }

    private fun rig(block: suspend Rig.() -> Unit) = runTest { Rig().block() }

    /** Cleans [zone] out of [owner]'s trips, the zone being one of the device's as it is when the button is there. */
    private suspend fun Rig.clean(
        zone: Zone,
        owner: Owner = "a1",
    ): Cleaned {
        stores.walks.putZone(zone)
        return library.cleanZone(owner, zone)
    }

    // The guest ----------------------------------------------------------------------------------------------------------

    @Test
    fun `a guest with three finished trips is at the limit, running or other owners' trips do not count`() =
        rig {
            seed("g1", Owners.GUEST)
            seed("g2", Owners.GUEST)
            seed("running", Owners.GUEST, running = true)
            seed("mine", "a1")
            assertFalse(library.guestLimitReached())
            seed("g3", Owners.GUEST)
            assertTrue(library.guestLimitReached())
        }

    @Test
    fun `making room deletes the oldest finished guest trips until two are left, with their queues`() =
        rig {
            seed("old", Owners.GUEST, at = 0)
            seed("mid", Owners.GUEST, at = 1)
            seed("new", Owners.GUEST, at = 2)
            seed("running", Owners.GUEST, running = true, at = 3)
            library.makeRoomForGuest()
            assertEquals(setOf("mid", "new", "running"), uuids(Owners.GUEST))
            assertEquals(0, stores.queue.length("old"))
            assertFalse(library.guestLimitReached())
        }

    @Test
    fun `making room with room to spare deletes nothing`() =
        rig {
            seed("g1", Owners.GUEST)
            library.makeRoomForGuest()
            assertEquals(setOf("g1"), uuids(Owners.GUEST))
        }

    // Adopting -----------------------------------------------------------------------------------------------------------

    @Test
    fun `the first sign-in asks about the guest's trips once for each account`() =
        rig {
            assertFalse(library.shouldAskAdopt("a1"))
            seed("g1", Owners.GUEST)
            assertTrue(library.shouldAskAdopt("a1"))
            assertTrue(library.shouldAskAdopt("a2"))
            library.declineAdopt("a1")
            assertFalse(library.shouldAskAdopt("a1"))
            // Another account is asked for itself.
            assertTrue(library.shouldAskAdopt("a2"))
            // The guest's trips stay the guest's.
            assertEquals(setOf("g1"), uuids(Owners.GUEST))
        }

    @Test
    fun `a guest's running walk is not asked about`() =
        rig {
            seed("g1", Owners.GUEST, running = true)
            assertFalse(library.shouldAskAdopt("a1"))
        }

    @Test
    fun `adopting moves the finished guest trips to the account and nothing else, and says how many`() =
        rig {
            seed("g1", Owners.GUEST)
            seed("g2", Owners.GUEST)
            seed("running", Owners.GUEST, running = true)
            seed("other", "a2")
            assertEquals(2, library.adopt("a1"))
            assertEquals(setOf("g1", "g2"), uuids("a1"))
            assertEquals(setOf("running"), uuids(Owners.GUEST))
            assertEquals(setOf("other"), uuids("a2"))
            assertFalse(library.shouldAskAdopt("a1"))
            // Their queues came along: the walk row is all that names an owner.
            assertEquals(3, stores.queue.length("g1"))
            assertEquals(3, stores.queue.waiting("a1") / 2)
        }

    @Test
    fun `an adopted trip is the account's to send, and no other account's`() =
        rig {
            seed("g1", Owners.GUEST)
            library.adopt("a1")
            assertEquals("a1", stores.walks.walk("g1")!!.owner)
            assertEquals(0, stores.queue.waiting(Owners.GUEST))
            assertEquals(0, stores.queue.waiting("a2"))
            assertEquals(3, stores.queue.waiting("a1"))
        }

    // Discards -----------------------------------------------------------------------------------------------------------

    @Test
    fun `discarding a saved trip takes it off the device and writes down a delete when the server may have it`() =
        rig {
            seed("sent", build = { it.copy(putSent = true) })
            seed("created", build = { it.copy(created = true) })
            seed("unsent")
            assertTrue(library.discard("sent", "a1"))
            assertTrue(library.discard("created", "a1"))
            assertTrue(library.discard("unsent", "a1"))
            assertEquals(emptySet<String>(), uuids("a1"))
            assertEquals(listOf("sent", "created"), stores.walks.pendingDiscards("a1"))
            assertEquals(0, stores.queue.length("sent"))
        }

    @Test
    fun `a guest's trip and a trip of an account that is not signed in leave no delete behind`() =
        rig {
            seed("guest", Owners.GUEST, build = { it.copy(putSent = true) })
            seed("theirs", "a2", build = { it.copy(putSent = true) })
            library.discard("guest", null)
            library.discard("theirs", "a1")
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards(Owners.GUEST))
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards("a2"))
            assertEquals(emptyList<String>(), stores.walks.pendingDiscards("a1"))
        }

    @Test
    fun `a running walk and an unknown one are not the library's to discard`() =
        rig {
            seed("running", running = true)
            assertFalse(library.discard("running", "a1"))
            assertFalse(library.discard("nope", "a1"))
            assertNotNull(stores.walks.walk("running"))
        }

    @Test
    fun `a discard holds the upload off while it runs`() =
        runTest {
            val stores = MemoryStores()
            val log = mutableListOf<String>()
            val library =
                Library(
                    stores.walks,
                    stores.queue,
                    FakeServer(),
                    { Login("t", "a1") },
                    exclusive = { work ->
                        log += "in"
                        work().also { log += "out" }
                    },
                )
            stores.walks.putWalk(Walk("w", "a1", TestClock.START, running = false, putSent = true))
            library.discard("w", "a1")
            assertEquals(listOf("in", "out"), log)
        }

    // The trip list ------------------------------------------------------------------------------------------------------

    @Test
    fun `the first read pages through everything and removes the synced trips the list lacks`() =
        rig {
            seed("kept", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            seed("lost", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            seed("never-sent")
            seed("running", running = true, build = { it.copy(created = true) })
            server.pages = listOf(listOf("kept"), listOf("elsewhere"))
            val result = library.refreshTrips("a1")
            assertEquals(Refreshed(200, listOf("lost")), result)
            assertEquals(setOf("kept", "never-sent", "running"), uuids("a1"))
            assertEquals(listOf<Pair<String?, String?>>(null to null, null to "1"), server.listQueries)
            // Everything held for it went: its queue too.
            assertEquals(0, stores.queue.length("lost"))
        }

    @Test
    fun `a trip only the full list left out is asked about before it goes`() =
        rig {
            listOf("moved", "gone", "unsure").forEach { uuid ->
                seed(uuid, build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            }
            server.pages = listOf(emptyList())
            server.missed += "moved"
            server.onCall = { if (it.op == "summary" && it.uuid == "unsure") server.fail("summary", Reply(0)) }
            assertEquals(Refreshed(200, listOf("gone")), library.refreshTrips("a1"))
            assertEquals(setOf("moved", "unsure"), uuids("a1"))
            // One that could not be asked about is named again: the next list starts where this one did.
            assertNull(stores.walks.meta("a1", Library.LAST_SYNC))
            server.onCall = {}
            assertEquals(listOf("unsure"), library.refreshTrips("a1").removed)
            assertNotNull(stores.walks.meta("a1", Library.LAST_SYNC))
        }

    @Test
    fun `each walk the list names is shown its summary, and one that cannot be judged does not stop the rest`() =
        rig {
            val seen = mutableListOf<String>()
            val library =
                Library(stores.walks, stores.queue, server, { login }, followCut = { walk, summary ->
                    seen += "${walk.uuid} ${summary?.optString("uuid")}"
                    if (walk.uuid == "a") error("the zones cannot be read")
                    true
                })
            listOf("a", "b").forEach { uuid -> seed(uuid, build = { it.copy(created = true, nextSeq = 3, endSent = true) }) }
            server.listed = listOf("a", "b")
            assertEquals(Refreshed(200, emptyList(), cut = listOf("b")), library.refreshTrips("a1"))
            assertEquals(setOf("a a", "b b"), seen.toSet())
            assertNull(stores.walks.meta("a1", Library.LAST_SYNC))
        }

    @Test
    fun `the next read asks from the server's time, and a tombstone removes a trip deleted elsewhere`() =
        rig {
            seed("a", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            seed("b", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            server.listed = listOf("a", "b")
            server.serverTime = "2026-12-18T10:00:00Z"
            library.refreshTrips("a1")
            assertEquals("2026-12-18T10:00:00Z", stores.walks.meta("a1", Library.LAST_SYNC))

            server.listed = emptyList()
            server.tombstones = listOf("b")
            server.serverTime = "2026-12-18T11:00:00Z"
            val result = library.refreshTrips("a1")
            assertEquals("2026-12-18T10:00:00Z", server.listQueries.last().first)
            // Only the tombstone, not a: the list was a difference, not everything.
            assertEquals(Refreshed(200, listOf("b")), result)
            assertEquals(setOf("a"), uuids("a1"))
        }

    @Test
    fun `a trip deleted elsewhere that still holds unsent fixes is kept and marked gone, never deleted`() =
        rig {
            seed("walked", points = 5, build = { it.copy(created = true, nextSeq = 2) })
            server.listed = emptyList()
            val result = library.refreshTrips("a1")
            assertEquals(Refreshed(200, emptyList()), result)
            assertEquals(UploadFailure.GONE, stores.walks.walk("walked")!!.failed)
            assertEquals(5, stores.queue.length("walked"))
        }

    @Test
    fun `a trip the upload found gone is removed once nothing of it is unsent, and not before`() =
        rig {
            seed("unsent", points = 4, build = { it.copy(created = true, nextSeq = 2, failed = UploadFailure.GONE) })
            seed("done", points = 4, build = { it.copy(created = true, nextSeq = 4, failed = UploadFailure.GONE) })
            // A difference since the last read (not a full list): neither is named, and the 404 said gone.
            server.listed = emptyList()
            stores.walks.putMeta("a1", Library.LAST_SYNC, "2026-12-17T00:00:00Z")
            val result = library.refreshTrips("a1")
            assertEquals(Refreshed(200, listOf("done")), result)
            assertNotNull(stores.walks.walk("unsent"))
        }

    @Test
    fun `a trip marked gone that the list names after all goes up again`() =
        rig {
            seed("back", points = 4, build = { it.copy(created = true, nextSeq = 2, failed = UploadFailure.GONE) })
            server.listed = listOf("back")
            stores.walks.putMeta("a1", Library.LAST_SYNC, "2026-12-17T00:00:00Z")
            library.refreshTrips("a1")
            assertNull(stores.walks.walk("back")!!.failed)
        }

    @Test
    fun `the trip list is read as one account and is not believed for another`() =
        rig {
            seed("lost", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            server.listed = emptyList()
            // The person signs in as someone else while the answer is on its way.
            server.onCall = { login = Login("tok-a2", "a2") }
            assertEquals(Refreshed(0, emptyList()), library.refreshTrips("a1"))
            assertNotNull(stores.walks.walk("lost"))
            assertNull(stores.walks.meta("a1", Library.LAST_SYNC))
        }

    @Test
    fun `no login and a failed read change nothing`() =
        rig {
            seed("lost", build = { it.copy(created = true, nextSeq = 3, endSent = true) })
            login = null
            assertEquals(Refreshed(0, emptyList()), library.refreshTrips("a1"))
            login = Login("tok-a1", "a1")
            server.fail("list", Reply(503))
            assertEquals(Refreshed(503, emptyList()), library.refreshTrips("a1"))
            server.fail("list", Reply(0))
            assertEquals(Refreshed(0, emptyList()), library.refreshTrips("a1"))
            assertNotNull(stores.walks.walk("lost"))
        }

    // A zone made later --------------------------------------------------------------------------------------------------

    private suspend fun Rig.queueNorth(
        uuid: String,
        metres: List<Double>,
        build: (Walk) -> Walk = { it },
    ) {
        stores.walks.putWalk(
            build(Walk(uuid, "a1", TestClock.START, running = false, endedAtMs = TestClock.START + 1, nextN = metres.size)),
        )
        metres.forEachIndexed { i, m -> stores.queue.append(uuid, QueueEntry(i, fixAt(i.toLong(), metresNorth = m))) }
    }

    @Test
    fun `a new zone takes what is queued and unsent out of the queue and leaves a break after the cut`() =
        rig {
            // The zone is 5,000 m north, radius 200 (cut circle 260 m round 5,060 m).
            queueNorth("w1", listOf(0.0, 5_000.0, 5_050.0, 9_000.0, 10_000.0))
            val zone = library.saveZone(zoneAt(5_000.0).copy(id = 0))
            assertTrue(zone.id > 0)
            val left = stores.queue.range("w1", 0, 100)
            assertEquals(listOf(0, 3, 4), left.map { it.n })
            assertEquals(listOf(false, true, false), left.map { it.newSegment })
            assertEquals(listOf(zone), stores.walks.zones())
        }

    @Test
    fun `what was sent already is not touched, the zone cuts from the walk's next seq`() =
        rig {
            queueNorth("w1", listOf(5_000.0, 5_020.0, 5_040.0, 5_060.0), build = { it.copy(created = true, nextSeq = 2) })
            library.saveZone(zoneAt(5_000.0).copy(id = 0))
            // 0 and 1 were sent (the server has them: cleanZone's), 2 and 3 are inside.
            assertEquals(listOf(0, 1), stores.queue.range("w1", 0, 100).map { it.n })
        }

    @Test
    fun `a walk whose end was sent is left alone`() =
        rig {
            queueNorth("done", listOf(5_000.0, 5_020.0), build = { it.copy(endSent = true) })
            assertEquals(0, library.cutUnsent(zoneAt(5_000.0)))
            assertEquals(2, stores.queue.length("done"))
        }

    @Test
    fun `where a lost reply may have been applied the cut starts after what the server may hold`() =
        rig {
            queueNorth("w1", listOf(5_000.0, 5_020.0, 5_040.0), build = { it.copy(created = true, nextSeq = 0, maybeSentTo = 2) })
            library.cutUnsent(zoneAt(5_000.0))
            assertEquals(listOf(0, 1), stores.queue.range("w1", 0, 100).map { it.n })
        }

    @Test
    fun `every owner's queue on the device is cut, and the zone cut waits for the fix being written`() =
        runTest {
            val rig = Rig()
            val log = mutableListOf<String>()
            val library = Library(rig.stores.walks, rig.stores.queue, rig.server, { rig.login }, settle = { log += "settled" })
            rig.queueNorth("mine", listOf(5_000.0))
            rig.stores.walks.putWalk(Walk("theirs", "a2", TestClock.START, running = false, nextN = 1))
            rig.stores.queue.append("theirs", QueueEntry(0, fixAt(0, metresNorth = 5_000.0)))
            library.saveZone(zoneAt(5_000.0).copy(id = 0))
            assertEquals(0, rig.stores.queue.length("mine"))
            assertEquals(0, rig.stores.queue.length("theirs"))
            assertEquals(listOf("settled"), log)
        }

    @Test
    fun `deleting a zone does not put cut points back`() =
        rig {
            queueNorth("w1", listOf(0.0, 5_000.0))
            val zone = library.saveZone(zoneAt(5_000.0).copy(id = 0))
            library.deleteZone(zone.id)
            assertEquals(emptyList<Zone>(), stores.walks.zones())
            assertEquals(1, stores.queue.length("w1"))
        }

    @Test
    fun `cleaning a zone from uploaded trips deletes the stretches inside it by seq and sends numbers only`() =
        rig {
            server.listed = listOf("t1", "t2", "t3")

            // t1: seq 2 and 3 are inside; t2 is far; t3 has two stretches.
            fun track(vararg metres: Double) =
                Triple(metres.indices.toList(), metres.map { 60.0 + it / Geodesy.METRES_PER_DEGREE }, metres.map { 10.0 })
            server.tracks["t1"] = track(0.0, 1_000.0, 5_000.0, 5_030.0, 9_000.0)
            server.tracks["t2"] = track(0.0, 1_000.0)
            server.tracks["t3"] = track(5_000.0, 9_000.0, 5_010.0)
            server.trips["t1"] = FakeServer.Trip("t1", 0)
            server.trips["t3"] = FakeServer.Trip("t3", 0)
            val result = clean(zoneAt(5_000.0))
            assertEquals(Cleaned(trips = 3, cleaned = 2), result)
            assertEquals(listOf("2-3"), server.callsOf("deletePoints").filter { it.uuid == "t1" }.map { it.detail })
            assertEquals(listOf("0-0,2-2"), server.callsOf("deletePoints").filter { it.uuid == "t3" }.map { it.detail })
            assertTrue(server.callsOf("deletePoints").none { it.uuid == "t2" })
            // The zone is not in anything that was sent: the requests hold uuids and numbers.
            assertTrue(server.calls.all { it.detail.all { c -> c.isDigit() || c == '-' || c == ',' } })
        }

    @Test
    fun `a damaged zone cannot delete points from uploaded walks or clear the queue`() =
        rig {
            seed("w1")
            val broken = zoneAt(0.0, radius = 99.0)
            assertEquals(Cleaned(0, 0, Cleaned.Stopped.FAILED), library.cleanZone("a1", broken))
            assertTrue(server.calls.isEmpty())
            assertEquals(0, library.cutUnsent(broken))
            assertEquals(3, stores.queue.length("w1"))
        }

    /** A track that goes north, one place for each of [metres]. */
    private fun north(vararg metres: Double) =
        Triple(metres.indices.toList(), metres.map { 60.0 + it / Geodesy.METRES_PER_DEGREE }, metres.map { 10.0 })

    @Test
    fun `cleaning stops at a 401 and at an error, and says how far it got`() =
        rig {
            server.listed = listOf("t1", "t2")
            server.tracks["t1"] = north(9_000.0)
            server.tracks["t2"] = north(0.0)
            server.fail("list", Reply(500))
            assertEquals(Cleaned(0, 0, Cleaned.Stopped.FAILED), clean(zoneAt(0.0)))
            server.fail("seqTrack", Reply(401))
            assertEquals(Cleaned(0, 0, Cleaned.Stopped.SIGN_IN, total = 2), clean(zoneAt(0.0)))
            // The trip whose delete was refused is not one that is done.
            server.fail("deletePoints", Reply(500))
            assertEquals(Cleaned(1, 0, Cleaned.Stopped.FAILED, total = 2), clean(zoneAt(0.0)))
        }

    @Test
    fun `a corrected trip is cleaned of what was taken out of it and of the old places of moved points`() =
        rig {
            server.listed = listOf("edited", "plain")
            server.summaries["edited"] = org.json.JSONObject("""{"uuid":"edited","edit_version":2}""")
            // As the trip is shown it never comes near the zone: its start was taken out, and point 3 was moved away.
            server.tracks["edited"] = Triple(listOf(2, 3), north(9_000.0, 9_100.0).second, listOf(10.0, 10.0))
            server.storedTracks["edited"] =
                Triple(listOf(0, 1, 2, 3, 3), north(0.0, 20.0, 9_000.0, 9_100.0, 10.0).second, listOf(10.0, 10.0, 10.0, 10.0, 10.0))
            server.tracks["plain"] = north(9_000.0)
            server.trips["edited"] = FakeServer.Trip("edited", 0)

            assertEquals(Cleaned(2, 1), clean(zoneAt(0.0)))

            assertEquals(listOf("0-1,3-3"), server.callsOf("deletePoints").map { it.detail })
            assertEquals("a plain trip costs no read of its history", listOf("edited"), server.callsOf("storedTrack").map { it.uuid })
            assertEquals(listOf("plain"), server.callsOf("seqTrack").map { it.uuid })
        }

    @Test
    fun `a trip corrected after the list was read is read again with what was taken out`() =
        rig {
            server.listed = listOf("t1")
            server.tracks["t1"] = north(9_000.0)
            server.editedSince["t1"] = org.json.JSONObject("""{"uuid":"t1","edit_version":1}""")
            server.storedTracks["t1"] = north(0.0, 9_000.0)
            server.trips["t1"] = FakeServer.Trip("t1", 0)

            assertEquals(Cleaned(1, 1), clean(zoneAt(0.0)))

            assertEquals(listOf("0-0"), server.callsOf("deletePoints").map { it.detail })
        }

    /** The account's limit as the server keeps it: [each] ms gives one request back, up to [size], and a refusal says one second. */
    private class Bucket(
        private val size: Int,
        private val each: Long,
        private val now: () -> Long,
    ) {
        private var left = size.toDouble()
        private var at = now()
        var refused = 0

        fun take(): Boolean {
            left = minOf(size.toDouble(), left + (now() - at) / each.toDouble())
            at = now()
            if (left < 1) return false.also { refused++ }
            left--
            return true
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an account with more trips than the server's limit is cleaned to the oldest, with the upload free all the while`() =
        runTest {
            val rig = Rig()
            val reads = Bucket(120, 500) { currentTime }
            val deletes = Bucket(30, 2_000) { currentTime }
            val limited =
                object : TripApi by rig.server {
                    override suspend fun seqTrack(
                        token: String,
                        uuid: String,
                    ): Reply {
                        delay(50)
                        return if (reads.take()) rig.server.seqTrack(token, uuid) else Reply(429, retryAfterS = 1)
                    }

                    override suspend fun deletePoints(
                        token: String,
                        uuid: String,
                        ranges: String,
                    ): Reply {
                        delay(50)
                        val may = reads.take() && deletes.take()
                        return if (may) rig.server.deletePoints(token, uuid, ranges) else Reply(429, retryAfterS = 2)
                    }
                }
            val library =
                Library(rig.stores.walks, rig.stores.queue, limited, { rig.login }, exclusive = { error("the upload was held off") })
            val all = (1..300).map { "t$it" }
            rig.server.listed = all
            all.forEach {
                rig.server.tracks[it] = north(0.0, 9_000.0)
                rig.server.trips[it] = FakeServer.Trip(it, 0)
            }
            val zone = zoneAt(0.0)
            rig.stores.walks.putZone(zone)
            val told = mutableListOf<Pair<Int, Int>>()

            val result = library.cleanZone("a1", zone) { looked, total -> told += looked to total }

            assertEquals(Cleaned(300, 300), result)
            assertEquals(all, rig.server.callsOf("deletePoints").map { it.uuid })
            assertTrue("the test met no limit", deletes.refused > 0)
            assertTrue("the walk being uploaded has no room left: ${reads.refused}", reads.refused == 0)
            assertEquals((0..300).map { it to 300 }, told)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a refusal is waited out as long as the server says and the same request made again, five times in a row at most`() =
        runTest {
            val rig = Rig()
            rig.server.listed = listOf("t1", "t2", "t3")
            listOf("t1", "t2", "t3").forEach { rig.server.tracks[it] = north(9_000.0) }
            rig.server.fail("list", Reply(429, retryAfterS = 7))
            rig.server.fail("seqTrack", Reply(429, retryAfterS = 7), times = 5)
            assertEquals(Cleaned(3, 0), rig.clean(zoneAt(0.0)))
            assertEquals(listOf("t1", "t1", "t1", "t1", "t1", "t1", "t2", "t3"), rig.server.callsOf("seqTrack").map { it.uuid })
            // Six waits, and from the first of them on a second before each of the three reads.
            assertEquals(6 * 7_000L + 3 * 1_000L, currentTime)

            // An answer begins the count anew; six refusals in a row end it, and the wait without a Retry-After is a minute.
            rig.server.calls.clear()
            val before = currentTime
            rig.server.fail("seqTrack", Reply(200, org.json.JSONObject("""{"track":{"seq":[],"lat":[],"lon":[]}}""")))
            rig.server.fail("seqTrack", Reply(429), times = 6)
            assertEquals(Cleaned(1, 0, Cleaned.Stopped.RATE_LIMITED, total = 3), rig.clean(zoneAt(0.0)))
            assertEquals(7, rig.server.callsOf("seqTrack").size)
            assertEquals(5 * 60_000L, currentTime - before)
        }

    @Test
    fun `a zone that is removed or resized while it is cleaned out deletes nothing more`() =
        rig {
            val zone = zoneAt(0.0)
            for (change in listOf<suspend () -> Unit>(
                { stores.walks.deleteZone(zone.id) },
                { stores.walks.putZone(zone.copy(radius = 500.0)) },
            )) {
                server.calls.clear()
                server.listed = listOf("t1", "t2")
                listOf("t1", "t2").forEach {
                    server.tracks[it] = north(0.0)
                    server.trips[it] = FakeServer.Trip(it, 0)
                }
                server.onCall = { if (it.op == "seqTrack" && it.uuid == "t2") runBlocking { change() } }

                assertEquals(Cleaned(1, 1, Cleaned.Stopped.CHANGED, total = 2), clean(zone))

                assertEquals(listOf("t1"), server.callsOf("deletePoints").map { it.uuid })
            }
        }

    @Test
    fun `a zone that is given a name meanwhile is still the same zone, and a trip that goes meanwhile is no failure`() =
        rig {
            val zone = zoneAt(0.0)
            server.listed = listOf("gone", "going", "t1")
            listOf("going", "t1").forEach {
                server.tracks[it] = north(0.0)
                server.trips[it] = FakeServer.Trip(it, 0)
            }
            server.fail("deletePoints", Reply(404))
            server.onCall = { if (it.uuid == "going") runBlocking { stores.walks.putZone(zone.copy(name = "Hytta")) } }

            assertEquals(Cleaned(3, 1), clean(zone))
        }

    @Test
    fun `the account that leaves during the waiting has nothing more deleted`() =
        rig {
            server.listed = listOf("t1")
            server.tracks["t1"] = north(0.0)
            server.trips["t1"] = FakeServer.Trip("t1", 0)
            server.fail("deletePoints", Reply(429, retryAfterS = 1))
            server.onCall = { if (it.op == "deletePoints") login = Login("tok-a2", "a2") }

            assertEquals(Cleaned(0, 0, Cleaned.Stopped.SIGN_IN, total = 1), clean(zoneAt(0.0)))

            assertEquals(1, server.callsOf("deletePoints").size)
        }

    @Test
    fun `a track with a JSON null, a text or a fraction in it stops the clean as failed and throws nothing`() =
        rig {
            server.listed = listOf("t1")
            val bad =
                listOf(
                    """{"seq":[0,null,2],"lat":[60.0,60.0,60.0],"lon":[10.0,10.0,10.0]}""",
                    """{"seq":[0,1,2],"lat":[60.0,"60",60.0],"lon":[10.0,10.0,10.0]}""",
                    """{"seq":[0,1.5,2],"lat":[60.0,60.0,60.0],"lon":[10.0,10.0,10.0]}""",
                    """{"seq":[0,1],"lat":[60.0,60.0],"lon":[10.0,null]}""",
                    """{"seq":[0,1],"lat":[90.1,60.0],"lon":[10.0,10.0]}""",
                    """{"seq":[0,1],"lat":[60.0,60.0],"lon":[10.0,-180.1]}""",
                    """{"seq":[0,-1],"lat":[60.0,60.0],"lon":[10.0,10.0]}""",
                )
            for (json in bad) {
                server.rawTracks["t1"] = org.json.JSONObject(json)
                assertEquals(json, Cleaned(0, 0, Cleaned.Stopped.FAILED, total = 1), clean(zoneAt(0.0)))
            }
            // A whole number may be a Long as well as an Int, and a coordinate an Int as well as a Double.
            server.trips["t1"] = FakeServer.Trip("t1", 0)
            server.rawTracks["t1"] = org.json.JSONObject("""{"seq":[0,1],"lat":[60,60.0],"lon":[10,10.0]}""")
            assertEquals(Cleaned(1, 1), clean(zoneAt(0.0)))
        }

    @Test
    fun `cleaning for an account that is not signed in sends nothing`() =
        rig {
            server.listed = listOf("t1")
            assertEquals(Cleaned(0, 0, Cleaned.Stopped.SIGN_IN), clean(zoneAt(0.0), "a2"))
            assertEquals(0, server.calls.size)
        }

    @Test
    fun `how far a guest's favourites have been asked about is kept for each account, and only goes forward`() =
        runBlocking {
            val stores = MemoryStores()
            val library = Library(stores.walks, stores.queue, FakeServer(), { null })
            assertNull(library.favouritesAskedUntil("account:1"))
            library.markFavouritesAsked("account:1", 2_000)
            library.markFavouritesAsked("account:1", 1_000)
            assertEquals(2_000L, library.favouritesAskedUntil("account:1"))
            assertNull(library.favouritesAskedUntil("account:2"))
        }
}
