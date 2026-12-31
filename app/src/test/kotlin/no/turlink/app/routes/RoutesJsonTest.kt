package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutesJsonTest {
    private fun page(change: JSONObject.() -> Unit) = RoutesJson.page(searchBody(listOf(routeBody("a", change))))

    @Test
    fun `a row is read whole`() {
        val row = page { put("follow", false).put("follow_reason", "catalogue.follow.network").put("shape", "network") }!!.rows.single()
        assertEquals("Rute a", row.summary.name)
        assertEquals(RouteShape.NETWORK, row.summary.shape)
        assertEquals("catalogue.follow.network", row.summary.followReason)
        assertEquals(LonLatPoint(10.15, 60.15), row.marker)
        assertEquals(listOf(listOf(0.0, 0.0, 240.0, 240.0)), row.drawing)
    }

    /** `follow` stays false with its reason, for a client that does not know the lines. This one follows them, and gives no reason. */
    @Test
    fun `a route that can be followed as its lines may be followed, in a list, a part and a favourite that is kept`() {
        val network: JSONObject.() -> Unit = {
            put("shape", "network").put("follow", false).put("follow_reason", "catalogue.follow.network").put("follow_lines", true)
        }
        val summary = page(network)!!.rows.single().summary
        assertTrue(summary.follow)
        assertNull(summary.followReason)
        assertEquals(summary, RoutesJson.summaryOf(RoutesJson.write(summary)))
        val parts =
            """[{"section":0,"shape":"unclear","length_m":900,"follow":false,"follow_reason":"catalogue.follow.unclear","follow_lines":true,
            "lines":[[[8.0,61.0],[8.01,61.0]]]},
            {"section":1,"shape":"network","length_m":900,"follow":false,"follow_reason":"catalogue.follow.too_long","lines":[]}]"""
        val (first, second) = RoutesJson.preview(previewBody(routeBody("a", network), sections = parts))!!.parts
        assertTrue(first.follow)
        assertNull(first.followReason)
        assertFalse(second.follow)
        assertEquals("catalogue.follow.too_long", second.followReason)
        // A line has one way through it: that is how it is followed, or not at all.
        assertFalse(
            page { put("follow", false).put("follow_lines", true) }!!
                .rows
                .single()
                .summary.follow,
        )
    }

    @Test
    fun `a walker's row has its own version and its line, and one of the catalogue has neither`() {
        val (near, away) =
            RoutesJson.page(searchBody(listOf(walkerBody("w1", version = "41"), walkerBody("w2", elsewhere = true), routeBody("a"))))!!.rows
        assertTrue(near.summary.byWalker)
        assertEquals("41", near.summary.communityRevision)
        assertEquals(listOf(LonLatPoint(10.1, 60.1), LonLatPoint(10.16, 60.14), LonLatPoint(10.2, 60.2)), near.walkerPath)
        assertFalse(near.walkerElsewhere)
        assertTrue(away.walkerElsewhere)
        val official = page { }!!.rows.single()
        assertFalse(official.summary.byWalker)
        assertTrue(official.walkerPath.isEmpty())
        // What a phone keeps of a favourite, and what a line of another shape does.
        assertEquals(near.summary, RoutesJson.summaryOf(RoutesJson.write(near.summary)))
        assertEquals(official.summary, RoutesJson.summaryOf(RoutesJson.write(official.summary)))
        assertNull(RoutesJson.page(searchBody(listOf(walkerBody("w") { put("walker_path", JSONArray("[[10.1]]")) }))))
        val long = JSONArray(List(65) { JSONArray(listOf(10.1, 60.1)) })
        assertNull(RoutesJson.page(searchBody(listOf(walkerBody("w") { put("walker_path", long) }))))
    }

    @Test
    fun `what a walker has not told is null in the answer, and none in the preview`() {
        val silent = RoutesJson.preview(walkerPreviewBody("w"))!!
        assertEquals(WalkerNotes(null, null, null, null), silent.notes)
        assertTrue(silent.notice.byWalker)
        assertEquals("Kari Eksempel", silent.notice.author)
        assertEquals(RouteLicence.BY, silent.notice.licence)

        val told =
            RoutesJson.preview(
                walkerPreviewBody("w", notice = walkerNotice(author = null, licence = CC0)) {
                    put("description", " Over myra. ").put("access", "").put("changes", "Kortet ned.")
                    put("credit", JSONObject("""{"title":"Eksempelruta","author":null,"licence":"CC0","original":null}"""))
                },
            )!!
        assertEquals(WalkerNotes("Over myra.", null, "Kortet ned.", WalkerNotes.Original("Eksempelruta", null, "CC0")), told.notes)
        assertNull(told.notice.author)
        assertEquals(RouteLicence.ZERO, told.notice.licence)

        val official = RoutesJson.preview(previewBody(routeBody("a")))!!
        assertNull(official.notes)
        assertFalse(official.notice.byWalker)
        assertNull("Kartverket is no walker", official.notice.author)
    }

    @Test
    fun `an answer of another shape is not used at all`() {
        assertNull(page { put("shape", "spiral") })
        assertNull(page { put("bounds", org.json.JSONArray(listOf(11, 60, 10, 61))) })
        assertNull(page { put("marker", org.json.JSONArray(listOf(200, 60))) })
        assertNull(page { put("name", 7) })
        assertNull(page { put("follow_reason", "<b>no</b>") })
        assertNull(page { remove("follow") })
        assertNull(RoutesJson.page(null))
    }

    @Test
    fun `a key the app does not know changes nothing`() {
        assertNotNull(page { put("weather", "sun") })
    }

    @Test
    fun `the day of the source is one of the calendar or none`() {
        assertEquals("2026-12-15", page {}!!.notice.sourceDay)
        val body = searchBody(emptyList()).apply { getJSONObject("notice").put("source_updated", "2026-02-31T00:00:00Z") }
        assertNull(RoutesJson.page(body)!!.notice.sourceDay)
    }

    @Test
    fun `GET routes id keeps preview facts separate from the source date and validates optional counts`() {
        fun read(change: JSONObject.() -> Unit) = RoutesJson.preview(previewBody(routeBody("a", change)))
        val preview = read { put("added_on", "2024-02-29").put("segment_count", 19).put("mapped_m", 8500).put("road_m", 0) }!!
        assertEquals("2026-12-15", preview.notice.sourceDay)
        assertEquals("2024-02-29", preview.addedOn)
        assertEquals(19, preview.segmentCount)
        assertEquals(8500, preview.mappedM)
        assertEquals(0, preview.roadM)
        assertNull(read { put("added_on", "2025-02-29") }!!.addedOn)
        assertNull(read { put("segment_count", 0) })
        assertNull(read { put("road_m", -1) })
        assertNull(read { put("mapped_m", 1.5) })
    }

    @Test
    fun `what walkers have written is read in the server's order, with a place only where they marked one`() {
        val there = LonLatPoint(10.15, 60.15)
        val body = reportsBody(reportBody("danger", "Snøskavl over stien.", at = there), reportBody("info", "Fin sti.", "2026-12-24"))
        assertEquals(
            listOf(
                RouteMessage(RouteMessage.Kind.DANGER, "Snøskavl over stien.", "2026-12-20", there),
                RouteMessage(RouteMessage.Kind.INFO, "Fin sti.", "2026-12-24", null),
            ),
            RoutesJson.messages(body),
        )
        assertEquals("nobody has written", emptyList<RouteMessage>(), RoutesJson.messages(reportsBody()))
    }

    @Test
    fun `messages of another shape are none that can be told, and not told as nothing written`() {
        assertNull(RoutesJson.messages(reportsBody(reportBody("rumour"))))
        assertNull("a complaint about privacy is never public", RoutesJson.messages(reportsBody(reportBody("privacy"))))
        assertNull(RoutesJson.messages(reportsBody(reportBody(day = "2026-13-40"))))
        assertNull(RoutesJson.messages(reportsBody(reportBody().put("message", JSONObject.NULL))))
        assertNull(RoutesJson.messages(reportsBody(*Array(51) { reportBody() })))
        assertNull(RoutesJson.messages(JSONObject()))
        assertNull(RoutesJson.messages(null))
    }

    @Test
    fun `the tiles are only ever the site's own`() {
        fun tiles(address: String) =
            RoutesJson.tiles(JSONObject().put("tiles", address).put("minzoom", 6).put("maxzoom", 12), "https://turlink.no/")
        assertEquals("https://turlink.no/api/routes/map/v1/{z}/{x}/{y}", tiles("/api/routes/map/v1/{z}/{x}/{y}")?.url)
        assertNull(tiles("https://elsewhere.example/{z}/{x}/{y}"))
        assertNull(tiles("//elsewhere.example/api/routes/map/v1/{z}/{x}/{y}"))
        assertNull(tiles("/api/routes/map/../../me/{z}/{x}/{y}"))
    }

    @Test
    fun `the whole line is of the route and the publication that were asked for`() {
        val body =
            JSONObject("""{"revision":"7","id":"a","exact":true,"lines":[[[10,60],[10.1,60]],[[11,60],[11,61]]],"section_lines":[1]}""")
        assertEquals(listOf(1), RoutesJson.whole(body, "a", "7")?.partLines)
        assertNull(RoutesJson.whole(body, "b", "7"))
        assertNull(RoutesJson.whole(body, "a", "8"))
        assertNull(RoutesJson.whole(body.put("section_lines", org.json.JSONArray(listOf(3))), "a", "7"))
    }

    @Test
    fun publishedReportImagesAreValidatedAndRetainedInOrder() {
        val first = "10000000-0000-4000-8000-000000000001"
        val next = "10000000-0000-4000-8000-000000000002"

        fun read(vararg ids: String) = RoutesJson.messages(reportsBody(reportBody().put("photo_ids", org.json.JSONArray(ids.toList()))))
        assertNull(read("../private"))
        assertNull(read(first, first))
        assertEquals(listOf(first, next), read(first, next)!!.single().photoIds)
    }
}
