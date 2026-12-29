package no.turlink.app.flyover

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * The flyover's web view, pinned (R32, decision 32): the page runs script and nothing more than that. Every setting that opens a way
 * from a web page into the phone is closed, and a test fails if one is opened. The source scan covers what a setting object cannot
 * show: a bridge from script to Kotlin is never added.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlyoverSettingsTest {
    /** The flyover's sources, from the module's directory (Gradle's) or the repository's. */
    private fun sourceDir(): File =
        listOf("src", "app/src")
            .map { File("$it/main/kotlin/no/turlink/app/flyover") }
            .first { it.isDirectory }

    private fun view(): WebView = WebView(ApplicationProvider.getApplicationContext()).also(FlyoverSettings::apply)

    @Test
    fun `script and the page's own storage are on, since the trip page is an app`() {
        val settings = view().settings
        assertTrue(settings.javaScriptEnabled)
        assertTrue(settings.domStorageEnabled)
    }

    @Test
    fun `no way to the phone's files or content providers is open`() {
        val settings = view().settings
        assertFalse(settings.allowFileAccess)
        assertFalse(settings.allowContentAccess)
        @Suppress("DEPRECATION")
        assertFalse(settings.allowFileAccessFromFileURLs)
        @Suppress("DEPRECATION")
        assertFalse(settings.allowUniversalAccessFromFileURLs)
    }

    @Test
    fun `nothing mixed, no pop up, no stored form, no place and no other window`() {
        val settings = view().settings
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertFalse(settings.supportMultipleWindows())
        @Suppress("DEPRECATION")
        assertFalse(settings.saveFormData)
        assertFalse(settings.blockNetworkLoads)
    }

    @Test
    fun `the browser's own protection is switched on`() {
        // Robolectric's WebSettings keeps no value for it, so it is pinned in the source where it is set.
        val source = File(sourceDir(), "FlyoverPolicy.kt")
        assertTrue(source.readLines().any { it.trim() == "settings.safeBrowsingEnabled = true" })
    }

    @Test
    fun `the page is asked for again every time and no cache outlives it`() {
        assertEquals(WebSettings.LOAD_NO_CACHE, view().settings.cacheMode)
    }

    @Test
    fun `no cookie is accepted, the page's or a third party's`() {
        val web = view()
        assertFalse(CookieManager.getInstance().acceptCookie())
        assertFalse(CookieManager.getInstance().acceptThirdPartyCookies(web))
    }

    @Test
    fun `teardown empties the cookies and frees the view`() {
        val web = view()
        FlyoverSettings.teardown(web)
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertFalse(CookieManager.getInstance().hasCookies())
    }

    @Test
    fun `a view whose page process died is taken out of its parent and destroyed, and nothing else is asked of it`() {
        val parent = FrameLayout(ApplicationProvider.getApplicationContext())
        val web = view()
        parent.addView(web)
        FlyoverSettings.discard(web)
        assertEquals("no longer in the screen", 0, parent.childCount)
        assertTrue(shadowOf(web).wasDestroyCalled())
    }

    @Test
    fun `no bridge from script to Kotlin is ever added, and no logging, in the flyover's sources`() {
        val sources = sourceDir().listFiles { file -> file.extension == "kt" }.orEmpty()
        assertTrue("the flyover sources were found", sources.isNotEmpty())
        // Comments may say these words; only code is checked.
        val code =
            sources
                .flatMap { it.readLines() }
                .filterNot { line -> line.trim().let { it.startsWith("*") || it.startsWith("//") || it.startsWith("/**") } }
                .joinToString("\n")
        val forbidden =
            listOf(
                "addJavascriptInterface",
                "evaluateJavascript",
                "javascript:",
                "setWebContentsDebuggingEnabled",
                "Log.",
                "println",
            )
        forbidden.forEach { assertFalse("`$it` is not allowed in the flyover", code.contains(it)) }
    }
}
