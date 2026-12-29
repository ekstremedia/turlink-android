package no.turlink.app.recording.service

import android.app.Application
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import no.turlink.app.recording.Fix
import no.turlink.app.recording.SeaLevelHeights
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A position asked for while the phone's location is off, for the recording's feed (R13) and for the position that
 * following (R27) and the map's dot read. The provider of the test does what Google Play services' did on the emulator: **a request
 * made while location is off is taken and never delivers**, also after location is turned on; only a new one does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationTurnedOnTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(LocationManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    /** The requests the provider holds, and whether each can ever deliver: settled when it is made. */
    private val requests = LinkedHashMap<LocationCallback, Boolean>()

    private val client =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FusedLocationProviderClient::class.java),
        ) { _, method, args ->
            when (method.name) {
                "requestLocationUpdates" -> requests[args!![1] as LocationCallback] = manager.isLocationEnabled
                "removeLocationUpdates" -> requests.remove(args!![0] as LocationCallback)
                else -> error("not a part of this test: ${method.name}")
            }
            Tasks.forResult<Void>(null)
        } as FusedLocationProviderClient

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The person turns the phone's location on or off: the system says so. */
    private fun location(on: Boolean) {
        shadowOf(manager).setLocationEnabled(on)
        app.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
        idle()
    }

    /** The phone has a position: every request that can deliver does. */
    private fun positionFound() {
        val found =
            Location("fused").apply {
                latitude = 61.6365
                longitude = 8.3135
                accuracy = 5f
                time = 1_000_000L
            }
        requests.filterValues { it }.keys.forEach { it.onLocationResult(LocationResult.create(listOf(found))) }
        idle()
    }

    private fun feed() =
        FusedLocationFeed(
            app,
            intervalSeconds = { 5 },
            pressureHpa = { null },
            heights = SeaLevelHeights { _, _, ellipsoid -> ellipsoid },
            client = client,
        )

    /** The fixes come off the main thread ([no.turlink.app.recording.FixLine]). */
    private class Fixes {
        val got = CopyOnWriteArrayList<Fix>()
        private val first = CountDownLatch(1)

        fun add(fix: Fix) {
            got += fix
            first.countDown()
        }

        fun awaitOne() = first.await(5, TimeUnit.SECONDS)
    }

    @Test
    fun `a recording started with location off gets positions when it is turned on`() {
        location(on = false)
        val fixes = Fixes()
        val stop = feed().watch(fixes::add) {}

        location(on = true)
        positionFound()

        assertTrue("no fix came", fixes.awaitOne())
        assertEquals(61.6365, fixes.got.single().lat, 1e-9)
        stop()
        assertTrue("nothing is left asked for", requests.isEmpty())
    }

    @Test
    fun `a recording that has stopped asks for nothing when location is turned on`() {
        location(on = false)
        val stop = feed().watch({}) {}
        stop()

        location(on = true)

        assertTrue(requests.isEmpty())
    }

    @Test
    fun `following and the map get positions when location is turned on`() {
        location(on = false)
        val got = mutableListOf<Position>()
        scope.launch { PositionSource(app, client).positions().collect(got::add) }
        idle()

        location(on = true)
        positionFound()

        assertEquals(listOf(61.6365), got.map { it.at.lat })
    }

    @Test
    fun `a position no longer read is not asked for when location is turned on`() {
        location(on = false)
        val reading = scope.launch { PositionSource(app, client).positions().collect {} }
        idle()
        reading.cancel()
        idle()

        location(on = true)

        assertTrue(requests.isEmpty())
    }
}
