package no.turlink.app.trips

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.data.db.TurLinkDatabase
import no.turlink.app.data.db.roomTripsCache
import no.turlink.app.recording.Owners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Nothing is kept on the device for a guest (map-screen R23, D31): the route a guest follows lives in the process only, so that the
 * service, in the same process, can read it, and a database that is read by anything else, or after the process is gone, holds none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomTripsCacheGuestTest {
    private val route =
        CachedRoute(
            "mine",
            "Min tur",
            1,
            1200.0,
            40.0,
            600.0,
            ServerTrack(listOf(10.0, 10.1), listOf(60.0, 60.1), listOf(1.0, 2.0), listOf(0)),
        )

    @Test
    fun `a guest's followed route is read by the service of the process and is in no table`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, TurLinkDatabase::class.java).allowMainThreadQueries().build()
            try {
                val cache = roomTripsCache(db)
                cache.follow(Owners.GUEST, route)
                assertEquals(route, cache.followed(Owners.GUEST))
                assertNull("a database holds no row of a guest", db.tripsCacheDao().followed(Owners.GUEST))
                assertNull(roomTripsCache(db).followed(Owners.GUEST))
                cache.stopFollowing(Owners.GUEST)
                assertNull(cache.followed(Owners.GUEST))
            } finally {
                db.close()
            }
        }

    @Test
    fun `a guest's route read for a review is not kept at all`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, TurLinkDatabase::class.java).allowMainThreadQueries().build()
            try {
                val cache = roomTripsCache(db)
                cache.putRoute(Owners.GUEST, route)
                cache.putGhosts(
                    Owners.GUEST,
                    listOf(Ghost("g", null, 1, null, listOf(listOf(LonLatPoint(1.0, 1.0), LonLatPoint(2.0, 2.0))))),
                )
                assertNull(db.tripsCacheDao().route(Owners.GUEST, "mine"))
                assertEquals(0, db.tripsCacheDao().ghosts(Owners.GUEST).size)
            } finally {
                db.close()
            }
        }
}
