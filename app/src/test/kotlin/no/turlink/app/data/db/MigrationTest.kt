package no.turlink.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.Fix
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.Walk
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.trips.Box
import no.turlink.app.trips.CachedHeat
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.HeatCells
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Version 1 to 2 (docs/decisions.md D16) and 2 to 3 (D31), against the **exported schemas** (`app/schemas/.../1.json`, `2.json` and
 * `3.json`, committed): a database is made from an old version's own `CREATE` statements, holds what that version could hold, is
 * migrated by [MIGRATION_1_2] and [MIGRATION_2_3] and then opened by Room, which validates every table, column, index and key against
 * the entities and fails on any difference. A change to the entities without a new schema and a migration fails here.
 *
 * Room's own `MigrationTestHelper` reads the schemas as assets of the test APK, which a Robolectric unit test does not have; this
 * reads the same files from the module's folder, which Gradle makes the working directory of the tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val schemas = File("schemas/no.turlink.app.data.db.TurLinkDatabase")

    private fun schema(version: Int) = JSONObject(File(schemas, "$version.json").readText()).getJSONObject("database")

    /** A database file at [version]: the tables and indices that version's schema file says, then [seed] puts in what it could hold. */
    private fun oldDatabase(
        name: String,
        version: Int,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) {
        context.deleteDatabase(name)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(name)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(version) {
                            override fun onCreate(db: SupportSQLiteDatabase) {
                                val entities = schema(version).getJSONArray("entities")
                                for (i in 0 until entities.length()) {
                                    val entity = entities.getJSONObject(i)
                                    val table = entity.getString("tableName")
                                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                                    val indices = entity.optJSONArray("indices")
                                    for (j in 0 until (indices?.length() ?: 0)) {
                                        db.execSQL(indices!!.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                                    }
                                }
                                seed(db)
                            }

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        helper.writableDatabase.close()
        helper.close()
    }

    private fun versionOne(name: String) =
        oldDatabase(name, 1) { db ->
            db.execSQL("INSERT INTO local_trips (trip_id, title, started_at_epoch_ms) VALUES ('t', 'Tur', 1)")
            db.execSQL(
                "INSERT INTO queued_track_points " +
                    "(trip_id, seq, latitude, longitude, recorded_at_epoch_ms, is_synced) VALUES ('t', 0, 60.0, 10.0, 1, 0)",
            )
        }

    /** A version-2 database with a walk, an original, a queued point, a zone, a discard and an answer: all of what a person has. */
    private fun versionTwo(name: String) =
        oldDatabase(name, 2) { db ->
            db.execSQL(
                "INSERT INTO trips (uuid, owner, startedAtMs, endedAtMs, running, utcOffsetS, lang, name, nextN, lastFixMs, " +
                    "distanceM, runMs, clockFromMs, pausedAtMs, pauseReminded, typedName, lastStepCounter, stepsTotal, stepsOutside, " +
                    "putSent, created, nextSeq, maybeSentTo, endSent, pendingDeletes, failed) " +
                    "VALUES ('w', 'a1', 1, 2, 0, 0, 'nb', NULL, 1, 1, 0.0, 0, NULL, NULL, 0, NULL, NULL, 0, 0, 0, 0, 0, NULL, 0, '', NULL)",
            )
            db.execSQL("INSERT INTO fixes (tripUuid, n, hidden, gap, t, lat, lon) VALUES ('w', 0, 1, 0, 1, 60.0, 10.0)")
            db.execSQL("INSERT INTO upload_queue (tripUuid, n, newSegment, t, lat, lon) VALUES ('w', 0, 0, 2, 60.1, 10.1)")
            db.execSQL(
                "INSERT INTO zones (lat, lon, radius, name, shiftBearing, shiftFraction) VALUES (60.0, 10.0, 300.0, 'home', 90.0, 0.4)",
            )
            db.execSQL("INSERT INTO discards (owner, uuid) VALUES ('a1', 'gone')")
            db.execSQL("INSERT INTO owner_meta (owner, name, value) VALUES ('a1', 'lastSync', '2026-12-18T10:15:00.123Z')")
        }

    private fun room(name: String): TurLinkDatabase =
        Room
            .databaseBuilder(context, TurLinkDatabase::class.java, name)
            .addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
                MIGRATION_8_9,
            ).allowMainThreadQueries()
            .build()

    private fun tables(db: TurLinkDatabase): List<String> =
        db.openHelper.writableDatabase
            .query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' " +
                    "AND name != 'android_metadata'",
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            .sorted()

    private val allTables = listOf("discards", "fixes", "ghosts", "heat_cache", "owner_meta", "routes", "trips", "upload_queue", "zones")

    private fun tableNames(version: Int): List<String> {
        val entities = schema(version).getJSONArray("entities")
        return (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.sorted()
    }

    /** Recreate a version 3 database with a cached track and an active route. */
    private fun versionThree(name: String) =
        oldDatabase(name, 3) { db ->
            db.execSQL(
                "INSERT INTO ghosts (owner, uuid, name, startedAtMs, distanceM, lines, savedAtMs) VALUES ('a1', 'g', 'Tur', 1, 5.0, '[]', 1)",
            )
            db.execSQL(
                "INSERT INTO routes (owner, uuid, name, startedAtMs, distanceM, ascentM, durationS, track, followed, savedAtMs) " +
                    "VALUES ('a1', 'r', 'Rute', 1, 100.0, 5.0, 60.0, " +
                    "'{\"lon\":[10.0,10.1],\"lat\":[60.0,60.1],\"ele\":[1.0,null],\"starts\":[0]}', 1, 1)",
            )
        }

    private fun columns(
        db: TurLinkDatabase,
        table: String,
    ): List<String> =
        db.openHelper.writableDatabase
            .query("PRAGMA table_info($table)")
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) } }

    @Test
    fun `version 3 becomes version 4, a kept route gains its offset and its access and every row stays`() {
        versionThree("v3.db")
        val db = room("v3.db")
        try {
            assertTrue(columns(db, "routes").containsAll(listOf("utcOffsetS", "access")))
            runBlocking {
                val cache = roomTripsCache(db)
                assertEquals(listOf("g"), cache.ghosts("a1").map { it.uuid })
                val followed = cache.followed("a1")
                assertEquals("r", followed?.uuid)
                assertEquals("a copy written before the offset was kept says UTC", 0, followed?.utcOffsetS)
                assertEquals("and does not know what the account may do with it", null, followed?.access)
                assertEquals(2, followed?.track?.lon?.size)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `version 6 becomes version 7, a walk keeps its row, and one whose end is not sent is never shared`() {
        oldDatabase("v6.db", 6) { db ->
            // One recording and on the server, one recording and never sent, one finished and sent.
            listOf(
                listOf("'up'", 1, 1, 1, 1, 0),
                listOf("'not-put'", 1, 0, 0, 0, 0),
                listOf("'sent'", 0, 1, 1, 1, 1),
            ).forEach { row ->
                db.execSQL(
                    "INSERT INTO trips (uuid, owner, startedAtMs, running, utcOffsetS, lang, nextN, lastFixMs, distanceM, runMs, " +
                        "pauseReminded, stepsTotal, stepsOutside, putSent, created, nextSeq, endSent, pendingDeletes) " +
                        "VALUES (${row[0]}, 'a1', 1, ${row[1]}, 0, 'nb', 1, 1, 0.0, 0, 0, 0, 0, " +
                        "${row[2]}, ${row[3]}, ${row[4]}, ${row[5]}, '')",
                )
            }
        }
        val db = room("v6.db")
        try {
            val walks = listOf("up", "not-put", "sent").map { runBlocking { roomWalkStore(db).walk(it) }!! }
            assertEquals(listOf(true, true, false), walks.map { it.running })
            assertEquals(listOf(null, null, null), walks.map { it.live })
            assertEquals(listOf(true, true, false), walks.map { it.zonesChanged })
        } finally {
            db.close()
        }
    }

    @Test
    fun `version 7 becomes version 8, and a route that is followed goes on with nothing asked of it`() {
        oldDatabase("v7.db", 7) { db ->
            // As the build before wrote a marked route that was turned round: which way it was gone says nothing any more.
            val marked = """{"id":"m","closed":false,"back":true,"settle":"DONE"}"""
            db.execSQL(
                "INSERT INTO routes (owner, uuid, name, startedAtMs, track, followed, savedAtMs, marked) VALUES " +
                    "('a1', 'route-m', 'Rute', 0, '{\"lon\":[10.0,10.1],\"lat\":[60.0,60.1],\"ele\":[],\"starts\":[0]}', 1, 1, '$marked')",
            )
        }
        val db = room("v7.db")
        try {
            val followed = runBlocking { roomTripsCache(db).followed("a1") }!!
            assertEquals(MarkedRoute("m"), followed.marked)
            assertEquals(FollowAim.NONE, followed.aim)
        } finally {
            db.close()
        }
    }

    @Test
    fun `version 8 keeps an uncertain batch and persists a later fence with its checkpoint`() {
        oldDatabase("v8.db", 8) { db ->
            db.execSQL(
                "INSERT INTO trips (uuid, owner, startedAtMs, running, utcOffsetS, lang, nextN, lastFixMs, distanceM, runMs, " +
                    "pauseReminded, stepsTotal, stepsOutside, putSent, created, nextSeq, maybeSentTo, endSent, pendingDeletes) " +
                    "VALUES ('w', 'a1', 1, 1, 0, 'nb', 3, 3, 0.0, 0, 0, 0, 0, 1, 1, 1, 3, 0, '')",
            )
        }
        val db = room("v8.db")
        try {
            runBlocking {
                val store = roomWalkStore(db)
                val old = store.walk("w")!!
                assertEquals(3, old.maybeSentTo)
                assertEquals(0L, old.uploadEpoch)
                assertEquals(0, old.deletedTail)
                val fenced = old.copy(nextSeq = 3, maybeSentTo = null, uploadEpoch = 1, deletedTail = 1)
                store.updateWalk("w") { fenced }
                assertEquals(fenced, store.walk("w"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `the schema files match the exported database versions`() {
        assertEquals(9, schema(9).getInt("version"))
        assertEquals(1, schema(1).getInt("version"))
        assertEquals(2, schema(2).getInt("version"))
        assertEquals(3, schema(3).getInt("version"))
        assertEquals(4, schema(4).getInt("version"))
        assertEquals(listOf("discards", "fixes", "owner_meta", "trips", "upload_queue", "zones"), tableNames(2))
        assertEquals(allTables, tableNames(3))
        assertEquals(allTables, tableNames(4))
    }

    @Test
    fun `version 1 becomes version 3 with the nine tables Room expects, and the v1 tables go`() {
        versionOne("migrates.db")
        val db = room("migrates.db")
        try {
            val found = tables(db)
            assertEquals(allTables, found)
            assertFalse(found.contains("local_trips"))
            assertFalse(found.contains("queued_track_points"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `version 2 becomes version 3 and keeps every walk, original, queued point, zone, discard and answer`() {
        versionTwo("v2.db")
        val db = room("v2.db")
        try {
            assertEquals(allTables, tables(db))
            runBlocking {
                val walks = roomWalkStore(db)
                assertEquals(listOf("w"), walks.walks("a1").map { it.uuid })
                assertEquals(1, roomUploadQueue(db).length("w"))
                assertEquals(1, roomOriginals(db).originals("a1", "w").size)
                assertEquals(1, walks.zones().size)
                assertEquals(listOf("gone"), walks.pendingDiscards("a1"))
                assertEquals("2026-12-18T10:15:00.123Z", walks.meta("a1", "lastSync"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `the three new tables are empty after the migration and take a copy of a heat view`() {
        versionTwo("v2cache.db")
        val db = room("v2cache.db")
        try {
            runBlocking {
                val cache = roomTripsCache(db)
                assertTrue(cache.ghosts("a1").isEmpty())
                val heat = CachedHeat(12, false, Box(10.0, 60.0, 10.5, 60.3), HeatCells(100.0, listOf(10.2), listOf(60.1), listOf(3)))
                cache.putHeat("a1", heat)
                assertNotNull(cache.heatCovering("a1", 12, false, Box(10.1, 60.1, 10.2, 60.2)))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `the migrated database takes a walk and its queue and cascades`() {
        versionOne("works.db")
        val db = room("works.db")
        try {
            runBlocking {
                val walks = roomWalkStore(db)
                val queue = roomUploadQueue(db)
                walks.putWalk(Walk(uuid = "w", owner = "a1", startedAtMs = 1))
                queue.append("w", QueueEntry(0, Fix(t = 1, lat = 60.0, lon = 10.0)))
                assertEquals(1, queue.length("w"))
                walks.deleteWalk("w")
                assertEquals(0, queue.length("w"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `the queue has no key to the originals, so nothing joins the two`() {
        versionOne("keys.db")
        val db = room("keys.db")
        try {
            val sql = db.openHelper.writableDatabase

            fun referencedBy(table: String) =
                sql.query("PRAGMA foreign_key_list($table)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("table"))) }
                }
            // The queue points at the walk and at nothing else: in particular not at `fixes` (map-screen R19).
            assertEquals(listOf("trips"), referencedBy("upload_queue"))
            assertEquals(listOf("trips"), referencedBy("fixes"))
            assertTrue(referencedBy("trips").isEmpty())
            // And the new tables point at nothing at all: a copy of what the server said has no part in the walks.
            listOf("ghosts", "routes", "heat_cache").forEach { assertTrue(it, referencedBy(it).isEmpty()) }
        } finally {
            db.close()
        }
    }
}
