package no.turlink.app.network

import java.net.URI

/**
 * Derives public site links from the configured TurLink API base URL.
 */
object ApiEndpoint {
    /**
     * Strips trailing slashes and ensures a clean API base URL (for example `https://turlink.no/api`).
     */
    fun normalizeApiBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "API base URL must start with http:// or https://"
        }
        return trimmed
    }

    /**
     * The site's page for a forgotten password (`docs/passkeys.md`: `/api` has no route for it) in [language], one of the site's four;
     * its addresses without a language are the Bokmål ones.
     */
    fun passwordResetUrl(
        rawApiBaseUrl: String,
        language: String = "nb",
    ): String = sitePage(rawApiBaseUrl, language, "/glemt-passord")

    /**
     * The site's "Edit profile", where the password is changed (`/api` has no route for it). Nothing of the account is in the
     * address: the browser's own login is what the site goes by.
     */
    fun profileEditUrl(
        rawApiBaseUrl: String,
        language: String = "nb",
    ): String = sitePage(rawApiBaseUrl, language, "/profil/rediger")

    /** The terms the person is asked to accept when registering. */
    fun termsUrl(
        rawApiBaseUrl: String,
        language: String,
    ): String = sitePage(rawApiBaseUrl, language, "/vilkar")

    /** The privacy notice in the same language as the terms. */
    fun privacyUrl(
        rawApiBaseUrl: String,
        language: String,
    ): String = sitePage(rawApiBaseUrl, language, "/personvern")

    /** The site's About page (`/om`) in [language]: what the menu's About opens. */
    fun aboutUrl(
        rawApiBaseUrl: String,
        language: String,
    ): String = sitePage(rawApiBaseUrl, language, "/om")

    /** The site's map in [language] with a view's [fragment] (`links/ViewLink.kt`): what Share this view hands out. */
    fun mapUrl(
        rawApiBaseUrl: String,
        language: String,
        fragment: String,
    ): String = sitePage(rawApiBaseUrl, language, "/kart") + fragment

    /** The site's GPX tool in [language]; [draw] starts a new route there, as the web's Draw route does (decision 4). */
    fun gpxUrl(
        rawApiBaseUrl: String,
        language: String,
        draw: Boolean,
    ): String = sitePage(rawApiBaseUrl, language, "/rediger-kart") + if (draw) "#draw" else ""

    private fun sitePage(
        rawApiBaseUrl: String,
        language: String,
        path: String,
    ): String = siteRoot(rawApiBaseUrl) + (if (language == "nb") "" else "/$language") + path

    /** The site's root without a trailing slash: the API base URL without its `/api`. */
    fun siteRoot(rawApiBaseUrl: String): String {
        val normalized = normalizeApiBaseUrl(rawApiBaseUrl)
        val uri = URI(normalized)
        val scheme = requireNotNull(uri.scheme) { "Missing API URL scheme" }
        val authority = requireNotNull(uri.rawAuthority) { "Missing API URL host" }
        val basePath =
            (uri.rawPath ?: "")
                .trimEnd('/')
                .removeSuffix("/api")
        return "$scheme://$authority$basePath"
    }
}
