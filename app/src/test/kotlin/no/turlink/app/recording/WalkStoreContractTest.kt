package no.turlink.app.recording

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomOriginals
import no.turlink.app.data.db.roomUploadQueue
import no.turlink.app.data.db.roomWalkStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The three stores a test works on. */
class Stores(
    val walks: WalkStore,
    val queue: UploadQueue,
    val originals: OriginalsStore,
)

/**
 * What every [WalkStore], [UploadQueue] and [OriginalsStore] does, run against the memory stores and against SQLite (Room, in
 * memory, under Robolectric) so that the recorder, the upload and the library are tested on stores that behave as the device's do.
 */
abstract class WalkStoreContractTest {
    abstract fun stores(): Stores

    protected val stores: Stores by lazy { stores() }
    private val walks get() = stores.walks
    private val queue get() = stores.queue
    private val originals get() = stores.originals

    private fun walk(
        uuid: String,
        owner: Owner = "a1",
        startedAtMs: Long = 1_000,
    ) = Walk(uuid = uuid, owner = owner, startedAtMs = startedAtMs)

    private fun entry(
        n: Int,
        newSegment: Boolean = false,
    ) = QueueEntry(n, Fix(t = 1_000L + n, lat = 60.0 + n / 1000.0, lon = 10.0), newSegment)

    private fun run(block: suspend () -> Unit) = runBlocking { block() }

    @Test
    fun `an owner reads its own walks, the newest first, and no other owner's`() =
        run {
            walks.putWalk(walk("old", startedAtMs = 1_000))
            walks.putWalk(walk("new", startedAtMs = 3_000))
            walks.putWalk(walk("other", owner = "a2", startedAtMs = 2_000))
            walks.putWalk(walk("guest", owner = Owners.GUEST))
            assertEquals(listOf("new", "old"), walks.walks("a1").map { it.uuid })
            assertEquals(listOf("other"), walks.walks("a2").map { it.uuid })
            assertEquals(listOf("guest"), walks.walks(Owners.GUEST).map { it.uuid })
            assertEquals(4, walks.allWalks().size)
        }

    @Test
    fun `a walk round-trips with every field`() =
        run {
            val full =
                Walk(
                    uuid = "full",
                    owner = "a7",
                    startedAtMs = 5,
                    endedAtMs = 9,
                    running = false,
                    utcOffsetS = 3_600,
                    lang = "nn",
                    name = "Tur",
                    nextN = 12,
                    lastFixMs = 8,
                    distanceM = 1_234.5,
                    runMs = 77,
                    clockFromMs = 6,
                    pausedAtMs = 7,
                    pauseReminded = true,
                    typedName = "Mi tur",
                    lastStepCounter = 5_000,
                    stepsTotal = 40,
                    stepsOutside = 30,
                    putSent = true,
                    created = true,
                    nextSeq = 4,
                    maybeSentTo = 9,
                    endSent = true,
                    pendingDeletes = listOf(SeqRange(1, 2), SeqRange(5, 5)),
                    failed = UploadFailure.GONE,
                )
            walks.putWalk(full)
            assertEquals(full, walks.walk("full"))
            walks.putWalk(full.copy(failed = null, maybeSentTo = null, pendingDeletes = emptyList(), pausedAtMs = null))
            assertEquals(full.copy(failed = null, maybeSentTo = null, pendingDeletes = emptyList(), pausedAtMs = null), walks.walk("full"))
        }

    @Test
    fun `a fence settles only against the zone snapshot it checked`() =
        run {
            walks.putWalk(walk("w").copy(maybeSentTo = 4))
            val before = walks.zones()
            walks.putZone(zoneAt(0.0))
            assertNull(walks.updateAfterZoneCheck("w", { walks.zones() == before }) { it.copy(nextSeq = 4) })
            assertEquals(0, walks.walk("w")?.nextSeq)
            val after = walks.zones()
            val settled =
                walks.updateAfterZoneCheck("w", { walks.zones() == after }) {
                    it.copy(nextSeq = 4, maybeSentTo = null, uploadEpoch = 2, hiddenRanges = listOf(SeqRange(1, 2), SeqRange(3, 3)))
                }
            assertEquals(3, settled?.deletedTail)
            assertEquals(settled, walks.walk("w"))
            assertEquals(1, walks.updateWalk("w") { it.copy(nextSeq = 2) }?.deletedTail)
        }

