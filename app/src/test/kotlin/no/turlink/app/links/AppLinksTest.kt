package no.turlink.app.links

import no.turlink.app.sharedText
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the app believes of an address that arrived in an intent from outside (R28): the table of what is accepted and, longer, of what
 * is not. The activity is exported, so any app, page or QR code can send anything.
 */
class AppLinksTest {
    private val code = "ExampleCode0000000000x"
    private val release = AppLinks.forBuild("https://turlink.no/api", debug = false)
    private val debug = AppLinks.forBuild("http://10.0.2.2:8140/api", debug = true)

    @Test
    fun `the site's own link opens the app, with or without a language, a query or a fragment`() {
        listOf(
            "https://turlink.no/t/$code",
            "https://turlink.no/nn/t/$code",
            "https://turlink.no/en/t/$code",
            "https://turlink.no/es/t/$code",
            "https://TURLINK.NO/t/$code",
            "https://turlink.no/t/$code?utm=x",
            "https://turlink.no/t/$code#walk",
        ).forEach { assertEquals(it, code, release.codeOf(it)) }
    }

    @Test
    fun `every other address is refused`() {
        val refused =
            listOf(
                // not https
                "http://turlink.no/t/$code",
                "turlink://t/$code",
                "javascript:alert(1)//turlink.no/t/$code",
                "content://turlink.no/t/$code",
                "file:///t/$code",
                "intent://turlink.no/t/$code#Intent;scheme=https;end",
                // another host, or one that looks like ours
                "https://evil.example/t/$code",
                "https://turlink.no.evil.example/t/$code",
                "https://evil.example/turlink.no/t/$code",
                "https://xturlink.no/t/$code",
                "https://www.turlink.no/t/$code",
                "https://turlink.no@evil.example/t/$code",
                "https://user@turlink.no/t/$code",
                "https://user:pw@turlink.no/t/$code",
                "https://turlink.no:8443/t/$code",
                "https://turlink.no:80/t/$code",
                "https://turlink.no:443/t/$code",
                "https://turlink.no%2eevil.example/t/$code",
                "https://turlink.no\\@evil.example/t/$code",
                // not the link's path
                "https://turlink.no/t/",
                "https://turlink.no/t",
                "https://turlink.no/",
                "https://turlink.no/map",
                "https://turlink.no/trips/5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10",
                "https://turlink.no/t/$code/",
                "https://turlink.no/t/$code/extra",
                "https://turlink.no/t/$code/gpx",
                "https://turlink.no//t/$code",
                "https://turlink.no/x/t/$code",
                "https://turlink.no/fr/t/$code",
                "https://turlink.no/NN/t/$code",
                "https://turlink.no/t/../t/$code",
                "https://turlink.no/t/%2e%2e/t/$code",
                "https://turlink.no/T/$code",
                // not a code
                "https://turlink.no/t/${code.dropLast(1)}",
                "https://turlink.no/t/${code}x",
                "https://turlink.no/t/${code.dropLast(1)}-",
                "https://turlink.no/t/${code.dropLast(1)}_",
                "https://turlink.no/t/${code.dropLast(3)}%41bc",
                "https://turlink.no/t/${code.dropLast(2)}å1",
                "https://turlink.no/t/${code.dropLast(1)}\n",
                "https://turlink.no/t/${code.dropLast(1)} ",
                // not an address
                "",
                "   ",
                "not a url",
                "https://",
                "https:///t/$code",
                "https://turlink.no/t/$code\u0000",
                "https://turlink.no/t/$code\r\nHost: evil.example",
            )
        refused.forEach { assertNull("refused: ${it.replace("\n", "\\n").replace("\r", "\\r")}", release.codeOf(it)) }
        assertNull(release.codeOf(null))
    }

    @Test
    fun `the site's map opens the app, with or without a language, a query or a fragment`() {
        listOf(
            "https://turlink.no/kart",
            "https://turlink.no/nn/kart",
            "https://turlink.no/en/kart#14.2/61.5/8.8",
            "https://turlink.no/es/kart?utm=x#find",
            "https://TURLINK.NO/kart#",
            // The address before the move: links, mails and exported files keep it for good.
            "https://turlink.no/map",
            "https://turlink.no/nn/map",
            "https://turlink.no/en/map#14.2/61.5/8.8",
            "https://turlink.no/es/map?utm=x#find",
        ).forEach { assertNotNull(it, release.viewOf(it)) }
        assertEquals(14.2, release.viewOf("https://turlink.no/kart#14.2/61.5/8.8")?.view?.zoom)
        assertEquals(14.2, release.viewOf("https://turlink.no/map#14.2/61.5/8.8")?.view?.zoom)
        assertEquals("a query is no fragment", null, release.viewOf("https://turlink.no/kart?14.2/61.5/8.8")?.view)
    }

    /** A made-up route, as the button of the mail "Your route is live" names it. */
    private val route = "0192e0a0-1111-7222-8333-0123456789ab"

    private fun mailed(address: String) = release.viewOf("https://turlink.no$address")

