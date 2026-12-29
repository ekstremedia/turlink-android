package no.turlink.app.flyover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the flyover's web view may open and fetch: our own site's trip page and what it needs, and nothing else (R32). */
class FlyoverPolicyTest {
    private val code = "ExampleCode0000000000x"
    private val site = FlyoverPolicy("https://turlink.no")
    private val debug = FlyoverPolicy("http://10.0.2.2:8140")

    @Test
    fun `the page is the trip page in the person's language`() {
        assertEquals("https://turlink.no/t/$code", site.pageUrl(code, "nb"))
        assertEquals("https://turlink.no/nn/t/$code", site.pageUrl(code, "nn"))
        assertEquals("https://turlink.no/en/t/$code", site.pageUrl(code, "en"))
        assertEquals("https://turlink.no/es/t/$code", site.pageUrl(code, "es"))
        assertEquals("a language the site has not is the default", "https://turlink.no/t/$code", site.pageUrl(code, "fr"))
        assertEquals("http://10.0.2.2:8140/t/$code", debug.pageUrl(code, "nb"))
    }

    @Test
    fun `a code that is not a code makes no page, and a language cannot carry anything into the address`() {
        listOf("", "short", "$code/../x", "$code?x", "$code\n", code + "x").forEach { assertNull(it, site.pageUrl(it, "nb")) }
        assertEquals("https://turlink.no/t/$code", site.pageUrl(code, "../evil"))
        assertEquals("https://turlink.no/t/$code", site.pageUrl(code, "en/../../x"))
    }

    @Test
    fun `the page itself, in each language, may be navigated to and fetched`() {
        listOf("t", "nn/t", "en/t", "es/t").forEach {
            assertTrue("https://turlink.no/$it/$code", site.allowsNavigation("https://turlink.no/$it/$code"))
        }
        assertTrue(debug.allowsNavigation("http://10.0.2.2:8140/t/$code"))
    }

    @Test
    fun `no other page of the site is navigated to, so a link in the page cannot take the view to the map, a login or the API`() {
        listOf(
            "https://turlink.no/",
            "https://turlink.no/map",
            "https://turlink.no/login",
            "https://turlink.no/profile",
            "https://turlink.no/api/me",
            "https://turlink.no/t/",
            "https://turlink.no/t/short",
            "https://turlink.no/t/$code/extra",
            "https://turlink.no/map#walk=$code",
        ).forEach { assertFalse(it, site.allowsNavigation(it)) }
    }

    @Test
    fun `the page's own files and reads come from the site's origin`() {
        listOf(
            "https://turlink.no/build/assets/trip-view-abc123.js",
            "https://turlink.no/build/assets/app-abc123.css",
            "https://turlink.no/fonts/manrope-700.woff2",
            "https://turlink.no/api/shared/$code",
            "https://turlink.no/map/style.json",
            "https://turlink.no/tiles/basemap/5/16/9.mvt",
        ).forEach { assertTrue(it, site.allowsResource(it)) }
        assertTrue(debug.allowsResource("http://10.0.2.2:8140/build/assets/x.js"))
    }

    @Test
    fun `a blob the page made and an inline data address are fetched, another origin's blob is not`() {
        assertTrue(site.allowsResource("blob:https://turlink.no/5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"))
        assertTrue(site.allowsResource("data:image/png;base64,AAAA"))
        assertFalse(site.allowsResource("blob:https://evil.example/5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"))
        assertFalse("data is never a page to navigate to", site.allowsNavigation("data:text/html,<script>1</script>"))
    }

    @Test
    fun `every other origin is refused, for the page and for what it fetches, whatever it looks like`() {
        val refused =
            listOf(
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/5/9/16",
                "https://evil.example/t/$code",
                "https://turlink.no.evil.example/t/$code",
                "https://xturlink.no/t/$code",
                "https://www.turlink.no/t/$code",
                "https://turlink.no@evil.example/t/$code",
                "https://user:pw@turlink.no/t/$code",
                "https://turlink.no:8443/t/$code",
                "http://turlink.no/t/$code",
                "//evil.example/t/$code",
                "https:turlink.no/t/$code",
                "javascript:alert(1)",
                "file:///data/data/no.turlink.app/databases/turlink.db",
                "file:///android_asset/x.html",
                "content://no.turlink.app.provider/x",
                "intent://turlink.no/t/$code#Intent;scheme=https;end",
                "market://details?id=x",
                "ftp://turlink.no/t/$code",
                "wss://turlink.no/t/$code",
                "about:blank",
                "",
                "   ",
                "not a url",
                "https://",
                "https://turlink.no\\@evil.example/t/$code",
                "https://turlink.no%2eevil.example/t/$code",
            )
        refused.forEach {
            assertFalse("navigate: $it", site.allowsNavigation(it))
            assertFalse("fetch: $it", site.allowsResource(it))
        }
        assertFalse(site.allowsNavigation(null))
        assertFalse(site.allowsResource(null))
    }

    @Test
    fun `a debug build's own address does not open the release site, nor the release site's address the debug one`() {
        assertFalse(site.allowsResource("http://10.0.2.2:8140/build/x.js"))
        assertFalse(debug.allowsResource("https://turlink.no/build/x.js"))
        assertFalse(debug.allowsResource("http://10.0.2.2:9999/build/x.js"))
        assertFalse(debug.allowsResource("https://10.0.2.2:8140/build/x.js"))
    }
}