    @Test
    fun `updating a walk changes it in one step and keeps its uuid and owner`() =
        run {
            walks.putWalk(walk("w"))
            val changed = walks.updateWalk("w") { it.copy(nextSeq = 5, uuid = "elsewhere", owner = "a9") }
            assertEquals(5, changed?.nextSeq)
            assertEquals("w", changed?.uuid)
            assertEquals("a1", changed?.owner)
            assertEquals(5, walks.walk("w")?.nextSeq)
            assertNull(walks.walk("elsewhere"))
        }

    @Test
    fun `updating a walk that is gone writes nothing and says null`() =
        run {
            assertNull(walks.updateWalk("missing") { it.copy(nextSeq = 1) })
            assertNull(walks.walk("missing"))
        }

    @Test
    fun `writing a walk again does not take its originals or its queue with it`() =
        run {
            walks.putWalk(walk("w"))
            queue.append("w", entry(0))
            originals.append("w", Original(0, entry(0).fix, hidden = false))
            walks.putWalk(walk("w").copy(nextN = 1))
            walks.updateWalk("w") { it.copy(nextN = 2) }
            assertEquals(1, queue.length("w"))
            assertEquals(1, originals.originals("a1", "w").size)
        }

    @Test
    fun `deleting a walk takes its queue and originals with it`() =
        run {
            walks.putWalk(walk("w"))
            walks.putWalk(walk("keep"))
            queue.append("w", entry(0))
            queue.append("keep", entry(0))
            originals.append("w", Original(0, entry(0).fix, hidden = false))
            walks.deleteWalk("w")
            assertNull(walks.walk("w"))
            assertEquals(0, queue.length("w"))
            assertEquals(1, queue.length("keep"))
        }

    @Test
    fun `a walk moved to another uuid takes its queue and originals along`() =
        run {
            walks.putWalk(walk("from"))
            queue.append("from", entry(0))
            queue.append("from", entry(1))
            originals.append("from", Original(0, entry(0).fix, hidden = false))
            walks.rekey("from", "to")
            assertNull(walks.walk("from"))
            assertEquals("to", walks.walk("to")?.uuid)
            assertEquals(2, queue.length("to"))
            assertEquals(0, queue.length("from"))
            assertEquals(1, originals.originals("a1", "to").size)
        }

    @Test
    fun `adopting gives the listed walks to the account and nothing else changes`() =
        run {
            walks.putWalk(walk("g1", Owners.GUEST).copy(nextN = 3))
            walks.putWalk(walk("g2", Owners.GUEST))
            queue.append("g1", entry(0))
            originals.append("g1", Original(0, entry(0).fix, hidden = false))
            walks.reassign(listOf("g1"), "a5")
            assertEquals("a5", walks.walk("g1")?.owner)
            assertEquals(3, walks.walk("g1")?.nextN)
            assertEquals(Owners.GUEST, walks.walk("g2")?.owner)
            assertEquals(1, queue.length("g1"))
            assertEquals(1, originals.originals("a5", "g1").size)
            assertEquals(0, originals.originals(Owners.GUEST, "g1").size)
            walks.reassign(emptyList(), "a5")
        }

    @Test
    fun `the queue is read by position, from a place and a limit`() =
        run {
            walks.putWalk(walk("w"))
            (0 until 5).forEach { queue.append("w", entry(it)) }
            assertEquals(5, queue.length("w"))
            assertEquals(listOf(1, 2), queue.range("w", 1, 2).map { it.n })
            assertEquals(listOf(3, 4), queue.range("w", 3, 500).map { it.n })
            assertEquals(emptyList<Int>(), queue.range("w", 5, 500).map { it.n })
            assertEquals(4, queue.last("w")?.n)
            assertNull(queue.last("none"))
        }

