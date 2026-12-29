package no.turlink.app.data.db

import androidx.room.withTransaction

/**
 * Runs [block] in one SQLite transaction. The stores are given this and **their own DAO**, never the database: a store that held
 * the database could ask it for `originalsDao()`, and the upload's stores must not be able to (map-screen R19).
 */
interface Transactor {
    suspend fun <T> run(block: suspend () -> T): T
}

/** The transactions of [db], as a [Transactor]. */
fun transactorOf(db: TurLinkDatabase): Transactor =
    object : Transactor {
        override suspend fun <T> run(block: suspend () -> T): T = db.withTransaction { block() }
    }

/** The walks' store of [db]: this is where the database is turned into the DAO and the transactions the store is allowed. */
fun roomWalkStore(db: TurLinkDatabase) = RoomWalkStore(db.walkDao(), transactorOf(db))

/** The upload queue of [db]. */
fun roomUploadQueue(db: TurLinkDatabase) = RoomUploadQueue(db.uploadQueueDao(), transactorOf(db))

/** The originals' store of [db]: for the recorder and the person's own export only. */
fun roomOriginals(db: TurLinkDatabase) = RoomOriginals(db.originalsDao())
