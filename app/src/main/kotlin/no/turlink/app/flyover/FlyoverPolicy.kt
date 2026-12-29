package no.turlink.app.flyover

import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import no.turlink.app.links.AppLinks

/**
 * What the 3D flyover's web view may load (decision 32, R32): the trip page of **our own site** and what that page itself fetches, and
 * nothing else. The page needs no other host (its map style, tiles, fonts and script are ours; the satellite layer is not in the trip
 * view), so any request elsewhere **that the web view lets the client see** is refused, not allowed "just this once" (the client's hook
 * does not cover a WebSocket or WebRTC: see [FlyoverClient]). An address is cut by the same strict reader the app's links
 * are ([AppLinks.split]), so a lookalike host, user info, a backslash or an encoded dot never passes for ours.
 */
class FlyoverPolicy(
    siteRoot: String,
) {
    private val root = siteRoot.trimEnd('/')
    private val origin = AppLinks.split(root)?.origin

    /** The page of a share code in the person's language, or null when it is not a code: a code is never put in an address unchecked. */
    fun pageUrl(
        code: String,
        language: String,
    ): String? {
        if (origin == null || !AppLinks.CODE.matches(code)) return null
        val prefix = if (language in LANGUAGES) "/$language" else ""
        return "$root$prefix/t/$code"
    }

    /** Whether the web view may **navigate** to [url]: only a trip page of the site, `/t/{code}` with or without a language. */
    fun allowsNavigation(url: String?): Boolean {
        val address = AppLinks.split(url) ?: return false
        return address.origin == origin && PAGE.matches(address.path)
    }

    /** Whether the page may **fetch** [url] (script, style, tile, font, `fetch`): the site's own origin, a `blob:` it made, or inline `data:`. */
    fun allowsResource(url: String?): Boolean {
        if (url == null) return false
        if (url.startsWith("data:") && url.none { it.code < SPACE }) return true
        // A blob's address is `blob:` and the origin that made it: it counts only when that origin is ours.
        val address = AppLinks.split(if (url.startsWith("blob:")) url.removePrefix("blob:") else url) ?: return false
        return address.origin == origin
    }

    private companion object {
        /** The site's other languages: the default (Bokmål) has no prefix. */
        val LANGUAGES = setOf("nn", "en", "es")

        val PAGE = Regex("\\A/(?:(?:nn|en|es)/)?t/[A-Za-z0-9]{22}\\z")

        const val SPACE = 0x20
    }
}

/** The web view's settings and its end of life: the single place that decides what the flyover's web view may do. */
object FlyoverSettings {
    /** Sets the view up. Called once, before the first load. Script is on (the trip page is an app); every way into the phone is shut. */
    @Suppress("DEPRECATION")
    fun apply(view: WebView) {
        val settings = view.settings
        settings.javaScriptEnabled = true
        // The page's own storage (the theme, the map's state) lives until the screen closes, and is emptied then.
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.allowFileAccessFromFileURLs = false
        settings.allowUniversalAccessFromFileURLs = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.saveFormData = false
        settings.setGeolocationEnabled(false)
        settings.safeBrowsingEnabled = true
        // A page that is asked for again each time: nothing of a share stays in the browser's cache after it.
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        // No cookie, the page's own or a third party's: the page needs none, and an account's session is never put in this view.
        CookieManager.getInstance().setAcceptCookie(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    }

    /**
     * A view whose page process died (`onRenderProcessGone`): the platform says the view is unusable and must be removed and destroyed,
     * so nothing else is asked of it (no stop, history or cache calls). What the page left in the shared stores goes as in [teardown].
     */
    fun discard(view: WebView) {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies(null)
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    /** Empties everything the page left behind (cache, storage, cookies, history) and frees the view. Called when the screen closes. */
    fun teardown(view: WebView) {
        view.stopLoading()
        view.clearHistory()
        view.clearCache(true)
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }
}