    @Test
    fun `an entry keeps every key of its fix`() =
        run {
            walks.putWalk(walk("w"))
            val fix =
                Fix(
                    t = 9,
                    lat = 60.5,
                    lon = 10.5,
                    ele = 12.5,
                    hAcc = 3.0,
                    vAcc = 4.0,
                    speed = 1.5,
                    bearing = 90.0,
                    compass = 80.0,
                    pressure = 1_000.5,
                    steps = 77,
                    battery = 60,
                    charging = true,
                    batteryTemp = 25.5,
                    netTransport = "wifi",
                    netMetered = false,
                    netRoaming = false,
                    netValidated = true,
                    netType = "wifi",
                    netSignalDbm = -60,
                    detectedActivity = "walking",
                    satellites = 11,
                )
            queue.append("w", QueueEntry(0, fix, newSegment = true))
            assertEquals(QueueEntry(0, fix, true), queue.range("w", 0, 1).single())
            originals.append("w", Original(0, fix, hidden = true, gap = true))
            assertEquals(Original(0, fix, hidden = true, gap = true), originals.originals("a1", "w").single())
        }

    @Test
    fun `an entry written again by its number replaces the one that was there`() =
        run {
            walks.putWalk(walk("w"))
            queue.append("w", entry(0))
            queue.append("w", entry(0, newSegment = true))
            assertEquals(1, queue.length("w"))
            assertTrue(queue.last("w")!!.newSegment)
        }

    @Test
    fun `removing entries closes the numbering up`() =
        run {
            walks.putWalk(walk("w"))
            (0 until 6).forEach { queue.append("w", entry(it)) }
            queue.remove("w", listOf(1, 4, 99))
            assertEquals(listOf(0, 2, 3, 5), queue.range("w", 0, 500).map { it.n })
        }

    @Test
    fun `a cut takes the doomed entries from a place on and starts a segment after each removed run`() =
        run {
            walks.putWalk(walk("w"))
            (0 until 8).forEach { queue.append("w", entry(it)) }
            // From position 2: entries 3, 4 and 6 are doomed; 0 and 1 are before the place and stay though they are doomed too.
            val doomed = setOf(1, 3, 4, 6)
            val removed = queue.cut("w", 2) { it.n in doomed }
            assertEquals(3, removed)
            val left = queue.range("w", 0, 500)
            assertEquals(listOf(0, 1, 2, 5, 7), left.map { it.n })
            assertEquals(listOf(false, false, false, true, true), left.map { it.newSegment })
        }

    @Test
    fun `a cut that takes the start of the queue starts no segment at what is left first`() =
        run {
            walks.putWalk(walk("w"))
            (0 until 4).forEach { queue.append("w", entry(it)) }
            assertEquals(2, queue.cut("w", 0) { it.n < 2 })
            assertEquals(listOf(false, false), queue.range("w", 0, 500).map { it.newSegment })
        }

    @Test
    fun `an entry that already starts a segment stays one`() =
        run {
            walks.putWalk(walk("w"))
            queue.append("w", entry(0))
            queue.append("w", entry(1))
            queue.append("w", entry(2, newSegment = true))
            queue.cut("w", 0) { it.n == 1 }
            assertEquals(listOf(false, true), queue.range("w", 0, 500).map { it.newSegment })
        }

    @Test
    fun `entries after an original are dropped, and it says where they stood`() =
        run {
            walks.putWalk(walk("w"))
            // Original 3 was never queued (a hidden fix): the queue has 0, 1, 2, 4, 5.
            listOf(0, 1, 2, 4, 5).forEach { queue.append("w", entry(it)) }
            assertEquals(UploadQueue.Dropped(first = 3, removed = 2), queue.dropAfter("w", 3))
            assertEquals(listOf(0, 1, 2), queue.range("w", 0, 500).map { it.n })
            assertEquals(UploadQueue.Dropped(first = 3, removed = 0), queue.dropAfter("w", 9))
        }

    @Test
    fun `a purged queue is empty and the walk stays`() =
        run {
            walks.putWalk(walk("w"))
            queue.append("w", entry(0))
            queue.purge("w")
            assertEquals(0, queue.length("w"))
            assertEquals("w", walks.walk("w")?.uuid)
        }

