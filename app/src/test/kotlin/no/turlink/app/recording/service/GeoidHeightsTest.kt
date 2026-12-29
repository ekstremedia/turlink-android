package no.turlink.app.recording.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real tables of the library, as a phone before Android 14 reads them (from 14 on it is the system's own converter, which only an
 * emulator or a phone can show). The places are open ground of the synthetic route and round coordinates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GeoidHeightsTest {
    private val heights = GeoidHeights(ApplicationProvider.getApplicationContext<Context>())

    /** Off the main thread, as `FixLine` calls it: the tables are a database, which refuses the main one. */
    private fun fromEllipsoid(
        lat: Double,
        lon: Double,
        metres: Double,
    ): Double? = runBlocking(Dispatchers.IO) { heights.fromEllipsoid(lat, lon, metres) }

    @Test
    fun `in the Norwegian mountains the sea is some 48 metres above the ellipsoid`() {
        assertEquals(1120.0 - 47.9, fromEllipsoid(61.6215, 8.281, 1120.0)!!, 1.0)
    }

    @Test
    fun `south of India it is a hundred metres below, so the difference is the place's and not a constant`() {
        assertEquals(100.0, fromEllipsoid(5.0, 78.0, 0.0)!!, 8.0)
    }

    @Test
    fun `a place that is not on the earth is refused, not answered`() {
        assertThrows(IllegalArgumentException::class.java) { fromEllipsoid(95.0, 8.0, 100.0) }
    }
}
