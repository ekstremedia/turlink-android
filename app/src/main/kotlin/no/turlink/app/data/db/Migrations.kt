package no.turlink.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Version 1 to 2 (docs/decisions.md D16): the recording's tables.
 *
 * Version 1 had `local_trips` and `queued_track_points`, "ready for" a recorder that was not written. Nothing in the app ever
 * wrote to them (no screen, service or test did), so there is nothing to carry over, and a guessed copy of rows that never
 * existed would only invent trips with no owner. They are dropped, and the six tables of version 2 are made exactly as Room
 * exports them (`app/schemas/.../2.json`): `MigrationTest` runs this against the version-1 schema and has Room validate the result.
 */
val MIGRATION_1_2: Migration =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS `queued_track_points`")
            db.execSQL("DROP TABLE IF EXISTS `local_trips`")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `trips` (`uuid` TEXT NOT NULL, `owner` TEXT NOT NULL, `startedAtMs` INTEGER NOT NULL, " +
                    "`endedAtMs` INTEGER, `running` INTEGER NOT NULL, `utcOffsetS` INTEGER NOT NULL, `lang` TEXT NOT NULL, " +
                    "`name` TEXT, `nextN` INTEGER NOT NULL, `lastFixMs` INTEGER NOT NULL, `distanceM` REAL NOT NULL, " +
                    "`runMs` INTEGER NOT NULL, `clockFromMs` INTEGER, `pausedAtMs` INTEGER, `pauseReminded` INTEGER NOT NULL, " +
                    "`typedName` TEXT, `lastStepCounter` INTEGER, `stepsTotal` INTEGER NOT NULL, `stepsOutside` INTEGER NOT NULL, " +
                    "`putSent` INTEGER NOT NULL, `created` INTEGER NOT NULL, `nextSeq` INTEGER NOT NULL, `maybeSentTo` INTEGER, " +
                    "`endSent` INTEGER NOT NULL, `pendingDeletes` TEXT NOT NULL, `failed` TEXT, PRIMARY KEY(`uuid`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_trips_owner` ON `trips` (`owner`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `fixes` (`tripUuid` TEXT NOT NULL, `n` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `gap` INTEGER NOT NULL, $POINT_COLUMNS, PRIMARY KEY(`tripUuid`, `n`), $TRIP_KEY)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `upload_queue` (`tripUuid` TEXT NOT NULL, `n` INTEGER NOT NULL, `newSegment` INTEGER NOT NULL, $POINT_COLUMNS, PRIMARY KEY(`tripUuid`, `n`), $TRIP_KEY)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `zones` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lat` REAL, `lon` REAL, " +
                    "`radius` REAL, `name` TEXT, `shiftBearing` REAL, `shiftFraction` REAL)",
            )
            db.execSQL("CREATE TABLE IF NOT EXISTS `discards` (`owner` TEXT NOT NULL, `uuid` TEXT NOT NULL, PRIMARY KEY(`owner`, `uuid`))")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `owner_meta` (`owner` TEXT NOT NULL, `name` TEXT NOT NULL, `value` TEXT NOT NULL, " +
                    "PRIMARY KEY(`owner`, `name`))",
            )
        }
    }

/**
 * Version 2 to 3 (docs/decisions.md D31): the offline copies of other trips, three new tables and nothing else. The walks, the
 * originals, the queue, the zones and the discards of version 2 are not touched: `MigrationTest` puts a walk, a queued point and a
 * discard into a version-2 database, migrates it, lets Room validate the result against `3.json` and reads them back.
 */