    @Test
    fun `what is waiting is the queued points the server has not got, of walks still being sent`() =
        run {
            walks.putWalk(walk("sending").copy(nextSeq = 1))
            walks.putWalk(walk("ended").copy(endSent = true))
            walks.putWalk(walk("rejected").copy(failed = UploadFailure.REJECTED))
            walks.putWalk(walk("other", owner = "a2"))
            walks.putWalk(walk("ahead").copy(nextSeq = 9))
            (0 until 3).forEach { queue.append("sending", entry(it)) }
            (0 until 3).forEach { queue.append("ended", entry(it)) }
            (0 until 3).forEach { queue.append("rejected", entry(it)) }
            (0 until 3).forEach { queue.append("other", entry(it)) }
            queue.append("ahead", entry(0))
            assertEquals(2, queue.waiting("a1"))
            assertEquals(3, queue.waiting("a2"))
            assertEquals(0, queue.waiting(Owners.GUEST))
        }

    @Test
    fun `originals are read only by the owner of the walk`() =
        run {
            walks.putWalk(walk("w", owner = "a1"))
            originals.append("w", Original(0, entry(0).fix, hidden = true))
            originals.append("w", Original(1, entry(1).fix, hidden = false))
            assertEquals(listOf(0, 1), originals.originals("a1", "w").map { it.n })
            assertEquals(emptyList<Original>(), originals.originals("a2", "w"))
            assertEquals(emptyList<Original>(), originals.originals(Owners.GUEST, "w"))
            assertEquals(emptyList<Original>(), originals.originals("a1", "none"))
        }

    @Test
    fun `originals after a number are dropped`() =
        run {
            walks.putWalk(walk("w"))
            (0 until 4).forEach { originals.append("w", Original(it, entry(it).fix, hidden = false)) }
            originals.dropAfter("w", 1)
            assertEquals(listOf(0, 1), originals.originals("a1", "w").map { it.n })
        }

    @Test
    fun `zones are made with an id, changed in place and deleted`() =
        run {
            val first = walks.putZone(Zone(0, 60.0, 10.0, 200.0, "Home", 90.0, 0.5))
            val second = walks.putZone(Zone(0, 61.0, 11.0, 100.0, null, 0.0, 0.3))
            assertTrue(first.id > 0 && second.id > first.id)
            assertEquals(listOf(first, second), walks.zones())
            val resized = walks.putZone(first.copy(radius = 500.0))
            assertEquals(first.id, resized.id)
            assertEquals(listOf(500.0, 100.0), walks.zones().map { it.radius })
            walks.deleteZone(first.id)
            assertEquals(listOf(second), walks.zones())
        }

    @Test
    fun `a zone made, moved, resized or removed marks every walk not yet ended on the server, and a new name does not`() =
        run {
            suspend fun marked() =
                walks
                    .allWalks()
                    .filter { it.zonesChanged }
                    .map { it.uuid }
                    .sorted()

            suspend fun fresh() {
                walks.putWalk(walk("running-$counter").copy(running = true))
                walks.putWalk(walk("waiting-$counter", owner = Owners.GUEST))
                walks.putWalk(walk("sent-$counter").copy(endSent = true))
            }

            fun expected() = listOf("running-$counter", "waiting-$counter")
            fresh()
            val zone = walks.putZone(Zone(0, 60.0, 10.0, 200.0, "Home", 90.0, 0.5))
            assertEquals(expected(), marked())

            val changes =
                listOf<Pair<String, suspend () -> Unit>>(
                    "moved" to { walks.putZone(zone.copy(lat = 60.5, name = "Home")) },
                    "resized" to { walks.putZone(zone.copy(lat = 60.5, radius = 500.0)) },
                    "removed" to { walks.deleteZone(zone.id) },
                )
            changes.forEach { (what, change) ->
                walks.removeAll()
                walks.putZone(zone)
                counter++
                fresh()
                change()
                assertEquals(what, expected(), marked())
            }

            walks.removeAll()
            walks.putZone(zone)
            counter++
            fresh()
            walks.putZone(zone.copy(name = "Cabin"))
            walks.deleteZone(zone.id + 100)
            assertEquals(emptyList<String>(), marked())
        }

    private var counter = 0

