package no.turlink.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.runBlocking

/**
 * The device's own SQLite database: the walks as they were recorded, the queue the upload reads, the hidden zones and the few
 * things that outlive a wipe (docs/decisions.md D16), and since version 3 (D31) the offline copies of other trips. Every version has an
 * **exported schema** (`app/schemas`), which `MigrationTest` replays from the one before.
 *
 * Three DAOs, deliberately: [walkDao], [uploadQueueDao] and [originalsDao] never share a query, and the upload is only ever given
 * the first two (map-screen R19).
 */
@Database(
    entities = [
        WalkEntity::class,
        FixEntity::class,
        QueueRow::class,
        ZoneEntity::class,
        DiscardEntity::class,
        MetaEntity::class,
        GhostEntity::class,
        RouteEntity::class,
        HeatEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
abstract class TurLinkDatabase : RoomDatabase() {
    abstract fun walkDao(): WalkDao

    /** The offline copies of other trips (version 3, D31): ghosts, routes and heat. Never the originals. */
    abstract fun tripsCacheDao(): TripsCacheDao

    abstract fun uploadQueueDao(): UploadQueueDao

    abstract fun originalsDao(): OriginalsDao

    companion object {
        const val DB_NAME = "turlink.db"

        @Volatile
        private var instance: TurLinkDatabase? = null

        /** Returns the process-wide SQLite database instance, creating it lazily on first access. */
        fun getInstance(context: Context): TurLinkDatabase =
            instance ?: synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }

        private fun build(context: Context): TurLinkDatabase =
            Room
                .databaseBuilder(context, TurLinkDatabase::class.java, DB_NAME)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                ).build()

        /**
         * Closes the database and deletes its files, with their journals ("Remove everything from this device", R23). The next
         * [getInstance] makes an empty one. Blocks: call it off the main thread.
         *
         * **The discards stay** (`docs/map-screen.md`, R13 and R23): a trip the person threw away and the server has not yet been
         * told of is only a uuid, and "Remove everything" must not turn it into a trip that stays on the account. They are read
         * before the file goes and written into the new one, which exists only when there is something to write. Says whether it
         * does: then its files are the one thing "Remove everything" leaves in the databases folder.
         */
        fun erase(context: Context): Boolean =
            synchronized(this) {
                val app = context.applicationContext
                val existing = instance ?: if (app.getDatabasePath(DB_NAME).exists()) build(app) else null
                // A read that fails is not "no discards": it throws, and nothing is deleted, so the erase can be run again. Dropping
                // them silently would turn a trip the person threw away into one that stays on the account.
                val kept =
                    try {
                        runBlocking { existing?.walkDao()?.allDiscards() }.orEmpty()
                    } catch (error: Exception) {
                        // The database this call opened only to look is closed again; the process's own is left as it was.
                        if (instance == null) existing?.close()
                        throw error
                    }
                existing?.close()
                instance = null
                app.deleteDatabase(DB_NAME)
                if (kept.isNotEmpty()) {
                    val fresh = build(app).also { instance = it }
                    runBlocking { kept.forEach { fresh.walkDao().addDiscard(it) } }
                }
                kept.isNotEmpty()
            }
    }
}
