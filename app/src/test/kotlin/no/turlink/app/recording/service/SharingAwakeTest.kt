package no.turlink.app.recording.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** The one wake lock of the app (D72): taken while live sharing needs the processor, and let go when it does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharingAwakeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val awake = SharingAwake(context)

    @Test
    fun `the processor is held while needed, once however often it is asked, and let go when not`() {
        assertFalse(awake.held)
        awake.keep(true)
        awake.keep(true)
        assertTrue(awake.held)
        val lock = shadowOf(ShadowPowerManager.getLatestWakeLock())
        assertEquals("turlink:live-sharing", lock.tag)
        awake.keep(false)
        assertFalse(awake.held)
    }

    @Test
    fun `release lets go, also when nothing is held`() {
        awake.release()
        awake.keep(true)
        awake.release()
        assertFalse(awake.held)
    }
}
