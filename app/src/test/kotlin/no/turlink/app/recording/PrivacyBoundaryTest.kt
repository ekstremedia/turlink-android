package no.turlink.app.recording

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.RoomUploadQueue
import no.turlink.app.data.db.RoomWalkStore
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomOriginals
import no.turlink.app.data.db.roomUploadQueue
import no.turlink.app.data.db.roomWalkStore
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.Uploader
import no.turlink.app.sync.UploaderDeps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Modifier

/**
 * Map-screen R19, proven four ways, because a leak here is a person's home address on a server:
 *
 *  1. **by types**: the upload and the library are constructed from stores that cannot read an original, and hold no reference to the
 *     database that can;
 *  2. **by source**: the DAO and the Room stores the upload is given never name the table of originals;
 *  3. **by schema**: the queue has no foreign key to the originals, so no join can reach them;
 *  4. **by behaviour**: a walk recorded through a hidden zone is recorded, stored and uploaded on the real database, and no
 *     coordinate inside the zone reaches the server, not even after the zone is deleted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacyBoundaryTest {
    private var db: TurLinkDatabase? = null
    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun open() {
        db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TurLinkDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun close() {
        scopes.forEach { it.cancel() }
        db?.close()
    }

    // 1. Types ------------------------------------------------------------------------------------------------------------

    private val forbiddenTypeNames = listOf("OriginalsStore", "OriginalsDao", "RoomOriginals", "TurLinkDatabase", "FixEntity")

    private fun typesHeldBy(type: Class<*>): List<String> =
        (
            type.declaredFields.map { it.type } + type.declaredConstructors.flatMap { it.parameterTypes.toList() } +
                type.declaredMethods.flatMap { it.parameterTypes.toList() + it.returnType }
        ).map { it.name }

    @Test
    fun `the upload, its dependencies and the library hold nothing that can read an original`() {
        for (type in listOf(Uploader::class.java, UploaderDeps::class.java, Library::class.java)) {
            val names = typesHeldBy(type)
            for (forbidden in forbiddenTypeNames) {
                assertFalse("${type.simpleName} must not hold $forbidden", names.any { it.endsWith(forbidden) })
            }
        }
    }

    @Test
    fun `the interfaces the upload is given have no way to an original`() {
        for (type in listOf(WalkStore::class.java, UploadQueue::class.java)) {
            val names = typesHeldBy(type)
            assertFalse("${type.simpleName} reads originals", names.any { it.endsWith("Original") || it.endsWith("OriginalsStore") })
        }
        // And the originals' interface is held by the recorder's dependencies: the one thing built with it.
        assertTrue(typesHeldBy(RecorderDeps::class.java).any { it.endsWith("OriginalsStore") })
    }

    @Test
    fun `the Room stores the upload is given do not reach the originals' DAO`() {
        for (type in listOf(RoomWalkStore::class.java, RoomUploadQueue::class.java)) {
            val names = typesHeldBy(type)
            assertFalse(type.simpleName, names.any { it.endsWith("OriginalsDao") || it.endsWith("FixEntity") })
            // Their fields are the one DAO they use and a transaction runner, never the originals' DAO and never the database,
            // which has a way to every DAO (`originalsDao()`): they are given the DAOs they need and nothing wider.
            assertTrue(type.declaredFields.none { !Modifier.isStatic(it.modifiers) && it.type.name.endsWith("OriginalsDao") })
            assertFalse("${type.simpleName} is given the whole database", names.any { it.endsWith("TurLinkDatabase") })
        }
        assertTrue(typesHeldBy(RoomWalkStore::class.java).any { it.endsWith("WalkDao") })
        assertTrue(typesHeldBy(RoomUploadQueue::class.java).any { it.endsWith("UploadQueueDao") })
    }

    // 2. Source -----------------------------------------------------------------------------------------------------------

    private fun source(path: String): String {
        val text = File("src/main/kotlin/no/turlink/app/$path").readText()
        // Comments may say what the code must not do; only the code is read.
        return text.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").lines().joinToString("\n") { it.substringBefore("//") }
    }

    @Test
    fun `the DAOs and the Room stores of the upload never name the originals`() {
        for (path in listOf("data/db/UploadQueueDao.kt", "data/db/WalkDao.kt", "data/db/RoomStores.kt")) {
            val code = source(path)
            assertFalse("$path names FixEntity", code.contains("FixEntity"))
            assertFalse("$path names OriginalsDao", code.contains("OriginalsDao"))
            assertFalse("$path names OriginalsStore", code.contains("OriginalsStore"))
            assertFalse("$path names the fixes table", Regex("""\bfixes\b""").containsMatchIn(code))
        }
        // The queue's DAO has queries, and each reads its own table or the walks'.
        val queries =
            Regex("""@Query\(\s*(?:\"\"\"([\s\S]*?)\"\"\"|\"([^\"]*)\")""")
                .findAll(source("data/db/UploadQueueDao.kt"))
                .map {
                    it.value
                }.toList()
        assertTrue(queries.size >= 8)
        queries.forEach { assertTrue(it, Regex("""upload_queue|trips""").containsMatchIn(it)) }
        // The walks' DAO is the other one the upload reads through: none of its queries names the table of originals either.
        val walkQueries =
            Regex("""@Query\(\s*(?:\"\"\"([\s\S]*?)\"\"\"|\"([^\"]*)\")""")
                .findAll(source("data/db/WalkDao.kt"))
                .map { it.value }
                .toList()
        assertTrue(walkQueries.size >= 8)
        walkQueries.forEach { assertFalse(it, Regex("""\bfixes\b""").containsMatchIn(it)) }
    }

    @Test
    fun `the sources of the upload, the library and the worker never import the originals`() {
        for (path in listOf("sync/Uploader.kt", "sync/UploadWorker.kt", "sync/HttpTripApi.kt", "sync/TripApi.kt", "recording/Library.kt")) {
            val code = source(path)
            assertFalse("$path imports the originals' store", code.contains("OriginalsStore"))
            assertFalse("$path imports the originals' Room store", code.contains("RoomOriginals"))
            assertFalse("$path imports the database", code.contains("TurLinkDatabase"))
        }
    }

    // 3. Schema -----------------------------------------------------------------------------------------------------------

    @Test
    fun `the queue's only key is to its walk`() {
        val sql = db!!.openHelper.writableDatabase
        val keys =
            sql.query("PRAGMA foreign_key_list(upload_queue)").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("table"))) }
            }
        assertEquals(listOf("trips"), keys)
    }

    // 4. Behaviour --------------------------------------------------------------------------------------------------------

    /** The real database, the real recorder and the real upload, and a server that remembers every point it is sent. */
    private class Rig(
        val db: TurLinkDatabase,
    ) {
        val clock = TestClock()
        val feed = FakeFeed()
        val server = FakeServer()
        val walks = roomWalkStore(db)
        val queue = roomUploadQueue(db)
        val originals = roomOriginals(db)
        var zones: List<Zone> = emptyList()
        var uuids = 0

        fun recorder(scope: CoroutineScope) =
            Recorder(
                RecorderDeps(
                    walks,
                    originals,
                    queue,
                    feed,
                    clock,
                    { "walk-${++uuids}" },
                    settings = { DeviceSettings() },
                    zones = { zones },
                    owner = { "a1" },
                    utcOffsetS = { 0 },
                    lang = { "nb" },
                ),
                scope,
            )

        fun uploader(login: () -> Login? = { Login("tok", "a1") }) =
            Uploader(
                UploaderDeps(
                    walks = walks,
                    queue = queue,
                    api = server,
                    login = { login() },
                    clock = clock,
                    uuid = { "new" },
                    settings = { DeviceSettings() },
                    zones = { walks.zones() },
                    io = Dispatchers.Unconfined,
                    lock = kotlinx.coroutines.sync.Mutex(),
                ),
            )

        suspend fun Recorder.take(vararg fixes: Fix) {
            for (fix in fixes) {
                clock.ms = fix.t
                feed.deliver(fix)
                idle()
            }
        }
    }

    private fun scope() = CoroutineScope(Dispatchers.Default + Job()).also { scopes += it }

    /** Home at 60 N, 10 E; the walk leaves it, goes a long way, and comes back. */
    private val home = zoneAt(0.0, radius = 300.0)

    private fun isAtHome(fix: Fix) = Zones.insideAny(listOf(home), fix.place, Geodesy)

    private suspend fun Rig.recordTheWalk(): Recorder {
        zones = listOf(home)
        walks.putZone(home.copy(id = 0))
        val recorder = recorder(scope())
        recorder.start()
        with(this) {
            recorder.take(
                fixAt(0), // at home
                fixAt(10, metresNorth = 50.0), // at home
                fixAt(20, metresNorth = 100.0), // at home
                fixAt(30, metresNorth = 3_000.0),
                fixAt(40, metresNorth = 3_100.0),
                fixAt(50, metresNorth = 2_000.0),
                fixAt(60, metresNorth = 80.0), // back home
                fixAt(70),
            )
        }
        return recorder
    }

    @Test
    fun `a walk through a hidden zone is recorded whole, queued without the zone, and no point inside it reaches the server`() =
        runBlocking {
            val rig = Rig(db!!)
            val recorder = rig.recordTheWalk()
            clock(rig, 80)
            val ended = recorder.stop()!!
            val walkUuid = ended.uuid

            // The person's own record has every fix, hidden ones marked.
            val originals = rig.originals.originals("a1", walkUuid)
            assertEquals(8, originals.size)
            assertEquals(listOf(true, true, true, false, false, false, true, true), originals.map { it.hidden })
            // The queue, which is all the upload reads, has the three outside fixes and none inside the zone.
            val queued = rig.queue.range(walkUuid, 0, 1_000)
            assertEquals(listOf(3, 4, 5), queued.map { it.n })
            assertTrue(queued.none { isAtHome(it.fix) })

            rig.uploader().tick()

            val sent =
                rig.server.trips
                    .getValue(walkUuid)
                    .points
                    .map { it.second }
            assertEquals(3, sent.size)
            assertTrue("a point inside the zone reached the server", sent.none { isAtHome(it) })
            // The server learns where the walk began and ended from the first and last point it was given, which are outside.
            assertEquals(
                originals[3].fix.t,
                rig.server.trips
                    .getValue(walkUuid)
                    .startedAtMs,
            )
            assertEquals(
                originals[5].fix.t,
                rig.server.trips
                    .getValue(walkUuid)
                    .endedAtMs,
            )
            assertTrue(rig.walks.walk(walkUuid)!!.endSent)
        }

    @Test
    fun `deleting the zone afterwards does not bring the hidden fixes back`() =
        runBlocking {
            val rig = Rig(db!!)
            val recorder = rig.recordTheWalk()
            clock(rig, 80)
            val walkUuid = recorder.stop()!!.uuid
            rig.walks.zones().forEach { rig.walks.deleteZone(it.id) }
            rig.zones = emptyList()

            rig.uploader().tick()

            val sent =
                rig.server.trips
                    .getValue(walkUuid)
                    .points
                    .map { it.second }
            assertTrue("a point inside the old zone reached the server", sent.none { isAtHome(it) })
            assertEquals(3, sent.size)
            // The person's own copy still has them.
            assertEquals(8, rig.originals.originals("a1", walkUuid).size)
        }

    @Test
    fun `a zone made after the walk was queued is applied at the last gate, on the real database`() =
        runBlocking {
            val rig = Rig(db!!)
            val recorder = rig.recorder(scope())
            recorder.start()
            with(rig) {
                recorder.take(
                    fixAt(0, metresNorth = 5_000.0),
                    fixAt(10, metresNorth = 5_100.0),
                    fixAt(20, metresNorth = 5_200.0),
                    fixAt(30, metresNorth = 9_000.0),
                )
            }
            clock(rig, 40)
            val walkUuid = recorder.stop()!!.uuid
            // The zone is saved to the device's store only: nothing cut the queue (a bug upstream, or another process).
            rig.walks.putZone(zoneAt(5_100.0, radius = 200.0, id = 0))

            rig.uploader().tick()

            val sent =
                rig.server.trips
                    .getValue(walkUuid)
                    .points
                    .map { it.second }
            // The zone's cut circle (260 m round 5,160 m north) covers the first three; only the last point went.
            assertEquals(1, sent.size)
            assertTrue(sent.none { Zones.insideAny(listOf(zoneAt(5_100.0, radius = 200.0)), it.place, Geodesy) })
        }

    @Test
    fun `a damaged stored zone pauses uploads and preserves originals until repaired`() =
        runBlocking {
            val rig = Rig(db!!)
            val recorder = rig.recorder(scope())
            recorder.start()
            with(rig) { recorder.take(fixAt(0), fixAt(10, metresNorth = 100.0)) }
            clock(rig, 20)
            val uuid = recorder.stop()!!.uuid
            val stored = rig.walks.putZone(zoneAt(5_000.0, radius = 99.0, id = 0))
            assertEquals(listOf(stored), rig.walks.zones())
            val uploader = rig.uploader()
            uploader.tick()
            assertTrue(rig.server.calls.isEmpty())
            assertEquals(2, rig.queue.length(uuid))
            assertEquals(2, rig.originals.originals("a1", uuid).size)
            rig.walks.putZone(stored.copy(radius = 100.0))
            uploader.tick()
            assertEquals(
                2,
                rig.server.trips
                    .getValue(uuid)
                    .points.size,
            )
        }

    @Test
    fun `another account's walk is never sent under this one's token, on the real database`() =
        runBlocking {
            val rig = Rig(db!!)
            val recorder = rig.recorder(scope())
            recorder.start()
            with(rig) { recorder.take(fixAt(0), fixAt(10, metresNorth = 100.0)) }
            clock(rig, 20)
            val walkUuid = recorder.stop()!!.uuid
            // Signed in as another account: the walk is a1's and stays on the device.
            rig.uploader { Login("tok-a2", "a2") }.tick()
            assertEquals(emptyList<FakeServer.Call>(), rig.server.calls)
            assertEquals(2, rig.queue.length(walkUuid))
            // And a2 cannot read its originals.
            assertEquals(emptyList<Original>(), rig.originals.originals("a2", walkUuid))
        }

    private fun clock(
        rig: Rig,
        seconds: Long,
    ) {
        rig.clock.ms = TestClock.START + seconds * 1000
    }
}
