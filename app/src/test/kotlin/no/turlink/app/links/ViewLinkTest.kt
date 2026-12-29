package no.turlink.app.links

import no.turlink.app.map.MapDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The fragment of a `/map` address, the same on both clients: the cases of the website's `tests/unit/view-link.test.ts`, on
 * made-up places. What the app does not have (3D's fifth number) is read and never written.
 */
class ViewLinkTest {
    private val routeUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val walkCode = "AbCdEfGhIjKlMnOpQrStUv"

    private fun view(fragment: String) = ViewLink.read(fragment).view

    @Test
    fun `a camera of three, four or five numbers is read, with the format's own defaults`() {
        assertEquals(LinkedView(14.2, 61.5, 8.8), view("#14.2/61.5/8.8"))
        assertEquals(LinkedView(14.2, 61.5, 8.8), view("14.2/61.5/8.8"))
        assertEquals(30.0, view("#14.2/61.5/8.8/30")?.bearing)
        assertEquals(-45.5, view("#14.2/61.5/8.8/-45.5")?.bearing)
        // The fifth number is the web's 3D: the view is read, and opens flat here.
        assertEquals(LinkedView(14.2, 61.5, 8.8, 30.0), view("#14.2/61.5/8.8/30/45"))
        assertEquals(
            LinkedView(
                14.2,
                61.5,
                8.8,
                30.0,
                satellite = true,
                details = MapDetails(paths = true, contours = false, huts = false, peaks = false),
                route = routeUuid,
            ),
            view("#14.2/61.5/8.8/30/45&satellite&paths&-contours&-huts&-peaks&r=${ViewLink.encodeRouteId(routeUuid)}"),
        )
        assertEquals(LinkedView(14.2, 61.5, 8.8), view("#14.2/61.5/8.8&outdoor&contours&huts&peaks&-paths"))
        // The format's defaults are the web's, and not what the app starts with (its contour lines are off).
        assertEquals(MapDetails(paths = false, contours = true, huts = true, peaks = true), view("#14.2/61.5/8.8")?.details)
        assertEquals("#14.2/61.5/8.8", ViewLink.write(LinkedView(14.2, 61.5, 8.8, details = MapDetails(contours = true))))
        assertEquals("#14.2/61.5/8.8&-contours", ViewLink.write(LinkedView(14.2, 61.5, 8.8, details = MapDetails())))
    }

    @Test
    fun `a broken camera is no view, and only the first camera is looked at`() {
        listOf(
            "",
            "#",
            "#garbage",
            "#14.2/61.5",
            "#14.2/61.5/8.8/0/0/0",
            "#NaN/61.5/8.8",
            "#14.2/abc/8.8",
            "#14.2//8.8",
            "#14.2/Infinity/8.8",
            "#0x10/61.5/8.8",
            "#1e1/61.5/8.8",
            "#14.2/61.5/8.8/0/NaN",
            "#14.2/61.5/8.8/0/86",
            "#23/61.5/8.8",
            "#14.2/90.1/8.8",
            "#14.2/61.5/-180.1",
            "#14.2/61.5/999&10/60/10",
            "#${"9".repeat(200)}/61.5/8.8",
        ).forEach { assertNull(it, view(it)) }
    }

    @Test
    fun `unknown words are ignored, and walk and find are words of their own`() {
        assertEquals(
            LinkedView(14.2, 61.5, 8.8, satellite = true, details = MapDetails(paths = true, contours = true)),
            view("#14.2/61.5/8.8&weather&satellite&-future&x=1/2&paths"),
        )
        assertEquals(ViewLink(walk = walkCode), ViewLink.read("#walk=$walkCode"))
        assertEquals(ViewLink(find = true), ViewLink.read("#find"))
        assertEquals(ViewLink(), ViewLink.read("#walk=too-short"))
        assertEquals(ViewLink(), ViewLink.read("#walk=${walkCode}x"))
        assertEquals(ViewLink(walk = walkCode, find = true), ViewLink.read("#14.2/61.5/999&walk=$walkCode&find"))
        assertNull(view("#14.2/61.5/8.8&r=short")?.route)
    }

    @Test
    fun `a view is written to half a pixel, with nothing that is the format's default`() {
        assertEquals(1, ViewLink.coordinatePrecision(0.0))
        assertEquals(2, ViewLink.coordinatePrecision(5.0))
        assertEquals(4, ViewLink.coordinatePrecision(10.0))
        assertEquals(5, ViewLink.coordinatePrecision(14.2))
        assertEquals(6, ViewLink.coordinatePrecision(18.0))
        assertEquals(7, ViewLink.coordinatePrecision(20.0))
        val place = LinkedView(0.0, 61.54321, 8.87654)
        assertEquals("#0/61.5/8.9", ViewLink.write(place))
        assertEquals("#5/61.54/8.88", ViewLink.write(place.copy(zoom = 5.0)))
        assertEquals("#14.24/61.54321/8.87654", ViewLink.write(place.copy(zoom = 14.236)))
        assertEquals("#14.2/61.5/8", ViewLink.write(LinkedView(14.2001, 61.500001, 8.000001)))
        assertEquals("#14/0/0", ViewLink.write(LinkedView(14.0, -0.000001, 0.0)))
        assertEquals("#22/90/-180", ViewLink.write(LinkedView(30.0, 95.0, -200.0)))
    }

    @Test
    fun `a bearing is written within a half turn, and left out when north is up`() {
        fun written(bearing: Double) = ViewLink.write(LinkedView(14.0, 61.5, 8.8, bearing))
        assertEquals("#14/61.5/8.8/30.5", written(30.46))
        assertEquals("#14/61.5/8.8", written(359.96))
        assertEquals("#14/61.5/8.8/180", written(-180.0))
        assertEquals("#14/61.5/8.8/-90", written(270.0))
    }

    @Test
    fun `the layers, the details and the route are words, and never a fifth number`() {
        val view =
            LinkedView(
                14.2,
                61.5,
                8.8,
                30.0,
                satellite = true,
                details = MapDetails(paths = true, contours = false, huts = false, peaks = false),
                route = routeUuid,
            )
        val written = ViewLink.write(view)
        assertEquals("#14.2/61.5/8.8/30&satellite&paths&-contours&-huts&-peaks&r=${ViewLink.encodeRouteId(routeUuid)}", written)
        assertEquals(ViewLink(view), ViewLink.read(written))
        assertEquals("#14.2/61.5/8.8", ViewLink.write(LinkedView(14.2, 61.5, 8.8, route = "link-0123456789abcdef")))
    }

    @Test
    fun `a route's id is 22 characters of base 62, and nothing past 128 bits`() {
        val max = "ffffffff-ffff-ffff-ffff-ffffffffffff"
        assertEquals("7n42DGM5Tflk9n8mt7Fhc7", ViewLink.encodeRouteId(max))
        assertEquals(max, ViewLink.decodeRouteId("7n42DGM5Tflk9n8mt7Fhc7"))
        assertNull(ViewLink.decodeRouteId("7n42DGM5Tflk9n8mt7Fhc8"))
        assertNull(ViewLink.decodeRouteId("z".repeat(22)))
        assertNull(ViewLink.decodeRouteId("0".repeat(21)))
        assertNull(ViewLink.decodeRouteId("0".repeat(21) + "-"))
        val zero = "00000000-0000-0000-0000-000000000000"
        assertEquals("0".repeat(22), ViewLink.encodeRouteId(zero))
        assertEquals(zero, ViewLink.decodeRouteId("0".repeat(22)))
        assertEquals(routeUuid, ViewLink.decodeRouteId(ViewLink.encodeRouteId(routeUuid.uppercase()).orEmpty()))
        assertNull(ViewLink.encodeRouteId("not-a-uuid"))
    }
}
