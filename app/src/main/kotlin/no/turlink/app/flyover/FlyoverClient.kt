package no.turlink.app.flyover

import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/**
 * The flyover's web view client: it keeps the view on [policy]'s site and tells the screen whether the page came. **Nothing is opened
 * outside the view**: a navigation the policy refuses is dropped, not handed to a browser or another app, and a request that comes
 * through [shouldInterceptRequest] and that the policy refuses is answered with an empty `403`. That hook sees the page's loads and
 * `fetch`/XHR requests, **not every kind of connection** (a WebSocket or WebRTC does not pass through it, and the web view has no way to
 * set a content security policy or a referrer policy from here), so it is defence in depth on top of a page that asks for no other host,
 * not a sandbox. A certificate that does not verify ends the page, always. Nothing here logs: an address holds a code.
 */
class FlyoverClient(
    private val policy: FlyoverPolicy,
    private val onLoaded: () -> Unit,
    private val onFailed: () -> Unit,
    private val onGone: (WebView) -> Unit,
) : WebViewClient() {
    /** `true` is "handled": the view does not go there. */
    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean = !policy.allowsNavigation(request.url.toString())

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = if (policy.allowsResource(request.url.toString())) null else refusal()

    override fun onPageStarted(
        view: WebView,
        url: String?,
        favicon: Bitmap?,
    ) {
        // A page that began on an address the policy does not allow (a redirect that slipped past) is not shown.
        if (!policy.allowsNavigation(url)) onFailed()
    }

    override fun onPageFinished(
        view: WebView,
        url: String?,
    ) {
        if (policy.allowsNavigation(url)) onLoaded()
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (request.isForMainFrame) onFailed()
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        // A dead code is a `404` of the page itself: the same failed state, not a blank view.
        if (request.isForMainFrame && errorResponse.statusCode >= HTTP_ERROR) onFailed()
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError,
    ) {
        handler.cancel()
        onFailed()
    }

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail,
    ): Boolean {
        // The page's process died or was killed: the app does not go with it. The view is dead, so the screen takes it out and destroys
        // it at once (it must not be asked to go back, stop or clear), and shows the failed state with a new view for Retry.
        onGone(view)
        return true
    }

    private fun refusal() =
        WebResourceResponse("text/plain", "utf-8", FORBIDDEN, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private companion object {
        const val HTTP_ERROR = 400
        const val FORBIDDEN = 403
    }
}
