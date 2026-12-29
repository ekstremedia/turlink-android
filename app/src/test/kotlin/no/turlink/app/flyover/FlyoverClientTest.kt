package no.turlink.app.flyover

import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.ByteArrayInputStream

/** Records what a certificate error's handler was told: a real one cannot be made by a test, and it must be `cancel`, never `proceed`. */
@Implements(SslErrorHandler::class)
class RecordingSslErrorHandler {
    @Implementation
    fun cancel() {
        cancelled++
    }

    @Implementation
    fun proceed() {
        proceeded++
    }

    companion object {
        var cancelled = 0
        var proceeded = 0
    }
}

/**
 * The flyover's web view client (R32): a navigation the policy refuses never goes anywhere (nor to a browser), a request it refuses is
 * answered with an empty `403`, and a page that does not come, a dead code or a bad certificate is the one failed state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RecordingSslErrorHandler::class])
class FlyoverClientTest {
    private val code = "ExampleCode0000000000x"
    private val view = WebView(ApplicationProvider.getApplicationContext())
    private var loaded = 0
    private var failed = 0
    private val gone = mutableListOf<WebView>()
    private val client = FlyoverClient(FlyoverPolicy("https://turlink.no"), { loaded++ }, { failed++ }, { gone += it })

    private fun request(
        url: String,
        main: Boolean = true,
    ) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)

        override fun isForMainFrame() = main

        override fun isRedirect() = false

        override fun hasGesture() = false

        override fun getMethod() = "GET"

        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    @Test
    fun `a navigation to the site's trip page goes on, and every other is dropped and opens nothing`() {
        assertFalse(client.shouldOverrideUrlLoading(view, request("https://turlink.no/t/$code")))
        assertTrue(client.shouldOverrideUrlLoading(view, request("https://turlink.no/map#walk=$code")))
        assertTrue(client.shouldOverrideUrlLoading(view, request("https://evil.example/t/$code")))
        assertTrue(client.shouldOverrideUrlLoading(view, request("intent://turlink.no/t/$code#Intent;scheme=https;end")))
        assertTrue(client.shouldOverrideUrlLoading(view, request("market://details?id=x")))
    }

    @Test
    fun `a request for another host is answered with an empty 403 and the site's own goes through`() {
        assertNull(client.shouldInterceptRequest(view, request("https://turlink.no/build/assets/trip-view.js", main = false)))
        val refused = client.shouldInterceptRequest(view, request("https://server.arcgisonline.com/tile/1/2/3", main = false))
        assertNotNull(refused)
        assertEquals(403, refused?.statusCode)
        assertEquals(0, refused?.data?.available())
    }

    @Test
    fun `a page that finished on the site is loaded, and one that began elsewhere failed`() {
        client.onPageFinished(view, "https://turlink.no/t/$code")
        assertEquals(1, loaded)
        client.onPageFinished(view, "https://evil.example/t/$code")
        assertEquals("an address that is not the site's is never 'loaded'", 1, loaded)
        client.onPageStarted(view, "https://evil.example/t/$code", null)
        assertEquals(1, failed)
    }

    @Test
    fun `a page process that died hands the dead view to the screen to be dropped, and the app goes on`() {
        val detail =
            object : RenderProcessGoneDetail() {
                override fun didCrash() = true

                override fun rendererPriorityAtExit() = 0
            }
        assertTrue("handled: the app is not taken down with the page", client.onRenderProcessGone(view, detail))
        // The dead view is the screen's to remove and destroy at once (it must not be asked to go back or clear its history).
        assertEquals(listOf(view), gone)
    }

    @Test
    fun `a certificate that does not verify is cancelled, never let through, and the page failed`() {
        RecordingSslErrorHandler.cancelled = 0
        RecordingSslErrorHandler.proceeded = 0
        // The handler's constructor is package-private: the class is made by reflection and its two calls are recorded by a shadow.
        val constructor = SslErrorHandler::class.java.getDeclaredConstructor()
        constructor.isAccessible = true
        val handler = constructor.newInstance()

        @Suppress("DEPRECATION")
        val certificate = SslCertificate("turlink.no", "nobody", "2020-01-01", "2030-01-01")
        client.onReceivedSslError(view, handler, SslError(SslError.SSL_UNTRUSTED, certificate, "https://turlink.no/t/$code"))
        assertEquals(1, RecordingSslErrorHandler.cancelled)
        assertEquals(0, RecordingSslErrorHandler.proceeded)
        assertEquals(1, failed)
    }

    @Test
    fun `a dead code is the failed state, and a missing sub-resource is not`() {
        fun answer(status: Int) = WebResourceResponse("text/html", "utf-8", status, "x", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        client.onReceivedHttpError(view, request("https://turlink.no/t/$code"), answer(404))
        assertEquals("the page itself is a 404: failed", 1, failed)
        client.onReceivedHttpError(view, request("https://turlink.no/build/a.js", main = false), answer(404))
        assertEquals("a script of the page that is missing does not end the page", 1, failed)
        client.onReceivedHttpError(view, request("https://turlink.no/t/$code"), answer(200))
        assertEquals("a success is not an error", 1, failed)
    }
}