val MIGRATION_2_3: Migration =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `ghosts` (`owner` TEXT NOT NULL, `uuid` TEXT NOT NULL, `name` TEXT, " +
                    "`startedAtMs` INTEGER NOT NULL, `distanceM` REAL, `lines` TEXT NOT NULL, `savedAtMs` INTEGER NOT NULL, PRIMARY KEY(`owner`, `uuid`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_ghosts_owner_startedAtMs` ON `ghosts` (`owner`, `startedAtMs`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `routes` (`owner` TEXT NOT NULL, `uuid` TEXT NOT NULL, `name` TEXT, " +
                    "`startedAtMs` INTEGER NOT NULL, `distanceM` REAL, `ascentM` REAL, `durationS` REAL, `track` TEXT NOT NULL, " +
                    "`followed` INTEGER NOT NULL, `savedAtMs` INTEGER NOT NULL, PRIMARY KEY(`owner`, `uuid`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_routes_owner_followed` ON `routes` (`owner`, `followed`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `heat_cache` (`owner` TEXT NOT NULL, `key` TEXT NOT NULL, `z` INTEGER NOT NULL, " +
                    "`friends` INTEGER NOT NULL, `west` REAL NOT NULL, `south` REAL NOT NULL, `east` REAL NOT NULL, " +
                    "`north` REAL NOT NULL, `cellM` REAL NOT NULL, `cells` TEXT NOT NULL, `savedAtMs` INTEGER NOT NULL, PRIMARY KEY(`owner`, `key`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_heat_cache_owner_savedAtMs` ON `heat_cache` (`owner`, `savedAtMs`)")
        }
    }

/**
 * Version 3 to 4 (docs/decisions.md D35): a kept route also keeps the trip's own offset from UTC (its day name, its file name) and
 * what the account may do with it (`access`), so an offline review of a friend's trip is never offered a rename or a delete.
 */
val MIGRATION_3_4: Migration =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `routes` ADD COLUMN `utcOffsetS` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `routes` ADD COLUMN `access` TEXT")
        }
    }

/** Version 4 to 5 (docs/decisions.md D59): a route of the catalogue that is followed is kept beside the trips, with how it is gone. */
val MIGRATION_4_5: Migration =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `routes` ADD COLUMN `marked` TEXT")
        }
    }

/** Version 5 to 6 (docs/decisions.md D60): what was cut off a sent walk is marked on it. */
val MIGRATION_5_6: Migration =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `trips` ADD COLUMN `cut` TEXT")
        }
    }

/**
 * Version 6 to 7 (docs/decisions.md D72): a walk keeps its live sharing and whether the hidden zones changed after it started.
 * A walk whose end is not sent yet, one still being recorded among them, is marked as if they had: the build before this did not
 * note zone changes, so nothing says they are the zones it started under, and it is never shared.
 */
val MIGRATION_6_7: Migration =
    object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `trips` ADD COLUMN `live` TEXT")
            db.execSQL("ALTER TABLE `trips` ADD COLUMN `zonesChanged` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE `trips` SET `zonesChanged` = 1 WHERE `endSent` = 0")
        }
    }

/** Version 7 to 8 (docs/decisions.md D89): a route that is followed keeps what the person asked of it, a goal and to be told. */
val MIGRATION_7_8: Migration =
    object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `routes` ADD COLUMN `aim` TEXT")
        }
    }

/** Existing walks have never fenced an upload and have no ranges removed by one. */
val MIGRATION_8_9: Migration =
    object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `trips` ADD COLUMN `uploadEpoch` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `trips` ADD COLUMN `hiddenRanges` TEXT NOT NULL DEFAULT ''")
        }
    }

/** The 22 columns of a point, as Room writes the embedded `Fix` (both `fixes` and `upload_queue` have them). */
private const val POINT_COLUMNS =
    "`t` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, `ele` REAL, `hAcc` REAL, `vAcc` REAL, `speed` REAL, " +
        "`bearing` REAL, `compass` REAL, `pressure` REAL, `steps` INTEGER, `battery` INTEGER, `charging` INTEGER, " +
        "`batteryTemp` REAL, `netTransport` TEXT, `netMetered` INTEGER, `netRoaming` INTEGER, `netValidated` INTEGER, " +
        "`netType` TEXT, `netSignalDbm` INTEGER, `detectedActivity` TEXT, `satellites` INTEGER"

private const val TRIP_KEY = "FOREIGN KEY(`tripUuid`) REFERENCES `trips`(`uuid`) ON UPDATE CASCADE ON DELETE CASCADE"