    @Test
    fun `the zone mark stays through later writes of the walk`() =
        run {
            walks.putWalk(walk("w").copy(running = true))
            val before = walks.walk("w")!!
            walks.putZone(Zone(0, 60.0, 10.0, 200.0, null, 90.0, 0.5))
            walks.updateWalk("w") { it.copy(zonesChanged = false, nextSeq = 1) }
            assertTrue(walks.walk("w")!!.zonesChanged)
            walks.putWalk(before)
            assertTrue(walks.walk("w")!!.zonesChanged)
        }

    @Test
    fun `the live state of a walk round-trips, and none stays none`() =
        run {
            val live =
                LiveState(
                    secret = "secret",
                    generation = "g",
                    revision = "r",
                    share = LiveShare(3, listOf(7, 9), 99, pending = true),
                    stop = true,
                    ended = LiveEnd.LAPSED,
                    renameUnsure = true,
                )
            walks.putWalk(walk("w").copy(live = live))
            assertEquals(live, walks.walk("w")!!.live)
            for (access in LiveLinkAccess.entries) {
                val link = LiveState(share = LiveShare(4, emptyList(), 123, link = access))
                walks.updateWalk("w") { it.copy(live = link) }
                assertEquals(link, walks.walk("w")!!.live)
            }
            val shown = LiveShare(4, emptyList(), 123, link = LiveLinkAccess.ANYONE, mask = 21, route = true, waits = true)
            val changing = LiveState(share = shown.copy(epoch = 5, mask = 1, pending = true, replaces = shown))
            walks.updateWalk("w") { it.copy(live = changing) }
            assertEquals(changing, walks.walk("w")!!.live)
            walks.updateWalk("w") { it.copy(live = LiveState(secret = "other")) }
            assertEquals(LiveState(secret = "other"), walks.walk("w")!!.live)
            walks.updateWalk("w") { it.copy(live = null) }
            assertNull(walks.walk("w")!!.live)
        }

    @Test
    fun `a discard is one entry for each owner and trip until the server answers`() =
        run {
            walks.queueDiscard("a1", "x")
            walks.queueDiscard("a1", "x")
            walks.queueDiscard("a1", "y")
            walks.queueDiscard("a2", "x")
            assertEquals(listOf("x", "y"), walks.pendingDiscards("a1"))
            assertEquals(listOf("x"), walks.pendingDiscards("a2"))
            walks.settleDiscard("a1", "x")
            assertEquals(listOf("y"), walks.pendingDiscards("a1"))
            assertEquals(listOf("x"), walks.pendingDiscards("a2"))
        }

    private suspend fun seedWalk(
        uuid: String,
        owner: Owner,
        created: Boolean = false,
        putSent: Boolean = false,
    ) {
        walks.putWalk(walk(uuid, owner = owner).copy(created = created, putSent = putSent))
        queue.append(uuid, entry(0))
        originals.append(uuid, Original(0, entry(0).fix, hidden = false))
    }

    @Test
    fun `discarding a walk the server may hold writes the delete down and removes the walk in one step`() =
        run {
            seedWalk("sent", "a1", putSent = true)
            seedWalk("made", "a1", created = true)

            assertTrue(walks.discardWalk("sent", "a1"))
            assertTrue(walks.discardWalk("made", "a1"))

            for (uuid in listOf("sent", "made")) {
                assertNull(walks.walk(uuid))
                assertEquals(0, queue.length(uuid))
                assertEquals(emptyList<Original>(), originals.originals("a1", uuid))
            }
            assertEquals(listOf("made", "sent"), walks.pendingDiscards("a1").sorted())
        }

    @Test
    fun `discarding a walk the server never heard of, a guest's or another account's leaves no delete`() =
        run {
            seedWalk("unsent", "a1")
            seedWalk("guest", Owners.GUEST, putSent = true)
            seedWalk("theirs", "a2", putSent = true)
            seedWalk("anonymous-session", "a1", putSent = true)

            assertFalse(walks.discardWalk("unsent", "a1"))
            assertFalse(walks.discardWalk("guest", "a1"))
            // Signed in as someone else, or as no one: the walk's owner cannot be spoken for.
            assertFalse(walks.discardWalk("theirs", "a1"))
            assertFalse(walks.discardWalk("anonymous-session", null))

            for (uuid in listOf("unsent", "guest", "theirs", "anonymous-session")) assertNull(uuid, walks.walk(uuid))
            for (owner in listOf("a1", "a2", Owners.GUEST)) assertEquals(owner, emptyList<String>(), walks.pendingDiscards(owner))
        }

