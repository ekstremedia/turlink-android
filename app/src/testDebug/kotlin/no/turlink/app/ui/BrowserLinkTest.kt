package no.turlink.app.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.links.browserIntent
import no.turlink.app.links.openIfAvailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app claims some of the site's addresses (`/kart`, `/map`, `/t/{code}`), so what it opens in the browser must not come back to it
 * (decision 4). Checked against this app's own manifest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserLinkTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun claimants(intent: Intent) =
        app.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }

    @Test
    fun `the app claims the site's map and its shares, and no other of its pages`() {
        fun claims(address: String) =
            claimants(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)).contains(app.packageName)

        listOf("", "/nn", "/en", "/es").forEach { language ->
            assertTrue(language, claims("https://turlink.no$language/kart#12/61.5/8.8"))
            assertTrue(language, claims("https://turlink.no$language/map#12/61.5/8.8"))
            assertTrue(language, claims("https://turlink.no$language/t/ExampleCode0000000000x"))
            listOf("/gpx#draw", "/rediger-kart", "", "/map/x", "/maps", "/kart/radar", "/profile/edit").forEach {
                assertTrue("$language$it", !claims("https://turlink.no$language$it"))
            }
        }
    }

    @Test
    fun `an unavailable or restricted activity leaves the current screen in place`() {
        val address = browserIntent("https://example.test/")
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            var attempts = 0
            val restricted =
                object : ContextWrapper(app) {
                    override fun startActivity(intent: Intent) {
                        assertEquals(address, intent)
                        attempts++
                        throw failure
                    }
                }
            restricted.openIfAvailable(address)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun `a browser address is resolved as a browser's, which the app is not, also for an address it claims`() {
        val intent = browserIntent("https://turlink.no/map#12/61.5/8.8")

        assertEquals("https://turlink.no/map#12/61.5/8.8", intent.dataString)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val selector = intent.selector
        assertNotNull(selector)
        // Android resolves the selector: an https address with no host, which no filter for turlink.no matches.
        assertTrue(app.packageName !in claimants(selector!!))
    }
}
