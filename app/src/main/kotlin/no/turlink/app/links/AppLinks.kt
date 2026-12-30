package no.turlink.app.links

import no.turlink.app.network.ApiEndpoint
import java.net.URI

/**
 * The links of the site that open the app, `https://turlink.no/t/{code}` (R28) and `https://turlink.no/kart#…`, taken from an
 * intent that **anyone can send**: the activity is exported. Only the data address is read, never an extra, and it is believed only when
 * every part of it is the site's own: the scheme, the host exactly (no user info, no port the origin has not), a path that is exactly
 * `/t/{code}` with a code of the right shape, or exactly `/kart` or `/map` (the map's
 * address before it moved, which old mails and shared links keep), each with an optional `/nn`, `/en`, `/es` before it. A query is ignored,
 * save for the route that a mail names on the map ([viewOf]), and so is the fragment of a share link. The address is parsed here by hand,
 * not with a URI class, so that nothing a lenient parser would forgive (a backslash, a space, an encoded dot) gets through.
 */
class AppLinks(
    private val origins: Set<Origin>,
) {
    /** A place a link may come from: scheme, host and port as written (a port of -1 is none). */
    data class Origin(
        val scheme: String,
        val host: String,
        val port: Int = -1,
    )

    /** The share code a [data] address carries, or null for anything that is not exactly the site's own `/t/{code}` link. */
    fun codeOf(data: String?): String? {
        val address = split(data) ?: return null
        if (address.origin !in origins) return null
        return PATH.matchEntire(address.path)?.groupValues?.get(1)
    }

    /**
     * What the fragment of a [data] address says, or null for anything that is not the site's own map. Where it names no view, no walk
     * and not the finder, the query may name one public route as `r=` and its UUID: that is the address in the mails about a walker's route.
     */
    fun viewOf(data: String?): ViewLink? {
        val address = split(data) ?: return null
        if (address.origin !in origins || !MAP_PATH.matches(address.path)) return null
        val link = ViewLink.read(data.orEmpty().substringAfter('#', ""))
        return if (link == ViewLink()) ViewLink(route = routeOf(data.orEmpty())) else link
    }

    /** The route of a query's one `r=`; null for none, for two, and for what is no UUID. */
    private fun routeOf(data: String): String? =
        data
            .substringBefore('#')
            .substringAfter('?', "")
            .split('&')
            .singleOrNull { it.startsWith("r=") }
            ?.removePrefix("r=")
            ?.takeIf(ViewLink.UUID_SHAPE::matches)
            ?.lowercase()

    /** An address cut into the origin it is from and its path; the query and the fragment are dropped. */
    data class Address(
        val origin: Origin,
        val path: String,
    )

    companion object {
        /**
         * Cuts an address into its origin and path, strictly: plain printable ASCII and nothing else (no control character, space,
         * newline, backslash or letter outside it), `scheme://host[:port]/path`, no user info, a port of digits only. Null for
         * anything else. Shared by the links the app opens and the addresses its web view may load, so they agree on what an address is.
         */
        fun split(data: String?): Address? {
            if (data == null || data.length > MAX_LENGTH) return null
            if (data.any { it.code <= SPACE || it.code >= DELETE || it == '\\' }) return null
            val parts = ADDRESS.matchEntire(data) ?: return null
            val (scheme, authority, path) = parts.destructured
            if ('@' in authority) return null
            val host = authority.substringBefore(':').lowercase()
            val port =
                if (':' in authority) {
                    authority
                        .substringAfter(':')
                        .takeIf { it.isNotEmpty() && it.length <= PORT_DIGITS && it.all(Char::isDigit) }
                        ?.toInt() ?: return null
                } else {
                    -1
                }
            return Address(Origin(scheme.lowercase(), host, port), path)
        }

        /** A share code: 22 letters and digits (`docs/app-api.md`, "A share"). */
        val CODE = Regex("\\A[A-Za-z0-9]{22}\\z")

        /** The one place the product's links are from. */
        val PRODUCTION = Origin("https", "turlink.no")

        private const val MAX_LENGTH = 300
        private const val SPACE = 0x20
        private const val DELETE = 0x7f
        private const val PORT_DIGITS = 5

        /** `scheme://authority/path`, with the query and the fragment cut off. */
        private val ADDRESS = Regex("\\A([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(/[^?#]*)?(?:\\?[^#]*)?(?:#.*)?\\z")

        /** The link's path as the site's pages have it, and only that. */
        private val PATH = Regex("\\A/(?:(?:nn|en|es)/)?t/([A-Za-z0-9]{22})\\z")

        /** The map's path, new or old, and only that: no slash after it, nothing under it. */
        private val MAP_PATH = Regex("\\A(?:/(?:nn|en|es))?/(?:kart|map)\\z")

        /** The links this build accepts: the site's, and in a debug build the address the app is configured against. */
        fun forBuild(
            apiBaseUrl: String,
            debug: Boolean,
        ): AppLinks {
            val configured =
                if (debug) {
                    try {
                        val uri = URI(ApiEndpoint.siteRoot(apiBaseUrl))
                        Origin(uri.scheme.lowercase(), uri.host.lowercase(), uri.port)
                    } catch (_: Exception) {
                        // A base address that is not an address adds nothing: only the site's own links open the app.
                        null
                    }
                } else {
                    null
                }
            return AppLinks(setOfNotNull(PRODUCTION, configured))
        }
    }
}