    @Test
    fun `discarding a walk that is gone says no and writes nothing`() =
        run {
            assertFalse(walks.discardWalk("nothing", "a1"))
            assertEquals(emptyList<String>(), walks.pendingDiscards("a1"))
        }

    @Test
    fun `small answers are kept for each owner and name`() =
        run {
            assertNull(walks.meta("a1", "adopt-asked"))
            walks.putMeta("a1", "adopt-asked", "1")
            walks.putMeta("a1", "adopt-asked", "2")
            assertEquals("2", walks.meta("a1", "adopt-asked"))
            assertNull(walks.meta("a2", "adopt-asked"))
        }

    @Test
    fun `removing an owner removes everything of its own and nothing of the others`() =
        run {
            walks.putWalk(walk("mine", owner = "a1"))
            walks.putWalk(walk("theirs", owner = "a2"))
            walks.putWalk(walk("guest", owner = Owners.GUEST))
            queue.append("mine", entry(0))
            queue.append("theirs", entry(0))
            originals.append("mine", Original(0, entry(0).fix, hidden = true))
            walks.queueDiscard("a1", "d")
            walks.queueDiscard("a2", "d")
            walks.putMeta("a1", "lastSync", "t")
            walks.putMeta("a2", "lastSync", "t")
            walks.putZone(Zone(0, 60.0, 10.0, 200.0, null, 0.0, 0.3))

            walks.removeOwner("a1")

            assertNull(walks.walk("mine"))
            assertEquals(0, queue.length("mine"))
            assertEquals(emptyList<Original>(), originals.originals("a1", "mine"))
            assertEquals(emptyList<String>(), walks.pendingDiscards("a1"))
            assertNull(walks.meta("a1", "lastSync"))
            assertEquals("theirs", walks.walk("theirs")?.uuid)
            assertEquals(1, queue.length("theirs"))
            assertEquals(listOf("d"), walks.pendingDiscards("a2"))
            assertEquals("t", walks.meta("a2", "lastSync"))
            assertEquals("guest", walks.walk("guest")?.uuid)
            assertEquals(1, walks.zones().size)
        }

    @Test
    fun `removing everything keeps the discards and nothing else`() =
        run {
            walks.putWalk(walk("w", owner = "a1"))
            walks.putWalk(walk("g", owner = Owners.GUEST))
            queue.append("w", entry(0))
            originals.append("w", Original(0, entry(0).fix, hidden = true))
            walks.putZone(Zone(0, 60.0, 10.0, 200.0, null, 0.0, 0.3))
            walks.putMeta("a1", "adopt-asked", "1")
            walks.queueDiscard("a1", "d1")
            walks.queueDiscard("a2", "d2")

            walks.removeAll()

            assertEquals(emptyList<Walk>(), walks.allWalks())
            assertEquals(0, queue.length("w"))
            assertEquals(emptyList<Original>(), originals.originals("a1", "w"))
            assertEquals(emptyList<Zone>(), walks.zones())
            assertNull(walks.meta("a1", "adopt-asked"))
            assertEquals(listOf("d1"), walks.pendingDiscards("a1"))
            assertEquals(listOf("d2"), walks.pendingDiscards("a2"))
        }
}

class MemoryWalkStoreContractTest : WalkStoreContractTest() {
    override fun stores(): Stores = MemoryStores().let { Stores(it.walks, it.queue, it.originals) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomWalkStoreContractTest : WalkStoreContractTest() {
    private var db: TurLinkDatabase? = null

    override fun stores(): Stores {
        val database =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TurLinkDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        db = database
        return Stores(roomWalkStore(database), roomUploadQueue(database), roomOriginals(database))
    }

    @After
    fun close() {
        db?.close()
    }
}