    @Test
    fun `the button of a mail names its route in the query, in any language`() {
        listOf(
            "/kart?r=$route",
            "/nn/kart?r=$route",
            "/map?r=$route",
            "/nn/map?r=$route",
            "/es/map?r=${route.uppercase()}",
            "/map?utm_source=mail&r=$route&utm_medium=x",
            "/map?r=$route#",
            "/map?r=$route#satellite",
        ).forEach { assertEquals(it, ViewLink(route = route), mailed(it)) }
        assertEquals(ViewLink(route = route), debug.viewOf("http://10.0.2.2:8140/map?r=$route"))
    }

    /** The addresses of the newer mails, with the view that shows the whole route: the website's `tests/fixtures/map-links.json`. */
    @Test
    fun `the button of a newer mail names its route and the view that shows it`() {
        val links = JSONArray(sharedText("map-links.json"))
        assertTrue(links.length() > 0)
        for (at in 0 until links.length()) {
            val link = links.getJSONObject(at).getString("link")
            val route = links.getJSONObject(at).getString("route")
            val (zoom, lat, lon) =
                link
                    .substringAfter('#')
                    .substringBefore('&')
                    .split('/')
                    .map(String::toDouble)
            for (address in listOf(link, "/nn$link")) {
                assertEquals(address, ViewLink(view = LinkedView(zoom, lat, lon, route = route)), mailed(address))
            }
        }
    }

    @Test
    fun `a query that does not name exactly one route names none, and the map opens`() {
        listOf(
            "/map",
            "/map?r=",
            "/map?r=$route&r=$route",
            "/map?r=${route.drop(1)}",
            "/map?r=${route}0",
            "/map?r=$route/line",
            "/map?r=${route.replace('0', 'g')}",
            "/map?r=${route.replace("-", "%2D")}",
            "/map?R=$route",
            "/map?for=$route",
            "/map#?r=$route",
        ).forEach { assertEquals(it, ViewLink(), mailed(it)) }
    }

    @Test
    fun `a view, a walk or the finder in the fragment goes before a route in the query`() {
        val walk = "ExampleCode0000000000x"
        assertEquals(ViewLink.read("14.2/61.5/8.8"), mailed("/map?r=$route#14.2/61.5/8.8"))
        assertEquals(ViewLink(walk = walk), mailed("/map?r=$route#walk=$walk"))
        assertEquals(ViewLink(find = true), mailed("/map?r=$route#find"))
        assertNull("a route on the site's other pages opens nothing", mailed("/ruter?r=$route"))
    }

    @Test
    fun `what only looks like the site's map is refused`() {
        val fragment = "#14.2/61.5/8.8"
        listOf(
            "http://turlink.no/map$fragment",
            "https://turlink.no.evil.example/map$fragment",
            "https://turlink.no@evil.example/map$fragment",
            "https://turlink.no:8443/map$fragment",
            "https://turlink.no/map/$fragment",
            "https://turlink.no/map/x$fragment",
            "https://turlink.no/maps$fragment",
            "https://turlink.no/fr/map$fragment",
            "https://turlink.no//map$fragment",
            "https://turlink.no/MAP$fragment",
            "https://turlink.no/x/map$fragment",
            "https://turlink.no/trips/map$fragment",
            "https://turlink.no/kart/$fragment",
            "https://turlink.no/kart/radar$fragment",
            "https://turlink.no/karts$fragment",
            "https://turlink.no/fr/kart$fragment",
            "turlink://map$fragment",
            "https://turlink.no/map#14.2/61.5/8.8 ",
            "https://turlink.no/map#walk=ExampleCode0000000000x\n",
            "https://turlink.no/map#" + "a".repeat(300),
        ).forEach { assertNull("refused: $it", release.viewOf(it)) }
        assertNull(release.viewOf(null))
        assertNull("a release build refuses the debug address", release.viewOf("http://10.0.2.2:8140/map"))
        assertNotNull(debug.viewOf("http://10.0.2.2:8140/map$fragment"))
    }

    @Test
    fun `a release build never accepts the address a debug build is configured against`() {
        assertNull(release.codeOf("http://10.0.2.2:8140/t/$code"))
        assertNull(release.codeOf("https://10.0.2.2:8140/t/$code"))
    }

    @Test
    fun `a debug build accepts the configured address as well, exactly, and still the site's own`() {
        assertEquals(code, debug.codeOf("http://10.0.2.2:8140/t/$code"))
        assertEquals(code, debug.codeOf("https://turlink.no/t/$code"))
        assertNull("another port", debug.codeOf("http://10.0.2.2:9999/t/$code"))
        assertNull("another host", debug.codeOf("http://10.0.2.3:8140/t/$code"))
        assertNull("the configured host over https is not the configured address", debug.codeOf("https://10.0.2.2:8140/t/$code"))
        assertNull("the api path is not a link", debug.codeOf("http://10.0.2.2:8140/api/shared/$code"))
        assertNull("no user info", debug.codeOf("http://user@10.0.2.2:8140/t/$code"))
    }

    @Test
    fun `a debug build with a base address that is not a url accepts only the site's`() {
        val odd = AppLinks.forBuild("not a url", debug = true)
        assertEquals(code, odd.codeOf("https://turlink.no/t/$code"))
        assertNull(odd.codeOf("http://not/t/$code"))
    }

    @Test
    fun `the code's shape is one rule`() {
        assertEquals(true, AppLinks.CODE.matches(code))
        assertEquals(false, AppLinks.CODE.matches("$code\n"))
        assertEquals(false, AppLinks.CODE.matches("short"))
    }
}
